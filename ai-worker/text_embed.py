"""Batch 7 (M2): MiniLM text embeddings over transformers only (no new deps).

Model: sentence-transformers/all-MiniLM-L6-v2 (384-D), same weights the NLP
agent already uses; HF cache hit expected. Mean-pooled, L2-normalized.
Random-init guard: refuses to embed unless the fine-tuned checkpoint loads
(allow_random_weights=True only for shape tests).
"""
import os
import threading
import numpy as np
import torch

MODEL_ID = os.getenv("NLP_MODEL_ID", "sentence-transformers/all-MiniLM-L6-v2")
MODEL_REVISION = os.getenv("NLP_MODEL_REVISION", "1110a243fdf4706b3f48f1d95db1a4f5529b4d41")
DIM = 384

_tokenizer = None
_model = None
_loaded_pretrained = False
_lock = threading.Lock()


def _allow_random(env_value=None):
    if env_value is not None:
        return bool(env_value)
    return os.getenv("ALLOW_RANDOM_WEIGHTS", "false").lower() in ("true", "1", "yes")


def _ensure_loaded(allow_random_weights=None):
    global _tokenizer, _model, _loaded_pretrained
    if _model is not None:
        return
    with _lock:
        if _model is not None:
            return
        allow_random_weights = _allow_random(allow_random_weights)
        from transformers import AutoTokenizer, AutoModel
        try:
            _tokenizer = AutoTokenizer.from_pretrained(
                MODEL_ID, revision=MODEL_REVISION, local_files_only=True, trust_remote_code=False
            )
            _model = AutoModel.from_pretrained(
                MODEL_ID, revision=MODEL_REVISION, local_files_only=True, trust_remote_code=False
            )
            _model.eval()
            _loaded_pretrained = True
        except Exception:
            if not allow_random_weights:
                raise RuntimeError(
                    f"MiniLM checkpoint '{MODEL_ID}' not in local HF cache and "
                    "random weights are refused for evidence writes. "
                    "Set ALLOW_RANDOM_WEIGHTS=true only for shape tests.")
            raise RuntimeError("random-weight text path intentionally unimplemented; use cached weights")


def chunk_text(text, max_chars=1500, max_chunks=8):
    """Deterministic character chunks. Returns [] for blank input."""
    if not text or not text.strip():
        return []
    text = text.strip()
    return [text[i:i + max_chars] for i in range(0, min(len(text), max_chars * max_chunks), max_chars)]


def embed_texts(texts, allow_random_weights=False):
    """Returns (vectors, dim, is_pretrained). Vectors L2-normalized lists."""
    _ensure_loaded(allow_random_weights)
    if not texts:
        return [], DIM, _loaded_pretrained
    with _lock, torch.inference_mode():
        enc = _tokenizer(list(texts), padding=True, truncation=True,
                         max_length=256, return_tensors="pt")
        out = _model(**enc).last_hidden_state
        mask = enc["attention_mask"].unsqueeze(-1).float()
        pooled = (out * mask).sum(1) / mask.sum(1).clamp(min=1e-9)
        normed = torch.nn.functional.normalize(pooled, p=2, dim=-1)
        vecs = normed.cpu().float().numpy()
    if not np.all(np.isfinite(vecs)):
        raise ValueError("text embedding produced non-finite values")
    return [v.tolist() for v in vecs], int(vecs.shape[1]), _loaded_pretrained
