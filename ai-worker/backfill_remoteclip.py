#!/usr/bin/env python3
"""Phase 2: backfill GeoRSCLIP 512-D image vectors for the EuroSAT corpus.

Reads canonical RGB channels from EuroSAT GeoTIFFs when present (with the
generated preview PNG as a fallback), embeds with the real pinned GeoRSCLIP
model, and upserts remoteclip_vec + provenance columns.
Resumable (skips rows already filled), idempotent, checkpointed.

Refuses to run without real weights — no stub vectors ever enter the DB.
Usage:
  python backfill_remoteclip.py --dry-run        # 10 images, no DB writes
  python backfill_remoteclip.py --limit 500
  DATABASE_URL=postgresql://... python backfill_remoteclip.py
"""
import argparse
import json
import os
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

DATA_DIR = os.getenv("DATA_DIR", "./data")
WEB_DIR = os.path.join(DATA_DIR, "eurosat", "web")
TIFF_DIR = os.path.join(DATA_DIR, "eurosat", "EuroSAT_MS")
DATABASE_URL = os.getenv("DATABASE_URL", "postgresql://postgres:password@localhost:5432/postgres")
BACKFILL_ADVISORY_LOCK = 0x475253434C495031


def find_previews(limit=None, filenames=None):
    pairs = []  # (db_filename, png_path)
    wanted = set(filenames) if filenames is not None else None
    if not os.path.isdir(WEB_DIR):
        return pairs
    for cls in sorted(os.listdir(WEB_DIR)):
        cdir = os.path.join(WEB_DIR, cls)
        if not os.path.isdir(cdir):
            continue
        for fn in sorted(os.listdir(cdir)):
            if not fn.lower().endswith(".png"):
                continue
            # Match the relative PNG path stored by ingest_eurosat, so UPDATE
            # hits the same row and the result previews resolve in the API.
            db_filename = f"{cls}/{fn}"
            if wanted is not None and db_filename not in wanted:
                continue
            pairs.append((db_filename, os.path.join(cdir, fn)))
            if limit and len(pairs) >= limit:
                return pairs
    return pairs


def find_inputs(limit=None, filenames=None):
    """Prefer source TIFFs to avoid slow cloud-managed preview-file reads."""
    wanted = set(filenames) if filenames is not None else None
    if not os.path.isdir(TIFF_DIR):
        return find_previews(limit=limit, filenames=wanted)
    pairs = []
    for cls in sorted(os.listdir(TIFF_DIR)):
        class_dir = os.path.join(TIFF_DIR, cls)
        if not os.path.isdir(class_dir):
            continue
        for name in sorted(os.listdir(class_dir)):
            if not name.lower().endswith((".tif", ".tiff")):
                continue
            db_filename = f"{cls}/{os.path.splitext(name)[0]}.png"
            if wanted is not None and db_filename not in wanted:
                continue
            pairs.append((db_filename, os.path.join(class_dir, name)))
            if limit and len(pairs) >= limit:
                return pairs
    return pairs if pairs else find_previews(limit=limit, filenames=wanted)


