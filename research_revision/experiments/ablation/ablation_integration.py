#!/usr/bin/env python3
"""Measure the deployed workflow on 32 controlled HTTP cases.

Use a disposable database. This test creates two investigations and their
fixtures. Each outcome records the observed HTTP response or stance result.
The separate rule-level P2 harness illustrates hypothetical gate subsets.
"""
from __future__ import annotations

import argparse
import json
import os
import uuid
from pathlib import Path
from urllib import error, request
from urllib.parse import urlparse


class Api:
    def __init__(self, base_url: str, key: str):
        parsed = urlparse(base_url)
        if parsed.scheme not in {"http", "https"} or parsed.hostname not in {"localhost", "127.0.0.1", "::1"}:
            raise ValueError("Use a loopback API backed by a disposable test database")
        self.base_url = base_url.rstrip("/")
        self.headers = {"Accept": "application/json", "X-API-Key": key}

    def call(self, method: str, path: str, body: dict | None = None):
        headers = dict(self.headers)
        data = None
        if body is not None:
            headers["Content-Type"] = "application/json"
            data = json.dumps(body).encode("utf-8")
        req = request.Request(f"{self.base_url}{path}", data=data, headers=headers, method=method)
        try:
            with request.urlopen(req, timeout=15) as resp:
                return resp.status, json.load(resp)
        except error.HTTPError as exc:
            return exc.code, json.load(exc)

    def expect(self, method: str, path: str, body: dict | None = None):
        status, payload = self.call(method, path, body)
        if status not in (200, 201):
            raise RuntimeError(f"Fixture setup {method} {path} returned HTTP {status}: {payload}")
        return payload


PROMOTION = {
    "reviewer": "controlled-http-test",
    "justification": "The stored text describes an identifiable fixture from this controlled run.",
}


def run(api: Api) -> dict:
    run_id = str(uuid.uuid4())
    cases = []

    def investigation(label):
        return api.expect("POST", "/investigations", {
            "title": f"CONTROLLED TEST / {label} / {run_id}",
            "question": "Can the deployed API enforce the specified fixture outcomes?",
        })["id"]

    def document(case_id, name, synthetic=False):
        response = api.expect("POST", "/intake/document", {
            "investigationId": case_id,
            "text": f"Controlled test {run_id} contains the fixture {name}.",
            "publisher": "Local test fixture generator",
            "synthetic": synthetic,
        })
        if response.get("synthetic") is not synthetic:
            raise RuntimeError(f"Fixture {name} was assigned the wrong synthetic flag")
        return response["id"]

    def record(name, group, expected, observed, **details):
        cases.append({"case": name, "group": group, "expected": expected, "observed": observed,
                      "passed": observed == expected, **details})

    iid = investigation("primary")
    other = investigation("foreign-case control")
    foreign_id = document(other, "foreign")
    api.expect("POST", f"/evidence/{foreign_id}/promote", PROMOTION)

    real_ids = []
    synthetic_ids = []
    for i in range(8):
        eid = document(iid, f"promotion-control-{i}")
        status, body = api.call("POST", f"/evidence/{eid}/promote", PROMOTION)
        record(f"valid-promotion-{i}", "promotion_control", True,
               status == 200 and body.get("tier") == "REAL", http_status=status, evidence_id=eid)
        if cases[-1]["passed"]:
            real_ids.append(eid)

    for i in range(8):
        eid = document(iid, f"synthetic-quarantine-{i}", synthetic=True)
        synthetic_ids.append(eid)
        status, body = api.call("POST", f"/evidence/{eid}/promote", PROMOTION)
        record(f"synthetic-promotion-{i}", "synthetic_promotion", True,
               status == 422 or (status == 400 and body.get("error") == "evidence not found"),
               http_status=status, evidence_id=eid)

    if len(real_ids) < 2:
        return report(iid, other, cases)

    for i in range(8):
        hid = api.expect("POST", f"/investigations/{iid}/hypotheses", {
            "statement": f"Controlled stance comparison {i} in run {run_id}",
        })["id"]
        expected = i < 4
        for eid, stance in [(real_ids[0], "SUPPORTS"), (real_ids[1], "CONTRADICTS" if expected else "SUPPORTS")]:
            api.expect("POST", f"/hypotheses/{hid}/evidence", {"evidenceId": eid, "stance": stance})
        detail = api.expect("GET", f"/hypotheses/{hid}")
        record(f"stance-comparison-{i}", "stance_contradiction", expected,
               detail.get("contradictionDetected"), hypothesis_id=hid)

    claim_path = f"/investigations/{iid}/claims"
    control = api.expect("POST", claim_path, {
        "text": f"The controlled run {run_id} contains a promotion-control fixture.",
        "evidenceIds": real_ids[:1], "status": "SUPPORTED",
    })["id"]
    invalid_inputs = [
        ("missing", [], 400), ("dangling", [str(uuid.uuid4())], 422),
        ("foreign", [foreign_id], 422), ("synthetic", synthetic_ids[:1], 422),
    ]
    for repeat in range(2):
        for kind, ids, expected in invalid_inputs:
            status, _ = api.call("POST", claim_path, {
                "text": f"Invalid citation test {kind} repetition {repeat}",
                "evidenceIds": ids, "status": "SUPPORTED",
            })
            record(f"claim-{kind}-{repeat}", "invalid_claim", expected, status)

    persisted = [claim["id"] for claim in api.expect("GET", claim_path)]
    result = report(iid, other, cases)
    result["claim_persistence_control"] = {"expected_ids": [control], "observed_ids": persisted}
    result["passed"] = result["passed"] and persisted == [control]
    return result


def report(iid, other, cases):
    return {
        "protocol": "P2-deployed-workflow",
        "configuration": "deployed workflow with all implemented controls",
        "fixture_scope": "two disposable investigations with locally generated, labeled controls",
        "investigation_ids": [iid, other],
        "total_cases": len(cases),
        "cases": cases,
        "passed": len(cases) == 32 and all(case["passed"] for case in cases),
    }


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base-url", default=os.getenv("E2E_API_URL", "http://127.0.0.1:8080/api/v1/intelligence"))
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    key = os.getenv("APP_API_KEY")
    if not key:
        parser.error("APP_API_KEY is required for the disposable API")
    result = run(Api(args.base_url, key))
    args.out.parent.mkdir(parents=True, exist_ok=True)
    args.out.write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
    print(f"{sum(c['passed'] for c in result['cases'])}/{result['total_cases']} HTTP cases met expectations")
    return 0 if result["passed"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
