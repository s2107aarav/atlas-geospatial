"""Offline unit self-checks for E2E harness helpers and native JSON reporter."""

from __future__ import annotations

import json
import socket
import subprocess
import sys
import threading
from pathlib import Path

import pytest
import rasterio

from helpers.config import load_config
from helpers.fixture_helper import (
    create_blank_png,
    create_corrupt_file,
    create_structured_csv,
    create_synthetic_geotiff,
    find_eurosat_png,
    find_eurosat_tif,
    find_sample_image,
)
from helpers.http_client import AtlasApiClient
from helpers.redis_helper import RedisHelper
from helpers.workspace_helper import IsolatedWorkspace

pytestmark = [pytest.mark.harness_self_check, pytest.mark.mode_static]


def test_self_check_config_loads_and_finds_repo_root() -> None:
    cfg = load_config()
    assert cfg.repo_root.is_dir()
    assert (cfg.repo_root / "e2e-tests" / "pytest.ini").is_file()
    assert cfg.ai_python.is_file()
    assert cfg.redis_port > 0


def test_self_check_redis_helper_resp2_against_ephemeral_socket() -> None:
    srv = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    srv.bind(("127.0.0.1", 0))
    srv.listen(4)
    port = srv.getsockname()[1]

    def _serve() -> None:
        for _ in range(3):
            conn, _ = srv.accept()
            with conn:
                data = conn.recv(4096)
                if b"PING" in data:
                    conn.sendall(b"+PONG\r\n")
                elif b"TTL" in data:
                    conn.sendall(b":42\r\n")
                elif b"SCAN" in data:
                    conn.sendall(
                        b"*2\r\n$1\r\n0\r\n*2\r\n$14\r\nratelimit:k1:1\r\n$14\r\nratelimit:k2:1\r\n"
                    )

    t = threading.Thread(target=_serve, daemon=True)
    t.start()
    try:
        helper = RedisHelper("127.0.0.1", port, timeout=2.0)
        assert helper.ping() == "PONG"
        assert helper.ttl("ratelimit:k1:1") == 42
        assert helper.keys("ratelimit:*") == ["ratelimit:k1:1", "ratelimit:k2:1"]
    finally:
        srv.close()


def test_self_check_workspace_isolation_never_mutates_repo(tmp_path: Path) -> None:
    cfg = load_config()
    ws = IsolatedWorkspace(tmp_path, cfg.repo_root)
    ws_root = ws.create("isolation")
    copied = ws.copy_tree("scripts/run-local.sh")
    assert copied.is_file()
    original_content = (cfg.repo_root / "scripts" / "run-local.sh").read_text(encoding="utf-8")
    copied.write_text("# mutated in temp workspace only\n", encoding="utf-8")
    assert (cfg.repo_root / "scripts" / "run-local.sh").read_text(encoding="utf-8") == original_content

    linked = ws.symlink_rel("sample_images")
    assert linked.is_symlink()
    assert (ws_root / "sample_images" / "Forest_1.tif").is_file()


def test_self_check_api_client_header_cloning() -> None:
    client = AtlasApiClient("http://127.0.0.1:8080/api/v1/intelligence", api_key="secret-123")
    assert client.session.headers["X-API-Key"] == "secret-123"

    no_auth = client.without_auth()
    assert "X-API-Key" not in no_auth.session.headers
    assert client.session.headers["X-API-Key"] == "secret-123"

    wrong_auth = client.with_api_key("wrong")
    assert wrong_auth.session.headers["X-API-Key"] == "wrong"

    custom = client.with_headers({"Origin": "http://localhost:4173"})
    assert custom.session.headers["Origin"] == "http://localhost:4173"
    assert custom.session.headers["X-API-Key"] == "secret-123"


