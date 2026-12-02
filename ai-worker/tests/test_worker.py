import os
import zipfile
import tempfile
import numpy as np
import rasterio
import pytest

from prithvi_adapter import PrithviEmbeddingAdapter
from worker import (extract_safe_time_series_zip, compute_spectral_indices,
                    compute_mean_signature, build_temporal_block, build_response_payload)

def create_synthetic_tiff(path, bands=13):
    bands_data = np.random.uniform(500, 3000, (bands, 64, 64)).astype(np.float32)
    with rasterio.open(path, 'w', driver='GTiff', height=64, width=64, count=bands, dtype=np.float32) as dst:
        dst.write(bands_data)

def test_spectral_indices_calculation():
    with tempfile.NamedTemporaryFile(suffix=".tif", delete=False) as tmp:
        tmp_path = tmp.name
    try:
        create_synthetic_tiff(tmp_path, bands=13)
        ndvi, ndwi, brightness = compute_spectral_indices(tmp_path)
        assert -1.0 <= ndvi <= 1.0
        assert -1.0 <= ndwi <= 1.0
        assert brightness > 0

        means = compute_mean_signature(tmp_path)
        assert len(means) == 6
    finally:
        if os.path.exists(tmp_path):
            os.remove(tmp_path)

def test_extract_safe_time_series_zip_valid():
    with tempfile.TemporaryDirectory() as tmpdir:
        t1 = os.path.join(tmpdir, "frame_01.tif")
        t2 = os.path.join(tmpdir, "frame_02.tif")
        t3 = os.path.join(tmpdir, "frame_03.tif")
        create_synthetic_tiff(t1, bands=13)
        create_synthetic_tiff(t2, bands=13)
        create_synthetic_tiff(t3, bands=13)

        zip_path = os.path.join(tmpdir, "time_series.zip")
        with zipfile.ZipFile(zip_path, 'w') as zf:
            zf.write(t1, "frame_01.tif")
            zf.write(t2, "frame_02.tif")
            zf.write(t3, "frame_03.tif")

        extract_dir = os.path.join(tmpdir, "extracted")
        os.makedirs(extract_dir, exist_ok=True)
        tif_files = extract_safe_time_series_zip(zip_path, extract_dir)
        assert len(tif_files) == 3
        assert all(f.endswith(".tif") for f in tif_files)

def test_extract_zip_path_traversal_rejection():
    with tempfile.TemporaryDirectory() as tmpdir:
        zip_path = os.path.join(tmpdir, "unsafe.zip")
        with zipfile.ZipFile(zip_path, 'w') as zf:
            zf.writestr("../evil.tif", b"malicious content")

        extract_dir = os.path.join(tmpdir, "extracted")
        os.makedirs(extract_dir, exist_ok=True)
        with pytest.raises(ValueError) as exc_info:
            extract_safe_time_series_zip(zip_path, extract_dir)
        assert "Unsafe path" in str(exc_info.value)

def test_extract_zip_empty_rejection():
    with tempfile.TemporaryDirectory() as tmpdir:
        zip_path = os.path.join(tmpdir, "empty.zip")
        with zipfile.ZipFile(zip_path, 'w') as zf:
            zf.writestr("readme.txt", "No tiffs here")

        extract_dir = os.path.join(tmpdir, "extracted")
        os.makedirs(extract_dir, exist_ok=True)
        with pytest.raises(ValueError) as exc_info:
            extract_safe_time_series_zip(zip_path, extract_dir)
        assert "contains no valid" in str(exc_info.value)


def _random_adapter():
    return PrithviEmbeddingAdapter(allow_random_weights=True)


def _dated_tiffs(tmpdir, names):
    paths = []
    for n in names:
        p = os.path.join(tmpdir, n)
        create_synthetic_tiff(p, bands=13)
        paths.append(p)
    return sorted(paths)


def test_temporal_block_three_dates():
    # Needs ALLOW_RANDOM arch (no weights): build_temporal_block is
    # model-agnostic plumbing — dates/frames/stack travel together.
    adapter = _random_adapter()
    with tempfile.TemporaryDirectory() as tmpdir:
        paths = _dated_tiffs(tmpdir, ["20240601_a.tif", "20240605_b.tif", "20240609_c.tif"])
        block = build_temporal_block(adapter, paths)
    assert block["mode"] == "mean-of-frames-legacy"
    assert block["numFrames"] == 3
    assert block["dates"] == ["2024-06-01", "2024-06-05", "2024-06-09"]
    assert len(block["frameVectors"]) == 3
    assert all(len(v) == 768 for v in block["frameVectors"])
    assert block["stackVector"] is not None and len(block["stackVector"]) == 768
    assert block["stackPadded"] is False
    # Frames are distinct inputs → distinct per-frame vectors (A≠B≠C downstream).
    assert block["frameVectors"][0] != block["frameVectors"][2]


