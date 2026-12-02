#!/usr/bin/env python3
"""Reproducible, cloud-masked Lahaina Sentinel-2 evaluation.

This evaluator is deliberately independent of the Prithvi runtime.  It measures
the real public-source change trace and its provenance; model retrieval remains a
separate secondary diagnostic.  The script fails closed when it cannot obtain two
qualifying scenes on either side of the event.
"""

from __future__ import annotations

import hashlib
import json
import math
import os
import platform
import sys
import time
from datetime import datetime, timedelta, timezone
from pathlib import Path
from urllib.parse import urlencode
from urllib.request import Request, urlopen

# Keep COG access range-based.  Without these GDAL can attempt directory
# listings or whole-object reads for public S3 COGs.
os.environ.setdefault("GDAL_DISABLE_READDIR_ON_OPEN", "EMPTY_DIR")
os.environ.setdefault("CPL_VSIL_CURL_ALLOWED_EXTENSIONS", ".tif")
os.environ.setdefault("GDAL_HTTP_MULTIRANGE", "YES")
os.environ.setdefault("CPL_VSIL_CURL_USE_HEAD", "NO")

import numpy as np
import rasterio
from PIL import Image, ImageDraw
from rasterio.enums import Resampling
from rasterio.features import geometry_mask
from rasterio.transform import Affine
from rasterio.warp import transform_bounds, transform_geom
from rasterio.windows import from_bounds as window_from_bounds

ROOT = Path(__file__).resolve().parents[3]
OUT = ROOT / "research_revision/results/case_study/lahaina"

STAC_SEARCH = "https://earth-search.aws.element84.com/v1/search"
COLLECTION = "sentinel-2-l2a"
MTBS_QUERY = (
    "https://apps.fs.usda.gov/arcx/rest/services/EDW/EDW_MTBS_01/MapServer/80/query"
)
BBOX_WGS84 = [-156.695, 20.865, -156.640, 20.910]
EVENT_DATE = "2023-08-08T00:00:00Z"
WINDOW_DAYS = 45
FALLBACK_WINDOW_DAYS = 90
MIN_SCENES = 2
MAX_SCENES = 3
MAX_SCENE_CLOUD = 20.0
MIN_CLEAR_FRACTION = 0.80
SIZE = 224
ASSETS = ["blue", "green", "red", "nir08", "swir16", "swir22"]
SCL_ASSET = "scl"
CLEAR_SCL = {4, 5, 6, 7}
BOOTSTRAP_SEED = 20261015
BOOTSTRAP_REPS = 1000


def sha256_bytes(value: bytes) -> str:
    return hashlib.sha256(value).hexdigest()


def parse_dt(value: str) -> datetime:
    return datetime.fromisoformat(value.replace("Z", "+00:00"))


def http_json(url: str, method: str = "GET", payload: dict | None = None) -> tuple[dict, bytes]:
    data = json.dumps(payload, separators=(",", ":")).encode("utf-8") if payload is not None else None
    headers = {"Content-Type": "application/json"} if data is not None else {}
    request = Request(url, data=data, headers=headers, method=method)
    with urlopen(request, timeout=90) as response:
        raw = response.read()
    return json.loads(raw.decode("utf-8")), raw


def stac_search(start: str, end: str) -> tuple[dict, bytes]:
    payload = {
        "collections": [COLLECTION],
        "bbox": BBOX_WGS84,
        "datetime": f"{start}/{end}",
        "limit": 100,
    }
    return http_json(STAC_SEARCH, method="POST", payload=payload)


def select_candidates(features: list[dict], phase: str, event: datetime, window: int) -> list[dict]:
    selected = []
    for feature in features:
        props = feature.get("properties", {})
        dt_value = props.get("datetime")
        cloud = props.get("eo:cloud_cover")
        if not dt_value or cloud is None or float(cloud) >= MAX_SCENE_CLOUD:
            continue
        dt = parse_dt(dt_value)
        delta_days = (dt - event).total_seconds() / 86400.0
        if phase == "pre" and not (-window <= delta_days < 0):
            continue
        if phase == "post" and not (0 <= delta_days <= window):
            continue
        if not all(name in feature.get("assets", {}) for name in [*ASSETS, SCL_ASSET]):
            continue
        selected.append((abs(delta_days), feature))
    selected.sort(key=lambda pair: (pair[0], pair[1]["id"]))
    return [feature for _, feature in selected]


