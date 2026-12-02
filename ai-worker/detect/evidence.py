"""Detection runs → DERIVED evidence (ledger-ready dicts).

One DETECTION_SET row per run (counts per class, score stats, config,
parent image evidence) plus the per-object list. Scores are detector
scores — the note field says so explicitly. Nothing writes to the DB here.
"""
import hashlib
import json
import time
import uuid


def detection_evidence(objects, parent_evidence_id, provenance,
                       image_time=None, investigation_id=None,
                       image_name=None, analyst_note=None):
    """objects: merged [{cx,cy,w,h,rot,score,class}] in parent-image pixels."""
    if not parent_evidence_id:
        raise ValueError("parent image evidence ID required")
    from detect.tiles import obb_corners
    objs = []
    for o in objects:
        objs.append({
            "class": o["class"], "score": round(float(o["score"]), 4),
            "box": {"cx": o["cx"], "cy": o["cy"], "w": o["w"], "h": o["h"],
                    "rot_deg": o["rot"]},
            "polygon": obb_corners(o["cx"], o["cy"], o["w"], o["h"], o["rot"]),
        })
    counts = {}
    for o in objs:
        counts[o["class"]] = counts.get(o["class"], 0) + 1
    canonical = json.dumps({
        "model": provenance.get("model"), "revision": provenance.get("revision"),
        "parent": str(parent_evidence_id),
        "counts": counts,
        "objects": sorted([(o["class"], round(o["box"]["cx"], 1), round(o["box"]["cy"], 1),
                            round(o["score"], 3)) for o in objs]),
    }, sort_keys=True).encode()
    return {
        "id": str(uuid.uuid4()),
        "investigation_id": str(investigation_id) if investigation_id else None,
        "source_type": "DETECTION_SET",
        "strength": "DERIVED_MODEL_OUTPUT",
        "ingest_method": "CD_OBB_DETECT",
        "publisher": "local detection pipeline",
        "sha256": hashlib.sha256(canonical).hexdigest(),
        "transform_chain": json.dumps(["tiled-obb-infer", "rotated-nms-merge",
                                       "polygonize", "count"]),
        "model_id": provenance.get("model"),
        "model_revision": provenance.get("revision"),
        "synthetic": False,
        "observed_at": image_time,
        "time_precision": "exact" if image_time else "unknown",
        "parent_evidence_ids": [str(parent_evidence_id)],
        "metrics": {
            "n_objects": len(objs),
            "counts": counts,
            "score_min": min([o["score"] for o in objs], default=None),
            "score_median": sorted([o["score"] for o in objs])[len(objs) // 2] if objs else None,
            "score_note": "detector scores, NOT truth probabilities",
        },
        "objects": objs,
        "image_name": image_name,
        "collected_at": int(time.time() * 1000),
        "analyst_note": (analyst_note + " " if analyst_note else "")
                        + "[scores are detector outputs, not P(truth)]",
    }
