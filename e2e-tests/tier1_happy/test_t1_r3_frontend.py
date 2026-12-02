"""Tier 1 — R3 Frontend Quality & Honesty happy-path tests."""

from __future__ import annotations

import re
import subprocess
from pathlib import Path

import pytest

pytestmark = [pytest.mark.tier1, pytest.mark.req_r3]


@pytest.mark.mode_static
def test_t1_r3_01_frontend_vitest_passes(e2e_config) -> None:
    frontend_dir = e2e_config.repo_root / "frontend"
    proc = subprocess.run(
        ["npm", "test"],
        cwd=str(frontend_dir),
        capture_output=True,
        text=True,
        timeout=90,
        check=False,
    )
    assert proc.returncode == 0, f"npm test failed:\n{proc.stdout}\n{proc.stderr}"


@pytest.mark.mode_static
def test_t1_r3_02_frontend_eslint_terminates_cleanly(e2e_config) -> None:
    frontend_dir = e2e_config.repo_root / "frontend"
    proc_npx = subprocess.run(
        ["npx", "eslint", "."],
        cwd=str(frontend_dir),
        capture_output=True,
        text=True,
        timeout=25,
        check=False,
    )
    assert proc_npx.returncode == 0, f"npx eslint . failed:\n{proc_npx.stdout}\n{proc_npx.stderr}"

    proc_npm = subprocess.run(
        ["npm", "run", "lint"],
        cwd=str(frontend_dir),
        capture_output=True,
        text=True,
        timeout=25,
        check=False,
    )
    assert proc_npm.returncode == 0, f"npm run lint failed:\n{proc_npm.stdout}\n{proc_npm.stderr}"


@pytest.mark.mode_static
def test_t1_r3_03_makefile_lint_unmasked_and_passes(e2e_config) -> None:
    makefile = (e2e_config.repo_root / "Makefile").read_text(encoding="utf-8")
    lint_match = re.search(r"^lint:\s*\n((?:\t.*\n?)+)", makefile, flags=re.MULTILINE)
    assert lint_match, "lint target missing from Makefile"
    assert "|| true" not in lint_match.group(1), "Makefile lint target must not mask errors with || true"

    proc = subprocess.run(
        ["make", "lint"],
        cwd=str(e2e_config.repo_root),
        capture_output=True,
        text=True,
        timeout=30,
        check=False,
    )
    assert proc.returncode == 0, f"make lint failed:\n{proc.stdout}\n{proc.stderr}"


@pytest.mark.mode_static
def test_t1_r3_04_frontend_vite_build_succeeds_in_isolated_outdir(
    e2e_config, tmp_path: Path
) -> None:
    frontend_dir = e2e_config.repo_root / "frontend"
    out_dir = tmp_path / "dist"
    proc = subprocess.run(
        ["npm", "run", "build", "--", "--outDir", str(out_dir)],
        cwd=str(frontend_dir),
        capture_output=True,
        text=True,
        timeout=90,
        check=False,
    )
    assert proc.returncode == 0, f"npm run build failed:\n{proc.stdout}\n{proc.stderr}"
    assert (out_dir / "index.html").is_file()
    assets = list((out_dir / "assets").glob("*.js")) if (out_dir / "assets").is_dir() else []
    assert len(assets) >= 1, "Expected bundled JS assets in Vite build output"


@pytest.mark.mode_live
def test_t1_r3_05_frontend_honest_rgb_viewer_and_band_labels(
    e2e_config, live_frontend
) -> None:
    import requests

    resp = requests.get(live_frontend, timeout=5.0)
    assert resp.status_code == 200
    assert "<div id=\"root\"" in resp.text or "root" in resp.text

    viewer_src = (e2e_config.repo_root / "frontend/src/components/FalseColorViewer.jsx").read_text(
        encoding="utf-8"
    )
    lower = viewer_src.lower()
    assert "rgb" in lower and ("approx" in lower or "tint" in lower or "client-side" in lower), (
        "FalseColorViewer must transparently disclose client-side RGB canvas visualization"
    )

    explain_src = (e2e_config.repo_root / "frontend/src/components/ExplainabilityPanel.jsx").read_text(
        encoding="utf-8"
    )
    assert "B02-B07" not in explain_src and "B2-B7" not in explain_src and "B2–B7" not in explain_src


@pytest.mark.mode_live
def test_t1_r3_06_backend_media_endpoints_serve_png_and_tif_with_cors(
    api_client, live_frontend
) -> None:
    cors_client = api_client.with_headers({"Origin": live_frontend})

    png_resp = cors_client.get("/image/Forest/Forest_1.png")
    assert png_resp.status_code == 200, f"PNG fetch failed: {png_resp.status_code}"
    assert "image/png" in png_resp.headers.get("Content-Type", "").lower()
    assert png_resp.content.startswith(b"\x89PNG\r\n\x1a\n")
    acao = png_resp.headers.get("Access-Control-Allow-Origin", "")
    assert acao in ("*", live_frontend), f"Missing CORS Access-Control-Allow-Origin: {png_resp.headers}"

    tif_resp = cors_client.get("/tif/Forest/Forest_1.tif")
    assert tif_resp.status_code == 200, f"TIFF fetch failed: {tif_resp.status_code}"
    assert len(tif_resp.content) > 1000
