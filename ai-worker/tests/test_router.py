from model_router import pick_for_budget, list_variants, log_temporal_location
from clip_branch import fuse
from sar_branch import coherence_loss_proxy, change_score
import numpy as np


def test_router_lists():
    vs = list_variants()
    assert any(v["name"] == "1.0-100M" for v in vs)


def test_router_budget():
    assert pick_for_budget(100) == "tiny"
    assert pick_for_budget(5000) in ("300M-TL", "100M-TL", "1.0-100M", "tiny")


def test_tl_dropout_logged():
    assert log_temporal_location(None, None)["tl_dropout"] is True
    assert log_temporal_location("2024-01-01", [2.3, 48.8])["tl_dropout"] is False


def test_clip_missing_weights_raise(monkeypatch):
    # the hash stub is deleted. Without real weights the only
    # correct behavior is an explicit unavailable error — never fake vectors.
    import clip_branch
    monkeypatch.setenv("GEORSCLIP_CHECKPOINT_PATH", "/nonexistent/RS5M_ViT-B-32.pt")
    monkeypatch.setattr(clip_branch, "_model", None)
    assert clip_branch.is_available() is False
    try:
        clip_branch.embed_text("solar farm near river")
        raise AssertionError("expected RemoteCLIPUnavailable")
    except clip_branch.RemoteCLIPUnavailable:
        pass


def test_clip_provenance_pinned():
    import clip_branch
    assert clip_branch.DIM == 512
    assert clip_branch.MODEL_ARCH == "ViT-B-32"
    assert clip_branch.MODEL_REVISION == "4920188e6eba4e711ef9848cfd7cb77e874ee33f"
    prov = clip_branch.model_provenance()
    assert prov["dim"] == 512 and prov["revision"] == clip_branch.MODEL_REVISION


def test_sar_proxy_range():
    pre = np.ones((8, 8), dtype=np.float32) * 5
    post = pre.copy()
    post[2:4, 2:4] = 0.1
    m = coherence_loss_proxy(pre, post)
    assert m.shape == (8, 8)
    assert float(m.min()) >= 0 and float(m.max()) <= 1
    assert change_score([1, 0], [1, 0]) < 0.01
