"""Model router — variant registry with honest serving status.

Worker default is 1.0-100M (EuroSAT order, serving). v2-100m-tl serves the
series path on HLS-ordered (or explicitly declared-remap) inputs when its
weights are present. tiny/300M-TL are registered but have no local serving
path — pick_for_budget may name them, but get_adapter only serves 1.0.
"""
import os
import logging
import time

logger = logging.getLogger(__name__)

VARIANTS = {
    "tiny": {"params": "5M", "p95_budget_ms": 250, "hf": "ibm-nasa-geospatial/Prithvi-EO-2.0-tiny-TL",
             "serving": False, "path": "none (weights absent)"},
    "100M-TL": {"params": "100M", "p95_budget_ms": 900, "hf": "ibm-nasa-geospatial/Prithvi-EO-2.0-100M-TL",
                "serving": True, "path": "series_ingest --variant v2-100m-tl (weights-gated)"},
    "300M-TL": {"params": "300M", "p95_budget_ms": 2000, "hf": "ibm-nasa-geospatial/Prithvi-EO-2.0-300M-TL",
                "serving": False, "path": "none (weights absent)"},
    "1.0-100M": {"params": "112M", "p95_budget_ms": 1200, "hf": "ibm-nasa-geospatial/Prithvi-EO-1.0-100M",
                 "serving": True, "path": "worker AMQP (default)"},
}

DEFAULT_VARIANT = os.getenv("MODEL_VARIANT", "1.0-100M")


def list_variants():
    return [{"name": k, **v, "active": k == DEFAULT_VARIANT} for k, v in VARIANTS.items()]


def pick_for_budget(budget_ms):
    """Smart-order-router style: fastest variant meeting recall needs within budget."""
    try:
        b = int(budget_ms)
    except Exception:
        return DEFAULT_VARIANT
    # simple: largest that fits, else tiny
    fits = [n for n in VARIANTS if VARIANTS[n]["p95_budget_ms"] <= b]
    if not fits:
        return "tiny"
    # prefer quality order
    for pref in ("300M-TL", "100M-TL", "1.0-100M", "tiny"):
        if pref in fits:
            return pref
    return fits[0]


def log_temporal_location(meta_datetime=None, centroid=None):
    """2.0-TL needs datetime + lon/lat. Log dropout like pretraining does."""
    if not meta_datetime or not centroid:
        logger.info("TL dropout: missing datetime/centroid, using zeros (matches pretrain dropout)")
        return {"tl_dropout": True}
    logger.info(f"TL embeddings: datetime={meta_datetime} centroid={centroid}")
    return {"tl_dropout": False, "datetime": str(meta_datetime), "centroid": list(centroid)}
