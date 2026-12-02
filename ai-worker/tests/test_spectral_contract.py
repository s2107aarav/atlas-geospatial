"""Phase 2: adapter vs worker spectral contract must match (B08-based)."""
import os
import tempfile
import numpy as np
import rasterio
import pytest

from prithvi_adapter import PrithviEmbeddingAdapter
from worker import compute_spectral_indices


def _make_13band(path):
    rng = np.random.default_rng(7)
    data = (rng.uniform(400, 3500, (13, 64, 64))).astype(np.float32)
    with rasterio.open(path, 'w', driver='GTiff', height=64, width=64, count=13, dtype=np.float32) as dst:
        dst.write(data)


def test_adapter_worker_ndvi_agree():
    adapter = PrithviEmbeddingAdapter(device="cpu", allow_random_weights=True)
    with tempfile.NamedTemporaryFile(suffix=".tif", delete=False) as tmp:
        p = tmp.name
    try:
        _make_13band(p)
        with rasterio.open(p) as src:
            _, _, ndvi_a, ndwi_a, _ = adapter.extract_six_bands(src)
        ndvi_w, ndwi_w, _ = compute_spectral_indices(p)
        assert abs(ndvi_a - ndvi_w) < 1e-5, f"NDVI mismatch {ndvi_a} vs {ndvi_w}"
        assert abs(ndwi_a - ndwi_w) < 1e-5, f"NDWI mismatch {ndwi_a} vs {ndwi_w}"
        assert -1.0 <= ndvi_a <= 1.0
        assert -1.0 <= ndwi_a <= 1.0
    finally:
        if os.path.exists(p):
            os.remove(p)


def test_known_ndvi_ndwi_and_canonical_nir_mapping():
    data = np.ones((13, 8, 8), dtype=np.float32)
    data[1] = 1.0   # B02 blue
    data[2] = 2.0   # B03 green
    data[3] = 2.0   # B04 red
    data[4] = 99.0  # B05 red edge: must not be used as NIR
    data[8] = 6.0   # B8A narrow NIR
    data[11] = 7.0  # B11 SWIR1
    data[12] = 8.0  # B12 SWIR2
    with tempfile.NamedTemporaryFile(suffix=".tif", delete=False) as tmp:
        p = tmp.name
    try:
        with rasterio.open(p, 'w', driver='GTiff', height=8, width=8, count=13,
                           dtype=np.float32, nodata=-9999.0) as dst:
            dst.write(data)
        adapter = PrithviEmbeddingAdapter(device="cpu", allow_random_weights=True)
        with rasterio.open(p) as src:
            six, _, ndvi_a, ndwi_a, _ = adapter.extract_six_bands(src)
        ndvi_w, ndwi_w, _ = compute_spectral_indices(p)
        assert np.allclose(six[:, 0, 0], [1, 2, 2, 6, 7, 8])
        assert ndvi_a == pytest.approx(0.5)
        assert ndwi_a == pytest.approx(-0.5)
        assert ndvi_w == pytest.approx(ndvi_a)
        assert ndwi_w == pytest.approx(ndwi_a)
    finally:
        if os.path.exists(p):
            os.remove(p)


def test_zero_denominator_and_nodata_are_finite():
    data = np.zeros((13, 8, 8), dtype=np.float32)
    data[:, 0, 0] = -9999.0
    with tempfile.NamedTemporaryFile(suffix=".tif", delete=False) as tmp:
        p = tmp.name
    try:
        with rasterio.open(p, 'w', driver='GTiff', height=8, width=8, count=13,
                           dtype=np.float32, nodata=-9999.0) as dst:
            dst.write(data)
        ndvi, ndwi, brightness = compute_spectral_indices(p)
        assert (ndvi, ndwi, brightness) == (0.0, 0.0, 0.0)
    finally:
        if os.path.exists(p):
            os.remove(p)
