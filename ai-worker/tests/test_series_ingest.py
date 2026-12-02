"""F1: drift math + filename contract (no model weights needed)."""
import datetime as dt

import numpy as np
import pytest

from series_ingest import parse_series_date, pick_window, cosine_drift


def test_date_prefix_valid():
    assert parse_series_date("20240615_tile.tif") == dt.date(2024, 6, 15)


def test_date_prefix_missing_or_impossible():
    with pytest.raises(ValueError):
        parse_series_date("tile.tif")
    with pytest.raises(ValueError):
        parse_series_date("20240230_x.tif")


def test_window_needs_two_dates():
    with pytest.raises(ValueError):
        pick_window([(dt.date(2024, 1, 1), "a")])


def test_window_picks_ends_and_middle():
    dated = [(dt.date(2024, m, 1), f"f{m}") for m in (1, 2, 3, 4, 5)]
    w = pick_window(dated)
    assert [d for d, _ in w] == [dt.date(2024, 1, 1), dt.date(2024, 3, 1), dt.date(2024, 5, 1)]


def test_drift_identical_is_zero():
    v = np.random.default_rng(0).normal(size=768)
    v /= np.linalg.norm(v)
    assert cosine_drift(v, v) == pytest.approx(0.0, abs=1e-9)


def test_drift_orthogonal_is_one():
    a = np.zeros(768)
    b = np.zeros(768)
    a[0] = 1.0
    b[1] = 1.0
    assert cosine_drift(a, b) == pytest.approx(1.0, abs=1e-9)


def test_drift_bounded():
    rng = np.random.default_rng(1)
    for _ in range(20):
        a = rng.normal(size=32)
        b = rng.normal(size=32)
        assert 0.0 <= cosine_drift(a, b) <= 2.0


def test_drift_rejects_zero_vector():
    with pytest.raises(ValueError):
        cosine_drift(np.zeros(8), np.ones(8))
