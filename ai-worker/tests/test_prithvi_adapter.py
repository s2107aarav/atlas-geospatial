import os
import tempfile
import pytest
import numpy as np
import torch
import rasterio

from prithvi_adapter import (
    PrithviEmbeddingAdapter,
    PrithviModelLoadError,
    PRITHVI_DEFAULT_MODEL_ID,
    PRITHVI_DEFAULT_REVISION,
    PRITHVI_PREPROCESSING_VERSION,
    PRITHVI_NUM_CHANNELS,
    PRITHVI_NUM_FRAMES,
    PRITHVI_IMG_SIZE,
    PRITHVI_BAND_NAMES,
    PRITHVI_CHANNEL_MEANS_DN,
    PRITHVI_CHANNEL_STDS_DN,
    PRITHVI_CHANNEL_MEANS_NORM,
    PRITHVI_CHANNEL_STDS_NORM,
    normalize_embedding_features,
)


def test_half_precision_features_are_normalized_in_float32():
    features = torch.randn(32, 768, dtype=torch.float16)

    normalized = normalize_embedding_features(features)

    assert normalized.dtype == torch.float32
    assert torch.allclose(
        torch.linalg.vector_norm(normalized, dim=-1),
        torch.ones(32),
        atol=1e-6,
    )

def test_six_band_mapping_and_order():
    adapter = PrithviEmbeddingAdapter(device="cpu", allow_random_weights=True)
    with tempfile.NamedTemporaryFile(suffix=".tif", delete=False) as tmp:
        tmp_path = tmp.name

    try:
        # Create a synthetic 13-band EuroSAT GeoTIFF where raster band i (1-indexed) has value i*100
        bands_data = np.zeros((13, 64, 64), dtype=np.float32)
        for i in range(13):
            bands_data[i, :, :] = (i + 1) * 100.0

        with rasterio.open(tmp_path, 'w', driver='GTiff', height=64, width=64, count=13, dtype=np.float32) as dst:
            dst.write(bands_data)

        with rasterio.open(tmp_path) as src:
            six_bands, rgb_vis, ndvi, ndwi, brightness = adapter.extract_six_bands(src)

        # Sentinel-2 physical mapping: B02, B03, B04, B8A, B11, B12.
        assert six_bands.shape == (6, 64, 64)
        assert np.allclose(six_bands[0], 200.0) # B02 -> band 2
        assert np.allclose(six_bands[1], 300.0) # B03 -> band 3
        assert np.allclose(six_bands[2], 400.0) # B04 -> band 4
        assert np.allclose(six_bands[3], 900.0)  # B8A -> band 9
        assert np.allclose(six_bands[4], 1200.0) # B11 -> band 12
        assert np.allclose(six_bands[5], 1300.0) # B12 -> band 13

        # RGB visualization (B04=Red, B03=Green, B02=Blue)
        assert np.allclose(rgb_vis[0], 400.0)
        assert np.allclose(rgb_vis[1], 300.0)
        assert np.allclose(rgb_vis[2], 200.0)
    finally:
        if os.path.exists(tmp_path):
            os.remove(tmp_path)

def test_reject_invalid_band_count():
    adapter = PrithviEmbeddingAdapter(device="cpu", allow_random_weights=True)
    with tempfile.NamedTemporaryFile(suffix=".tif", delete=False) as tmp:
        tmp_path = tmp.name

    try:
        # Create an RGB-only (3-band) GeoTIFF
        bands_data = np.zeros((3, 64, 64), dtype=np.float32)
        with rasterio.open(tmp_path, 'w', driver='GTiff', height=64, width=64, count=3, dtype=np.float32) as dst:
            dst.write(bands_data)

        with rasterio.open(tmp_path) as src:
            with pytest.raises(ValueError) as exc_info:
                adapter.extract_six_bands(src)
        assert "requires a 13-band Sentinel-2/EuroSAT GeoTIFF" in str(exc_info.value)
    finally:
        if os.path.exists(tmp_path):
            os.remove(tmp_path)

def test_scientific_normalization_mean_zero():
    adapter = PrithviEmbeddingAdapter(device="cpu", allow_random_weights=True)

    # Input matching channel means exactly must normalize to ~0.0
    dummy_dn = np.zeros((6, 64, 64), dtype=np.float32)
    for c in range(6):
        dummy_dn[c, :, :] = PRITHVI_CHANNEL_MEANS_DN[c]

    tensor = adapter.preprocess_image(dummy_dn)
    assert tensor.shape == (1, 6, 3, 224, 224)
    assert torch.allclose(tensor, torch.zeros_like(tensor), atol=1e-2)

def test_static_frame_repetition_shape():
    adapter = PrithviEmbeddingAdapter(device="cpu", allow_random_weights=True)
    dummy_dn = np.random.uniform(500, 3000, (6, 64, 64)).astype(np.float32)
    tensor = adapter.preprocess_image(dummy_dn)

    assert tensor.shape == (1, 6, 3, 224, 224)
    # Check that all 3 temporal frames are identical (static frame repeat)
    assert torch.allclose(tensor[:, :, 0, :, :], tensor[:, :, 1, :, :])
    assert torch.allclose(tensor[:, :, 1, :, :], tensor[:, :, 2, :, :])

def test_time_series_t3_handling():
    adapter = PrithviEmbeddingAdapter(device="cpu", allow_random_weights=True)
    f1 = np.ones((6, 64, 64), dtype=np.float32) * 1000
    f2 = np.ones((6, 64, 64), dtype=np.float32) * 2000

    # 2 frames provided -> should be padded to 3 using last frame (f2)
    stacked = adapter.preprocess_time_series([f1, f2])
    assert stacked.shape == (1, 6, 3, 224, 224)
    assert torch.allclose(stacked[:, :, 1, :, :], stacked[:, :, 2, :, :])

def test_cls_token_exclusion_and_l2_norm():
    adapter = PrithviEmbeddingAdapter(device="cpu", allow_random_weights=True)
    dummy_input = torch.randn(1, 6, 3, 224, 224)
    vector, _ = adapter.generate_embedding(dummy_input)

    assert len(vector) == 768
    norm = np.linalg.norm(np.array(vector))
    assert abs(norm - 1.0) < 1e-4, f"L2 norm is not unit: {norm}"
    assert not np.isnan(vector).any()
    assert not np.isinf(vector).any()

def test_model_provenance_metadata():
    adapter = PrithviEmbeddingAdapter(device="cpu", allow_random_weights=True)
    meta = adapter.get_metadata()
    assert meta["model_id"] == PRITHVI_DEFAULT_MODEL_ID
    assert meta["revision"] == PRITHVI_DEFAULT_REVISION
    assert meta["embedding_dimension"] == 768
    assert meta["input_bands"] == ["B02", "B03", "B04", "B8A", "B11", "B12"]
    assert meta["band_configuration"] == "B02,B03,B04,B8A,B11,B12"
    assert meta["physical_channels"] == ["BLUE", "GREEN", "RED", "NIR_NARROW", "SWIR1", "SWIR2"]
    assert meta["static_frame_repeat"] is True

def test_fail_loud_when_missing_weights():
    with pytest.raises(PrithviModelLoadError):
        PrithviEmbeddingAdapter(
            model_id="non-existent/fake-prithvi",
            checkpoint_path="/tmp/non_existent_weights.pt",
            allow_random_weights=False,
            offline_mode=True
        )
