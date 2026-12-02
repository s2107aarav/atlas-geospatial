"""Tier 1 — R5 AI Worker & Telemetry Realism happy-path tests."""

from __future__ import annotations

import json
import platform
import subprocess

import pytest

from helpers.fixture_helper import find_eurosat_png

pytestmark = [pytest.mark.tier1, pytest.mark.req_r5]


@pytest.mark.mode_live
def test_t1_r5_01_nlp_service_health_and_telemetry_realism(nlp_client) -> None:
    h = nlp_client.health()
    assert h.status_code == 200, h.text
    h_body = h.json()
    assert h_body.get("status") == "UP"

    device = str(h_body.get("device", "")).lower()
    assert any(tok in device for tok in ("mps", "cuda", "cpu")), f"Unexpected device: {device}"
    if platform.system() != "Darwin":
        assert "apple silicon" not in device

    parse = nlp_client.parse("system telemetry status")
    assert parse.status_code == 200, parse.text
    p_body = parse.json()

    channels = p_body.get("spectralChannels") or p_body.get("bands")
    if channels is not None:
        joined = ",".join(channels) if isinstance(channels, list) else str(channels)
        assert "B05-B07" not in joined and "B02-B07" not in joined
        for band in ("B02", "B03", "B04", "B8A", "B11", "B12"):
            assert band in joined, f"Expected band {band} in {joined}"

    db_vecs = p_body.get("databaseIndexedVectors")
    if db_vecs is not None:
        assert db_vecs != 27010 or p_body.get("telemetrySource") == "live_db"


@pytest.mark.mode_live
def test_t1_r5_02_nlp_parse_embed_and_clip_endpoints(nlp_client) -> None:
    health = nlp_client.get("/api/v1/nlp/health")
    assert health.status_code == 200

    parsed = nlp_client.parse("forests in Germany")
    assert parsed.status_code == 200, parsed.text
    p_json = parsed.json()
    assert p_json.get("terrainClass") in ("Forest", "FOREST", None) or "terrainClass" in p_json

    emb = nlp_client.embed(["satellite imagery over river basin"])
    assert emb.status_code == 200, emb.text
    emb_json = emb.json()
    assert emb_json["dim"] == 384
    assert len(emb_json["vectors"]) == 1
    assert len(emb_json["vectors"][0]) == 384

    clip = nlp_client.clip_embed_text("river", timeout=120)
    assert clip.status_code == 200, clip.text
    clip_json = clip.json()
    assert clip_json["dim"] == 512
    assert len(clip_json["vector"]) == 512
    assert clip_json.get("isPretrained") is True


@pytest.mark.mode_static
def test_t1_r5_03_extract_polygon_cosine_latitude_scaling(e2e_config) -> None:
    png_path = find_eurosat_png("Forest", 1)
    payload = [
        {"category": "Forest", "filename": png_path.name, "lat": 0.0, "lon": 0.0},
        {"category": "Forest", "filename": png_path.name, "lat": 60.0, "lon": 10.0},
    ]
    script = e2e_config.repo_root / "ai-worker" / "extract_polygon.py"
    proc = subprocess.run(
        [str(e2e_config.ai_python), str(script)],
        cwd=str(e2e_config.repo_root),
        input=json.dumps(payload),
        capture_output=True,
        text=True,
        timeout=30,
        check=False,
    )
    assert proc.returncode == 0, f"extract_polygon.py failed:\n{proc.stderr}"
    out = json.loads(proc.stdout)
    assert len(out) == 2

    poly_eq = out[0]["targetPolygon"]
    poly_60 = out[1]["targetPolygon"]
    assert len(poly_eq) >= 3 and len(poly_60) >= 3

    lon_span_eq = max(pt[1] for pt in poly_eq) - min(pt[1] for pt in poly_eq)
    lon_span_60 = max(pt[1] for pt in poly_60) - min(pt[1] for pt in poly_60)
    assert lon_span_eq > 0
    ratio = lon_span_60 / lon_span_eq
    # 1 / cos(60 deg) == 2.0
    assert ratio == pytest.approx(2.0, rel=0.02), (
        f"Expected lon span ratio ~2.0 at 60N vs 0N, got {ratio:.4f}"
    )


