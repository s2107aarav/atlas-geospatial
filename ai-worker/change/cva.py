"""Classical CVA change detection: measured, deterministic, weight-free.

INPUT: before/after arrays (H,W,C) float, same shape, coregistered.
OUTPUT: binary mask, polygons (pixel coords), changed fraction, magnitude
stats, threshold + method provenance. Deterministic given inputs.
"""
import numpy as np

METHOD = "cva-otsu"
METHOD_VERSION = "cva-otsu/1"


def change_magnitude(before, after):
    """Euclidean change-vector magnitude per pixel over shared channels."""
    before = np.asarray(before, dtype=np.float64)
    after = np.asarray(after, dtype=np.float64)
    if before.shape != after.shape:
        raise ValueError("before %s vs after %s: coregistered pair required"
                         % (before.shape, after.shape))
    if before.ndim != 3 or before.shape[2] < 1:
        raise ValueError("expected (H,W,C), got %s" % (before.shape,))
    if not (np.all(np.isfinite(before)) and np.all(np.isfinite(after))):
        raise ValueError("non-finite pixels refused (normalize first)")
    return np.sqrt(np.sum((after - before) ** 2, axis=-1))


def otsu_threshold(mag, bins=256):
    """Otsu threshold on magnitude histogram. Pure numpy (no sklearn)."""
    mag = np.asarray(mag, dtype=np.float64).ravel()
    lo, hi = float(mag.min()), float(mag.max())
    if not np.isfinite(lo) or not np.isfinite(hi) or hi <= lo:
        raise ValueError("degenerate magnitude range")
    hist, edges = np.histogram(mag, bins=bins, range=(lo, hi))
    total = hist.sum()
    if total == 0:
        raise ValueError("empty magnitude")
    centers = (edges[:-1] + edges[1:]) / 2.0
    w1 = np.cumsum(hist) / total
    w2 = 1.0 - w1
    mu1 = np.cumsum(hist * centers) / np.maximum(np.cumsum(hist), 1)
    mu_total = (hist * centers).sum() / total
    mu2 = (mu_total - w1 * mu1) / np.maximum(w2, 1e-12)
    between = w1 * w2 * (mu1 - mu2) ** 2
    between[w2 <= 0] = -1.0
    return float(centers[int(np.argmax(between))])


def clean_mask(mask, min_area=16, open_ksize=3):
    """Morphological open + small-object removal. Returns cleaned bool mask."""
    import cv2
    m = (np.asarray(mask) > 0).astype(np.uint8)
    if open_ksize and open_ksize >= 3:
        k = cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (open_ksize, open_ksize))
        m = cv2.morphologyEx(m, cv2.MORPH_OPEN, k)
    n, lab, stats, _ = cv2.connectedComponentsWithStats(m, connectivity=8)
    out = np.zeros_like(m)
    for i in range(1, n):
        if stats[i, cv2.CC_STAT_AREA] >= min_area:
            out[lab == i] = 1
    return out.astype(bool)


def polygonize(mask, min_area=16):
    """External contours → polygons in (x, y) pixel coords + pixel areas."""
    import cv2
    m = (np.asarray(mask) > 0).astype(np.uint8)
    contours, _ = cv2.findContours(m, cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_SIMPLE)
    polys = []
    for c in contours:
        area = float(cv2.contourArea(c))
        if area < min_area:
            continue
        pts = c.reshape(-1, 2)
        polys.append({"pixels": [[int(x), int(y)] for x, y in pts.tolist()],
                      "area_px": area})
    polys.sort(key=lambda p: -p["area_px"])
    return polys


def detect(before, after, min_area=16, open_ksize=3, threshold=None):
    """Full pipeline. Returns dict with mask, polygons, metrics, provenance."""
    mag = change_magnitude(before, after)
    thr = float(threshold) if threshold is not None else otsu_threshold(mag)
    raw = mag >= thr
    mask = clean_mask(raw, min_area=min_area, open_ksize=open_ksize)
    polys = polygonize(mask, min_area=min_area)
    n = mask.size
    changed = int(mask.sum())
    return {
        "mask": mask,
        "polygons": polys,
        "changed_px": changed,
        "changed_fraction": changed / n,
        "threshold": thr,
        "threshold_source": "fixed" if threshold is not None else "otsu",
        "magnitude_mean": float(mag.mean()),
        "magnitude_p99": float(np.percentile(mag, 99)),
        "method": METHOD,
        "method_version": METHOD_VERSION,
        "shape": list(mask.shape),
    }
