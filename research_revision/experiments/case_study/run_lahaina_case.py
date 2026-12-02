#!/usr/bin/env python3
"""Reproducible, non-forensic Lahaina Sentinel-2 before/after case study.

The script resolves two fixed STAC item identifiers, reads only a fixed WGS84
window from public Cloud Optimized GeoTIFFs, calculates transparent spectral
descriptors, and runs the audited Prithvi adapter.  It does not treat either
the model distance or the spectral deltas as proof of cause.
"""

from __future__ import annotations

import hashlib
import json
import platform
import sys
import time
from pathlib import Path

import matplotlib.pyplot as plt
import numpy as np
import rasterio
import requests
import torch
from rasterio.enums import Resampling
from rasterio.warp import transform_bounds
from rasterio.windows import from_bounds

ROOT = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(ROOT / "ai-worker"))

from prithvi_adapter import (  # noqa: E402
    PrithviEmbeddingAdapter,
    spectral_telemetry_from_channels,
)

STAC_SEARCH = "https://earth-search.aws.element84.com/v1/search"
COLLECTION = "sentinel-2-l2a"
ITEMS = {
    "before": "S2A_4QGJ_20230724_0_L2A",
    "after": "S2B_4QGJ_20230818_0_L2A",
}
# Coastal Lahaina and immediately adjacent burned area; fixed before execution.
BBOX_WGS84 = [-156.695, 20.865, -156.640, 20.910]
ASSETS = ["blue", "green", "red", "nir08", "swir16", "swir22"]
SIZE = 224


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def fetch_items():
    response = requests.post(
        STAC_SEARCH,
        json={"collections": [COLLECTION], "ids": list(ITEMS.values()), "limit": 2},
        timeout=60,
    )
    response.raise_for_status()
    features = {f["id"]: f for f in response.json()["features"]}
    missing = set(ITEMS.values()) - set(features)
    if missing:
        raise RuntimeError(f"STAC items unavailable: {sorted(missing)}")
    return {phase: features[item_id] for phase, item_id in ITEMS.items()}


def read_crop(href: str) -> np.ndarray:
    with rasterio.open(href) as src:
        bounds = transform_bounds("EPSG:4326", src.crs, *BBOX_WGS84, densify_pts=21)
        window = from_bounds(*bounds, transform=src.transform)
        arr = src.read(
            1,
            window=window,
            out_shape=(SIZE, SIZE),
            masked=True,
            resampling=Resampling.bilinear,
        ).astype(np.float32)
        return np.asarray(np.ma.filled(arr, np.nan), dtype=np.float32)


def normalized_difference(a, b):
    den = a + b
    return np.divide(a - b, den, out=np.full_like(den, np.nan), where=np.abs(den) > 1e-6)


def rgb(arr):
    x = np.stack([arr[2], arr[1], arr[0]], axis=-1)
    lo, hi = np.nanpercentile(x, [2, 98])
    return np.clip((x - lo) / max(hi - lo, 1e-6), 0, 1)


