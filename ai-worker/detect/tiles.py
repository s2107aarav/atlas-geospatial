"""Tiled inference geometry + rotated-NMS merge (numpy + cv2 only)."""
import numpy as np


def tile_windows(h, w, tile=1024, overlap=0.15):
    """Cover (h, w) with tiles. Returns [(x0, y0, x1, y1)]. No gaps, no
    out-of-bounds reads; overlap fraction in [0, 0.5)."""
    if h <= 0 or w <= 0:
        raise ValueError("image dims must be positive")
    if tile < 32:
        raise ValueError("tile too small")
    if not (0 <= overlap < 0.5):
        raise ValueError("overlap must be in [0, 0.5)")
    if h <= tile and w <= tile:
        return [(0, 0, w, h)]
    step = max(1, int(tile * (1 - overlap)))

    def spans(n):
        if n <= tile:
            return [(0, n)]
        out, x = [], 0
        while x + tile < n:
            out.append((x, x + tile))
            x += step
        out.append((n - tile, n))
        return out

    return [(x0, y0, x1, y1)
            for (y0, y1) in spans(h) for (x0, x1) in spans(w)]


def _rect(cx, cy, w, h, rot_deg):
    return ((float(cx), float(cy)), (float(w), float(h)), float(rot_deg))


def rotated_iou(a, b):
    """IoU of two rotated boxes a/b = (cx, cy, w, h, rot_deg). cv2-based."""
    import cv2
    import numpy as np
    ra, rb = _rect(*a), _rect(*b)
    try:
        # Returns (retval, points) — order matters.
        _retval, inter = cv2.rotatedRectangleIntersection(ra, rb)
    except Exception:
        return 0.0
    if inter is None:
        return 0.0
    try:
        area_i = float(cv2.contourArea(np.asarray(inter, dtype=np.float32)))
    except Exception:
        return 0.0
    area_a = max(a[2], 0.0) * max(a[3], 0.0)
    area_b = max(b[2], 0.0) * max(b[3], 0.0)
    union = area_a + area_b - area_i
    if union <= 0:
        return 0.0
    return max(0.0, min(1.0, area_i / union))


def merge_detections(dets, iou_thresh=0.5):
    """Greedy class-wise rotated NMS. dets: [{cx,cy,w,h,rot,score,class}].
    Keeps highest-score box per overlapping group. Deterministic."""
    if not dets:
        return []
    if not (0 < iou_thresh <= 1.0):
        raise ValueError("iou_thresh must be in (0, 1]")
    out = []
    by_class = {}
    for d in dets:
        by_class.setdefault(d["class"], []).append(d)
    for cls in sorted(by_class):
        group = sorted(by_class[cls], key=lambda d: -d["score"])
        kept = []
        for d in group:
            a = (d["cx"], d["cy"], d["w"], d["h"], d["rot"])
            if all(rotated_iou(a, (k["cx"], k["cy"], k["w"], k["h"], k["rot"])) < iou_thresh
                   for k in kept):
                kept.append(d)
        out.extend(kept)
    out.sort(key=lambda d: (-d["score"], d["class"]))
    return out


def offset_to_global(dets, x0, y0):
    """Shift tile-local box centers into parent-image coords."""
    out = []
    for d in dets:
        d2 = dict(d)
        d2["cx"] = d["cx"] + x0
        d2["cy"] = d["cy"] + y0
        out.append(d2)
    return out


def obb_corners(cx, cy, w, h, rot_deg):
    """Four (x, y) corners of a rotated box (for evidence polygons)."""
    import cv2
    pts = cv2.boxPoints(_rect(cx, cy, w, h, rot_deg))
    return [[float(x), float(y)] for x, y in pts.tolist()]
