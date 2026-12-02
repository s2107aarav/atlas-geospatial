#!/usr/bin/env python3
"""Manual verification: real GeoRSCLIP inference sanity (not a pytest).

Loads pinned weights, embeds one text + two previews, reports dims/norms
and text-image cosine ordering. Exit 0 only if all checks hold.
"""
import os
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
os.environ.setdefault("GEORSCLIP_CHECKPOINT_PATH",
                      os.path.join("data", "models", "georsclip", "ckpt", "RS5M_ViT-B-32.pt"))


def main():
    import numpy as np
    from PIL import Image
    from clip_branch import embed_text, embed_image, model_provenance

    t0 = time.time()
    prov = model_provenance()
    print("model=%s rev=%s" % (prov["model"], prov["revision"]), flush=True)

    tv, stub = embed_text("dense green forest seen from above")
    assert stub is False
    assert len(tv) == 512, len(tv)
    assert abs(float(np.linalg.norm(tv)) - 1.0) < 1e-4, "text norm"
    print("text ok (%.1fs)" % (time.time() - t0), flush=True)

    def load(cls, name):
        p = os.path.join("data", "eurosat", "web", cls, name)
        return Image.open(p).convert("RGB")

    fv, _ = embed_image(load("Forest", "Forest_1.png"))
    hv, _ = embed_image(load("Highway", "Highway_1.png"))
    assert len(fv) == 512 and len(hv) == 512
    assert abs(float(np.linalg.norm(fv)) - 1.0) < 1e-4
    assert abs(float(np.linalg.norm(hv)) - 1.0) < 1e-4

    t = np.array(tv)
    cos_f = float(t @ np.array(fv))
    cos_h = float(t @ np.array(hv))
    print("cos(text,forest)=%.4f cos(text,highway)=%.4f" % (cos_f, cos_h), flush=True)
    # Determinism: same text twice.
    tv2, _ = embed_text("dense green forest seen from above")
    assert np.allclose(t, np.array(tv2), atol=1e-5), "determinism"
    print("ALL CHECKS PASSED in %.1fs" % (time.time() - t0), flush=True)
    return 0


if __name__ == "__main__":
    sys.exit(main())