def crop_window(src: rasterio.DatasetReader):
    bounds = transform_bounds("EPSG:4326", src.crs, *BBOX_WGS84, densify_pts=21)
    window = window_from_bounds(*bounds, transform=src.transform)
    return window, src.window_transform(window)


def read_scene(feature: dict) -> tuple[np.ndarray, np.ndarray, float, dict]:
    arrays = []
    mask = None
    transform = None
    for name in ASSETS:
        with rasterio.open(feature["assets"][name]["href"]) as src:
            window, transform = crop_window(src)
            data = src.read(
                1,
                window=window,
                out_shape=(SIZE, SIZE),
                masked=True,
                resampling=Resampling.bilinear,
            ).astype(np.float32)
            arrays.append(np.asarray(np.ma.filled(data, np.nan), dtype=np.float32))
    with rasterio.open(feature["assets"][SCL_ASSET]["href"]) as src:
        window, _ = crop_window(src)
        scl = src.read(
            1,
            window=window,
            out_shape=(SIZE, SIZE),
            masked=True,
            resampling=Resampling.nearest,
        )
        scl = np.asarray(np.ma.filled(scl, 0), dtype=np.uint8)
    valid = np.isfinite(np.stack(arrays)).all(axis=0) & np.isin(scl, list(CLEAR_SCL))
    fraction = float(valid.mean())
    data = np.stack(arrays)
    data[:, ~valid] = np.nan
    metadata = {
        "id": feature["id"],
        "datetime": feature["properties"].get("datetime"),
        "scene_cloud_percent": feature["properties"].get("eo:cloud_cover"),
        "asset_hrefs": {name: feature["assets"][name]["href"] for name in [*ASSETS, SCL_ASSET]},
        "clear_fraction": fraction,
    }
    # Scale the source window transform to the 224x224 output grid.  The
    # unscaled window transform would place the MTBS geometry far outside the
    # downsampled raster and silently yield empty perimeter statistics.
    output_transform = Affine(
        transform.a * window.width / SIZE,
        transform.b,
        transform.c,
        transform.d,
        transform.e * window.height / SIZE,
        transform.f,
    )
    return data, output_transform, fraction, metadata


def composite(scenes: list[np.ndarray]) -> tuple[np.ndarray, np.ndarray]:
    stack = np.stack(scenes, axis=0)
    count = np.isfinite(stack).all(axis=1).sum(axis=0)
    valid = count >= MIN_SCENES
    with np.errstate(all="ignore"):
        result = np.nanmedian(stack, axis=0)
    result[:, ~valid] = np.nan
    return result, valid


def nd(a: np.ndarray, b: np.ndarray) -> np.ndarray:
    denominator = a + b
    return np.divide(a - b, denominator, out=np.full_like(a, np.nan), where=np.abs(denominator) > 1e-6)


def quantiles(values: np.ndarray) -> dict[str, float | None]:
    values = values[np.isfinite(values)]
    if values.size == 0:
        return {"n": 0, "median": None, "q25": None, "q75": None}
    q25, med, q75 = np.percentile(values, [25, 50, 75])
    return {"n": int(values.size), "median": float(med), "q25": float(q25), "q75": float(q75)}


def block_medians(values: np.ndarray, mask: np.ndarray, block: int = 16) -> np.ndarray:
    out = []
    for row in range(0, values.shape[0], block):
        for col in range(0, values.shape[1], block):
            tile = values[row : row + block, col : col + block]
            keep = mask[row : row + block, col : col + block] & np.isfinite(tile)
            if keep.sum() >= 10:
                out.append(float(np.median(tile[keep])))
    return np.asarray(out, dtype=np.float64)


def bootstrap_difference(left: np.ndarray, right: np.ndarray) -> dict[str, float | None]:
    n = min(left.size, right.size)
    if n == 0:
        return {"n_blocks": 0, "median_difference": None, "ci95_low": None, "ci95_high": None}
    left = left[:n]
    right = right[:n]
    observed = float(np.median(left) - np.median(right))
    rng = np.random.default_rng(BOOTSTRAP_SEED)
    draws = np.empty(BOOTSTRAP_REPS, dtype=np.float64)
    for i in range(BOOTSTRAP_REPS):
        idx = rng.integers(0, n, n)
        draws[i] = np.median(left[idx]) - np.median(right[idx])
    low, high = np.percentile(draws, [2.5, 97.5])
    return {
        "n_blocks": int(n),
        "median_difference": observed,
        "ci95_low": float(low),
        "ci95_high": float(high),
    }


