import os
import tempfile
import json
import pytest
import torch
import numpy as np

from prithvi_adapter import PrithviEmbeddingAdapter
from ingest_eurosat import (
    process_batch,
    deterministic_coordinates,
    write_checkpoint,
    checkpoint_metadata,
    collate_valid_samples
)

def test_deterministic_uuid_and_coordinates():
    import uuid
    cat = "Forest"
    fn = "Forest_10.tif"

    id1 = str(uuid.uuid5(uuid.NAMESPACE_URL, f"eurosat://{cat}/{fn}"))
    id2 = str(uuid.uuid5(uuid.NAMESPACE_URL, f"eurosat://{cat}/{fn}"))
    assert id1 == id2

    lat1, lon1 = deterministic_coordinates(cat, fn)
    lat2, lon2 = deterministic_coordinates(cat, fn)
    assert lat1 == lat2
    assert lon1 == lon2

def test_ingest_process_batch():
    adapter = PrithviEmbeddingAdapter(device="cpu", allow_random_weights=True)
    batch_size = 3
    tensors = torch.randn(batch_size, 6, 3, 224, 224)
    file_paths = [f"/tmp/{c}_{i}.tif" for i, c in enumerate(["Forest", "Highway", "River"])]
    categories = ["Forest", "Highway", "River"]
    norm_arrays = [torch.zeros(3, 64, 64) for _ in range(batch_size)]
    ndvis = torch.tensor([0.6, 0.1, -0.4])
    ndwis = torch.tensor([-0.3, -0.2, 0.7])
    brightnesses = torch.tensor([500.0, 1200.0, 300.0])

    data_rows = []
    process_batch(
        adapter, tensors, file_paths, categories, norm_arrays, ndvis, ndwis, brightnesses, data_rows, write_thumbnails=False
    )

    assert len(data_rows) == batch_size
    for row in data_rows:
        assert len(row) == 14
        rec_id, rel_path, lat, lon, cat, ndvi, ndwi, bright, vec_str, m_id, m_ver, emb_dim, rev, bands = row
        assert cat in categories
        assert m_id == adapter.model_id
        assert emb_dim == 768
        assert vec_str.startswith("[") and vec_str.endswith("]")

def test_checkpoint_atomicity():
    adapter = PrithviEmbeddingAdapter(device="cpu", allow_random_weights=True)
    with tempfile.NamedTemporaryFile(suffix=".json", delete=False) as tmp:
        cp_path = tmp.name

    try:
        files = ["Forest/Forest_1.tif", "Highway/Highway_2.tif"]
        write_checkpoint(cp_path, adapter, files)

        with open(cp_path, "r", encoding="utf-8") as f:
            data = json.load(f)

        assert data["metadata"] == checkpoint_metadata(adapter)
        assert data["ingested_files"] == sorted(files)
    finally:
        if os.path.exists(cp_path):
            os.remove(cp_path)

def test_collate_corrupted_samples():
    valid = (torch.zeros(6, 3, 224, 224), "/path/1.tif", "Forest", torch.zeros(3, 64, 64), 0.5, 0.2, 500.0)
    batch = [valid, None, valid]

    collated = collate_valid_samples(batch)
    assert collated is not None
    tensors, file_paths, categories, norm_arrays, ndvis, ndwis, brightnesses = collated
    assert len(file_paths) == 2 # Dropped 1 corrupted/None sample
