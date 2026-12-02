#!/bin/zsh
# Create an explicitly synthetic training case. Requires the local API only.
set -eu
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
if [[ -x "${PYTHON_BIN:-}" ]]; then
  GEN="$PYTHON_BIN"
elif [[ -x "$ROOT/ai-worker-env/bin/python" ]]; then
  GEN="$ROOT/ai-worker-env/bin/python"
else
  GEN="$(command -v python3)"
fi

exec "$GEN" - "$@" <<'PY'
import argparse
import json
import os
import urllib.request
from pathlib import Path

parser = argparse.ArgumentParser(description="Create a local synthetic practice investigation")
parser.add_argument("--scenario", choices=["solvane", "meridian"], default="solvane")
parser.add_argument("--manifest", type=Path)
args = parser.parse_args()
key = os.environ.get("APP_API_KEY")
if not key:
    parser.error("export APP_API_KEY before seeding")
base = os.getenv("ATLAS_DEMO_API_URL", "http://127.0.0.1:8080/api/v1/intelligence").rstrip("/")
site = {"solvane": "Solvane quarry", "meridian": "Meridian works"}[args.scenario]
headers = {"Content-Type": "application/json", "X-API-Key": key}


def request(method, path, payload=None):
    body = json.dumps(payload).encode() if payload is not None else None
    req = urllib.request.Request(base + path, data=body, headers=headers, method=method)
    with urllib.request.urlopen(req, timeout=15) as response:
        return json.load(response)


case = request("POST", "/investigations", {
    "title": f"SYNTHETIC PRACTICE — {site}",
    "question": f"What evidence would corroborate a reported boundary change at the fictional {site}?",
})
iid = case["id"]
notes = [
    "Practice bulletin reports new clearing inside the buffer.",
    "Practice operator filing disputes the reported location.",
]
fixtures = []
for note in notes:
    result = request("POST", "/intake/document", {
        "investigationId": iid, "synthetic": True,
        "publisher": "Fictional practice fixture", "text": f"[SYNTHETIC] {note}",
    })
    if result.get("synthetic") is not True:
        raise RuntimeError("The API did not preserve the synthetic flag")
    fixtures.append(result["id"])
request("POST", f"/investigations/{iid}/requirements", {
    "code": "IR-001", "question": "What dated public sources would resolve the reported disagreement?",
})
request("POST", f"/investigations/{iid}/hypotheses", {
    "statement": f"Practice hypothesis for the fictional {site}: clearing reached the buffer.",
    "origin": "AUTO_RED_TEAM",
})
request("POST", f"/investigations/{iid}/gaps", {
    "description": "Independent observations are required before any assessment can be supported.",
    "neededType": "SATELLITE_OPTICAL",
})
pack = request("GET", f"/investigations/{iid}/pack")
if pack["leafCount"] != 0 or pack["excludedSynthetic"] != len(fixtures):
    raise RuntimeError("Practice case failed the REAL evidence pack exclusion check")
manifest = {"investigation_id": iid, "scenario": args.scenario, "synthetic_fixture_ids": fixtures}
if args.manifest is not None:
    args.manifest.write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
print(json.dumps(manifest, indent=2))
print(f"http://127.0.0.1:4173/?investigation={iid}")
PY