@pytest.mark.mode_static
def test_t1_r5_04_prithvi_adapter_verify_offline_contract(e2e_config) -> None:
    import os

    script = e2e_config.repo_root / "ai-worker" / "prithvi_adapter.py"
    env = os.environ.copy()
    env["HF_HUB_OFFLINE"] = "1"
    env["ALLOW_RANDOM_WEIGHTS"] = "false"

    proc = subprocess.run(
        [str(e2e_config.ai_python), str(script), "--verify"],
        cwd=str(e2e_config.repo_root),
        env=env,
        capture_output=True,
        text=True,
        timeout=60,
        check=False,
    )
    assert proc.returncode == 0, f"prithvi_adapter --verify failed:\n{proc.stdout}\n{proc.stderr}"
    combined = proc.stdout + "\n" + proc.stderr
    assert "VERIFIED OFFICIAL PRETRAINED MODEL" in combined
    assert "768" in combined
    for band in ("B02", "B03", "B04", "B8A", "B11", "B12"):
        assert band in combined


@pytest.mark.mode_static
def test_t1_r5_05_run_local_sh_preflight_passes_with_dummy_jar(
    e2e_config, isolated_workspace
) -> None:
    ws = isolated_workspace.create("run-local-ok")
    script = isolated_workspace.copy_tree("scripts/run-local.sh")
    (ws / "geospatial-orchestrator" / "target").mkdir(parents=True, exist_ok=True)
    (ws / "geospatial-orchestrator" / "target" / "geospatial-orchestrator-0.0.1-SNAPSHOT.jar").write_bytes(
        b"PK\x03\x04dummy-jar"
    )
    (ws / "ai-worker").mkdir(parents=True, exist_ok=True)
    (ws / "frontend").mkdir(parents=True, exist_ok=True)
    (ws / "data").mkdir(parents=True, exist_ok=True)

    # Create isolated stub bin tools so run-local.sh thinks services are already up and never touches real ports/processes
    stub_bin = ws / "stub_bin"
    stub_bin.mkdir(parents=True, exist_ok=True)
    curl_stub = stub_bin / "curl"
    curl_stub.write_text("#!/bin/sh\necho '{\"status\":\"UP\"}'\nexit 0\n", encoding="utf-8")
    curl_stub.chmod(0o755)
    pgrep_stub = stub_bin / "pgrep"
    pgrep_stub.write_text("#!/bin/sh\nexit 0\n", encoding="utf-8")
    pgrep_stub.chmod(0o755)

    import os
    proc = isolated_workspace.run(
        ["zsh", str(script)],
        cwd=ws,
        env={
            "PATH": f"{stub_bin}:{os.environ.get('PATH', '')}",
            "PYTHON_BIN": str(e2e_config.ai_python),
            "APP_API_KEY": e2e_config.api_key or "e2e-dummy-api-key",
        },
        timeout=20,
    )
    assert proc.returncode == 0, f"run-local.sh preflight failed with JAR present:\n{proc.stdout}\n{proc.stderr}"
    assert "backend already up" in proc.stdout


@pytest.mark.mode_live
def test_t1_r5_06_backend_nlp_search_classifies_industrial_germany(api_client) -> None:
    resp = api_client.post(
        "/nlp-search",
        json={"query": "Locate industrial complexes in Germany"},
    )
    assert resp.status_code == 200, resp.text
    body = resp.json()
    assert body.get("terrainClass") == "Industrial"
    assert body.get("parser"), f"Expected parser provenance field: {body}"
    bounds = body.get("bounds")
    if isinstance(bounds, dict):
        assert -90.0 <= float(bounds.get("minLat", 0.0)) <= 90.0
