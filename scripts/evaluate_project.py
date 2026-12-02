#!/usr/bin/env python3
"""Offline evaluation for the geospatial investigation platform.

This harness intentionally uses only Python's standard library so it can run
when the heavyweight AI environment is unavailable. It evaluates committed,
cached RSITMD image embeddings and source-level contracts that are central to
the project:

* self-retrieval leakage with and without leave-one-out exclusion;
* same-category top-k retrieval as a dataset-label proxy;
* raw cosine-score bands and empirical reliability gaps;
* embedding L2-normalization;
* source-contract checks for exclusion, provenance, fail-loud loading, and
  finite evaluation inputs.

It does not claim to reproduce GeoRSCLIP inference. The cache is treated as an
input artifact; its model provenance must be verified separately before using
these numbers as a formal model benchmark.
"""

from __future__ import annotations

import argparse
import ast
import json
import math
import re
import struct
from pathlib import Path


def load_npy_float32(path: Path):
    """Read a simple C-order float32 .npy file without NumPy."""
    raw = path.read_bytes()
    if raw[:6] != b"\x93NUMPY":
        raise ValueError(f"not a NumPy file: {path}")
    major, minor = raw[6], raw[7]
    if (major, minor) == (1, 0):
        header_len = struct.unpack_from("<H", raw, 8)[0]
        header_start = 10
    elif (major, minor) in ((2, 0), (3, 0)):
        header_len = struct.unpack_from("<I", raw, 8)[0]
        header_start = 12
    else:
        raise ValueError(f"unsupported .npy version {(major, minor)}")
    header = ast.literal_eval(raw[header_start:header_start + header_len].decode("ascii"))
    if header.get("descr") != "<f4" or header.get("fortran_order"):
        raise ValueError(f"expected C-order little-endian float32: {path}")
    shape = header.get("shape")
    if not isinstance(shape, tuple) or len(shape) != 2:
        raise ValueError(f"expected a 2-D matrix: {path}")
    rows, cols = shape
    payload_start = header_start + header_len
    expected = rows * cols * 4
    payload = raw[payload_start:payload_start + expected]
    if len(payload) != expected:
        raise ValueError(f"truncated .npy payload: {path}")
    values = struct.unpack("<" + "f" * (rows * cols), payload)
    return [values[i * cols:(i + 1) * cols] for i in range(rows)], shape


def dot(a, b):
    return sum(x * y for x, y in zip(a, b))


def label_from_filename(name: str) -> str:
    match = re.match(r"^(.*)_\d+\.tif$", name, re.IGNORECASE)
    return match.group(1).lower() if match else name.lower()


def pct(value: float) -> float:
    return round(100.0 * value, 4)