def test_self_check_fixture_generators_and_locators(tmp_path: Path) -> None:
    sample = find_sample_image("Forest_1.tif")
    with rasterio.open(sample) as src:
        assert src.count == 13

    assert find_eurosat_png("Forest", 1).is_file()
    assert find_eurosat_tif("Forest", 1).is_file()

    syn_tif = create_synthetic_geotiff(tmp_path / "syn.tif", bands=6, width=64, height=64)
    with rasterio.open(syn_tif) as src:
        assert src.count == 6
        assert src.width == 64
        assert src.height == 64

    corrupt = create_corrupt_file(tmp_path / "bad.tif")
    assert corrupt.read_bytes() == b"NOT_A_TIFF"

    csv_path = create_structured_csv(tmp_path / "obs.csv")
    assert "Crane collapse" in csv_path.read_text(encoding="utf-8")

    blank_png = create_blank_png(tmp_path / "blank.png", width=64, height=64)
    assert blank_png.is_file() and blank_png.stat().st_size > 0


def test_self_check_json_report_and_zero_skip_enforcement(tmp_path: Path) -> None:
    import os
    import shutil

    cfg = load_config()
    e2e_dir = cfg.repo_root / "e2e-tests"
    shutil.copy2(e2e_dir / "pytest.ini", tmp_path / "pytest.ini")
    dummy_test = tmp_path / "test_dummy_report.py"
    dummy_test.write_text(
        "import pytest\n"
        "@pytest.mark.tier1\n"
        "@pytest.mark.mode_static\n"
        "@pytest.mark.req_r1\n"
        "def test_ok():\n"
        "    assert 1 == 1\n",
        encoding="utf-8",
    )
    report_out = tmp_path / "report.json"
    env = os.environ.copy()
    existing_pp = env.get("PYTHONPATH", "")
    env["PYTHONPATH"] = f"{e2e_dir}{os.pathsep}{existing_pp}" if existing_pp else str(e2e_dir)

    proc = subprocess.run(
        [
            sys.executable,
            "-m",
            "pytest",
            "-c",
            "pytest.ini",
            f"--basetemp={tmp_path / 'bt'}",
            "-p",
            "conftest",
            "--e2e-mode=static",
            "--e2e-tier=1",
            f"--json-report-path={report_out}",
            "test_dummy_report.py",
        ],
        cwd=str(tmp_path),
        env=env,
        capture_output=True,
        text=True,
        timeout=30,
        check=False,
    )
    assert proc.returncode == 0, proc.stdout + proc.stderr
    data = json.loads(report_out.read_text(encoding="utf-8"))
    assert data["schema_version"] == "1.0"
    assert data["summary"]["passed"] == 1
    assert data["summary"]["skipped"] == 0
    assert data["tests"][0]["tier"] == "tier1"
    assert data["tests"][0]["mode"] == "mode_static"
    assert data["tests"][0]["requirements"] == ["R1"]

    # Also verify strict zero-skip enforcement rejects skipped tests under --e2e-mode=live
    skip_test = tmp_path / "test_dummy_skip.py"
    skip_test.write_text(
        "import pytest\n"
        "@pytest.mark.tier1\n"
        "@pytest.mark.mode_live\n"
        "@pytest.mark.req_r1\n"
        "def test_should_not_skip():\n"
        "    pytest.skip('forbidden skip')\n",
        encoding="utf-8",
    )
    skip_report = tmp_path / "skip_report.json"
    proc_skip = subprocess.run(
        [
            sys.executable,
            "-m",
            "pytest",
            "-c",
            "pytest.ini",
            f"--basetemp={tmp_path / 'bt_skip'}",
            "-p",
            "conftest",
            "--e2e-mode=live",
            "--e2e-tier=1",
            f"--json-report-path={skip_report}",
            "test_dummy_skip.py",
        ],
        cwd=str(tmp_path),
        env=env,
        capture_output=True,
        text=True,
        timeout=30,
        check=False,
    )
    assert proc_skip.returncode != 0, "Zero-skip policy must fail non-zero when a test skips in live mode"
    assert "zero-skip" in (proc_skip.stdout + proc_skip.stderr).lower()
    skip_data = json.loads(skip_report.read_text(encoding="utf-8"))
    assert skip_data["summary"]["skipped"] == 1
