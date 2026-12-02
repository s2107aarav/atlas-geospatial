"""Change results → DERIVED evidence rows (ledger-ready dicts).

A change finding cites its parents (before/after evidence IDs), carries the
method + revision, timestamps, footprint (bbox of changed pixels in the
pair's pixel frame + optional geo transform hook), and quality metrics.
Nothing here writes to the DB — callers persist via intake/evidence paths.
"""
import hashlib
import json
import time
import uuid


def change_evidence(before_evidence_id, after_evidence_id, result,
                    before_time=None, after_time=None, investigation_id=None,
                    analyst_note=None):
    """Build the evidence + scene-link payload for one detection result."""
    if not before_evidence_id or not after_evidence_id:
        raise ValueError("parent evidence IDs required (before + after)")
    mask = result["mask"]
    ys, xs = (mask > 0).nonzero() if hasattr(mask, "nonzero") else (None, None)
    footprint = None
    if ys is not None and len(xs):
        footprint = {"xmin": int(xs.min()), "ymin": int(ys.min()),
                     "xmax": int(xs.max()), "ymax": int(ys.max()),
                     "frame": "pair-pixel-coords"}
    canonical = json.dumps({
        "method": result["method"], "version": result["method_version"],
        "threshold": result["threshold"], "thr_src": result["threshold_source"],
        "changed_px": result["changed_px"], "shape": result["shape"],
        "parents": sorted([str(before_evidence_id), str(after_evidence_id)]),
    }, sort_keys=True).encode()
    eid = uuid.uuid4()
    return {
        "id": str(eid),
        "investigation_id": str(investigation_id) if investigation_id else None,
        "source_type": "CHANGE_MAP",
        "strength": "DERIVED_MODEL_OUTPUT",
        "ingest_method": "CD_" + str(result["method"]).upper().replace("-", "_"),
        "publisher": "local change pipeline",
        "sha256": hashlib.sha256(canonical).hexdigest(),
        "transform_chain": json.dumps(["bitemporal-cva", "otsu-threshold"
                                       if result["threshold_source"] == "otsu"
                                       else "fixed-threshold",
                                       "morphology-clean", "polygonize"]),
        "model_id": result["method"],
        "model_revision": result["method_version"],
        "synthetic": False,
        "observed_at": after_time,
        "event_time": after_time,
        "report_time": None,
        "time_precision": "exact" if (before_time and after_time) else "unknown",
        "parent_evidence_ids": [str(before_evidence_id), str(after_evidence_id)],
        "metrics": {
            "changed_px": result["changed_px"],
            "changed_fraction": result["changed_fraction"],
            "threshold": result["threshold"],
            "magnitude_mean": result["magnitude_mean"],
            "magnitude_p99": result["magnitude_p99"],
            "n_polygons": len(result["polygons"]),
        },
        "footprint": footprint,
        "before_time": before_time,
        "after_time": after_time,
        "collected_at": int(time.time() * 1000),
        "analyst_note": analyst_note,
    }
