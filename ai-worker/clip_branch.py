"""Phase 2: real vision-language embeddings via GeoRSCLIP (RS5M ViT-B/32).

RS-tuned CLIP in the open_clip ViT-B/32 architecture (512-D, L2-normalized).
Chosen over RemoteCLIP (GitHub-release weights, no HF revision pinning) and
general CLIP (weaker RS alignment): GeoRSCLIP trains on RS5M (5M RS
image-text pairs) with published +3..6% RS cross-modal retrieval gains, and
ships open_clip-native .pt checkpoints on Hugging Face for exact pinning.

There is NO stub path. Missing weights raise RemoteCLIPUnavailable —
callers must surface unavailable/INSUFFICIENT_EVIDENCE, never fake vectors.
"""
import os
import threading

DIM = 512
MODEL_ID = "Zilun/GeoRSCLIP:RS5M_ViT-B-32"
MODEL_REVISION = "4920188e6eba4e711ef9848cfd7cb77e874ee33f"
MODEL_ARCH = "ViT-B-32"
PREPROCESSING_VERSION = "openclip-vitb32-224-v1"
CHECKPOINT_FILE = "RS5M_ViT-B-32.pt"

_enabled = os.getenv("TEXT_SEARCH", "true").lower() in ("1", "true", "yes")

_model = None
_preprocess = None
_tokenizer = None
_lock = threading.Lock()


class RemoteCLIPUnavailable(Exception):
    """Real weights are absent and no fallback exists. Surface, don't simulate."""


def checkpoint_path():
    """Explicit checkpoint resolution. No silent downloads by default."""
    env = os.getenv("GEORSCLIP_CHECKPOINT_PATH", "").strip()
    if env:
        return env
    here = os.path.dirname(os.path.abspath(__file__))
    repo = os.path.join(here, "..", "data", "models", "georsclip", "ckpt", CHECKPOINT_FILE)
    return os.path.normpath(repo)


def is_available():
    return _enabled and os.path.isfile(checkpoint_path())


def _load():
    global _model, _preprocess, _tokenizer
    # Fail fast BEFORE heavy imports: unit tests and health checks must never
    # pay the open_clip import cost when weights are absent.
    path = checkpoint_path()
    if not os.path.isfile(path):
        allow_dl = os.getenv("GEORSCLIP_ALLOW_DOWNLOAD", "false").lower() in ("1", "true", "yes")
        if not allow_dl:
            raise RemoteCLIPUnavailable(
                "GeoRSCLIP weights absent at %s. Download ckpt/%s from "
                "Zilun/GeoRSCLIP@%s (or set GEORSCLIP_CHECKPOINT_PATH / "
                "GEORSCLIP_ALLOW_DOWNLOAD=true). No stub fallback exists."
                % (path, CHECKPOINT_FILE, MODEL_REVISION)
            )
    import torch
    import open_clip

    if not os.path.isfile(path):
        from huggingface_hub import hf_hub_download
        path = hf_hub_download(
            repo_id="Zilun/GeoRSCLIP",
            filename="ckpt/" + CHECKPOINT_FILE,
            revision=MODEL_REVISION,
        )
    model, _, preprocess = open_clip.create_model_and_transforms(
        MODEL_ARCH, pretrained=path, device="cpu"
    )
    model.eval()
    _model = model
    _preprocess = preprocess
    _tokenizer = open_clip.get_tokenizer(MODEL_ARCH)
    return _model, _preprocess, _tokenizer


def get_model():
    """Lazy singleton. Thread-safe. Raises RemoteCLIPUnavailable without weights."""
    global _model
    if _model is not None:
        return _model, _preprocess, _tokenizer
    with _lock:
        if _model is not None:
            return _model, _preprocess, _tokenizer
        return _load()


def model_provenance():
    return {
        "model": MODEL_ID,
        "revision": MODEL_REVISION,
        "arch": MODEL_ARCH,
        "dim": DIM,
        "preprocessing": PREPROCESSING_VERSION,
        "checkpoint": checkpoint_path(),
    }


def _l2norm(vec):
    import numpy as np
    n = float(np.linalg.norm(vec)) + 1e-9
    return (vec / n).astype("float32")


def embed_text(text):
    """Real GeoRSCLIP text embedding. Returns (vector, False). Never a stub."""
    import torch

    text = (text or "")[:512]
    if not text.strip():
        raise ValueError("empty text query")
    model, _, tokenizer = get_model()
    with _lock, torch.no_grad():
        tokens = tokenizer([text])
        feats = model.encode_text(tokens)
        feats = feats / (feats.norm(dim=-1, keepdim=True) + 1e-9)
        return feats[0].cpu().numpy().astype("float32").tolist(), False


def embed_image(pil_image):
    """Real GeoRSCLIP image embedding (RGB PIL). Returns (vector, False)."""
    import torch

    if pil_image is None:
        raise ValueError("image required")
    model, preprocess, _ = get_model()
    if pil_image.mode != "RGB":
        pil_image = pil_image.convert("RGB")
    with _lock, torch.no_grad():
        img = preprocess(pil_image).unsqueeze(0)
        feats = model.encode_image(img)
        feats = feats / (feats.norm(dim=-1, keepdim=True) + 1e-9)
        return feats[0].cpu().numpy().astype("float32").tolist(), False


def fuse(img_scores, txt_scores, lam=0.7):
    """Composed retrieval: lam*image + (1-lam)*text. WeiCom pattern."""
    out = {}
    for k, s in (img_scores or {}).items():
        out[k] = lam * float(s)
    for k, s in (txt_scores or {}).items():
        out[k] = out.get(k, 0.0) + (1 - lam) * float(s)
    return out
