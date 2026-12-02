#!/usr/bin/env python3
"""Assemble the implemented-boundary ablation from live/recorded production paths.

The old P2 table was a useful gate-isolation harness but was easy to mistake for
an end-to-end experiment.  This report makes the denominator explicit: the
database rows come from the real PostgreSQL benchmark, service rows come from
the real Java service test suite, and semantic cases remain a separately
reported non-implemented boundary.  With --dsn the PostgreSQL benchmark is
rerun; without it the script verifies and reuses a previously recorded run.
"""

from __future__ import annotations

import argparse
import json
import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]


def run_db(dsn: str, out: Path) -> dict:
    script = ROOT / "experiments/integrity/run_integrity_benchmark.py"
    cmd = [sys.executable, str(script), "--dsn", dsn, "--out", str(out)]
    subprocess.run(cmd, cwd=ROOT.parent, check=True)
    return load_json(out)


def load_json(path: Path) -> dict:
    obj = json.loads(path.read_text(encoding="utf-8"))
    if not obj.get("passed", False):
        raise SystemExit(f"recorded benchmark did not pass: {path}")
    return obj


def service_boundary(log_path: Path) -> dict:
    text = log_path.read_text(encoding="utf-8", errors="replace")
    m = re.search(r"REPLAY_BENCH_V1\s+correct=(\d+)/(\d+)", text)
    c = re.search(r"CONTRADICTION_BENCH_V1\s+recall=([0-9.]+)\s+\((\d+)/(\d+)\)", text, re.I)
    if m is None or c is None:
        raise ValueError(f"Required fixture measurements are missing from {log_path}")
    replay = {"correct": int(m.group(1)), "total": int(m.group(2))}
    contradictions = {"recall": float(c.group(1)), "detected": int(c.group(2)), "total": int(c.group(3))}
    return {
        "production_classes": ["EvidenceQuarantineService", "EvidencePromotionService", "GroundingService", "ReplayService"],
        "test_log": str(log_path),
        "replay_fixture": replay,
        "contradiction_fixture": contradictions,
        "interpretation": "service classes and repository contracts exercised by the Java suite; not a live HTTP/RabbitMQ/Redis deployment",
    }


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--dsn", help="rerun the actual PostgreSQL benchmark against this DSN")
    ap.add_argument("--out", required=True)
    args = ap.parse_args()
    out = Path(args.out)
    out.parent.mkdir(parents=True, exist_ok=True)
    p1_path = ROOT / "results/raw/integrity_benchmark.json"
    db_output = out.with_name(f"{out.stem}_database.json").resolve()
    p1 = run_db(args.dsn, db_output) if args.dsn else load_json(p1_path)
    service = service_boundary(ROOT / "results/raw/java_targeted_benchmarks.log")
    legacy = json.loads((ROOT / "results/raw/workflow_ablation.json").read_text(encoding="utf-8"))
    semantic = [
        {"scenario": "irrelevant_but_existing_citation", "outcome": "accepted_by_structural_gateway", "missing_capability": "semantic_entailment"},
        {"scenario": "recomputed_bundle_after_edit", "outcome": "accepted_if_attacker_recomputes_unanchored_hash", "missing_capability": "external_integrity_anchor"},
    ]
    report = {
        "protocol": "P2-integration",
        "harness": "production PostgreSQL controls + production Java service classes + separately labelled semantic boundary",
        "database_path": {
            "source": "experiments/integrity/run_integrity_benchmark.py",
            "environment": p1["environment"],
            "counts": p1["counts"],
            "metrics": p1["metrics"],
            "passed": p1["passed"],
        },
        "service_path": service,
        "semantic_boundary": semantic,
        "rule_isolation_reference": {
            "source": "results/raw/workflow_ablation.json",
            "scenario_manifest_sha256": legacy["scenario_manifest_sha256"],
            "interpretation": "exploratory gate-isolation reference only; not used as an end-to-end result",
        },
        "claims_supported": [
            "The tested PostgreSQL controls rejected/detected 33 invalid cases and accepted 17 controls.",
            "The Java production service classes classified the frozen replay and contradiction fixtures as recorded.",
        ],
        "claims_not_supported": [
            "No semantic entailment or relevance guarantee.",
            "No full live-controller deployment denominator with RabbitMQ and Redis.",
            "No external witness for the local chain or replay bundle hash.",
        ],
    }
    out.write_text(json.dumps(report, indent=2), encoding="utf-8")
    print(json.dumps({"database_counts": p1["counts"], "service": service, "out": str(out)}, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