def load_scene_image(path):
    """Build the same display RGB image as ingestion without opening cloud previews."""
    from PIL import Image
    import numpy as np

    if not path.lower().endswith((".tif", ".tiff")):
        return Image.open(path).convert("RGB")
    import rasterio

    with rasterio.open(path) as src:
        if src.count < 4:
            raise ValueError(f"Expected a multispectral EuroSAT TIFF: {path}")
        bands = src.read([4, 3, 2], masked=True).astype(np.float32)
        rgb = np.asarray(np.ma.filled(bands, np.nan), dtype=np.float32)
    normalized = np.zeros_like(rgb, dtype=np.float32)
    for channel in range(rgb.shape[0]):
        band = rgb[channel]
        finite = band[np.isfinite(band)]
        if finite.size == 0:
            continue
        low, high = np.percentile(finite, (2, 98))
        if high > low:
            normalized[channel] = np.clip((band - low) / (high - low), 0, 1)
    return Image.fromarray(np.transpose((normalized * 255).astype(np.uint8), (1, 2, 0)), mode="RGB")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--dry-run", action="store_true")
    ap.add_argument("--limit", type=int, default=None)
    ap.add_argument("--batch-size", type=int, default=32)
    args = ap.parse_args()

    from clip_branch import (
        get_model, model_provenance, is_available, RemoteCLIPUnavailable,
        _l2norm,
    )
    if not is_available():
        print("REFUSED: GeoRSCLIP weights absent. " + str(RemoteCLIPUnavailable.__doc__),
              flush=True)
        return 2
    prov = model_provenance()
    print("model=%s rev=%s" % (prov["model"], prov["revision"]), flush=True)

    import torch
    from PIL import Image
    conn = None
    needed_filenames = None
    if not args.dry_run:
        import psycopg2
        conn = psycopg2.connect(DATABASE_URL)
        with conn.cursor() as cur:
            cur.execute("SELECT pg_try_advisory_lock(%s)", (BACKFILL_ADVISORY_LOCK,))
            acquired = bool(cur.fetchone()[0])
        if not acquired:
            conn.close()
            print("REFUSED: another GeoRSCLIP backfill is already running.", flush=True)
            return 2
        with conn.cursor() as cur:
            cur.execute(
                "SELECT filename FROM tactical_terrain "
                "WHERE remoteclip_vec IS NULL OR remoteclip_model IS DISTINCT FROM %s "
                "OR remoteclip_revision IS DISTINCT FROM %s "
                "OR remoteclip_preprocessing IS DISTINCT FROM %s",
                (prov["model"], prov["revision"], prov["preprocessing"]),
            )
            needed_filenames = {row[0] for row in cur.fetchall()}

    pairs = find_inputs(args.limit, filenames=needed_filenames)
    print("images=%d" % len(pairs), flush=True)
    if args.dry_run:
        pairs = pairs[:args.limit or 10]
    elif not pairs:
        print("No indexed rows need GeoRSCLIP vectors.", flush=True)
        conn.close()
        return 0

    model, _preprocess, _tokenizer = get_model()
    device = os.getenv("GEORSCLIP_DEVICE", "auto").lower()
    if device == "auto":
        if torch.cuda.is_available():
            device = "cuda"
        else:
            # On the tested 8 GB Apple Silicon Mac, small CPU batches were
            # substantially faster and avoided MPS unified-memory pressure.
            device = "cpu"
    try:
        model.to(device)
    except Exception as exc:
        if device == "cpu":
            raise
        print("device=%s unavailable (%s); falling back to CPU" % (device, exc), flush=True)
        device = "cpu"
        model.to(device)
    print("device=%s batch_size=%d" % (device, args.batch_size), flush=True)

    t0 = time.time()
    embedded = 0
    updated = 0
    missing = 0
    sample_vecs = []
    batch = []
    for _fn, image_path in pairs:
        try:
            img = load_scene_image(image_path)
        except Exception as e:
            print("skip unreadable %s: %s" % (image_path, e), flush=True)
            continue
        batch.append((_fn, _preprocess(img)))
        if len(batch) >= args.batch_size:
            encoded = encode_batch(model, batch)
            if args.dry_run and not sample_vecs:
                sample_vecs = encoded[:5]
            embedded += len(encoded)
            if not args.dry_run:
                batch_updated, batch_missing = persist_batch(conn, encoded, prov)
                updated += batch_updated
                missing += batch_missing
            batch = []
            print("embedded=%d updated=%d elapsed=%.1fs" % (embedded, updated, time.time() - t0), flush=True)
    if batch:
        encoded = encode_batch(model, batch)
        if args.dry_run and not sample_vecs:
            sample_vecs = encoded[:5]
        embedded += len(encoded)
        if not args.dry_run:
            batch_updated, batch_missing = persist_batch(conn, encoded, prov)
            updated += batch_updated
            missing += batch_missing
    print("embedded total=%d in %.1fs" % (embedded, time.time() - t0), flush=True)

    if args.dry_run:
        import numpy as np
        # Reuse a few vectors from the inference batch above for contract checks.
        # This avoids a second forward pass and works with autograd disabled.
        norms = [float(np.linalg.norm(np.array(v))) for _, v in sample_vecs]
        print("dry-run norms (expect ~1.0): %s" % norms, flush=True)
        print("dry-run dim (expect 512): %s" % (len(sample_vecs[0][1]) if sample_vecs else None), flush=True)
        return 0

    print("updated=%d missing(filename not in DB)=%d" % (updated, missing), flush=True)
    with conn.cursor() as cur:
        cur.execute(
            "SELECT count(*) FROM tactical_terrain "
            "WHERE remoteclip_vec IS NULL OR remoteclip_model IS DISTINCT FROM %s "
            "OR remoteclip_revision IS DISTINCT FROM %s "
            "OR remoteclip_preprocessing IS DISTINCT FROM %s",
            (prov["model"], prov["revision"], prov["preprocessing"]),
        )
        remaining = cur.fetchone()[0]
    print("indexed rows still missing current GeoRSCLIP vectors=%d" % remaining, flush=True)
    conn.close()
    return 0 if remaining == 0 else 2


def persist_batch(conn, encoded, prov):
    """Update a bounded image batch and commit before decoding more previews."""
    import psycopg2.extras

    values = [
        (
            filename,
            "[" + ",".join("%.6f" % value for value in vector) + "]",
            prov["model"],
            prov["revision"],
            prov["preprocessing"],
        )
        for filename, vector in encoded
    ]
    query = """UPDATE tactical_terrain AS t
               SET remoteclip_vec = v.vector_text::vector,
                   remoteclip_model = v.model,
                   remoteclip_revision = v.revision,
                   remoteclip_preprocessing = v.preprocessing
               FROM (VALUES %s) AS v(filename, vector_text, model, revision, preprocessing)
               WHERE t.filename = v.filename
               RETURNING t.filename"""
    try:
        with conn.cursor() as cursor:
            updated_rows = psycopg2.extras.execute_values(
                cursor, query, values, page_size=len(values), fetch=True
            )
        conn.commit()
        updated = len(updated_rows or [])
        return updated, len(values) - updated
    except Exception:
        conn.rollback()
        raise


def encode_batch(model, batch):
    import torch
    import numpy as np
    device = next(model.parameters()).device
    imgs = torch.stack([t for _, t in batch]).to(device)
    with torch.inference_mode():
        feats = model.encode_image(imgs).float()
        feats = feats / (feats.norm(dim=-1, keepdim=True) + 1e-9)
        arr = feats.detach().cpu().numpy().astype("float32")
    return [(fn, _l2norm_fallback(row)) for (fn, _), row in zip(batch, arr)]


def _l2norm_fallback(row):
    import numpy as np
    n = float(np.linalg.norm(row)) + 1e-9
    return (row / n).tolist()


if __name__ == "__main__":
    sys.exit(main())
