"""Tier 2 boundary, negative, and corner tests for R1 (Scientific Integrity)."""
from __future__ import annotations

import json
import pytest

from helpers.research_checks import check_deployed_results
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]


@pytest.mark.tier2
@pytest.mark.mode_static
@pytest.mark.req_r1
def test_t2_r1_01_benchmark_guide_states_evaluation_boundaries():
    text = (ROOT / "docs/BENCHMARKS.md").read_text(encoding="utf-8")
    assert "geographic generalization" in text
    assert "single repeated frame" in text.lower()
    assert "have not been remeasured" in text


@pytest.mark.tier2
@pytest.mark.mode_static
@pytest.mark.req_r1
def test_t2_r1_02_ablation_json_retains_per_case_http_evidence():
    path = ROOT / "research_revision/results/case_study/ablation_results.json"
    check_deployed_results(json.loads(path.read_text(encoding="utf-8")))


@pytest.mark.tier2
@pytest.mark.mode_static
@pytest.mark.req_r1
def test_t2_r1_03_prithvi_raw_metrics_within_unit_interval_and_paired_delta_negative():
    """Pinned EuroSAT Prithvi run preserves negative hybrid delta without duplicate leakage."""
    data = json.loads((ROOT / "research_revision/results/raw/prithvi_eurosat_500.json").read_text(encoding="utf-8"))
    by_mode = {row["mode"]: row for row in data["modes"]}
    emb_r1 = by_mode["embedding_only"]["R@1"]
    hyb_r1 = by_mode["hybrid_0.70_0.15_0.10_0.05"]["R@1"]
    assert 0.0 <= hyb_r1 < emb_r1 <= 100.0
    assert data["exact_content_duplicates_excluded"] == 0


@pytest.mark.tier2
@pytest.mark.mode_static
@pytest.mark.req_r1
def test_t2_r1_04_integrity_benchmark_zero_false_negatives_and_controls_clean():
    """PostgreSQL v2 integrity benchmark rejects all 33 constructed attacks and accepts all 17 controls."""
    data = json.loads((ROOT / "research_revision/results/raw/integrity_benchmark.json").read_text(encoding="utf-8"))
    counts = data["counts"]
    metrics = data["metrics"]
    assert counts["cases"] == 50
    assert counts["attack_or_invalid"] == 33
    assert counts["valid_controls"] == 17
    assert metrics["precision"] == 1.0 and metrics["recall"] == 1.0 and metrics["f1"] == 1.0


@pytest.mark.tier2
@pytest.mark.mode_static
@pytest.mark.req_r1
def test_t2_r1_05_cva_levir_cdplus_floor_f1_strictly_bounded():
    """Classical CVA/Otsu baseline across all 348 LEVIR-CD+ pairs remains transparently weak (F1 < 0.25)."""
    data = json.loads((ROOT / "research_revision/results/raw/cva_levir_cdplus.json").read_text(encoding="utf-8"))
    assert data["n_images"] == 348
    assert 0.0 < data["f1"] < 0.25
