#!/bin/zsh
# Check the REAL evidence pack exclusion for a fictional practice case.
set -eu
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
INV="${1:?investigation id required}"
MANIFEST="${2:?practice manifest path required}"
OUT="${3:-/tmp/atlas-practice-pack-$INV.json}"
: "${APP_API_KEY:?export APP_API_KEY for the local API}"
BASE="${ATLAS_DEMO_API_URL:-http://127.0.0.1:8080/api/v1/intelligence}"
curl --fail-with-body -sS --max-time 15 -H "X-API-Key: $APP_API_KEY" "${BASE%/}/investigations/$INV/pack" -o "$OUT"
python3 "$ROOT/scripts/verify_pack.py" "$OUT"
python3 - "$MANIFEST" "$OUT" "$INV" <<'PY'
import json
import sys
from pathlib import Path

manifest, pack = (json.loads(Path(name).read_text()) for name in sys.argv[1:3])
if manifest["investigation_id"] != sys.argv[3] or pack["investigation"]["id"] != sys.argv[3]:
    raise SystemExit("Investigation does not match the practice manifest")
if pack["leafCount"] != 0 or pack["excludedSynthetic"] != len(manifest["synthetic_fixture_ids"]):
    raise SystemExit("Practice evidence exclusion did not match the manifest")
print(f"Verified exclusion of {pack['excludedSynthetic']} synthetic fixtures.")
PY
