"""extract_polygon traversal guard: malicious category/filename never escapes DATA_DIR."""
import io
import json
import math
import os
import sys

import numpy as np
import pytest

cv2 = pytest.importorskip("cv2")
import extract_polygon as ep


def _run(payload, tmp_path, monkeypatch, capsys):
    monkeypatch.setenv("DATA_DIR", str(tmp_path))
    web = tmp_path / "eurosat" / "web"
    web.mkdir(parents=True, exist_ok=True)
    monkeypatch.setattr(sys, "stdin", io.StringIO(json.dumps(payload)))
    ep.extract_polygon()
    return json.loads(capsys.readouterr().out)


def test_traversal_blocked(tmp_path, monkeypatch, capsys):
    out = _run([{"category": "../../..", "filename": "x.png", "lat": 0.0, "lon": 0.0}],
               tmp_path, monkeypatch, capsys)
    assert out[0]["targetPolygon"] == []
    assert "error" in out[0].get("polygonError", "").lower() or "invalid" in out[0].get("polygonError", "").lower()


def test_absolute_filename_blocked(tmp_path, monkeypatch, capsys):
    out = _run([{"category": "Forest", "filename": "/etc/passwd", "lat": 0.0, "lon": 0.0}],
               tmp_path, monkeypatch, capsys)
    assert out[0]["targetPolygon"] == []


def test_bad_lat_rejected(tmp_path, monkeypatch, capsys):
    out = _run([{"category": "Forest", "filename": "a.png", "lat": 999.0, "lon": 0.0}],
               tmp_path, monkeypatch, capsys)
    assert out[0]["targetPolygon"] == []


def test_invalid_json_reports_error(monkeypatch, capsys):
    monkeypatch.setattr(sys, "stdin", io.StringIO("{not json"))
    ep.extract_polygon()
    assert "error" in capsys.readouterr().out


def test_fallback_box_equator_vs_60n(tmp_path, monkeypatch, capsys):
    out = _run(
        [
            {"category": "Forest", "filename": "missing_eq.png", "lat": 0.0, "lon": 10.0},
            {"category": "Forest", "filename": "missing_60n.png", "lat": 60.0, "lon": 10.0},
        ],
        tmp_path,
        monkeypatch,
        capsys,
    )
    eq_poly = out[0]["targetPolygon"]
    n60_poly = out[1]["targetPolygon"]
    assert len(eq_poly) == 4 and len(n60_poly) == 4

    eq_lat_span = max(p[0] for p in eq_poly) - min(p[0] for p in eq_poly)
    eq_lon_span = max(p[1] for p in eq_poly) - min(p[1] for p in eq_poly)
    n60_lat_span = max(p[0] for p in n60_poly) - min(p[0] for p in n60_poly)
    n60_lon_span = max(p[1] for p in n60_poly) - min(p[1] for p in n60_poly)

    assert eq_lat_span == pytest.approx(0.004)
    assert eq_lon_span == pytest.approx(0.004)
    assert n60_lat_span == pytest.approx(0.004)
    assert n60_lon_span == pytest.approx(0.008, rel=1e-4)


def test_pole_clamping_finite(tmp_path, monkeypatch, capsys):
    out = _run(
        [
            {"category": "SeaLake", "filename": "missing_north.png", "lat": 90.0, "lon": 0.0},
            {"category": "SeaLake", "filename": "missing_south.png", "lat": -90.0, "lon": 0.0},
        ],
        tmp_path,
        monkeypatch,
        capsys,
    )
    for item in out:
        poly = item["targetPolygon"]
        assert len(poly) == 4
        for pt_lat, pt_lon in poly:
            assert math.isfinite(pt_lat) and math.isfinite(pt_lon)
            assert -90.0 <= pt_lat <= 90.0
        lon_span = max(p[1] for p in poly) - min(p[1] for p in poly)
        assert lon_span == pytest.approx(2.0 * (0.002 / 1e-4), rel=1e-4)


def test_contour_extraction_cosine_scaling(tmp_path, monkeypatch, capsys):
    web_dir = tmp_path / "eurosat" / "web" / "Forest"
    web_dir.mkdir(parents=True, exist_ok=True)
    img = np.zeros((64, 64), dtype=np.uint8)
    img[16:48, 16:48] = 255
    cv2.imwrite(str(web_dir / "sq.png"), img)

    out = _run(
        [
            {"category": "Forest", "filename": "sq.png", "lat": 0.0, "lon": 10.0},
            {"category": "Forest", "filename": "sq.png", "lat": 60.0, "lon": 10.0},
        ],
        tmp_path,
        monkeypatch,
        capsys,
    )
    eq_poly = out[0]["targetPolygon"]
    n60_poly = out[1]["targetPolygon"]
    assert len(eq_poly) >= 4 and len(n60_poly) >= 4

    eq_lat_span = max(p[0] for p in eq_poly) - min(p[0] for p in eq_poly)
    eq_lon_span = max(p[1] for p in eq_poly) - min(p[1] for p in eq_poly)
    n60_lat_span = max(p[0] for p in n60_poly) - min(p[0] for p in n60_poly)
    n60_lon_span = max(p[1] for p in n60_poly) - min(p[1] for p in n60_poly)

    assert eq_lat_span > 0 and eq_lon_span > 0
    assert n60_lat_span == pytest.approx(eq_lat_span, rel=1e-6)
    assert n60_lon_span == pytest.approx(2.0 * eq_lon_span, rel=1e-4)
