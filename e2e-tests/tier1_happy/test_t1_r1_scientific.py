"""Tier 1 — R1 Scientific & Experimental Integrity happy-path tests."""

from __future__ import annotations

import json
from pathlib import Path

import pytest

from helpers.research_checks import check_deployed_results

pytestmark = [pytest.mark.tier1, pytest.mark.req_r1]


@pytest.mark.mode_static
def test_t1_r1_01_raw_benchmark_artifacts_valid(e2e_config) -> None:
    geors_path = e2e_config.repo_root / "research_revision/results/raw/georsclip_rsitmd_regenerated.json"
    prithvi_path = e2e_config.repo_root / "research_revision/results/raw/prithvi_eurosat_500.json"
    assert geors_path.is_file(), f"Missing {geors_path}"
    assert prithvi_path.is_file(), f"Missing {prithvi_path}"

    geors = json.loads(geors_path.read_text(encoding="utf-8"))
    assert geors["text_to_image"]["R@1"] == pytest.approx(12.35, abs=0.05)
    assert geors["text_to_image"]["R@5"] == pytest.approx(38.58, abs=0.05)
    assert geors["text_to_image"]["R@10"] == pytest.approx(55.31, abs=0.05)
    assert geors["cache"]["embedding_dimension"] == 512

    prithvi = json.loads(prithvi_path.read_text(encoding="utf-8"))
    assert prithvi["model"]["is_pretrained"] is True
    assert prithvi["model"]["embedding_dimension"] == 768
    assert prithvi["model"]["input_bands"] == ["B02", "B03", "B04", "B8A", "B11", "B12"]
    emb_modes = [m for m in prithvi["modes"] if m.get("mode") == "embedding_only"]
    assert len(emb_modes) == 1
    assert emb_modes[0]["R@1"] == pytest.approx(67.60, abs=0.05)
    assert emb_modes[0]["R@5"] == pytest.approx(88.00, abs=0.05)
    assert emb_modes[0]["R@10"] == pytest.approx(94.80, abs=0.05)


@pytest.mark.mode_static
def test_t1_r1_02_benchmark_guide_matches_recorded_retrieval(e2e_config) -> None:
    text = (e2e_config.repo_root / "docs/BENCHMARKS.md").read_text(encoding="utf-8")
    assert "12.35%" in text and "67.60%" in text
    assert "55.60%" in text and "underperformed" in text
    assert "synthetic" in text.lower() and "proxy" in text.lower()


@pytest.mark.mode_static
def test_t1_r1_03_deployed_results_record_distinct_http_cases(e2e_config) -> None:
    path = e2e_config.repo_root / "research_revision/results/case_study/ablation_results.json"
    check_deployed_results(json.loads(path.read_text(encoding="utf-8")))


@pytest.mark.mode_static
def test_t1_r1_04_change_benchmark_preserves_complete_denominator(e2e_config) -> None:
    path = e2e_config.repo_root / "research_revision/results/raw/cva_levir_cdplus.json"
    result = json.loads(path.read_text(encoding="utf-8"))
    assert result["n_images"] == 348
    assert 0 <= result["f1"] <= 1
    assert 0 <= result["iou"] <= 1


@pytest.mark.mode_live
def test_t1_r1_05_ablation_integration_runs_genuinely(
    e2e_config, live_backend, live_postgres, isolated_workspace
) -> None:
    ws = isolated_workspace.create("ablation")
    script_rel = "research_revision/experiments/ablation/ablation_integration.py"
    copied_script = isolated_workspace.copy_tree(script_rel)
    out_file = ws / "deployed-workflow.json"

    env = {
        "APP_API_KEY": e2e_config.api_key,
        "E2E_API_URL": e2e_config.api_base_url,
    }
    proc = isolated_workspace.run(
        [str(e2e_config.ai_python), str(copied_script), "--out", str(out_file)],
        cwd=ws,
        env=env,
        timeout=180,
    )
    assert proc.returncode == 0, f"ablation_integration.py failed:\n{proc.stdout}\n{proc.stderr}"

    check_deployed_results(json.loads(out_file.read_text(encoding="utf-8")))


@pytest.mark.mode_live
def test_t1_r1_06_persist_lahaina_case_verifies_replay(
    e2e_config, live_backend, live_postgres, tmp_path: Path
) -> None:
    import os
    import subprocess

    base_origin = e2e_config.api_base_url.split("/api/v1/")[0]
    script = e2e_config.repo_root / "research_revision/experiments/case_study/persist_lahaina_case.py"
    result_in = e2e_config.repo_root / "research_revision/results/case_study/lahaina/result.json"
    out_json = tmp_path / "persisted_case.json"

    env = os.environ.copy()
    env["APP_API_KEY"] = e2e_config.api_key
    proc = subprocess.run(
        [
            str(e2e_config.ai_python),
            str(script),
            "--base-url",
            base_origin,
            "--result",
            str(result_in),
            "--out",
            str(out_json),
        ],
        cwd=str(e2e_config.repo_root),
        env=env,
        capture_output=True,
        text=True,
        timeout=60,
        check=False,
    )
    assert proc.returncode == 0, f"persist_lahaina_case.py failed:\n{proc.stdout}\n{proc.stderr}"
    persisted = json.loads(out_json.read_text(encoding="utf-8"))
    assert persisted["replay"]["verify"]["valid"] is True

    bundle = json.loads((tmp_path / "persisted_replay_bundle.json").read_text(encoding="utf-8"))
    assert bundle["version"] == "replay/2"
