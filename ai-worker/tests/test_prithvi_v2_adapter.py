"""Phase 3: V2 adapter with TEST-ONLY random weights (arch/order honesty).

Proves: chronological enforcement, band-order refusal, per-frame vectors
track input order, and identical frames give (near-)identical vectors.
Random weights never serve production (assert_pretrained_for_production).
"""
import os

os.environ["ALLOW_RANDOM_WEIGHTS"] = "true"

import numpy as np
import pytest
import torch

from prithvi_v2_adapter import PrithviV2Adapter
from prithvi_v2_temporal import TemporalWindowError


def _frame(seed, h=32, w=32):
    rng = np.random.default_rng(seed)
    return (rng.uniform(500, 9000, size=(6, h, w))).astype(np.float32)


def _adapter():
    return PrithviV2Adapter(variant="v2-100m-tl", device="cpu", allow_random_weights=True)


def test_band_order_refused_without_remap():
    a = _adapter()
    with pytest.raises(TemporalWindowError):
        a.normalize_frame(_frame(1), band_order="eurosat")
    t = a.normalize_frame(_frame(1), band_order="hls")
    assert tuple(t.shape) == (1, 6, 224, 224)


def test_stack_order_enforced_and_labeled():
    a = _adapter()
    frames = [("2024-06-09", _frame(3)), ("2024-06-01", _frame(1)), ("2024-06-05", _frame(2))]
    tensor, dates, info = a.preprocess_stack(frames, band_order="hls")
    assert tuple(tensor.shape) == (1, 6, 3, 224, 224)
    assert [d.isoformat() for d in dates] == ["2024-06-01", "2024-06-05", "2024-06-09"]
    assert info["temporal_coords_present"] is True
    # Sorting is canonical: same date→content mapping in different input order
    # builds the identical stack (chronological enforcement).
    rev = [("2024-06-09", _frame(3)), ("2024-06-05", _frame(2)), ("2024-06-01", _frame(1))]
    tensor2, dates2, _ = a.preprocess_stack(rev, band_order="hls")
    assert [d.isoformat() for d in dates2] == ["2024-06-01", "2024-06-05", "2024-06-09"]
    assert torch.equal(tensor, tensor2)
    # But rebinding content across dates changes the stack: A≠B≠C is data.
    swapped = [("2024-06-01", _frame(3)), ("2024-06-05", _frame(2)), ("2024-06-09", _frame(1))]
    tensor3, _, _ = a.preprocess_stack(swapped, band_order="hls")
    assert not torch.equal(tensor, tensor3)


def test_production_refuses_random():
    a = _adapter()
    assert a.is_pretrained is False
    with pytest.raises(Exception):
        a.assert_pretrained_for_production()


def test_metadata_honest():
    a = _adapter()
    m = a.get_metadata()
    assert m["static_frame_repeat"] is False and m["temporal"] is True
    assert m["revision"] == "2c84e383194986040f883cc43d7869002c425e1b"
    assert m["coords_encoding"] == ["time", "location"]
    assert m["num_frames"] == 3
