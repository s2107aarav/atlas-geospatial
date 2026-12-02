"""AST and marker validator enforcing 4-tier E2E matrix completeness."""

from __future__ import annotations

import argparse
import ast
import sys
from collections import defaultdict
from pathlib import Path
from typing import Dict, List, Set, Tuple


TIER_DIRS = {
    "tier1": "tier1_happy",
    "tier2": "tier2_boundary",
    "tier3": "tier3_pairwise",
    "tier4": "tier4_workflows",
}

MIN_COUNTS = {
    "tier1": 30,
    "tier2": 30,
    "tier3": 18,
    "tier4": 6,
}

VALID_MODES = {"mode_static", "mode_live"}
VALID_REQS = {"req_r1", "req_r2", "req_r3", "req_r4", "req_r5", "req_r6"}


def _decorator_marker_names(func: ast.FunctionDef | ast.AsyncFunctionDef) -> Set[str]:
    names: Set[str] = set()
    for dec in func.decorator_list:
        if isinstance(dec, ast.Call):
            dec = dec.func
        if isinstance(dec, ast.Attribute):
            # Handles pytest.mark.<name>
            if isinstance(dec.value, ast.Attribute) and dec.value.attr == "mark":
                names.add(dec.attr)
    return names


def _uses_pytest_skip(node: ast.AST) -> bool:
    for child in ast.walk(node):
        if isinstance(child, ast.Attribute) and child.attr == "skip":
            if isinstance(child.value, ast.Name) and child.value.id == "pytest":
                return True
    return False


def validate(e2e_root: Path, tiers_to_check: List[str]) -> Tuple[bool, Dict[str, int], List[str]]:
    errors: List[str] = []
    counts: Dict[str, int] = {t: 0 for t in tiers_to_check}

    for tier in tiers_to_check:
        tdir = e2e_root / TIER_DIRS[tier]
        if not tdir.is_dir():
            errors.append(f"Missing directory for {tier}: {tdir}")
            continue

        req_counts: Dict[str, int] = defaultdict(int)
        test_files = sorted(tdir.glob("test_*.py"))
        if not test_files:
            errors.append(f"No test_*.py files found in {tdir}")
            continue

        for tf in test_files:
            tree = ast.parse(tf.read_text(encoding="utf-8"), filename=str(tf))
            file_markers: Set[str] = set()
            for stmt in tree.body:
                if isinstance(stmt, ast.Assign):
                    for tgt in stmt.targets:
                        if isinstance(tgt, ast.Name) and tgt.id == "pytestmark":
                            # Extract markers from pytestmark = [...] or single marker
                            for sub in ast.walk(stmt.value):
                                if isinstance(sub, ast.Attribute) and isinstance(
                                    sub.value, ast.Attribute
                                ) and sub.value.attr == "mark":
                                    file_markers.add(sub.attr)

            for node in tree.body:
                if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef)) and node.name.startswith(
                    "test_"
                ):
                    counts[tier] += 1
                    markers = file_markers | _decorator_marker_names(node)

                    if tier not in markers:
                        errors.append(f"{tf.name}:{node.name} missing @{tier} marker")

                    modes = markers & VALID_MODES
                    if len(modes) != 1:
                        errors.append(
                            f"{tf.name}:{node.name} must have exactly one mode marker (got {sorted(modes)})"
                        )

                    reqs = markers & VALID_REQS
                    if not reqs:
                        errors.append(f"{tf.name}:{node.name} missing @pytest.mark.req_r1..6")
                    for r in reqs:
                        req_counts[r] += 1

                    if "skip" in markers or _uses_pytest_skip(node):
                        errors.append(f"{tf.name}:{node.name} must not use pytest.skip")

        min_req = MIN_COUNTS[tier]
        if counts[tier] < min_req:
            errors.append(f"{tier} has {counts[tier]} tests; required >= {min_req}")

        if tier in ("tier1", "tier2"):
            for req in sorted(VALID_REQS):
                if req_counts[req] < 5:
                    errors.append(
                        f"{tier} {req} has {req_counts[req]} tests; required >= 5"
                    )

    return (len(errors) == 0, counts, errors)


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument(
        "--tiers",
        default="1,2,3,4",
        help="Comma-separated tier numbers to validate (default: 1,2,3,4)",
    )
    args = ap.parse_args()
    tiers = [f"tier{t.strip()}" for t in args.tiers.split(",") if t.strip()]
    e2e_root = Path(__file__).resolve().parents[1]
    ok, counts, errors = validate(e2e_root, tiers)
    print(f"Matrix counts: {counts}")
    if not ok:
        for err in errors:
            print(f"[MATRIX ERROR] {err}", file=sys.stderr)
        return 1
    print("Matrix coverage validation PASSED.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
