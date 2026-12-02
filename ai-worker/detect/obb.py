"""YOLO-OBB detector loader (real weights or explicit unavailable).

Model: yolo11n-obb.pt, ultralytics-pretrained on DOTAv2, pinned release.
Lazy ultralytics import (heavy) inside get_model — module top stays light.
"""
import os
import threading

MODEL_ID = "ultralytics/yolo11n-obb"
MODEL_REVISION = "v8.3.0-assets"
DATASET = "DOTAv2"
WEIGHTS_FILE = "yolo11n-obb.pt"
ASSETS_URL = ("https://github.com/ultralytics/assets/releases/download/"
              "v8.3.0/yolo11n-obb.pt")
DIM_NOTE = "oriented boxes (cx,cy,w,h,rot_deg) + score + class; no embedding"
PREPROCESSING = "ultralytics-obb/640-letterbox"

_lock = threading.Lock()
_model = None
_class_names = None


class DetectorUnavailable(Exception):
    """No vendored OBB weights. Surface unavailable — never stub detections."""


def weights_path():
    env = os.getenv("OBB_CHECKPOINT_PATH", "").strip()
    if env:
        return env
    here = os.path.dirname(os.path.abspath(__file__))
    return os.path.normpath(os.path.join(here, "..", "..", "data", "models", "obb", WEIGHTS_FILE))


def is_available():
    return os.path.isfile(weights_path())


def model_provenance():
    return {"model": MODEL_ID, "revision": MODEL_REVISION, "dataset": DATASET,
            "weights": weights_path(), "preprocessing": PREPROCESSING,
            "classes": list(_class_names) if _class_names else None}


def get_model():
    """Lazy singleton. Raises DetectorUnavailable without weights."""
    global _model, _class_names
    if _model is not None:
        return _model
    with _lock:
        if _model is not None:
            return _model
        path = weights_path()
        if not os.path.isfile(path):
            raise DetectorUnavailable(
                "OBB weights absent at %s. Download %s (or set "
                "OBB_CHECKPOINT_PATH). No stub detections exist." % (path, ASSETS_URL))
        from ultralytics import YOLO
        _model = YOLO(path)
        try:
            _class_names = dict(_model.names)
        except Exception:
            _class_names = None
        return _model


def infer_pil(pil_image, conf=0.25, imgsz=640):
    """Run OBB inference on one RGB PIL image. Returns raw dicts
    [{cx,cy,w,h,rot,score,class}] in image pixels + class names map."""
    if not (0 < conf < 1.0):
        raise ValueError("conf must be in (0, 1)")
    if pil_image is None:
        raise ValueError("image required")
    model = get_model()
    if pil_image.mode != "RGB":
        pil_image = pil_image.convert("RGB")
    with _lock:
        res = model.predict(pil_image, conf=conf, imgsz=imgsz, verbose=False)[0]
    out = []
    obb = getattr(res, "obb", None)
    if obb is None:
        return out, dict(_class_names or {})
    import numpy as np
    xywh = np.asarray(obb.xywhr.cpu().numpy(), dtype=np.float64)
    confs = np.asarray(obb.conf.cpu().numpy(), dtype=np.float64).ravel()
    clss = np.asarray(obb.cls.cpu().numpy(), dtype=int).ravel()
    names = dict(_class_names or {})
    for (cx, cy, w, h, rot), s, c in zip(xywh, confs, clss):
        out.append({"cx": float(cx), "cy": float(cy), "w": float(w), "h": float(h),
                    "rot": float(np.degrees(rot)), "score": float(s),
                    "class": str(names.get(int(c), int(c)))})
    return out, names