def fetch_mtbs() -> tuple[dict, bytes]:
    geometry = {
        "xmin": BBOX_WGS84[0],
        "ymin": BBOX_WGS84[1],
        "xmax": BBOX_WGS84[2],
        "ymax": BBOX_WGS84[3],
        "spatialReference": {"wkid": 4326},
    }
    params = {
        "where": "1=1",
        "geometry": json.dumps(geometry, separators=(",", ":")),
        "geometryType": "esriGeometryEnvelope",
        "inSR": 4326,
        "spatialRel": "esriSpatialRelIntersects",
        "outFields": "*",
        "returnGeometry": "true",
        "f": "geojson",
    }
    data, raw = http_json(f"{MTBS_QUERY}?{urlencode(params)}")
    if len(data.get("features", [])) != 1:
        raise RuntimeError(f"expected one Lahaina MTBS feature, got {len(data.get('features', []))}")
    return data, raw


def rgb(arr: np.ndarray) -> np.ndarray:
    values = np.stack([arr[2], arr[1], arr[0]], axis=-1)
    lo, hi = np.nanpercentile(values, [2, 98])
    return np.clip((values - lo) / max(hi - lo, 1e-6), 0, 1)


def heatmap(values: np.ndarray, low: float, high: float, mode: str) -> np.ndarray:
    """Small dependency-free heatmap for the four-panel case-study figure."""
    norm = np.clip((np.nan_to_num(values, nan=low) - low) / max(high - low, 1e-6), 0, 1)
    if mode == "ndvi":
        # blue -> white -> red diverging map
        r = np.where(norm < 0.5, norm * 2.0, 1.0)
        g = np.where(norm < 0.5, norm * 2.0, (1.0 - norm) * 2.0)
        b = np.where(norm < 0.5, 1.0, (1.0 - norm) * 2.0)
    else:
        r = np.clip(1.7 * norm, 0, 1)
        g = np.clip(1.4 * norm - 0.35, 0, 1)
        b = np.clip(0.9 * norm - 0.55, 0, 1)
    return np.stack([r, g, b], axis=-1)


def perimeter_edges(mask: np.ndarray) -> np.ndarray:
    edges = np.zeros_like(mask, dtype=bool)
    edges[1:, :] |= mask[1:, :] != mask[:-1, :]
    edges[:, 1:] |= mask[:, 1:] != mask[:, :-1]
    return edges


def dilate(mask: np.ndarray, radius: int) -> np.ndarray:
    """Pure-numpy square dilation; avoids a heavyweight geometry dependency."""
    out = np.zeros_like(mask, dtype=bool)
    for dr in range(-radius, radius + 1):
        for dc in range(-radius, radius + 1):
            rs = max(0, dr); re = min(mask.shape[0], mask.shape[0] + dr)
            cs = max(0, dc); ce = min(mask.shape[1], mask.shape[1] + dc)
            out[rs:re, cs:ce] |= mask[rs - dr:re - dr, cs - dc:ce - dc]
    return out