def evaluate(root: Path, cache: Path):
    dataset_path = root / "dataset_RSITMD.json"
    image_cache = cache / "img_n452.npy"
    data = json.loads(dataset_path.read_text())
    test = [row for row in data["images"] if row.get("split") == "test"]
    vectors, shape = load_npy_float32(image_cache)
    if len(test) != len(vectors):
        raise AssertionError(f"test split has {len(test)} rows but cache has {len(vectors)}")

    labels = [label_from_filename(row["filename"]) for row in test]
    norms = [math.sqrt(dot(row, row)) for row in vectors]

    self_with = 0
    self_with_top5 = 0
    self_without = 0
    self_without_top5 = 0
    top1_scores = []
    top1_correct = []
    topk_correct = {1: 0, 5: 0, 10: 0}

    for i, query in enumerate(vectors):
        scores = [dot(query, candidate) for candidate in vectors]
        ranking = sorted(range(len(scores)), key=lambda j: scores[j], reverse=True)
        if ranking[0] == i:
            self_with += 1
        if i in ranking[:5]:
            self_with_top5 += 1

        leave_one_out = [j for j in ranking if j != i]
        if leave_one_out and leave_one_out[0] == i:
            self_without += 1
        if i in leave_one_out[:5]:
            self_without_top5 += 1

        top1 = leave_one_out[0]
        top1_scores.append(scores[top1])
        top1_correct.append(labels[top1] == labels[i])
        for k in topk_correct:
            if any(labels[j] == labels[i] for j in leave_one_out[:k]):
                topk_correct[k] += 1

    # Match the repository's CalibrationService thresholds. These are display
    # bands, not calibrated probabilities; the report says so explicitly.
    bands = [("LOW", -math.inf, 0.6), ("MEDIUM", 0.6, 0.8), ("HIGH", 0.8, math.inf)]
    band_rows = []
    weighted_gap = 0.0
    for name, lower, upper in bands:
        members = [i for i, s in enumerate(top1_scores) if lower <= s < upper]
        if not members:
            continue
        accuracy = sum(top1_correct[i] for i in members) / len(members)
        mean_score = sum(top1_scores[i] for i in members) / len(members)
        gap = abs(accuracy - mean_score)
        weighted_gap += len(members) / len(top1_scores) * gap
        band_rows.append({
            "band": name,
            "n": len(members),
            "accuracy": round(accuracy, 6),
            "mean_raw_cosine": round(mean_score, 6),
            "absolute_gap": round(gap, 6),
        })

    repo = Path(__file__).resolve().parents[1]
    sql = (repo / "geospatial-orchestrator/src/main/java/com/military/intelligence/repository/"
           "TacticalTerrainRepositoryCustomImpl.java").read_text()
    adapter = (repo / "ai-worker/prithvi_adapter.py").read_text()
    migration = (repo / "db/init/018_provenance_class.sql").read_text()
    evaluation_controller = (repo / "geospatial-orchestrator/src/main/java/com/military/intelligence/controller/"
                             "EvaluationController.java").read_text()

    contracts = {
        "leave_one_out_sql_contract": all(token in sql for token in (
            "excludeFilename", "t.filename <> :excludeFilename",
            "excludeFilenameOnly", "NOT LIKE")),
        "pinned_prithvi_revision_present": "f3a9ea7a1723621b0aeceb4de993093704d712c5" in adapter,
        "random_weights_are_explicitly_gated": "ALLOW_RANDOM_WEIGHTS" in adapter,
        "provenance_classes_present": all(token in migration for token in (
            "REAL", "UNVERIFIED", "SYNTHETIC")),
        "evaluation_values_must_be_finite_and_0_to_1": all(token in evaluation_controller for token in (
            "Float.isFinite", "v >= 0.0f", "v <= 1.0f")),
    }

    return {
        "protocol": "RSITMD cached image-image leave-one-out evaluation",
        "cache": str(image_cache),
        "cache_shape": list(shape),
        "n_test_images": len(test),
        "embedding_dimension": shape[1],
        "max_l2_norm_error": round(max(abs(n - 1.0) for n in norms), 8),
        "self_retrieval_without_exclusion": {
            "top1_rate_percent": pct(self_with / len(test)),
            "top5_rate_percent": pct(self_with_top5 / len(test)),
        },
        "self_retrieval_with_leave_one_out": {
            "top1_rate_percent": pct(self_without / len(test)),
            "top5_rate_percent": pct(self_without_top5 / len(test)),
        },
        "same_filename_prefix_category_after_leave_one_out": {
            "top1_accuracy_percent": pct(sum(top1_correct) / len(test)),
            "top5_hit_rate_percent": pct(topk_correct[5] / len(test)),
            "top10_hit_rate_percent": pct(topk_correct[10] / len(test)),
            "label_definition": "prefix before numeric suffix in RSITMD filename; proxy, not semantic annotation",
        },
        "raw_cosine_score": {
            "mean_top1": round(sum(top1_scores) / len(top1_scores), 6),
            "min_top1": round(min(top1_scores), 6),
            "max_top1": round(max(top1_scores), 6),
            "calibration_gap_using_repository_bands": round(weighted_gap, 6),
            "bands": band_rows,
            "warning": "raw cosine is not a probability; repository CalibrationService reports calibrated=false until fitted calibration exists",
        },
        "source_contracts": contracts,
        "all_source_contracts_pass": all(contracts.values()),
    }


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--root", type=Path, default=Path("data/eval/rsitmd"))
    parser.add_argument("--cache", type=Path, default=Path("data/eval/rsitmd/cache"))
    parser.add_argument("--out", type=Path, default=Path("reports/project_evaluation.json"))
    args = parser.parse_args()
    result = evaluate(args.root, args.cache)
    args.out.parent.mkdir(parents=True, exist_ok=True)
    args.out.write_text(json.dumps(result, indent=2) + "\n")
    print(json.dumps(result, indent=2))
    return 0 if result['all_source_contracts_pass'] else 1


if __name__ == "__main__":
    raise SystemExit(main())
