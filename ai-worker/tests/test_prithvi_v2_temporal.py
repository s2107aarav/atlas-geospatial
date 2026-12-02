"""Phase 3: weight-free temporal logic (no torch, no weights)."""
import datetime as dt
import numpy as np
import pytest

from prithvi_v2_temporal import (
    V2_BAND_NAMES, V2_CHANNEL_MEANS, V2_CHANNEL_STDS, V2_NUM_FRAMES,
    V2_100M_TL_MODEL_ID, V2_100M_TL_REVISION, V2_PREPROCESSING_VERSION,
    TemporalWindowError, parse_date, select_window,
    temporal_coords, location_coords,
)


def test_pinned_constants():
    assert V2_100M_TL_MODEL_ID == "ibm-nasa-geospatial/Prithvi-EO-2.0-100M-TL"
    assert V2_100M_TL_REVISION == "2c84e383194986040f883cc43d7869002c425e1b"
    assert V2_BAND_NAMES == ["B02", "B03", "B04", "B8A", "B11", "B12"]
    assert len(V2_CHANNEL_MEANS) == len(V2_CHANNEL_STDS) == 6
    assert V2_NUM_FRAMES == 3
    assert "hls" in V2_PREPROCESSING_VERSION


def test_select_window_orders_and_spaces():
    dated = [("2024-06-09", "c"), ("2024-06-01", "a"), ("2024-06-05", "b"),
             ("2024-06-03", "x"), ("2024-06-07", "y")]
    w = select_window(dated, 3)
    assert [d.isoformat() for d, _ in w] == ["2024-06-01", "2024-06-05", "2024-06-09"]
    assert [p for _, p in w] == ["a", "b", "c"]


def test_select_window_rejects():
    with pytest.raises(TemporalWindowError):
        select_window([], 3)
    with pytest.raises(TemporalWindowError):
        select_window([("2024-06-01", "a")], 3)  # one date never becomes a sequence
    with pytest.raises(TemporalWindowError):
        select_window([("2024-06-01", "a"), ("2024-06-01", "b")], 3)  # duplicates
    with pytest.raises(TemporalWindowError):
        select_window([(None, "a"), ("2024-06-02", "b")], 3)
    with pytest.raises(TemporalWindowError):
        select_window([("06/01/2024", "a"), ("2024-06-02", "b")], 3)


def test_temporal_coords_year_doy():
    tc = temporal_coords([dt.date(2024, 6, 1), dt.date(2024, 6, 9)])
    assert tc.shape == (2, 2)
    assert tc[0, 0] == 2024.0 and tc[0, 1] == 153.0 and tc[1, 1] == 161.0
    assert temporal_coords([dt.date(2024, 6, 1), None]) is None


def test_location_coords_range():
    lc = location_coords(52.5, 13.4)
    assert lc.shape == (2,)
    assert location_coords(None, 13.4) is None
    with pytest.raises(TemporalWindowError):
        location_coords(95.0, 0.0)