def test_temporal_block_two_frames_padded_and_flagged():
    adapter = _random_adapter()
    with tempfile.TemporaryDirectory() as tmpdir:
        paths = _dated_tiffs(tmpdir, ["frame_a.tif", "frame_b.tif"])
        block = build_temporal_block(adapter, paths)
    assert block["numFrames"] == 2
    assert block["dates"] == [None, None]  # undated: unknown, never guessed
    assert block["stackVector"] is not None
    assert block["stackPadded"] is True


def test_payload_temporal_optional():
    adapter = _random_adapter()
    vec = [0.0] * 768
    vec[0] = 1.0
    sig = [100.0] * 6
    p1 = build_response_payload("t1", vec, 0.5, 0.1, 1000.0, sig, adapter)
    assert "temporal" not in p1
    p2 = build_response_payload("t2", vec, 0.5, 0.1, 1000.0, sig, adapter,
                                temporal={"mode": "single-frame", "numFrames": 1})
    assert p2["temporal"]["mode"] == "single-frame"


def test_zip_callback_no_double_inference_and_canonical_bands(tmp_path, monkeypatch):
    import json
    import worker

    t1 = tmp_path / "20240601_a.tif"
    t2 = tmp_path / "20240605_b.tif"
    create_synthetic_tiff(str(t1), bands=13)
    create_synthetic_tiff(str(t2), bands=13)

    zip_path = tmp_path / "series.zip"
    with zipfile.ZipFile(zip_path, "w") as zf:
        zf.write(t1, "20240601_a.tif")
        zf.write(t2, "20240605_b.tif")

    adapter = _random_adapter()
    extract_calls = []
    orig_extract = adapter.extract_features

    def spy_extract_features(tensor):
        extract_calls.append(tensor.shape)
        return orig_extract(tensor)

    monkeypatch.setattr(adapter, "extract_features", spy_extract_features)
    monkeypatch.setattr(worker, "UPLOAD_DIR", str(tmp_path))
    monkeypatch.setattr(worker, "get_adapter", lambda: adapter)

    published = []
    acked = []

    class FakeChannel:
        def basic_publish(self, exchange, routing_key, body, properties=None):
            published.append((routing_key, json.loads(body)))

        def basic_ack(self, delivery_tag):
            acked.append(delivery_tag)

        def basic_reject(self, delivery_tag, requeue=False):
            raise AssertionError("unexpected basic_reject")

    class FakeMethod:
        delivery_tag = 42

    ch = FakeChannel()
    worker.callback(
        ch,
        FakeMethod(),
        None,
        json.dumps({"taskId": "zip-dedup-1", "filePath": str(zip_path)}),
    )

    assert acked == [42]
    # Must extract features once per frame (2), NOT twice per frame (4)
    assert len(extract_calls) == 2

    status_msgs = [payload for rk, payload in published if rk == "ai.status"]
    ingest_statuses = [m for m in status_msgs if m["status"] == "OPTICAL_INGESTION"]
    assert len(ingest_statuses) == 1
    assert "B02-B07" not in ingest_statuses[0]["desc"]
    assert "B8A, B11, B12" in ingest_statuses[0]["desc"]

    resp_msgs = [payload for rk, payload in published if rk == "ai.response"]
    assert len(resp_msgs) == 1
    resp = resp_msgs[0]
    assert len(resp["vector"]) == 768
    assert resp["temporal"]["numFrames"] == 2
    assert len(resp["temporal"]["frameVectors"]) == 2
    assert len(resp["temporal"]["stackVector"]) == 768
    assert resp["temporal"]["stackPadded"] is True


def test_response_preserves_dispatch_time():
    from types import SimpleNamespace
    from worker import build_response_payload
    adapter = SimpleNamespace(model_id="model", model_version="version", model_revision="revision", band_configuration="bands", embedding_dim=768, is_pretrained=True)
    payload = build_response_payload("task", [0.1] * 768, 0, 0, 0, [0] * 6, adapter, dispatched_at=1000, completed_at=2600)
    assert payload["dispatchedAt"] == 1000
    assert payload["embeddingCompletedAt"] - payload["dispatchedAt"] == 1600


def test_zip_sorts_frame_dates_across_directories(tmp_path):
    import zipfile
    from worker import extract_safe_time_series_zip
    archive = tmp_path / "series.zip"
    with zipfile.ZipFile(archive, "w") as z:
        z.writestr("a/20230102.tif", b"tiff")
        z.writestr("z/20210101.tif", b"tiff")
    result = extract_safe_time_series_zip(archive, tmp_path / "extracted")
    assert [__import__("os").path.basename(p) for p in result] == ["20210101.tif", "20230102.tif"]
