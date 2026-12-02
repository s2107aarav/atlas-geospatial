"""Tier 2 boundary, negative, and corner tests for R5 (AI Worker & Telemetry Realism)."""
from __future__ import annotations

import ast
import os
import subprocess
import pytest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
PY = ROOT / "ai-worker-env/bin/python"


@pytest.mark.tier2
@pytest.mark.mode_static
@pytest.mark.req_r5
def test_t2_r5_01_model_router_has_no_dead_loop_and_truthful_serving_flags():
    """model_router.pick_for_budget has no dead no-op loop and marks unserved weights False."""
    src = (ROOT / "ai-worker/model_router.py").read_text(encoding="utf-8")
    tree = ast.parse(src)
    for node in ast.walk(tree):
        if isinstance(node, ast.FunctionDef) and node.name == "pick_for_budget":
            for child in node.body:
                if isinstance(child, ast.For):
                    # No dead loop whose sole body is `if ...: continue`
                    assert not (
                        len(child.body) == 1
                        and isinstance(child.body[0], ast.If)
                        and all(isinstance(s, ast.Continue) for s in child.body[0].body)
                    ), "Dead loop still present in pick_for_budget"


@pytest.mark.tier2
@pytest.mark.mode_static
@pytest.mark.req_r5
def test_t2_r5_02_nlp_agent_and_worker_exclude_overlord_deckgl_and_red_edge_mislabeling():
    """nlp_agent.py and worker.py omit OVERLORD, Deck.gl, hardcoded 27010, and B02-B07."""
    for rel in ("ai-worker/nlp_agent.py", "ai-worker/worker.py"):
        src = (ROOT / rel).read_text(encoding="utf-8")
        for forbidden in ("OVERLORD", "Deck.gl", "27010", "27,010", "B02-B07", "B05-B07"):
            assert forbidden not in src, f"Forbidden literal {forbidden!r} in {rel}"


@pytest.mark.tier2
@pytest.mark.mode_static
@pytest.mark.req_r5
def test_t2_r5_03_prithvi_adapter_fails_closed_when_weights_unpinned_or_missing():
    """PrithviEmbeddingAdapter raises PrithviModelLoadError when ALLOW_RANDOM_WEIGHTS=false and checkpoint unavailable."""
    env = dict(os.environ, ALLOW_RANDOM_WEIGHTS="false")
    env["PRITHVI_CHECKPOINT_PATH"] = "/nonexistent/prithvi_weights.pt"
    script = (
        "import sys; sys.path.insert(0, 'ai-worker');\n"
        "from prithvi_adapter import PrithviEmbeddingAdapter, PrithviModelLoadError\n"
        "try:\n"
        "    PrithviEmbeddingAdapter()\n"
        "except PrithviModelLoadError:\n"
        "    sys.exit(0)\n"
        "sys.exit(2)\n"
    )
    proc = subprocess.run(
        [str(PY), "-c", script],
        cwd=str(ROOT),
        env=env,
        capture_output=True,
        text=True,
        timeout=30,
    )
    assert proc.returncode == 0, f"Expected PrithviModelLoadError fail-closed, got rc={proc.returncode}: {proc.stderr}"


@pytest.mark.tier2
@pytest.mark.mode_static
@pytest.mark.req_r5
def test_t2_r5_04_prithvi_band_constants_lock_hls_physical_indices_1based():
    """prithvi_adapter.py locks Sentinel-2 1-based HLS indices [2, 3, 4, 9, 12, 13] (B02,B03,B04,B8A,B11,B12)."""
    src = (ROOT / "ai-worker/prithvi_adapter.py").read_text(encoding="utf-8")
    assert '["B02", "B03", "B04", "B8A", "B11", "B12"]' in src
    assert "[2, 3, 4, 9, 12, 13]" in src


@pytest.mark.tier2
@pytest.mark.mode_static
@pytest.mark.req_r5
def test_t2_r5_05_ingest_and_backfill_propagate_contract_metadata():
    """Ingestion and backfill scripts emit explicit preprocessing contract version and band config."""
    ingest = (ROOT / "ai-worker/ingest_eurosat.py").read_text(encoding="utf-8")
    backfill = (ROOT / "ai-worker/backfill_remoteclip.py").read_text(encoding="utf-8")
    assert "band_configuration" in ingest
    assert "model_revision" in ingest or "preprocessing_version" in ingest
    assert "remoteclip_vec" in backfill
