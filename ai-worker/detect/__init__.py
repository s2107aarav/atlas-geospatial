"""Phase 5: object-level GEOINT (oriented boxes, tiled inference).

- Detector weights are real (YOLO-OBB, DOTAv2-pretrained, pinned) or the
  loader raises DetectorUnavailable. No stub detections, ever.
- Scores are detector scores, NOT truth probabilities. Counting answers
  report counts + score distributions, never certainty.
"""
from detect.tiles import tile_windows, merge_detections, rotated_iou
from detect.evidence import detection_evidence
from detect.query import count_by_class, delta_counts
from detect.obb import (
    DetectorUnavailable, MODEL_ID, MODEL_REVISION, DATASET, DIM_NOTE,
    is_available, model_provenance,
)

__all__ = [
    "tile_windows", "merge_detections", "rotated_iou",
    "detection_evidence", "count_by_class", "delta_counts",
    "DetectorUnavailable", "MODEL_ID", "MODEL_REVISION", "DATASET",
    "DIM_NOTE", "is_available", "model_provenance",
]
