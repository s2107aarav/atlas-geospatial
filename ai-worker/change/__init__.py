"""Phase 4: real change detection (measured masks, never SIM).

Backends:
- CVA+Otsu (classical, CPU, no weights): change-vector magnitude over
  shared channels + Otsu threshold + morphology + polygonization.
- Learned heads (SAM2-pattern etc.): registry interface; heads report
  unavailable until weights land. No silent substitution.
"""
from change.cva import detect as cva_detect, METHOD as CVA_METHOD, METHOD_VERSION as CVA_VERSION
from change.heads import (
    HeadUnavailable, ChangeHead, registered_heads, get_head, METHOD_FAMILY,
)

__all__ = [
    "cva_detect", "CVA_METHOD", "CVA_VERSION",
    "HeadUnavailable", "ChangeHead", "registered_heads", "get_head", "METHOD_FAMILY",
]
