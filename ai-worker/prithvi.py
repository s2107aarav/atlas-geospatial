"""
NASA-IBM Prithvi Model Forwarder & Compatibility Layer
"""
from prithvi_adapter import (
    PrithviEmbeddingAdapter,
    PrithviModelLoadError,
    PRITHVI_DEFAULT_MODEL_ID,
    PRITHVI_BAND_NAMES,
    PRITHVI_NUM_CHANNELS,
    PRITHVI_IMG_SIZE,
    PRITHVI_PREPROCESSING_VERSION
)

def load_prithvi_model(device="cpu", pretrained=True, allow_random_weights=False):
    """
    Backward-compatible factory method for loading the official Prithvi model.
    Honours `pretrained`: pretrained=True never silently returns random weights.
    """
    if pretrained and allow_random_weights:
        raise ValueError("pretrained=True is incompatible with allow_random_weights=True")
    adapter = PrithviEmbeddingAdapter(
        device=device,
        allow_random_weights=allow_random_weights,
    )
    if pretrained and not adapter.is_pretrained:
        from prithvi_adapter import PrithviModelLoadError
        raise PrithviModelLoadError(
            "pretrained=True requested but only random weights are available. "
            "Provide the official checkpoint or set pretrained=False explicitly for tests."
        )
    return adapter.model
