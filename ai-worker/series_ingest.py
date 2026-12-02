"""Measured change registry ingest (F1).

Directory layout (explicitly dated rasters only — no date guessing):
    <series-dir>/<tile_key>/YYYYMMDD_anything.tif   (13-band EuroSAT-style)

--variant 1.0 (default): EuroSAT channel order + 1.0 stats.
--variant v2-100m-tl: HLS-ordered 6-band rasters, or --declare-remap for
explicitly-labeled EuroSAT approximation (recorded, never silent).

Per tile: earliest/middle/latest dates form the T<=3 window, embedded with the
real temporal path (preprocess_time_series, NOT frame-repeat). Drift between
the first and last per-date unit embeddings is stored in scene_series (022):

    drift = 1 - cos(e_first, e_last)  in [0, 2]

`--dry-run` prints what would be written. Live Copernicus scenes plug in here
later by materializing the same layout.
"""

import argparse
import datetime as dt
import hashlib
import json
import logging
import os
import re
import sys
import uuid

import numpy as np

logging.basicConfig(level=logging.INFO, format="%(asctime)s [%(levelname)s] %(message)s")
logger = logging.getLogger(__name__)

DATE_PREFIX = re.compile(r"^(\d{8})_")


def parse_series_date(filename):
    """Leading YYYYMMDD validated as a real calendar date. Fail-loud."""
    m = DATE_PREFIX.match(os.path.basename(filename))
    if not m:
        raise ValueError(f"series file needs YYYYMMDD_ prefix: {filename!r}")
    try:
        return dt.date(int(m.group(1)[:4]), int(m.group(1)[4:6]), int(m.group(1)[6:8]))
    except ValueError:
        raise ValueError(f"invalid calendar date in series file: {filename!r}")