def main():
    out_dir = ROOT / "research_revision/results/case_study/lahaina"
    out_dir.mkdir(parents=True, exist_ok=True)
    started = time.time()
    items = fetch_items()
    crops = {}
    for phase, feature in items.items():
        crops[phase] = np.stack(
            [read_crop(feature["assets"][name]["href"]) for name in ASSETS], axis=0
        )
        print(f"read {phase} crop {crops[phase].shape}", flush=True)

    adapter = PrithviEmbeddingAdapter()
    adapter.assert_pretrained_for_production()
    embeddings = {}
    for phase in ("before", "after"):
        tensor = adapter.preprocess_image(crops[phase])
        embeddings[phase] = np.asarray(adapter.generate_embedding(tensor)[0], dtype=np.float32)

    before, after = crops["before"], crops["after"]
    before_ndvi = normalized_difference(before[3], before[2])
    after_ndvi = normalized_difference(after[3], after[2])
    before_nbr = normalized_difference(before[3], before[5])
    after_nbr = normalized_difference(after[3], after[5])
    dnbr = before_nbr - after_nbr
    ndvi_delta = after_ndvi - before_ndvi

    fig, axes = plt.subplots(2, 2, figsize=(8, 7), constrained_layout=True)
    axes[0, 0].imshow(rgb(before)); axes[0, 0].set_title("2023-07-24 (before)")
    axes[0, 1].imshow(rgb(after)); axes[0, 1].set_title("2023-08-18 (after)")
    im1 = axes[1, 0].imshow(ndvi_delta, cmap="RdYlGn", vmin=-0.6, vmax=0.6)
    axes[1, 0].set_title("NDVI after - before")
    im2 = axes[1, 1].imshow(dnbr, cmap="inferno", vmin=-0.2, vmax=1.0)
    axes[1, 1].set_title("dNBR before - after")
    for ax in axes.ravel(): ax.axis("off")
    fig.colorbar(im1, ax=axes[1, 0], fraction=0.046)
    fig.colorbar(im2, ax=axes[1, 1], fraction=0.046)
    figure_path = out_dir / "lahaina_before_after.png"
    fig.savefig(figure_path, dpi=220)
    plt.close(fig)

    canonical_stac = json.dumps(items, sort_keys=True, separators=(",", ":")).encode()
    np.savez_compressed(out_dir / "lahaina_crops.npz", before=before, after=after)
    crop_hashes = {phase: sha256_bytes(np.ascontiguousarray(arr).tobytes())
                   for phase, arr in crops.items()}
    similarity = float(np.dot(embeddings["before"], embeddings["after"]))
    result = {
        "protocol": "P8-illustrative-case",
        "case": "Lahaina, Maui, before/after public Sentinel-2 L2A",
        "bbox_wgs84": BBOX_WGS84,
        "stac_api": STAC_SEARCH,
        "collection": COLLECTION,
        "items": {
            phase: {
                "id": f["id"],
                "datetime": f["properties"].get("datetime"),
                "cloud_cover_scene_percent": f["properties"].get("eo:cloud_cover"),
                "asset_hrefs": {name: f["assets"][name]["href"] for name in ASSETS},
            } for phase, f in items.items()
        },
        "stac_response_sha256": sha256_bytes(canonical_stac),
        "crop_array_sha256": crop_hashes,
        "crop_shape": list(before.shape),
        "physical_channels": ["BLUE", "GREEN", "RED", "NIR_NARROW", "SWIR1", "SWIR2"],
        "source_band_assets": ASSETS,
        "before_telemetry": dict(zip(
            ["mean_ndvi", "mean_ndwi", "mean_visible_dn"],
            spectral_telemetry_from_channels(before),
        )),
        "after_telemetry": dict(zip(
            ["mean_ndvi", "mean_ndwi", "mean_visible_dn"],
            spectral_telemetry_from_channels(after),
        )),
        "mean_ndvi_delta_after_minus_before": float(np.nanmean(ndvi_delta)),
        "mean_dnbr_before_minus_after": float(np.nanmean(dnbr)),
        "fraction_dnbr_gt_0_27": float(np.nanmean(dnbr > 0.27)),
        "prithvi_embedding_cosine_similarity": similarity,
        "prithvi_embedding_cosine_distance": 1.0 - similarity,
        "model": adapter.get_metadata(),
        "environment": {
            "python": sys.version.split()[0], "torch": torch.__version__,
            "numpy": np.__version__, "rasterio": rasterio.__version__,
            "platform": platform.platform(),
        },
        "elapsed_seconds": round(time.time() - started, 3),
        "interpretation_boundary": (
            "This is an illustrative two-scene change trace, not a validated burn-severity map, "
            "causal attribution, or operational forensic conclusion. Scene-level cloud percentages "
            "do not certify cloud-free pixels inside the crop."
        ),
    }
    result_path = out_dir / "result.json"
    result_path.write_text(json.dumps(result, indent=2), encoding="utf-8")
    print(json.dumps({k: result[k] for k in [
        "mean_ndvi_delta_after_minus_before", "mean_dnbr_before_minus_after",
        "fraction_dnbr_gt_0_27", "prithvi_embedding_cosine_distance",
        "elapsed_seconds"]}, indent=2))


if __name__ == "__main__":
    main()
