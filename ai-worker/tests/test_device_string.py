"""Phase 2: string devices must normalize to torch.device, half-precision must not crash init."""
import torch
from prithvi_adapter import PrithviEmbeddingAdapter


def test_string_device_normalizes():
    a = PrithviEmbeddingAdapter(device="cpu", allow_random_weights=True)
    assert isinstance(a.device, torch.device)
    assert a.device.type == "cpu"


def test_stats_pool_shape():
    import torch as _t
    a = PrithviEmbeddingAdapter(device="cpu", allow_random_weights=True)
    fake = _t.randn(1, 197, 768)
    mean = a.pool_features(fake, mode="mean")
    stats = a.pool_features(fake, mode="stats")
    assert tuple(mean.shape) == (1, 768)
    assert tuple(stats.shape) == (1, 3072)
