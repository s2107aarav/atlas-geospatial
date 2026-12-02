#!/usr/bin/env python3
"""CLI: image → tiled OBB detections + DERIVED evidence JSON + counts.

  python detect_objects.py image.png --out ./out --parent-evidence <uuid> \\
      [--conf 0.25] [--tile 1024] [--image-time 2024-06-09]

Writes detections.json, evidence.json. Prints per-class counts with the
score floor stated. Exit non-zero on any failure (incl. missing weights).
"""
import argparse
import json
import os
import sys


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("image")
    ap.add_argument("--out", required=True)
    ap.add_argument("--parent-evidence", required=True)
    ap.add_argument("--conf", type=float, default=0.25)
    ap.add_argument("--tile", type=int, default=1024)
    ap.add_argument("--image-time", default=None)
    ap.add_argument("--investigation", default=None)
    ap.add_argument("--iou", type=float, default=0.5)
    args = ap.parse_args()

    from PIL import Image
    from detect.obb import infer_pil, model_provenance
    from detect.tiles import tile_windows, offset_to_global, merge_detections
    from detect.evidence import detection_evidence
    from detect.query import count_by_class

    img = Image.open(args.image).convert("RGB")
    wins = tile_windows(img.height, img.width, tile=args.tile)
    merged, all_raw = [], []
    for x0, y0, x1, y1 in wins:
        crop = img.crop((x0, y0, x1, y1))
        dets, _ = infer_pil(crop, conf=args.conf)
        all_raw.extend(dets)
        merged.extend(offset_to_global(dets, x0, y0))
    merged = merge_detections(merged, iou_thresh=args.iou)
    prov = model_provenance()
    ev = detection_evidence(merged, args.parent_evidence, prov,
                            image_time=args.image_time,
                            investigation_id=args.investigation,
                            image_name=os.path.basename(args.image))
    os.makedirs(args.out, exist_ok=True)
    with open(os.path.join(args.out, "detections.json"), "w") as f:
        json.dump({"objects": ev["objects"], "tiles": len(wins),
                   "raw_detections": len(all_raw)}, f)
    slim = dict(ev)
    slim["objects"] = slim["objects"][:500]
    with open(os.path.join(args.out, "evidence.json"), "w") as f:
        json.dump(slim, f, indent=2, default=str)
    counts = count_by_class([{"class": o["class"], "score": o["score"]} for o in merged])
    print("tiles=%d raw=%d merged=%d counts=%s (conf>=%.2f)" % (
        len(wins), len(all_raw), len(merged), json.dumps(counts), args.conf), flush=True)
    print("model=%s rev=%s" % (prov["model"], prov["revision"]), flush=True)
    print("wrote %s" % args.out, flush=True)
    return 0


if __name__ == "__main__":
    sys.exit(main())
