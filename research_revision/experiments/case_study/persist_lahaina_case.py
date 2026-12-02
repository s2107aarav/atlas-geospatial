#!/usr/bin/env python3
"""Persist the Lahaina packet through the implemented Spring investigation API.

This is intentionally separate from the public-imagery computation.  It turns
the computed packet into an investigation, requirements, evidence rows,
promotion events, a hypothesis/evidence graph, a timeline event, and a replay
bundle.  The script fails closed on non-2xx responses and records the returned
IDs so the result is auditable without treating the case as ground truth.
"""

from __future__ import annotations

import argparse
import json
import os
from pathlib import Path

import requests


def post(s, url, payload):
    r = s.post(url, json=payload, timeout=30)
    r.raise_for_status()
    return r.json()


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--base-url", default="http://127.0.0.1:8080")
    ap.add_argument("--result", default="research_revision/results/case_study/lahaina/result.json")
    ap.add_argument("--out", default="research_revision/results/case_study/lahaina/persisted_case.json")
    args = ap.parse_args()
    result_path = Path(args.result)
    result = json.loads(result_path.read_text(encoding="utf-8"))
    base = args.base_url.rstrip("/")
    key = os.environ.get("APP_API_KEY")
    if not key:
        ap.error("APP_API_KEY is required")
    s = requests.Session()
    s.headers["X-API-Key"] = key
    case = post(s, base + "/api/v1/intelligence/investigations", {
        "title": "Lahaina public Sentinel-2 change trace",
        "question": "What reproducible spectral and model changes are observed in the fixed Lahaina crop between the two public scenes?",
    })
    iid = case["id"]
    common = {
        "investigationId": iid,
        "publisher": "Element84 Earth Search STAC",
    }
    items = result["items"]
    evid = {}
    for phase in ("before", "after"):
        item = items[phase]
        text = (
            f"STAC item {item['id']}; public COG window; bbox {result['bbox_wgs84']}; "
            f"crop hash {result['crop_array_sha256'][phase]}; "
            f"scene source {result['stac_api']} collection {result['collection']}."
        )
        payload = dict(common, reportTime=item["datetime"], text=text)
        evid[phase] = post(s, base + "/api/v1/intelligence/intake/document", payload)["id"]
    telemetry = post(s, base + "/api/v1/intelligence/intake/observation", {
        "investigationId": iid,
        "analyst": "revision-audit",
        "observedAt": "2026-10-08T00:00:00Z",
        "timePrecision": "day",
        "text": (
            "Deterministic assessment telemetry: "
            f"NDVI delta={result['mean_ndvi_delta_after_minus_before']:.8f}; "
            f"dNBR={result['mean_dnbr_before_minus_after']:.8f}; "
            f"fraction dNBR>0.27={result['fraction_dnbr_gt_0_27']:.8f}; "
            f"Prithvi cosine distance={result['prithvi_embedding_cosine_distance']:.8f}. "
            "Descriptive only; no causal or forensic conclusion."
        ),
    })["id"]
    evid["telemetry"] = telemetry
    promoted = {}
    for phase, eid in evid.items():
        promoted[phase] = post(s, base + f"/api/v1/intelligence/evidence/{eid}/promote", {
            "reviewer": "revision-audit",
            "justification": "public source and deterministic transform recorded in the case packet",
        })
    hyp = post(s, base + f"/api/v1/intelligence/investigations/{iid}/hypotheses", {
        "statement": "The fixed Lahaina crop exhibits a measurable post-event spectral change between the two public Sentinel-2 observations.",
        "status": "OPEN",
        "analyst": "revision-audit",
    })["id"]
    for eid, stance, strength in ((evid["before"], "SUPPORTS", "STRONG"),
                                  (evid["after"], "SUPPORTS", "STRONG"),
                                  (evid["telemetry"], "NEUTRAL", "MODERATE")):
        post(s, base + f"/api/v1/intelligence/hypotheses/{hyp}/evidence", {
            "evidenceId": eid, "stance": stance, "strength": strength,
            "analyst": "revision-audit", "note": "case packet link",
        })
    event = post(s, base + f"/api/v1/intelligence/investigations/{iid}/events", {
        "title": "Public Sentinel-2 before/after crop comparison",
        "observedAt": items["after"]["datetime"], "timePrecision": "day",
        "evidenceIds": [evid["before"], evid["after"]],
        "justification": "Two independently identified STAC scenes bracket the descriptive comparison.",
    })["id"]
    requirement = post(s, base + f"/api/v1/intelligence/investigations/{iid}/requirements", {
        "code": "PIR-01",
        "question": "What changes are measured, and what remains unproven?",
        "analyst": "revision-audit",
    })["id"]

    claim = post(s, base + f"/api/v1/intelligence/investigations/{iid}/claims", {
        "text": "The fixed Lahaina crop exhibits a measurable post-event spectral change (NDVI delta, dNBR) between the two public Sentinel-2 observations, though this is descriptive and does not prove causation.",
        "evidenceIds": [evid["before"], evid["after"], evid["telemetry"]],
        "status": "SUPPORTED"
    })["id"]

    bundle = s.get(base + f"/api/v1/intelligence/investigations/{iid}/replay/export", timeout=30)
    bundle.raise_for_status()
    bundle_json = bundle.json()
    verify = post(s, base + "/api/v1/intelligence/replay/verify", bundle_json)
    if verify.get("valid") is not True:
        raise RuntimeError(f"Persisted snapshot did not verify: {verify.get('problems')}")
    out = {
        "protocol": "P8-persisted-investigation",
        "base_url": base,
        "investigation_id": iid,
        "evidence_ids": evid,
        "promotions": promoted,
        "hypothesis_id": hyp,
        "event_id": event,
        "requirement_id": requirement,
        "replay": {"bundle_hash": bundle_json["bundleHash"], "counts": bundle_json["counts"], "verify": verify},
        "interpretation_boundary": result["interpretation_boundary"],
    }
    out_path = Path(args.out)
    out["claim_id"] = claim
    out_path.parent.mkdir(parents=True, exist_ok=True)
    (out_path.parent / "persisted_replay_bundle.json").write_text(
        json.dumps(bundle_json, indent=2), encoding="utf-8"
    )
    (out_path.parent / "persisted_replay_verify.json").write_text(
        json.dumps(verify, indent=2), encoding="utf-8"
    )
    out_path.write_text(json.dumps(out, indent=2), encoding="utf-8")
    print(json.dumps(out, indent=2))


if __name__ == "__main__":
    main()
