"""Phase 3: Prithvi-EO-2.0-TL temporal adapter (100M-TL default).

Real multi-date stacks with chronological enforcement, HLS band order +
2.0 normalization, and optional time/location coords (dropout-tolerant by
design — absent metadata is recorded, never invented).

Band WARNING: 2.0 channels are HLS Blue/Green/Red/Narrow-NIR/SWIR1/SWIR2.
EuroSAT B05-B07 are RedEdge — feeding them as Narrow-NIR/SWIR is physically
wrong, so the adapter requires band_order='hls' and refuses EuroSAT-ordered
arrays unless the caller explicitly declares the remap (declare_remap=True),
which is then recorded in provenance. No silent channel fraud.
"""
import os
import sys
import importlib.util
import logging
import numpy as np
import torch
import torch.nn.functional as F

from prithvi_v2_temporal import (
    V2_100M_TL_MODEL_ID, V2_100M_TL_REVISION, V2_100M_TL_CHECKPOINT,
    V2_300M_TL_MODEL_ID, V2_300M_TL_REVISION,
    V2_PREPROCESSING_VERSION, V2_BAND_NAMES, V2_NUM_CHANNELS,
    V2_IMG_SIZE, V2_NUM_FRAMES, V2_EMBED_DIM,
    V2_CHANNEL_MEANS, V2_CHANNEL_STDS,
    TemporalWindowError, select_window, temporal_coords, location_coords,
)

logger = logging.getLogger(__name__)

VARIANTS = {
    "v2-100m-tl": {
        "model_id": V2_100M_TL_MODEL_ID,
        "revision": V2_100M_TL_REVISION,
        "checkpoint": V2_100M_TL_CHECKPOINT,
        "source_file": "prithvi_mae.py",
        "depth": 12, "num_heads": 12,
    },
    "v2-300m-tl": {
        "model_id": V2_300M_TL_MODEL_ID,
        "revision": V2_300M_TL_REVISION,
        "checkpoint": "Prithvi_EO_V2_300M_TL.pt",
        "source_file": "prithvi_mae.py",
        "depth": 24, "num_heads": 16,
    },
}


class PrithviV2LoadError(Exception):
    """Raised when 2.0 weights/source fail to load. No random fallback in prod."""


def _resolve_source(variant):
    here = os.path.dirname(os.path.abspath(__file__))
    vendored = os.path.normpath(os.path.join(here, "..", "data", "models", "prithvi-v2", "prithvi_v2_mae.py"))
    if os.path.isfile(vendored):
        return vendored
    home = os.path.expanduser("~/.cache/prithvi-v2/prithvi_v2_mae.py")
    if os.path.isfile(home):
        return home
    raise PrithviV2LoadError(
        "2.0 source (prithvi_mae.py) absent. Download it pinned: "
        "huggingface.co/%s/resolve/%s/prithvi_mae.py -> %s"
        % (variant["model_id"], variant["revision"], vendored))


def _resolve_checkpoint(variant):
    env = os.getenv("PRITHVI_V2_CHECKPOINT_PATH", "").strip()
    if env:
        if not os.path.isfile(env):
            raise PrithviV2LoadError("PRITHVI_V2_CHECKPOINT_PATH missing: %s" % env)
        return env
    here = os.path.dirname(os.path.abspath(__file__))
    local = os.path.normpath(os.path.join(
        here, "..", "data", "models", "prithvi-v2", variant["checkpoint"]))
    if os.path.isfile(local):
        return local
    raise PrithviV2LoadError(
        "2.0 weights absent. Download %s from %s@%s (or set "
        "PRITHVI_V2_CHECKPOINT_PATH). No random fallback in production."
        % (variant["checkpoint"], variant["model_id"], variant["revision"]))