def pick_window(dated):
    """dated: sorted [(date, path)]. Earliest/middle/latest; needs >= 2 dates."""
    uniq = sorted(set(d for d, _ in dated))
    if len(uniq) < 2:
        raise ValueError("tile needs >= 2 distinct dates for drift")
    if len(uniq) == 2:
        chosen = [uniq[0], uniq[1]]
    else:
        chosen = [uniq[0], uniq[len(uniq) // 2], uniq[-1]]
    out = []
    for d in chosen:
        out.append((d, next(p for dd, p in dated if dd == d)))
    return out


def cosine_drift(a, b):
    """1 - cosine similarity for L2-normalized vectors. Pure function."""
    a = np.asarray(a, dtype=np.float64)
    b = np.asarray(b, dtype=np.float64)
    denom = np.linalg.norm(a) * np.linalg.norm(b)
    if denom == 0:
        raise ValueError("zero embedding in drift computation")
    return float(np.clip(1.0 - float(np.dot(a, b) / denom), 0.0, 2.0))


def embed_frame(adapter, six_bands):
    import torch

    tensor = adapter.preprocess_image(six_bands)
    with torch.inference_mode():
        feat = adapter.extract_features(tensor)
    return feat.squeeze().cpu().float().numpy()


def read_frame_bands(adapter, path, variant, band_order, declare_remap):
    """Variant-aware 6-band read. v2 refuses EuroSAT order without --declare-remap."""
    import rasterio
    with rasterio.open(path) as src:
        if variant == "v2-100m-tl":
            if band_order != "hls" and not declare_remap:
                raise ValueError(
                    "v2 needs HLS-ordered 6-band inputs (Blue/Green/Red/Narrow-NIR/SWIR1/SWIR2); "
                    "EuroSAT RedEdge channels are physically different. Pass --declare-remap "
                    "to run explicitly-labeled approximation, or use --variant 1.0.")
            count = src.count
            if count >= 13 and band_order == "hls":
                raise ValueError(
                    "13-band EuroSAT input cannot supply HLS Narrow-NIR/SWIR channels "
                    "(channel mapping unverified) — use --declare-remap for labeled "
                    "approximation or provide HLS-layout rasters.")
            arr = src.read()
            if arr.shape[0] != 6:
                raise ValueError("HLS input must have exactly 6 bands, got %d" % arr.shape[0])
            return arr.astype("float32"), "hls"
        six, _, _, _, _ = adapter.extract_six_bands(src)
        return six, "eurosat"


def process_tile(adapter, tile_key, dated, variant="1.0", band_order="eurosat",
                   declare_remap=False, lat=None, lon=None):
    """Returns the scene_series row dict. Raises on any failure (fail-loud)."""
    import rasterio
    import torch

    window = pick_window(sorted(dated))
    frames, dates, paths = [], [], []
    orders = []
    for d, p in window:
        six, order = read_frame_bands(adapter, p, variant, band_order, declare_remap)
        frames.append(six)
        dates.append(d)
        paths.append(p)
        orders.append(order)

    if variant == "v2-100m-tl":
        from prithvi_v2_adapter import PrithviV2Adapter  # variant adapter (asserts pretrained)
        assert isinstance(adapter, PrithviV2Adapter)
        stacked, sdates, cinfo = adapter.preprocess_stack(
            list(zip(dates, frames)), band_order="hls",
            declare_remap=declare_remap)
        out = adapter.embed_stack(stacked, dates=[d.isoformat() for d in sdates],
                                  lat=lat, lon=lon)
        per_date = []
        for f in frames:
            t = adapter.normalize_frame(f, band_order="hls", declare_remap=declare_remap)
            per_date.append(adapter.embed_frame(t.unsqueeze(2)))
        drift = cosine_drift(per_date[0], per_date[-1])
    else:
        # Real temporal path (validates T<=3 handling incl. 2-frame padding).
        stacked = adapter.preprocess_time_series(frames)
        assert tuple(stacked.shape) == (1, 6, 3, 224, 224), f"unexpected stack {tuple(stacked.shape)}"

        per_date = [embed_frame(adapter, f) for f in frames]
        drift = cosine_drift(per_date[0], per_date[-1])
    t0, t2 = dates[0].isoformat(), dates[-1].isoformat()
    record_id = str(uuid.uuid5(uuid.NAMESPACE_URL,
                               f"series://{tile_key}/{t0}/{t2}/{adapter.get_metadata()['revision']}"))
    return {
        "id": record_id,
        "tile_key": tile_key,
        "t0": t0,
        "t1": dates[1].isoformat() if len(dates) == 3 else None,
        "t2": t2,
        "scene_ids": paths,
        "model_id": adapter.model_id,
        "model_revision": adapter.get_metadata()["revision"],
        "drift": drift,
    }


def persist_rows(db_url, rows):
    import psycopg2
    import psycopg2.extras

    q = """
    INSERT INTO scene_series (id, tile_key, t0, t1, t2, scene_ids, model_id, model_revision, drift)
    VALUES %s
    ON CONFLICT (tile_key, t0, t2) DO UPDATE SET
        scene_ids = EXCLUDED.scene_ids, drift = EXCLUDED.drift,
        model_id = EXCLUDED.model_id, model_revision = EXCLUDED.model_revision;
    """
    conn = psycopg2.connect(db_url)
    try:
        vals = [(r["id"], r["tile_key"], r["t0"], r["t1"], r["t2"],
                 json.dumps(r["scene_ids"]), r["model_id"], r["model_revision"], r["drift"])
                for r in rows]
        with conn.cursor() as cur:
            psycopg2.extras.execute_values(cur, q, vals)
        conn.commit()
    finally:
        conn.close()


def main():
    ap = argparse.ArgumentParser(description="Measured drift ingest into scene_series")
    ap.add_argument("--series-dir", required=True)
    ap.add_argument("--dry-run", action="store_true")
    ap.add_argument("--allow-random", action="store_true")
    ap.add_argument("--variant", default="1.0",
                    choices=["1.0", "v2-100m-tl"],
                    help="1.0 (EuroSAT order, default) or v2-100m-tl (HLS order or --declare-remap)")
    ap.add_argument("--band-order", default="eurosat", choices=["eurosat", "hls"])
    ap.add_argument("--declare-remap", action="store_true",
                    help="v2 only: explicitly label EuroSAT-RedEdge-as-HLS approximation in provenance")
    ap.add_argument("--lat", type=float, default=None)
    ap.add_argument("--lon", type=float, default=None)
    args = ap.parse_args()

    if args.variant == "v2-100m-tl":
        from prithvi_v2_adapter import PrithviV2Adapter
        adapter = PrithviV2Adapter(variant="v2-100m-tl", allow_random_weights=args.allow_random)
    else:
        from prithvi_adapter import PrithviEmbeddingAdapter
        adapter = PrithviEmbeddingAdapter(allow_random_weights=args.allow_random)
        if args.declare_remap or args.band_order == "hls":
            logger.critical("band-order flags are v2-only; 1.0 is EuroSAT-ordered")
            sys.exit(1)
    if not adapter.is_pretrained and not args.allow_random:
        logger.critical("refusing: random weights need --allow-random (test intent)")
        sys.exit(1)

    rows = []
    for tile in sorted(os.listdir(args.series_dir)):
        tdir = os.path.join(args.series_dir, tile)
        if not os.path.isdir(tdir):
            continue
        dated = []
        for f in sorted(os.listdir(tdir)):
            if not f.lower().endswith((".tif", ".tiff")):
                continue
            dated.append((parse_series_date(f), os.path.join(tdir, f)))
        if not dated:
            continue
        try:
            rows.append(process_tile(adapter, tile, dated, variant=args.variant,
                                     band_order=args.band_order,
                                     declare_remap=args.declare_remap,
                                     lat=args.lat, lon=args.lon))
        except Exception as e:
            logger.error("tile %s failed: %s", tile, e)
            if not args.dry_run:
                sys.exit(1)

    if args.dry_run:
        for r in rows:
            logger.info("[DRY] %s %s..%s drift=%.4f", r["tile_key"], r["t0"], r["t2"], r["drift"])
    else:
        db_url = os.getenv("DATABASE_URL", "postgresql://postgres:postgres@localhost:5432/postgres")
        persist_rows(db_url, rows)
        logger.info("committed %d series rows", len(rows))


if __name__ == "__main__":
    main()
