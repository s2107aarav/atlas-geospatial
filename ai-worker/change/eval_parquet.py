#!/usr/bin/env python3
"""Evaluate CVA on HF-parquet CD rows (blanchon/LEVIR_CDPlus test split).

Reads downloaded parquet files with pyarrow (no `datasets` lib needed),
decodes embedded images, runs CVA, reports micro-averaged metrics.
1024x1024 RGB pairs on CPU: slow (~1-2 min/pair incl. paging) — use --limit
for smoke runs, full split for the reported benchmark.

  python -m change.eval_parquet --parquet data/eval/levir-cdplus/data --limit 10
"""
import argparse
import glob
import io
import json
import os
import sys
import time


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--parquet", required=True)
    ap.add_argument("--limit", type=int, default=None)
    ap.add_argument("--out", default="change_eval_levir.json")
    args = ap.parse_args()

    import pyarrow.parquet as pq
    from PIL import Image
    import numpy as np
    from change.cva import detect
    from change.metrics import scores, accumulate

    files = sorted(glob.glob(os.path.join(args.parquet, "*.parquet")))
    if not files:
        print("no parquet under %s" % args.parquet, flush=True)
        return 2
    counts, t0, n = [], time.time(), 0
    for fp in files:
        table = pq.read_table(fp)
        cols = table.column_names
        c1 = "image1" if "image1" in cols else cols[0]
        c2 = "image2" if "image2" in cols else cols[1]
        cm = "mask" if "mask" in cols else cols[2]
        for i in range(table.num_rows):
            if args.limit and n >= args.limit:
                break
            def img(col, idx):
                cell = table.column(col)[idx].as_py()
                raw = cell["bytes"] if isinstance(cell, dict) else cell
                return np.asarray(Image.open(io.BytesIO(raw)).convert("RGB"),
                                  dtype=np.float64)
            before, after = img(c1, i), img(c2, i)
            raw_m = table.column(cm)[i].as_py()
            raw_m = raw_m["bytes"] if isinstance(raw_m, dict) else raw_m
            # NOTE: this mirror stores {0,1} masks (classic LEVIR PNGs are
            # 0/255 — see datasets.read_mask). Threshold at >0 here.
            truth = np.asarray(Image.open(io.BytesIO(raw_m)).convert("L")) > 0
            try:
                r = detect(before, after)
            except Exception as e:
                print("FAIL row %d: %s" % (n, e), flush=True)
                return 1
            s = scores(r["mask"], truth)
            counts.append(s)
            n += 1
            if n % 5 == 0:
                print("done %d elapsed=%.0fs" % (n, time.time() - t0), flush=True)
        if args.limit and n >= args.limit:
            break
    agg = accumulate(counts)
    agg.update({"method": "cva-otsu/1", "n_images": n,
                "elapsed_s": round(time.time() - t0, 1)})
    print(json.dumps({k: (round(v, 4) if isinstance(v, float) else v)
                      for k, v in agg.items()}, indent=2), flush=True)
    with open(args.out, "w") as f:
        json.dump(agg, f, indent=2)
    return 0


if __name__ == "__main__":
    sys.exit(main())
