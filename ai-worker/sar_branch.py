"""Phase 3: Sentinel-1 SAR branch — intensity-change heuristic + damage proxy.
Rural: incoherent log-ratio. Urban: stable-brightness drop heuristic.
This is NOT coherence / CCD: true coherence needs SLC phase pairs, which we do
not process. Labeled as heuristic everywhere it surfaces; no numeric confidence.
"""
import numpy as np


def intensity_change_proxy(pre, post):
    """Heuristic 0..1 change map (1 = changed). NOT coherence: no phase used."""
    pre = np.asarray(pre, dtype=np.float32)
    post = np.asarray(post, dtype=np.float32)
    # intensity log-ratio (incoherent)
    ratio = np.log1p(np.abs(post) + 1e-6) - np.log1p(np.abs(pre) + 1e-6)
    inc = (np.clip(np.abs(ratio) / 2.0, 0, 1))
    # stable-bright urban heuristic: high pre energy that vanishes => loss.
    stab = np.clip(pre / (np.median(np.abs(pre)) + 1e-6), 0, 3) / 3.0
    change = np.clip(np.abs(post - pre) / (np.abs(pre) + 1e-3), 0, 1)
    heur = np.clip(stab * change * 1.5, 0, 1)
    fused = np.maximum(inc * 0.6, heur)
    return np.nan_to_num(fused, nan=0.0).astype(np.float32)


def coherence_loss_proxy(pre, post):
    """Deprecated alias kept for older callers. Use intensity_change_proxy."""
    return intensity_change_proxy(pre, post)


def change_score(pre_feat, post_feat):
    """Embedding-space change: 1 - cosine. Long/short signal."""
    a = np.asarray(pre_feat, dtype=np.float32)
    b = np.asarray(post_feat, dtype=np.float32)
    denom = (np.linalg.norm(a) * np.linalg.norm(b)) + 1e-9
    return float(1.0 - np.dot(a, b) / denom)
