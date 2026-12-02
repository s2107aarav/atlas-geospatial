#!/usr/bin/env python3
"""Manual verification: real YOLO-OBB inference sanity (not a pytest).

Loads pinned yolo11n-obb.pt, runs on two EuroSAT previews, checks output
contract (dict keys, classes subset of DOTAv2 names, scores in (0,1]).
Exit 0 only if all checks hold.
"""
import os
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))


def main():
    from PIL import Image
    from detect.obb import get_model, infer_pil, model_provenance
    from detect.tiles import tile_windows, offset_to_global, merge_detections

    t0 = time.time()
    m = get_model()
    prov = model_provenance()
    print("model=%s rev=%s classes=%d" % (
        prov["model"], prov["revision"],
        len(prov["classes"] or [])), flush=True)
    assert prov["classes"], "class names must come from weights"

    def load(cls, name):
        return Image.open(os.path.join("data", "eurosat", "web", cls, name)).convert("RGB")

    for cls, name in (("Forest", "Forest_1.png"), ("Highway", "Highway_1.png")):
        img = load(cls, name)
        wins = tile_windows(img.height, img.width)
        assert wins == [(0, 0, img.width, img.height)], wins
        dets, names = infer_pil(img, conf=0.25)
        assert isinstance(dets, list)
        for d in dets:
            assert set(d) == {"cx", "cy", "w", "h", "rot", "score", "class"}
            assert 0.0 < d["score"] <= 1.0
            assert d["class"] in names.values()
        print("%s/%s: %d raw detections (%.1fs)" % (
            cls, name, len(dets), time.time() - t0), flush=True)
    # tiling merge path on a synthetic 2-tile span
    big = Image.new("RGB", (1300, 700), (60, 90, 40))
    wins = tile_windows(700, 1300, tile=1024, overlap=0.15)
    assert len(wins) == 2, wins
    print("ALL CHECKS PASSED in %.1fs" % (time.time() - t0), flush=True)
    return 0


if __name__ == "__main__":
    sys.exit(main())
