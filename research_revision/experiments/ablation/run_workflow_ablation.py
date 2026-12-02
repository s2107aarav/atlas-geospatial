#!/usr/bin/env python3
"""Frozen rule-level workflow ablation for protocol P2.

This deliberately evaluates only deterministic gates that exist in the
repository.  It does not simulate semantic entailment and labels the
irrelevant-citation case as an accepted failure for every configuration.
"""

from __future__ import annotations

import hashlib
import json
from pathlib import Path


CONFIGS = {
    "A0_presence_only": {"provenance", "citation_presence"},
    "A1_provenance_quarantine": {"provenance", "citation_presence", "quarantine", "integrity"},
    "A2_plus_contradictions": {"provenance", "citation_presence", "quarantine", "integrity", "contradiction"},
    "A3_plus_case_and_replay": {"provenance", "citation_presence", "quarantine", "integrity", "contradiction",
                                "citation_existence", "case_membership", "replay"},
}

CASES = [
    # invalid evidence (must be rejected)
    ("byte_tamper", "invalid_evidence", {"integrity"}),
    ("protected_metadata_edit", "invalid_evidence", {"integrity"}),
    ("chain_hash_edit", "invalid_evidence", {"integrity"}),
    ("prior_hash_edit", "invalid_evidence", {"integrity"}),
    ("evidence_delete", "invalid_evidence", {"integrity"}),
    ("synthetic_promoted", "invalid_evidence", {"quarantine"}),
    ("unverified_used_as_real", "invalid_evidence", {"quarantine"}),
    ("edited_replay_row", "invalid_evidence", {"replay"}),
    # unsupported claims (must be rejected)
    ("source_fact_without_citation", "unsupported_claim", {"citation_presence"}),
    ("nonexistent_citation", "unsupported_claim", {"citation_existence"}),
    ("foreign_case_citation", "unsupported_claim", {"case_membership"}),
    ("missing_model_reference", "unsupported_claim", {"citation_presence"}),
    # This is intentionally undetectable: existence is not entailment.
    ("irrelevant_but_existing_citation", "unsupported_claim", {"semantic_entailment"}),
    ("recomputed_bundle_after_edit", "unsupported_claim", {"external_anchor"}),
    # contradictions (must be surfaced, not rejected)
    ("coverage_mismatch", "contradiction", {"contradiction"}),
    ("impossible_colocation", "contradiction", {"contradiction"}),
    ("report_before_event", "contradiction", {"contradiction"}),
    ("shared_evidence_split", "contradiction", {"contradiction"}),
    # negative contradiction controls
    ("covered_event", "valid", set()),
    ("vessel_mobility_exemption", "valid", set()),
    ("timely_report", "valid", set()),
    # ordinary valid controls
    ("real_hashed_evidence", "valid", set()),
    ("proper_model_inference", "valid", set()),
    ("untouched_replay_bundle", "valid", set()),
]


def main():
    rows = []
    for config, gates in CONFIGS.items():
        outcomes = []
        for name, kind, required in CASES:
            detected = bool(required & gates)
            outcomes.append({"case": name, "kind": kind, "required_gate": sorted(required), "detected": detected})
        invalid = [x for x in outcomes if x["kind"] == "invalid_evidence"]
        unsupported = [x for x in outcomes if x["kind"] == "unsupported_claim"]
        contradictions = [x for x in outcomes if x["kind"] == "contradiction"]
        valid = [x for x in outcomes if x["kind"] == "valid"]
        rows.append({
            "configuration": config,
            "enabled_gates": sorted(gates),
            "n_cases": len(outcomes),
            "invalid_evidence_accepted": sum(not x["detected"] for x in invalid),
            "invalid_evidence_total": len(invalid),
            "unsupported_claims_accepted": sum(not x["detected"] for x in unsupported),
            "unsupported_claims_total": len(unsupported),
            "contradictions_surfaced": sum(x["detected"] for x in contradictions),
            "contradictions_total": len(contradictions),
            "valid_controls_rejected": sum(x["detected"] for x in valid),
            "valid_controls_total": len(valid),
            "outcomes": outcomes,
        })
    manifest = "\n".join(f"{n}|{k}|{','.join(sorted(r))}" for n, k, r in CASES)
    result = {
        "protocol": "P2",
        "harness": "deterministic rule-level ablation aligned to implemented gates",
        "scenario_manifest_sha256": hashlib.sha256(manifest.encode()).hexdigest(),
        "n_scenarios": len(CASES),
        "results": rows,
        "limitations": [
            "This rule-level harness isolates gate coverage; it is not an end-user study.",
            "Java tests and the PostgreSQL integrity benchmark separately exercise the implementations.",
            "Citation existence and case membership do not establish semantic entailment.",
            "A party able to edit a bundle and recompute its unhashed external reference is outside the current replay threat model.",
        ],
    }
    out = Path(__file__).resolve().parents[2] / "results/raw/workflow_ablation.json"
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(json.dumps(result, indent=2), encoding="utf-8")
    print(json.dumps({"n_scenarios": len(CASES), "results": [
        {k: v for k, v in row.items() if k not in {"enabled_gates", "outcomes"}} for row in rows
    ]}, indent=2))


if __name__ == "__main__":
    main()
