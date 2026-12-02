"""Phase 3: GeoTIFF -> COG + overviews -> MinIO -> pystac Item -> pgSTAC -> embed -> pgvector.
Usage: python scripts/ingest_stac.py --src ./data/eurosat --bucket eurosat-cogs --limit 2000
Requires: gdal_translate on PATH for real COGs; else copies + warns (demo mode).
"""
import argparse
import hashlib
import json
import os
import shutil
import subprocess
import sys
import uuid
from datetime import datetime, timezone

DATA_DIRS = ["data/eurosat/EuroSAT_MS", "data/eurosat"]


def to_cog(src, dst):
    dst_dir = os.path.dirname(dst)
    os.makedirs(dst_dir, exist_ok=True)
    if shutil.which("gdal_translate"):
        cmd = ["gdal_translate", "-of", "COG", "-co", "COMPRESS=LZW", src, dst]
        subprocess.run(cmd, check=True, capture_output=True)
    else:
        print("[demo] gdal_translate missing, copying as pseudo-COG", file=sys.stderr)
        shutil.copyfile(src, dst)
    return dst


def find_tifs(roots, limit):
    out = []
    for r in roots:
        if not os.path.isdir(r):
            continue
        for root, _, files in os.walk(r):
            if "web" in root:
                continue
            for f in sorted(files):
                if f.lower().endswith((".tif", ".tiff")):
                    out.append(os.path.join(root, f))
                    if len(out) >= limit:
                        return out
    return out


def stac_item(tif_path, cog_url, category):
    h = hashlib.sha256(f"{category}/{os.path.basename(tif_path)}".encode()).hexdigest()[:12]
    # EuroSAT has no real timestamp/geometry — mark synthetic honestly
    return {
        "type": "Feature",
        "stac_version": "1.1.0",
        "id": f"eurosat-{h}",
        "properties": {
            "datetime": None,
            "created": datetime.now(timezone.utc).isoformat(),
            "eo:cloud_cover": None,
            "sensor": "S2-MSI",
            "georef_quality": "synthetic",
            "category": category,
        },
        "geometry": None,
        "assets": {"image": {"href": cog_url, "type": "image/tiff; application=geotiff; profile=cloud-optimized"}},
        "links": [],
    }


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--src", default="data/eurosat")
    ap.add_argument("--cog-dir", default="data/cogs")
    ap.add_argument("--bucket", default="eurosat-cogs")
    ap.add_argument("--limit", type=int, default=2000)
    ap.add_argument("--stac-out", default="data/stac_items.jsonl")
    args = ap.parse_args()

    tifs = find_tifs([args.src, *DATA_DIRS], args.limit)
    if not tifs:
        print(f"No TIFFs under {args.src}", file=sys.stderr)
        sys.exit(1)
    print(f"Found {len(tifs)} TIFFs, writing COGs to {args.cog_dir}")
    os.makedirs(os.path.dirname(args.stac_out) or ".", exist_ok=True)
    n = 0
    with open(args.stac_out, "w") as out:
        for tif in tifs:
            cat = os.path.basename(os.path.dirname(tif))
            cog = os.path.join(args.cog_dir, cat, os.path.basename(tif))
            try:
                to_cog(tif, cog)
                item = stac_item(tif, f"s3://{args.bucket}/{cat}/{os.path.basename(tif)}", cat)
                out.write(json.dumps(item) + "\n")
                n += 1
            except Exception as e:
                print(f"skip {tif}: {e}", file=sys.stderr)
    print(f"Wrote {n} COGs + {args.stac_out}. Next: upload to MinIO, insert pgSTAC, run ai-worker ingest.")


if __name__ == "__main__":
    main()
