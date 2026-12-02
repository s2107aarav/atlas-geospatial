"""Phase 4: real change detection — measured behavior, no weights needed."""
import numpy as np
import pytest

from change.cva import change_magnitude, otsu_threshold, clean_mask, polygonize, detect
from change.metrics import scores, accumulate
from change.heads import get_head, registered_heads, head_status, HeadUnavailable
from change.evidence import change_evidence


def _pair(shift=(20, 15), size=20, img=128):
    rng = np.random.default_rng(11)
    base = rng.uniform(80, 160, size=(img, img, 3))
    before = base.copy()
    after = base.copy()
    # changed square appears in `after` only
    after[shift[1]:shift[1] + size, shift[0]:shift[0] + size, :] += 120.0
    truth = np.zeros((img, img), dtype=bool)
    truth[shift[1]:shift[1] + size, shift[0]:shift[0] + size] = True
    return before, after, truth


def test_otsu_splits_bimodal():
    mag = np.concatenate([np.full(5000, 2.0), np.full(500, 40.0)])
    thr = otsu_threshold(mag)
    assert 2.0 < thr < 40.0


def test_cva_known_change_iou():
    before, after, truth = _pair()
    r = detect(before, after, min_area=64, open_ksize=0)
    s = scores(r["mask"], truth)
    assert s["iou"] > 0.90, s
    assert r["changed_fraction"] > 0
    assert r["threshold_source"] == "otsu"
    assert r["method_version"] == "cva-otsu/1"
    assert len(r["polygons"]) >= 1
    assert r["polygons"][0]["area_px"] > 0


def test_cva_rejects():
    b = np.zeros((32, 32, 3))
    with pytest.raises(ValueError):
        change_magnitude(b, np.zeros((16, 16, 3)))
    bad = b.copy()
    bad[0, 0, 0] = np.inf
    with pytest.raises(ValueError):
        change_magnitude(bad, b)
    with pytest.raises(ValueError):
        otsu_threshold(np.full((8, 8), 3.0))


def test_clean_and_polygonize():
    m = np.zeros((64, 64), dtype=bool)
    m[10:30, 10:30] = True
    m[60, 60] = True  # speckle
    cleaned = clean_mask(m, min_area=16, open_ksize=0)
    assert cleaned.sum() == 400
    polys = polygonize(cleaned)
    assert len(polys) == 1 and polys[0]["area_px"] == pytest.approx(361.0, abs=40.0)


def test_metrics_math():
    pred = np.array([[True, False], [False, False]])
    truth = np.array([[True, True], [False, False]])
    s = scores(pred, truth)
    assert s["precision"] == 1.0 and s["recall"] == 0.5
    assert s["f1"] == pytest.approx(2 / 3) and s["iou"] == 0.5
    agg = accumulate([s, s])
    assert agg["n_images"] == 2 and agg["f1"] == pytest.approx(2 / 3)


def test_heads_unavailable_by_default():
    assert "sam2-cd" in registered_heads() and "sa-cdnet" in registered_heads()
    with pytest.raises(HeadUnavailable):
        get_head("sam2-cd")
    with pytest.raises(HeadUnavailable):
        get_head("nope")
    assert head_status()["cva-otsu"]["status"].startswith("available")


def test_evidence_linkage():
    before, after, truth = _pair()
    r = detect(before, after, min_area=64, open_ksize=0)
    e1 = change_evidence("aaaaaaaa-0000-4000-8000-000000000001",
                         "bbbbbbbb-0000-4000-8000-000000000002", r,
                         before_time="2024-06-01", after_time="2024-06-09")
    assert e1["source_type"] == "CHANGE_MAP"
    assert e1["strength"] == "DERIVED_MODEL_OUTPUT"
    assert e1["parent_evidence_ids"] == ["aaaaaaaa-0000-4000-8000-000000000001",
                                        "bbbbbbbb-0000-4000-8000-000000000002"]
    assert e1["footprint"]["xmin"] == 20 and e1["footprint"]["ymin"] == 15
    e2 = change_evidence("aaaaaaaa-0000-4000-8000-000000000001",
                         "bbbbbbbb-0000-4000-8000-000000000002", r)
    assert e1["sha256"] == e2["sha256"]  # deterministic canonical hash
    with pytest.raises(ValueError):
        change_evidence(None, "x", r)
