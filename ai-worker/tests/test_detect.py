"""Phase 5: tiling/NMS/evidence/query logic (no weights)."""
import pytest

from detect.tiles import tile_windows, merge_detections, rotated_iou, offset_to_global, obb_corners
from detect.evidence import detection_evidence
from detect.query import count_by_class, delta_counts, match_new
import detect.obb as obb


def test_tiles_cover_without_gaps():
    wins = tile_windows(2000, 3000, tile=1024, overlap=0.15)
    assert wins[0] == (0, 0, 1024, 1024)
    assert wins[-1][2] == 3000 and wins[-1][3] == 2000
    # every pixel covered: check a grid of sample points
    for y in (0, 500, 1023, 1024, 1500, 1999):
        for x in (0, 1023, 1024, 2000, 2999):
            assert any(x0 <= x < x1 and y0 <= y < y1 for x0, y0, x1, y1 in wins)
    assert tile_windows(64, 64) == [(0, 0, 64, 64)]
    with pytest.raises(ValueError):
        tile_windows(100, 100, overlap=0.6)


def test_rotated_nms():
    a = {"cx": 50.0, "cy": 50.0, "w": 40.0, "h": 20.0, "rot": 0.0, "score": 0.9, "class": "ship"}
    dup = {"cx": 52.0, "cy": 51.0, "w": 40.0, "h": 20.0, "rot": 0.0, "score": 0.6, "class": "ship"}
    far = {"cx": 500.0, "cy": 500.0, "w": 40.0, "h": 20.0, "rot": 0.0, "score": 0.5, "class": "ship"}
    other = {"cx": 52.0, "cy": 51.0, "w": 40.0, "h": 20.0, "rot": 0.0, "score": 0.95, "class": "plane"}
    merged = merge_detections([dup, a, far, other])
    kept_ship = [d for d in merged if d["class"] == "ship"]
    assert len(kept_ship) == 2 and kept_ship[0]["score"] == 0.9  # dup suppressed
    assert any(d["class"] == "plane" for d in merged)  # per-class: plane kept
    assert rotated_iou(
        (50.0, 50.0, 40.0, 20.0, 0.0), (500.0, 500.0, 40.0, 20.0, 0.0)) == 0.0
    assert merge_detections([]) == []


def test_offset_and_corners():
    d = [{"cx": 10.0, "cy": 20.0, "w": 40.0, "h": 20.0, "rot": 0.0, "score": 0.9, "class": "ship"}]
    g = offset_to_global(d, 100, 200)
    assert (g[0]["cx"], g[0]["cy"]) == (110.0, 220.0)
    corners = obb_corners(50.0, 50.0, 40.0, 20.0, 0.0)
    assert len(corners) == 4
    xs = sorted(p[0] for p in corners)
    assert xs[0] == pytest.approx(30.0) and xs[-1] == pytest.approx(70.0)


def test_evidence_linkage_and_honesty():
    objs = [{"cx": 10.0, "cy": 20.0, "w": 40.0, "h": 20.0, "rot": 5.0,
             "score": 0.83, "class": "ship"}]
    prov = {"model": "ultralytics/yolo11n-obb", "revision": "v8.3.0-assets"}
    e = detection_evidence(objs, "11111111-0000-4000-8000-000000000001", prov,
                           image_time="2024-06-09", image_name="tile.png")
    assert e["source_type"] == "DETECTION_SET"
    assert e["strength"] == "DERIVED_MODEL_OUTPUT"
    assert e["parent_evidence_ids"] == ["11111111-0000-4000-8000-000000000001"]
    assert e["metrics"]["counts"] == {"ship": 1}
    assert "NOT truth probabilities" in e["metrics"]["score_note"]
    assert len(e["objects"][0]["polygon"]) == 4
    with pytest.raises(ValueError):
        detection_evidence(objs, None, prov)


def test_queries():
    b = [{"cx": 0.0, "cy": 0.0, "score": 0.9, "class": "ship"},
         {"cx": 5.0, "cy": 5.0, "score": 0.2, "class": "ship"}]
    a = b + [{"cx": 100.0, "cy": 100.0, "score": 0.8, "class": "ship"},
             {"cx": 0.0, "cy": 0.0, "score": 0.7, "class": "plane"}]
    assert count_by_class(a) == {"ship": 3, "plane": 1}
    assert count_by_class(a, min_score=0.5) == {"ship": 2, "plane": 1}
    d = delta_counts(b, a, min_score=0.5)
    assert d["ship"] == {"before": 1, "after": 2, "delta": 1}
    assert d["plane"]["delta"] == 1
    new = match_new(b, a, radius_px=25.0, min_score=0.5)
    assert len(new) == 2  # far ship + plane (near ship matches, low-score excluded)
    with pytest.raises(ValueError):
        match_new(b, a, radius_px=0)


def test_loader_unavailable_without_weights(monkeypatch):
    monkeypatch.setenv("OBB_CHECKPOINT_PATH", "/nonexistent/yolo11n-obb.pt")
    monkeypatch.setattr(obb, "_model", None)
    assert obb.is_available() is False
    with pytest.raises(obb.DetectorUnavailable):
        obb.get_model()


def test_spatial_queries_accept_detection_evidence_output():
    obj = {"cx": 10.0, "cy": 20.0, "w": 40.0, "h": 20.0, "rot": 0.0, "score": 0.9, "class": "ship"}
    before = detection_evidence([obj], "parent", {})["objects"]
    after = detection_evidence([obj, {**obj, "cx": 500.0}], "parent", {})["objects"]
    assert len(match_new(before, after)) == 1
    assert match_new(before, after)[0]["box"]["cx"] == 500.0
