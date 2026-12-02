"""Binary change-detection metrics from stored masks only."""
import numpy as np


def scores(pred, truth):
    """pred/truth: bool arrays, same shape. Returns precision/recall/F1/IoU + counts."""
    pred = np.asarray(pred).astype(bool)
    truth = np.asarray(truth).astype(bool)
    if pred.shape != truth.shape:
        raise ValueError("pred %s vs truth %s" % (pred.shape, truth.shape))
    tp = int((pred & truth).sum())
    fp = int((pred & ~truth).sum())
    fn = int(((~pred) & truth).sum())
    tn = int(((~pred) & (~truth)).sum())
    precision = tp / (tp + fp) if (tp + fp) else 0.0
    recall = tp / (tp + fn) if (tp + fn) else 0.0
    f1 = 2 * precision * recall / (precision + recall) if (precision + recall) else 0.0
    iou = tp / (tp + fp + fn) if (tp + fp + fn) else 0.0
    return {"tp": tp, "fp": fp, "fn": fn, "tn": tn,
            "precision": precision, "recall": recall, "f1": f1, "iou": iou}


def accumulate(counts_list):
    """Micro-average over per-image counts (the CD benchmark convention)."""
    tp = sum(c["tp"] for c in counts_list)
    fp = sum(c["fp"] for c in counts_list)
    fn = sum(c["fn"] for c in counts_list)
    tn = sum(c["tn"] for c in counts_list)
    precision = tp / (tp + fp) if (tp + fp) else 0.0
    recall = tp / (tp + fn) if (tp + fn) else 0.0
    f1 = 2 * precision * recall / (precision + recall) if (precision + recall) else 0.0
    iou = tp / (tp + fp + fn) if (tp + fp + fn) else 0.0
    return {"tp": tp, "fp": fp, "fn": fn, "tn": tn, "n_images": len(counts_list),
            "precision": precision, "recall": recall, "f1": f1, "iou": iou}
