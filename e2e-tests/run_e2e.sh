#!/bin/zsh
set -uo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
PY_BIN="$REPO_ROOT/ai-worker-env/bin/python"
BASE_TMP="$SCRIPT_DIR/.tmp"

if [ ! -x "$PY_BIN" ]; then
  echo "[ERROR] Expected Python runtime not found or not executable: $PY_BIN" >&2
  exit 1
fi

TIER="all"
MODE="all"
SELF_CHECK=0
JSON_REPORT=""
K_EXPR=""

usage() {
  cat <<'EOF'
Usage: ./e2e-tests/run_e2e.sh [OPTIONS]

Options:
  --tier 1|2|3|4|all        Select test tier(s) (default: all)
  --mode static|live|all    Select execution mode (default: all)
  --self-check              Run syntax, collection, matrix, fixture, and helper checks
  --json-report [PATH]      Write JSON summary report (default: e2e-tests/.reports/e2e_report.json)
  -k EXPR                   Optional pytest -k expression
  -h, --help                Show this help message
EOF
}

while [ $# -gt 0 ]; do
  case "$1" in
    --tier)
      if [ $# -lt 2 ]; then
        echo "[ERROR] --tier requires an argument" >&2
        exit 2
      fi
      TIER="$2"
      shift 2
      ;;
    --mode)
      if [ $# -lt 2 ]; then
        echo "[ERROR] --mode requires an argument" >&2
        exit 2
      fi
      MODE="$2"
      shift 2
      ;;
    --self-check)
      SELF_CHECK=1
      shift
      ;;
    --json-report)
      if [ $# -ge 2 ] && [ "${2#-}" = "$2" ]; then
        JSON_REPORT="$2"
        shift 2
      else
        JSON_REPORT="$SCRIPT_DIR/.reports/e2e_report.json"
        shift
      fi
      ;;
    -k)
      if [ $# -lt 2 ]; then
        echo "[ERROR] -k requires an argument" >&2
        exit 2
      fi
      K_EXPR="$2"
      shift 2
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    *)
      echo "[ERROR] Unknown argument: $1" >&2
      usage >&2
      exit 2
      ;;
  esac
done

mkdir -p "$BASE_TMP" || exit 1
BASE_TMP="$(mktemp -d "$BASE_TMP/run.XXXXXX")" || exit 1

if [ "$SELF_CHECK" -eq 1 ]; then
  echo "=== [1/5] Shell & Python Syntax Check ==="
  zsh -n "$SCRIPT_DIR/run_e2e.sh" || exit 1
  py_files=("$SCRIPT_DIR"/**/*.py(N))
  if [ ${#py_files[@]} -eq 0 ]; then
    echo "[ERROR] No Python files found under $SCRIPT_DIR" >&2
    exit 1
  fi
  "$PY_BIN" -m py_compile "${py_files[@]}" || exit 1

  echo "=== [2/5] Pytest Collection Check ==="
  "$PY_BIN" -m pytest -c "$SCRIPT_DIR/pytest.ini" --basetemp="$BASE_TMP" "$SCRIPT_DIR" --collect-only -q || exit 1

  echo "=== [3/5] Matrix Coverage Validation ==="
  "$PY_BIN" "$SCRIPT_DIR/self_check/validate_matrix.py" || exit 1

  echo "=== [4/5] Fixture Integrity Verification ==="
  "$PY_BIN" - <<PY || exit 1
from pathlib import Path
import rasterio
import json

root = Path("$REPO_ROOT")
for name in ("Forest_1.tif", "Highway_1.tif", "River_1.tif"):
    p = root / "sample_images" / name
    assert p.is_file(), f"Missing sample image: {p}"
    with rasterio.open(p) as src:
        assert src.count == 13, f"Expected 13 bands in {p}, got {src.count}"

EUROSAT_CLASSES = {
    "AnnualCrop", "Forest", "HerbaceousVegetation", "Highway", "Industrial",
    "Pasture", "PermanentCrop", "Residential", "River", "SeaLake",
}
for sub in ("EuroSAT_MS", "web"):
    base = root / "data" / "eurosat" / sub
    dirs = {d.name for d in base.iterdir() if d.is_dir()}
    assert EUROSAT_CLASSES.issubset(dirs), f"Missing EuroSAT classes in {base}: {EUROSAT_CLASSES - dirs}"

rsitmd = root / "data" / "eval" / "rsitmd" / "dataset_RSITMD.json"
assert rsitmd.is_file(), f"Missing RSITMD json: {rsitmd}"
json.loads(rsitmd.read_text(encoding="utf-8"))

parquets = list((root / "data" / "eval" / "levir-cdplus").glob("*.parquet"))
assert len(parquets) >= 1, "Missing LEVIR-CD+ parquet files"
print("Fixtures verified cleanly.")
PY

  echo "=== [5/5] Harness Unit Self-Check Tests ==="
  pytest_args=(
    -c "$SCRIPT_DIR/pytest.ini"
    --basetemp="$BASE_TMP"
    "$SCRIPT_DIR"
    -m "harness_self_check"
    --e2e-mode="static"
    --e2e-tier="self_check"
    -v
  )
  if [ -n "$JSON_REPORT" ]; then
    pytest_args+=(--json-report-path="$JSON_REPORT")
  fi
  if [ -n "$K_EXPR" ]; then
    pytest_args+=(-k "$K_EXPR")
  fi
  "$PY_BIN" -m pytest "${pytest_args[@]}"
  exit $?
fi

case "$TIER" in
  1) TIER_EXPR="tier1" ;;
  2) TIER_EXPR="tier2" ;;
  3) TIER_EXPR="tier3" ;;
  4) TIER_EXPR="tier4" ;;
  all) TIER_EXPR="tier1 or tier2 or tier3 or tier4" ;;
  *)
    echo "[ERROR] Invalid --tier: $TIER (expected 1|2|3|4|all)" >&2
    exit 2
    ;;
esac

case "$MODE" in
  static) MARKER_EXPR="($TIER_EXPR) and mode_static" ;;
  live) MARKER_EXPR="($TIER_EXPR) and mode_live" ;;
  all) MARKER_EXPR="($TIER_EXPR)" ;;
  *)
    echo "[ERROR] Invalid --mode: $MODE (expected static|live|all)" >&2
    exit 2
    ;;
esac

pytest_args=(
  -c "$SCRIPT_DIR/pytest.ini"
  --basetemp="$BASE_TMP"
  "$SCRIPT_DIR"
  -m "$MARKER_EXPR"
  --e2e-mode="$MODE"
  --e2e-tier="$TIER"
  -v
)
if [ -n "$JSON_REPORT" ]; then
  pytest_args+=(--json-report-path="$JSON_REPORT")
fi
if [ -n "$K_EXPR" ]; then
  pytest_args+=(-k "$K_EXPR")
fi

exec "$PY_BIN" -m pytest "${pytest_args[@]}"