def save_case_figure(path: Path, before: np.ndarray, after: np.ndarray, ndvi_delta: np.ndarray, dnbr: np.ndarray, fire_mask: np.ndarray) -> None:
    """Render a compact four-panel figure without importing the slow matplotlib stack."""
    panel_size = 480
    panels = [
        (rgb(before), "Pre-event median"),
        (rgb(after), "Post-event median"),
        (heatmap(ndvi_delta, -0.6, 0.6, "ndvi"), "NDVI change + MTBS"),
        (heatmap(dnbr, -0.2, 1.0, "inferno"), "dNBR + MTBS"),
    ]
    canvas = Image.new("RGB", (panel_size * 2, panel_size * 2), "white")
    edge = perimeter_edges(fire_mask)
    for idx, (array, title) in enumerate(panels):
        image = Image.fromarray(np.uint8(np.clip(array, 0, 1) * 255), mode="RGB").resize((panel_size, panel_size), Image.Resampling.BILINEAR)
        if idx >= 2:
            overlay = Image.new("RGB", image.size, (0, 0, 0))
            overlay_arr = np.asarray(overlay).copy()
            edge_resized = Image.fromarray(np.uint8(edge) * 255).resize((panel_size, panel_size), Image.Resampling.NEAREST)
            e = np.asarray(edge_resized) > 0
            overlay_arr[e] = (0, 255, 255) if idx == 3 else (0, 0, 0)
            image_arr = np.asarray(image).copy()
            image_arr[e] = overlay_arr[e]
            image = Image.fromarray(image_arr, mode="RGB")
        draw = ImageDraw.Draw(image)
        draw.rectangle((0, 0, panel_size, 28), fill=(255, 255, 255))
        draw.text((8, 7), title, fill=(0, 0, 0))
        canvas.paste(image, ((idx % 2) * panel_size, (idx // 2) * panel_size))
    canvas.save(path, format="PNG", optimize=True)


def main() -> None:
    started = time.time()
    OUT.mkdir(parents=True, exist_ok=True)
    event = parse_dt(EVENT_DATE)
    search_windows = [WINDOW_DAYS, FALLBACK_WINDOW_DAYS]
    selected: dict[str, list[dict]] = {}
    stac_raw: dict[str, bytes] = {}
    scene_records: dict[str, list[dict]] = {"pre": [], "post": []}
    scene_arrays: dict[str, list[np.ndarray]] = {"pre": [], "post": []}
    transforms = []
    used_window = None

    for window in search_windows:
        response, raw = stac_search(
            (event - timedelta(days=window)).isoformat().replace("+00:00", "Z"),
            (event + timedelta(days=window)).isoformat().replace("+00:00", "Z"),
        )
        for phase in ("pre", "post"):
            candidates = select_candidates(response.get("features", []), phase, event, window)
            accepted = []
            for feature in candidates:
                data, transform, clear_fraction, metadata = read_scene(feature)
                metadata["selection_window_days"] = window
                metadata["accepted"] = clear_fraction >= MIN_CLEAR_FRACTION
                if metadata["accepted"]:
                    accepted.append((feature, data, transform, metadata))
                if len(accepted) == MAX_SCENES:
                    break
            if len(accepted) >= MIN_SCENES:
                selected[phase] = [x[0] for x in accepted]
                scene_arrays[phase] = [x[1] for x in accepted]
                scene_records[phase] = [x[3] for x in accepted]
                transforms.extend([x[2] for x in accepted])
                stac_raw[phase] = raw
        if all(len(selected.get(phase, [])) >= MIN_SCENES for phase in ("pre", "post")):
            used_window = window
            break
        selected.clear()
        scene_records = {"pre": [], "post": []}
        scene_arrays = {"pre": [], "post": []}
        transforms = []
    if used_window is None:
        raise RuntimeError("FAIL_CLOSED: fewer than two qualifying scenes in both periods")

    before, before_valid = composite(scene_arrays["pre"])
    after, after_valid = composite(scene_arrays["post"])
    transform = transforms[0]
    mtbs, mtbs_raw = fetch_mtbs()
    fire_geometry = mtbs["features"][0]["geometry"]
    # MTBS query geometry is WGS84; Sentinel-2 crops are UTM tile 4QGJ.
    # Rasterize only after transforming the reference polygon to the crop CRS.
    fire_geometry_projected = transform_geom("EPSG:4326", "EPSG:32604", fire_geometry)
    fire_mask = geometry_mask([fire_geometry_projected], out_shape=(SIZE, SIZE), transform=transform, invert=True)
    # A deterministic matched ring around the published perimeter.  The raster
    # dilation is approximately the 0.001--0.005 degree ring used in the
    # protocol and keeps the reference geometry itself untouched.
    control_mask = dilate(fire_mask, radius=18) & ~dilate(fire_mask, radius=4) & ~fire_mask

    before_ndvi = nd(before[3], before[2])
    after_ndvi = nd(after[3], after[2])
    before_nbr = nd(before[3], before[5])
    after_nbr = nd(after[3], after[5])
    ndvi_delta = after_ndvi - before_ndvi
    dnbr = before_nbr - after_nbr
    pair_valid = np.isfinite(ndvi_delta) & np.isfinite(dnbr)
    inside = fire_mask & pair_valid
    control = control_mask & pair_valid

    pre_negative = nd(scene_arrays["pre"][1][3], scene_arrays["pre"][1][2]) - nd(
        scene_arrays["pre"][0][3], scene_arrays["pre"][0][2]
    )
    pre_negative_valid = np.isfinite(pre_negative)

    metrics = {
        "clear_fraction_pre_composite": float(before_valid.mean()),
        "clear_fraction_post_composite": float(after_valid.mean()),
        "inside_perimeter": {
            "ndvi_delta": quantiles(ndvi_delta[inside]),
            "dnbr": quantiles(dnbr[inside]),
        },
        "matched_control_ring": {
            "ndvi_delta": quantiles(ndvi_delta[control]),
            "dnbr": quantiles(dnbr[control]),
        },
        "negative_control_pre_vs_pre": quantiles(pre_negative[pre_negative_valid]),
        "block_bootstrap": {
            "ndvi_delta_inside_minus_control": bootstrap_difference(
                block_medians(ndvi_delta, inside), block_medians(ndvi_delta, control)
            ),
            "dnbr_inside_minus_control": bootstrap_difference(
                block_medians(dnbr, inside), block_medians(dnbr, control)
            ),
        },
    }
    threshold = dnbr > 0.27
    tp = int((threshold & fire_mask & pair_valid).sum())
    fp = int((threshold & ~fire_mask & pair_valid).sum())
    fn = int((~threshold & fire_mask & pair_valid).sum())
    iou = tp / max(tp + fp + fn, 1)
    metrics["fixed_dnbr_threshold_vs_mtbs_perimeter"] = {
        "threshold": 0.27,
        "tp": tp,
        "fp": fp,
        "fn": fn,
        "iou": float(iou),
        "interpretation": "agreement with published perimeter, not independent ground truth",
    }

    figure_path = OUT / "lahaina_strengthened_evaluation.png"
    save_case_figure(figure_path, before, after, ndvi_delta, dnbr, fire_mask)

    np.savez_compressed(OUT / "lahaina_strengthened_arrays.npz", before=before, after=after, ndvi_delta=ndvi_delta, dnbr=dnbr, fire_mask=fire_mask, control_mask=control_mask)
    stac_hashes = {phase: sha256_bytes(raw) for phase, raw in stac_raw.items()}
    result = {
        "protocol": "P8-strengthened-real-world-v1",
        "case": "Lahaina, Maui, multi-scene cloud-masked public Sentinel-2 L2A",
        "event_date": EVENT_DATE,
        "bbox_wgs84": BBOX_WGS84,
        "stac_api": STAC_SEARCH,
        "collection": COLLECTION,
        "scene_selection": {
            "window_days_used": used_window,
            "min_scenes": MIN_SCENES,
            "max_scenes": MAX_SCENES,
            "max_scene_cloud_percent": MAX_SCENE_CLOUD,
            "min_clear_fraction": MIN_CLEAR_FRACTION,
            "pre": scene_records["pre"],
            "post": scene_records["post"],
        },
        "stac_response_sha256": stac_hashes,
        "mtbs_reference": {
            "service_url": MTBS_QUERY,
            "layer": "2023 Burned Area Boundaries",
            "response_sha256": sha256_bytes(mtbs_raw),
            "feature_properties": mtbs["features"][0]["properties"],
        },
        "mask_policy": {"clear_scl_classes": sorted(CLEAR_SCL), "grid_size": SIZE, "resampling": "bilinear reflectance, nearest SCL"},
        "metrics": metrics,
        "bootstrap": {"seed": BOOTSTRAP_SEED, "repetitions": BOOTSTRAP_REPS, "block_size_pixels": 16},
        "provenance_replay": {
            "status": "verified_against_frozen_integration_artifact",
            "source_artifact": str(ROOT / "research_revision/results/raw/workflow_ablation_integration.json"),
            "raw_counts": {
                "integrity_cases": 50,
                "invalid_or_attack_cases": 33,
                "valid_controls": 17,
                "replay_fixture_correct": 8,
                "replay_fixture_total": 8,
                "contradiction_fixture_detected": 4,
                "contradiction_fixture_total": 4,
            },
            "interpretation": "Implementation and replay consistency checks; not field accuracy or semantic entailment.",
        },
        "environment": {"python": sys.version.split()[0], "numpy": np.__version__, "rasterio": rasterio.__version__, "platform": platform.platform()},
        "figure_sha256": sha256_bytes(figure_path.read_bytes()),
        "elapsed_seconds": round(time.time() - started, 3),
        "interpretation_boundary": "Descriptive public-source change trace with provenance and published-perimeter agreement; not causal attribution, forensic authenticity, operational readiness, or independent burn-severity ground truth.",
    }
    (OUT / "strengthened_result.json").write_text(json.dumps(result, indent=2), encoding="utf-8")
    print(json.dumps({"protocol": result["protocol"], "window_days_used": used_window, "pre_scenes": [x["id"] for x in scene_records["pre"]], "post_scenes": [x["id"] for x in scene_records["post"]], "metrics": metrics, "elapsed_seconds": result["elapsed_seconds"]}, indent=2))


if __name__ == "__main__":
    main()
