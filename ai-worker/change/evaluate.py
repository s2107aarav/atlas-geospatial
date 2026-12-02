#!/usr/bin/env python3
"""Evaluate CVA change detection on a public CD split. Real numbers only.

Usage:
  python -m change.evaluate --root /data/LEVIR-CD --split test [--limit N]
  python -m change.evaluate --hf-mirror blanchon/LEVIR_CDPlus --split test [--limit N]

Prints per-image means + micro-averaged precision/recall/F1/IoU (the CD
benchmark convention) and writes results JSON. No training, no tuning on
the test split: Otsu is unsupervised per image.
"""
import argparse
import json
import sys
import time


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--root", default=None)
    ap.add_argument("--split", default="test")
    ap.add_argument("--hf-mirror", default=None)
    ap.add_argument("--limit", type=int, default=None)
    ap.add_argument("--out", default="change_eval.json")
    args = ap.parse_args()

    from change.cva import detect
    from change.metrics import scores, accumulate
    from change import datasets as D

    if args.hf_mirror:
        triplets = list(D.iter_hf_parquet(args.hf_mirror, args.split, args.limit))
        if not triplets:
            print("no rows from mirror", flush=True)
            return 2
        pairs = triplets
        preloaded = True
    elif args.root:
        triplets = D.list_classic_triplets(args.root, args.split)
        if args.limit:
            triplets = triplets[:args.limit]
        preloaded = False
    else:
        print("need --root or --hf-mirror", flush=True)
        return 2

    counts, per_image, t0 = [], [], time.time()
    for i, t in enumerate(triplets):
        if preloaded:
            before, after, truth = t
            name = "row-%d" % i
        else:
            a, b, l = t
            name = a.split("/")[-1]
            before, after, truth = D.read_rgb(a), D.read_rgb(b), D.read_mask(l)
        try:
            r = detect(before, after)
        except Exception as e:
            print("FAIL %s: %s" % (name, e), flush=True)
            return 1
        s = scores(r["mask"], truth)
        s["name"] = name
        s["changed_fraction"] = r["changed_fraction"]
        counts.append(s)
        per_image.append({k: (round(v, 4) if isinstance(v, float) else v)
                          for k, v in s.items()})
        if (i + 1) % 10 == 0:
            print("done %d/%d" % (i + 1, len(triplets)), flush=True)
    agg = accumulate(counts)
    agg["elapsed_s"] = round(time.time() - t0, 1)
    agg["method"] = "cva-otsu/1"
    print(json.dumps({k: (round(v, 4) if isinstance(v, float) else v)
                      for k, v in agg.items() if k != "per_image"}, indent=2), flush=True)
    with open(args.out, "w") as f:
        json.dump({"aggregate": agg, "per_image": per_image}, f, indent=2)
    print("wrote %s" % args.out, flush=True)
    return 0


if __name__ == "__main__":
    sys.exit(main())
