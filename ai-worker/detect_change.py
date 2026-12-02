#!/usr/bin/env python3
"""CLI: before/after rasters → change mask + polygons + DERIVED evidence JSON.

  python detect_change.py before.tif after.tif --out ./out \\
      --before-evidence <uuid> --after-evidence <uuid> \\
      [--before-time 2024-06-01] [--after-time 2024-06-09] [--min-area 16]

Reads GeoTIFF (rasterio, any band count) or PNG/JPG (PIL). Writes
mask.png, polygons.json, evidence.json. Exit non-zero on any failure.
"""
import argparse
import json
import os
import sys


def read_raster(path):
    import numpy as np
    if path.lower().endswith((".tif", ".tiff")):
        import rasterio
        with rasterio.open(path) as src:
            arr = src.read().astype(np.float64)
        return np.moveaxis(arr, 0, -1)
    from PIL import Image
    return np.asarray(Image.open(path).convert("RGB"), dtype=np.float64)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("before")
    ap.add_argument("after")
    ap.add_argument("--out", required=True)
    ap.add_argument("--before-evidence", required=True)
    ap.add_argument("--after-evidence", required=True)
    ap.add_argument("--before-time", default=None)
    ap.add_argument("--after-time", default=None)
    ap.add_argument("--investigation", default=None)
    ap.add_argument("--min-area", type=int, default=16)
    ap.add_argument("--threshold", type=float, default=None)
    args = ap.parse_args()

    from change.cva import detect
    from change.evidence import change_evidence

    before = read_raster(args.before)
    after = read_raster(args.after)
    result = detect(before, after, min_area=args.min_area, threshold=args.threshold)

    os.makedirs(args.out, exist_ok=True)
    from PIL import Image
    Image.fromarray((result["mask"] * 255).astype("uint8")).save(
        os.path.join(args.out, "mask.png"))
    with open(os.path.join(args.out, "polygons.json"), "w") as f:
        json.dump(result["polygons"], f)
    ev = change_evidence(args.before_evidence, args.after_evidence, result,
                         before_time=args.before_time, after_time=args.after_time,
                         investigation_id=args.investigation,
                         analyst_note="CLI detection %s -> %s" % (args.before, args.after))
    # mask/polygons are numpy-free already except mask bool array: drop it.
    ev["result_summary"] = {k: v for k, v in result.items() if k not in ("mask",)}
    with open(os.path.join(args.out, "evidence.json"), "w") as f:
        json.dump(ev, f, indent=2, default=str)
    print("changed_px=%d fraction=%.4f polys=%d thr=%.3f(%s)" % (
        result["changed_px"], result["changed_fraction"],
        len(result["polygons"]), result["threshold"], result["threshold_source"]), flush=True)
    print("wrote %s" % args.out, flush=True)
    return 0


if __name__ == "__main__":
    sys.exit(main())
