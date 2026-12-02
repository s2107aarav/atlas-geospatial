#!/usr/bin/env python3
"""Manual verification: real Prithvi-EO-2.0-100M-TL stack inference (not pytest).

Loads pinned weights, builds a 3-date HLS-order synthetic stack, runs the
joint temporal embedding with TL coords + per-frame vectors. Exit 0 only if
dims/norms/order checks hold. Needs ~500MB RAM + patience on small boxes.
"""
import os
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))


def main():
    import numpy as np
    from prithvi_v2_adapter import PrithviV2Adapter

    t0 = time.time()
    a = PrithviV2Adapter(variant="v2-100m-tl", device="cpu")
    assert a.is_pretrained, "real weights required"
    print("loaded %s (%.1fs)" % (a.variant["model_id"], time.time() - t0), flush=True)

    rng = np.random.default_rng(7)
    frames = [
        ("2024-06-01", rng.uniform(500, 9000, size=(6, 64, 64)).astype(np.float32)),
        ("2024-06-05", rng.uniform(500, 9000, size=(6, 64, 64)).astype(np.float32)),
        ("2024-06-09", rng.uniform(500, 9000, size=(6, 64, 64)).astype(np.float32)),
    ]
    stacked, dates, cinfo = a.preprocess_stack(frames, band_order="hls")
    assert tuple(stacked.shape) == (1, 6, 3, 224, 224), tuple(stacked.shape)
    out = a.embed_stack(stacked, dates=[d.isoformat() for d in dates], lat=52.5, lon=13.4)
    v = np.array(out["vector"])
    assert len(v) == 768 and abs(float(np.linalg.norm(v)) - 1.0) < 1e-4
    assert out["dates"] == ["2024-06-01", "2024-06-05", "2024-06-09"]
    assert out["temporal_coords"] is True and out["location_coords"] is True
    assert out["mode"] == "temporal-stack"
    # Dropout-tolerant path: no coords still embeds.
    out2 = a.embed_stack(stacked, dates=[d.isoformat() for d in dates])
    assert len(out2["vector"]) == 768
    assert out2["temporal_coords"] is True and out2["location_coords"] is False
    print("ALL CHECKS PASSED in %.1fs" % (time.time() - t0), flush=True)
    return 0


if __name__ == "__main__":
    sys.exit(main())
