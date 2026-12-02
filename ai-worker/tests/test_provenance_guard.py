"""Phase 2: random weights must never silently pass as production."""
import pytest
from prithvi_adapter import PrithviEmbeddingAdapter, PrithviModelLoadError


def test_random_adapter_is_flagged():
    a = PrithviEmbeddingAdapter(device="cpu", allow_random_weights=True)
    assert a.is_pretrained is False
    with pytest.raises(PrithviModelLoadError):
        a.assert_pretrained_for_production()


def test_prithvi_factory_honours_pretrained():
    from prithvi import load_prithvi_model
    with pytest.raises((ValueError, PrithviModelLoadError)):
        load_prithvi_model(device="cpu", pretrained=True, allow_random_weights=True)
