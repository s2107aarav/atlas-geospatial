#!/usr/bin/env python3
"""Leakage-controlled EuroSAT category-proxy retrieval for corrected Prithvi bands."""

from __future__ import annotations

import argparse
import hashlib
import json
import math
import os
import platform
import sys
import time
from collections import defaultdict
from pathlib import Path

import numpy as np
import rasterio
import torch
import torch.nn.functional as F

# macOS marks cloud-only File Provider entries with SF_DATALESS (sys/stat.h).
MACOS_DATALESS = 0x40000000
AI_WORKER = Path(__file__).resolve().parents[3] / "ai-worker"
sys.path.insert(0, str(AI_WORKER))

from ingest_eurosat import CLASS_COORDINATES  # noqa: E402
from prithvi_adapter import PrithviEmbeddingAdapter  # noqa: E402


def sha256_file(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def sample_paths(root, per_class):
    selected = []
    seen_hashes = set()
    duplicate_count = 0
    for category in sorted(CLASS_COORDINATES):
        cls_dir = Path(root) / category
        candidates = sorted(cls_dir.glob("*.tif")) + sorted(cls_dir.glob("*.tiff"))
        ranked = sorted((hashlib.sha256(str(p.relative_to(root)).encode()).hexdigest(), p)
                        for p in candidates)
        class_rows = []
        for _, p in ranked:
            if sys.platform == "darwin" and p.stat().st_flags & MACOS_DATALESS:
                raise RuntimeError(f"Dataset input must be downloaded locally before evaluation: {p}")
            digest = sha256_file(p)
            if digest in seen_hashes:
                duplicate_count += 1
                continue
            seen_hashes.add(digest)
            class_rows.append((p, cls_dir.name, digest))
            if len(class_rows) == per_class:
                break
        if len(class_rows) < per_class:
            raise RuntimeError(f"{cls_dir.name}: found only {len(class_rows)} unique images")
        selected.extend(class_rows)
    return selected, duplicate_count


def wilson(hits, n, z=1.96):
    p = hits / n
    den = 1 + z * z / n
    center = (p + z * z / (2 * n)) / den
    half = z * math.sqrt((p * (1 - p) + z * z / (4 * n)) / n) / den
    return [round(100 * (center - half), 2), round(100 * (center + half), 2)]


def rank_metrics(scores, labels, name):
    n = len(labels)
    order = np.argsort(-scores, axis=1)
    top1 = top5 = top10 = 0
    reciprocal = []
    class_hits = defaultdict(lambda: [0, 0])
    for i in range(n):
        ranked = order[i]
        rel = labels[ranked] == labels[i]
        first = int(np.flatnonzero(rel)[0])
        reciprocal.append(1.0 / (first + 1))
        top1 += int(rel[:1].any())
        top5 += int(rel[:5].any())
        top10 += int(rel[:10].any())
        class_hits[str(labels[i])][0] += int(rel[:1].any())
        class_hits[str(labels[i])][1] += 1
    return {
        "mode": name,
        "R@1": round(100 * top1 / n, 2), "R@1_95pct_wilson": wilson(top1, n),
        "R@5": round(100 * top5 / n, 2), "R@5_95pct_wilson": wilson(top5, n),
        "R@10": round(100 * top10 / n, 2), "R@10_95pct_wilson": wilson(top10, n),
        "MRR": round(float(np.mean(reciprocal)), 4),
        "top1_by_class": {k: round(100 * v[0] / v[1], 2) for k, v in sorted(class_hits.items())},
    }


def top1_correct(scores, labels):
    """Return query-level top-1 correctness for paired, same-query comparisons."""
    order = np.argsort(-scores, axis=1)
    return labels[order[:, 0]] == labels


def exact_mcnemar_p(b, c):
    """Two-sided exact McNemar p-value without relying on scipy."""
    n = b + c
    if n == 0:
        return 1.0
    k = min(b, c)
    tail = sum(math.comb(n, i) for i in range(k + 1)) / (2 ** n)
    return min(1.0, 2.0 * tail)


def paired_result(left, right, labels, left_name, right_name):
    a = top1_correct(left, labels)
    b = top1_correct(right, labels)
    left_only = int(np.sum(a & ~b))
    right_only = int(np.sum(~a & b))
    both = int(np.sum(a & b))
    neither = int(np.sum(~a & ~b))
    return {
        "left": left_name,
        "right": right_name,
        "same_query_n": int(len(labels)),
        "left_correct_right_incorrect": left_only,
        "left_incorrect_right_correct": right_only,
        "both_correct": both,
        "both_incorrect": neither,
        "delta_R@1_points_right_minus_left": round(100.0 * (right_only - left_only) / len(labels), 2),
        "mcnemar_exact_two_sided_p": round(exact_mcnemar_p(left_only, right_only), 6),
    }


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--root", default="data/eurosat/EuroSAT_MS")
    ap.add_argument("--per-class", type=int, default=50)
    ap.add_argument("--batch-size", type=int, default=8)
    ap.add_argument("--cache", required=True)
    ap.add_argument("--out", required=True)
    args = ap.parse_args()

    cache = Path(args.cache)
    if args.per_class < 2 or args.batch_size < 1:
        ap.error("--per-class must be at least 2 and --batch-size must be positive")
    if cache.exists():
        ap.error("Choose a new --cache path. Existing embeddings cannot attest inference for this run.")
    rows, duplicates = sample_paths(args.root, args.per_class)
    cache.parent.mkdir(parents=True, exist_ok=True)
    adapter = PrithviEmbeddingAdapter()
    adapter.assert_pretrained_for_production()
    metadata = adapter.get_metadata()

    paths = [str(p) for p, _, _ in rows]
    labels = np.array([c for _, c, _ in rows])
    content_hashes = [h for _, _, h in rows]
    sample_manifest = hashlib.sha256("\n".join(
        f"{Path(p).relative_to(args.root)}|{c}|{h}" for (p, c, h) in rows
    ).encode()).hexdigest()

    t0 = time.time()
    embeddings_out, spectral_out, batch = [], [], []
    for idx, path in enumerate(paths):
        with rasterio.open(path) as src:
            six, _, ndvi, ndwi, brightness = adapter.extract_six_bands(src)
        batch.append(adapter.preprocess_image(six).squeeze(0))
        spectral_out.append([ndvi, ndwi, brightness])
        if len(batch) == args.batch_size or idx == len(paths) - 1:
            x = torch.stack(batch).to(adapter.device)
            with torch.inference_mode():
                pooled = adapter.pool_features(adapter.model(x), mode="mean")
                vec = F.normalize(pooled, p=2, dim=-1).cpu().float().numpy()
            embeddings_out.append(vec)
            batch = []
            print(f"embedded {idx + 1}/{len(paths)}", flush=True)
    embeddings = np.concatenate(embeddings_out).astype("float32")
    spectral = np.asarray(spectral_out, dtype="float32")

    if embeddings.shape != (len(rows), 768) or not np.all(np.isfinite(embeddings)):
        raise RuntimeError(f"invalid embeddings {embeddings.shape}")
    norms = np.linalg.norm(embeddings, axis=1)
    if not np.allclose(norms, 1.0, atol=1e-4) or spectral.shape != (len(rows), 3) or not np.all(np.isfinite(spectral)):
        raise RuntimeError("Invalid cached-output contract for embeddings or spectral features")
    with cache.open("xb") as stream:
        np.savez_compressed(stream, embeddings=embeddings, spectral=spectral,
                            sample_manifest=np.array(sample_manifest))
    cosine = embeddings @ embeddings.T
    np.fill_diagonal(cosine, -np.inf)

    ndvi = spectral[:, 0]
    ndwi = spectral[:, 1]
    bright = spectral[:, 2]
    a_ndvi = 1 - np.minimum(np.abs(ndvi[:, None] - ndvi[None, :]) / 2.0, 1.0)
    a_ndwi = 1 - np.minimum(np.abs(ndwi[:, None] - ndwi[None, :]) / 2.0, 1.0)
    a_bright = 1 - np.minimum(np.abs(bright[:, None] - bright[None, :]) / 10000.0, 1.0)
    for m in (a_ndvi, a_ndwi, a_bright):
        np.fill_diagonal(m, -np.inf)
    spectral_score = (0.15 * a_ndvi + 0.10 * a_ndwi + 0.05 * a_bright) / 0.30
    hybrid = np.clip(0.70 * cosine + 0.15 * a_ndvi + 0.10 * a_ndwi + 0.05 * a_bright, 0, 1)
    np.fill_diagonal(spectral_score, -np.inf)
    np.fill_diagonal(hybrid, -np.inf)

    modes = [
        rank_metrics(cosine, labels, "embedding_only"),
        rank_metrics(a_ndvi, labels, "ndvi_only"),
        rank_metrics(a_ndwi, labels, "ndwi_only"),
        rank_metrics(a_bright, labels, "brightness_only"),
        rank_metrics(spectral_score, labels, "spectral_only"),
        rank_metrics(hybrid, labels, "hybrid_0.70_0.15_0.10_0.05"),
    ]
    paired = [
        paired_result(cosine, hybrid, labels, "embedding_only", "hybrid_0.70_0.15_0.10_0.05"),
        paired_result(cosine, spectral_score, labels, "embedding_only", "spectral_only"),
    ]
    checkpoint = os.path.realpath(adapter.checkpoint_path or os.path.join(
        os.path.expanduser("~/.cache/huggingface/hub/models--ibm-nasa-geospatial--Prithvi-EO-1.0-100M"),
        "snapshots", metadata["revision"], "Prithvi_100M.pt"))
    out = {
        "protocol": "P4", "model": metadata, "checkpoint_sha256": sha256_file(checkpoint),
        "dataset": "EuroSAT multispectral", "task": "within-corpus land-cover category proxy",
        "n_queries": len(rows), "n_classes": len(set(labels)), "per_class": args.per_class,
        "exact_content_duplicates_excluded": duplicates,
        "query_identity_excluded": True, "sample_manifest_sha256": sample_manifest,
        "embedding_artifact_sha256": sha256_file(cache), "embedding_origin": "generated in this run",
        "embedding_norm_max_error": float(np.max(np.abs(norms - 1.0))),
        "elapsed_seconds": round(time.time() - t0, 3), "device": str(adapter.device),
        "environment": {"python": sys.version.split()[0], "torch": torch.__version__,
                        "numpy": np.__version__, "platform": platform.platform()},
        "modes": modes,
        "paired_comparison": paired,
        "limitations": [
            "Labels measure land-cover category agreement, not investigative relevance.",
            "The same deterministic subset serves as query and gallery after identity and exact-content exclusion.",
            "No geographic holdout is available in the public EuroSAT distribution used here.",
            "Single-date frames are repeated to T=3 and do not test temporal reasoning.",
        ],
    }
    Path(args.out).parent.mkdir(parents=True, exist_ok=True)
    Path(args.out).write_text(json.dumps(out, indent=2), encoding="utf-8")
    print(json.dumps({"n": len(rows), "modes": modes, "elapsed_seconds": out["elapsed_seconds"]}, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