class PrithviV2Adapter:
    """Temporal 2.0-TL adapter. Stacks stay stacks: no frame averaging."""

    def __init__(self, variant="v2-100m-tl", device=None, allow_random_weights=None,
                 num_frames=V2_NUM_FRAMES):
        if variant not in VARIANTS:
            raise PrithviV2LoadError("unknown 2.0 variant %r (v2-100m-tl, v2-300m-tl)" % (variant,))
        self.variant_name = variant
        self.variant = VARIANTS[variant]
        self.num_frames = int(num_frames or V2_NUM_FRAMES)
        env_allow = os.environ.get("ALLOW_RANDOM_WEIGHTS", "false").lower() in ("true", "1", "yes")
        self.allow_random_weights = env_allow if allow_random_weights is None else allow_random_weights
        self.device = torch.device(str(device or "cpu"))
        self.preprocessing_version = V2_PREPROCESSING_VERSION
        self.is_pretrained = False
        self.pos_embed_adapted = False
        self.model = self._load()
        self.model.eval()
        self.embed_dim = V2_EMBED_DIM

    def _load(self):
        if self.allow_random_weights:
            logger.warning("[TEST ONLY] 2.0 arch with random weights.")
            mod = self._load_source()
            m = mod.PrithviViT(img_size=V2_IMG_SIZE, patch_size=(1, 16, 16),
                               num_frames=self.num_frames, in_chans=V2_NUM_CHANNELS,
                               embed_dim=V2_EMBED_DIM, depth=2, num_heads=4,
                               coords_encoding=["time", "location"])
            self.is_pretrained = False
            return m
        mod = self._load_source()
        ckpt = _resolve_checkpoint(self.variant)
        m = mod.PrithviViT(img_size=V2_IMG_SIZE, patch_size=(1, 16, 16),
                           num_frames=self.num_frames, in_chans=V2_NUM_CHANNELS,
                           embed_dim=V2_EMBED_DIM, depth=self.variant["depth"],
                           num_heads=self.variant["num_heads"],
                           coords_encoding=["time", "location"],
                           coords_scale_learn=True)
        try:
            state = torch.load(ckpt, map_location="cpu", weights_only=True)
            if isinstance(state, dict) and "state_dict" in state:
                state = state["state_dict"]
            # Checkpoints ship the full MAE (encoder.* + decoder.*); the
            # feature path loads the encoder subset strictly.
            if any(k.startswith("encoder.") for k in state.keys()):
                state = {k[len("encoder."):]: v for k, v in state.items()
                         if k.startswith("encoder.")}
            # Native checkpoint T=4 (pos_embed 785 = 1+4×14×14); the platform
            # runs T=3. The source's own _interpolate_pos_encoding recomputes
            # analytic sin/cos for a changed T (exact on the temporal axis;
            # spatial 14×14 unchanged) — the officially supported path,
            # same as TerraTorch backbone_num_frames: 3.
            self.pos_embed_adapted = False
            if ("pos_embed" in state
                    and tuple(state["pos_embed"].shape) != tuple(m.pos_embed.shape)):
                new_pe = mod.get_3d_sincos_pos_embed(
                    V2_EMBED_DIM, (self.num_frames, 14, 14), add_cls_token=True)
                state["pos_embed"] = torch.from_numpy(new_pe).float().unsqueeze(0)
                self.pos_embed_adapted = True
            m.load_state_dict(state, strict=True)
        except Exception as exc:
            raise PrithviV2LoadError("2.0 checkpoint load failed: %s" % exc) from exc
        self.is_pretrained = True
        return m

    def _load_source(self):
        path = _resolve_source(self.variant)
        spec = importlib.util.spec_from_file_location("prithvi_v2_mae", path)
        if spec is None or spec.loader is None:
            raise PrithviV2LoadError("cannot load 2.0 source module")
        mod = importlib.util.module_from_spec(spec)
        sys.modules[spec.name] = mod
        spec.loader.exec_module(mod)
        return mod

    def assert_pretrained_for_production(self):
        if not self.is_pretrained:
            raise PrithviV2LoadError("Random-weight 2.0 adapter cannot serve production.")

    # ---- preprocessing (HLS order, 2.0 stats) ----

    def normalize_frame(self, six_bands_hls, band_order="hls", declare_remap=False):
        """(6,H,W) float32 → normalized tensor (1,6,H,W). Refuses EuroSAT order
        unless declare_remap=True (recorded in provenance by the caller)."""
        if band_order != "hls" and not declare_remap:
            raise TemporalWindowError(
                "band_order=%r: 2.0 expects HLS Blue/Green/Red/Narrow-NIR/SWIR1/SWIR2. "
                "EuroSAT RedEdge channels are physically different — declare_remap=True to proceed." % (band_order,))
        arr = np.nan_to_num(np.asarray(six_bands_hls, dtype=np.float32),
                            nan=0.0, posinf=10000.0, neginf=0.0)
        if arr.ndim != 3 or arr.shape[0] != V2_NUM_CHANNELS:
            raise TemporalWindowError("expected (6,H,W), got %s" % (arr.shape,))
        means = np.array(V2_CHANNEL_MEANS, dtype=np.float32).reshape(6, 1, 1)
        stds = np.array(V2_CHANNEL_STDS, dtype=np.float32).reshape(6, 1, 1)
        norm = np.clip((arr - means) / (stds + 1e-6), -5.0, 5.0).astype(np.float32)
        t = torch.from_numpy(norm).unsqueeze(0)
        _, _, h, w = t.shape
        if h != V2_IMG_SIZE or w != V2_IMG_SIZE:
            t = F.interpolate(t, size=(V2_IMG_SIZE, V2_IMG_SIZE), mode="bilinear", align_corners=False)
        return t

    def preprocess_stack(self, dated_frames, band_order="hls", declare_remap=False):
        """dated_frames: [(date_like, (6,H,W))]. Returns (tensor (1,6,T,224,224),
        [dates chronologically], coords_info). Order enforced; no padding."""
        window = select_window(dated_frames, self.num_frames)
        dates = [d for d, _ in window]
        frames = [self.normalize_frame(a, band_order, declare_remap) for _, a in window]
        stacked = torch.stack([f.squeeze(0) for f in frames], dim=1).unsqueeze(0)
        coords = temporal_coords(dates)
        return stacked.to(self.device), dates, {
            "temporal_coords_present": coords is not None,
            "num_frames": self.num_frames,
            "band_order": band_order,
            "declared_remap": bool(declare_remap),
        }

    # ---- inference ----

    def _pool(self, feats):
        if isinstance(feats, (list, tuple)):
            feats = feats[-1]
        if feats.dim() != 3 or feats.size(1) <= 1:
            raise TemporalWindowError("unexpected 2.0 feature shape %s" % (tuple(feats.shape),))
        return feats[:, 1:, :].mean(dim=1)

    def embed_stack(self, tensor, dates=None, lat=None, lon=None):
        """Joint temporal embedding: one 768-D vector for the whole stack,
        plus the ordered dates it represents. T is preserved in the 3D
        patch interaction — never averaged away."""
        import datetime as dt
        self.assert_pretrained_for_production()
        if tensor.size(2) != self.num_frames:
            raise TemporalWindowError("stack has T=%d, adapter expects T=%d"
                                      % (tensor.size(2), self.num_frames))
        tcoords = None
        if dates is not None:
            arr = temporal_coords([d if not isinstance(d, str) else dt.date.fromisoformat(d)
                                   for d in dates])
            if arr is not None:
                tcoords = torch.from_numpy(arr).unsqueeze(0).to(self.device)
        lcoords = None
        lc = location_coords(lat, lon)
        if lc is not None:
            lcoords = torch.from_numpy(lc).unsqueeze(0).to(self.device)
        with torch.inference_mode():
            feats = self.model.forward_features(tensor.to(self.device), tcoords, lcoords)
            pooled = self._pool(feats)
            normed = F.normalize(pooled, p=2, dim=-1)
            vec = normed.cpu().float().numpy().tolist()[0]
        if len(vec) != V2_EMBED_DIM or not np.all(np.isfinite(vec)):
            raise TemporalWindowError("bad 2.0 stack embedding")
        out = {
            "vector": vec,
            "mode": "temporal-stack",
            "num_frames": self.num_frames,
            "dates": [str(d) for d in (dates or [])],
            "temporal_coords": tcoords is not None,
            "location_coords": lcoords is not None,
        }
        return out

    def embed_frame(self, tensor):
        """Single-frame embedding (T=1 forward) for per-date comparison/drift.
        Labeled single-frame — NOT a temporal representation."""
        self.assert_pretrained_for_production()
        if tensor.size(2) != 1:
            raise TemporalWindowError("embed_frame needs T=1 input")
        with torch.inference_mode():
            feats = self.model.forward_features(tensor.to(self.device), None, None)
            pooled = self._pool(feats)
            normed = F.normalize(pooled, p=2, dim=-1)
            vec = normed.cpu().float().numpy().tolist()[0]
        if len(vec) != V2_EMBED_DIM or not np.all(np.isfinite(vec)):
            raise TemporalWindowError("bad 2.0 frame embedding")
        return vec

    def get_metadata(self):
        return {
            "model_id": self.variant["model_id"],
            "revision": self.variant["revision"],
            "variant": self.variant_name,
            "is_pretrained": self.is_pretrained,
            "embedding_dimension": V2_EMBED_DIM,
            "device": str(self.device),
            "preprocessing_version": self.preprocessing_version,
            "input_bands": list(V2_BAND_NAMES),
            "band_configuration": ",".join(V2_BAND_NAMES),
            "num_frames": self.num_frames,
            "pos_embed": ("analytic-recompute-T%d-from-T4-checkpoint" % self.num_frames
                          if self.pos_embed_adapted else "native-checkpoint"),
            "static_frame_repeat": False,
            "temporal": True,
            "coords_encoding": ["time", "location"],
        }
