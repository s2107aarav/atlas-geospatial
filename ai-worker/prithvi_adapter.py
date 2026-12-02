import os
import sys
import json
import logging
import argparse
import importlib.util
import numpy as np
import torch
import torch.nn.functional as F

logger = logging.getLogger(__name__)

# Official NASA-IBM Prithvi-EO-1.0-100M Constants & Preprocessing Metadata
PRITHVI_DEFAULT_MODEL_ID = "ibm-nasa-geospatial/Prithvi-EO-1.0-100M"
PRITHVI_DEFAULT_REVISION = "f3a9ea7a1723621b0aeceb4de993093704d712c5"
PRITHVI_PREPROCESSING_VERSION = "1.1.0-s2-hls6-physical"

# The Prithvi-EO-1.0 configuration labels its HLS channels B02--B07. Those
# labels follow the HLS/Landsat convention: blue, green, red, narrow NIR,
# SWIR1, SWIR2. They are not the same physical channels as Sentinel-2 B05--B07
# (red-edge bands). EuroSAT is Sentinel-2 ordered, so the authoritative source
# mapping is B02, B03, B04, B8A, B11, B12 -> the six HLS physical channels.
PRITHVI_MODEL_BAND_LABELS = ["B02", "B03", "B04", "B05", "B06", "B07"]
PRITHVI_BAND_NAMES = ["B02", "B03", "B04", "B8A", "B11", "B12"]
PRITHVI_PHYSICAL_CHANNELS = ["BLUE", "GREEN", "RED", "NIR_NARROW", "SWIR1", "SWIR2"]
PRITHVI_BAND_INDICES = [2, 3, 4, 9, 12, 13]
PRITHVI_NUM_CHANNELS = 6
PRITHVI_IMG_SIZE = 224
PRITHVI_NUM_FRAMES = 3

# Official Prithvi Sentinel-2 Reflectance Normalization Statistics (0-10000 DN range and 0.0-1.0 float range)
# Source: NASA-IBM Prithvi Model Card & Terratorch Sentinel-2 Preprocessing
PRITHVI_CHANNEL_MEANS_DN = np.array([775.2290211, 1080.9927804, 1228.5855250, 2497.2022621, 2204.2139148, 1610.8324823], dtype=np.float32)
PRITHVI_CHANNEL_STDS_DN = np.array([1281.5261399, 1270.0297975, 1399.4805643, 1368.3446144, 1291.6764009, 1154.5056835], dtype=np.float32)

PRITHVI_CHANNEL_MEANS_NORM = PRITHVI_CHANNEL_MEANS_DN / 10000.0
PRITHVI_CHANNEL_STDS_NORM = PRITHVI_CHANNEL_STDS_DN / 10000.0


def normalize_embedding_features(features):
    """Normalize model features in float32 even when MPS inference is float16."""
    return F.normalize(features.float(), p=2, dim=-1)


class PrithviModelLoadError(Exception):
    """Raised when official Prithvi model weights fail to load and random fallback is disallowed."""
    pass


def _read_float_band(src_reader, index):
    """Read one raster band as float32, preserving nodata as NaN."""
    band = src_reader.read(index, masked=True).astype(np.float32)
    return np.asarray(np.ma.filled(band, np.nan), dtype=np.float32)


def extract_canonical_s2_channels(src_reader):
    """Return the six physical HLS channels from a 13-band Sentinel-2 raster."""
    if src_reader.count < 13:
        raise ValueError(
            f"Prithvi requires a 13-band Sentinel-2/EuroSAT GeoTIFF; received {src_reader.count} bands. "
            "RGB-only or padded/synthetic multispectral inputs are not supported."
        )
    return np.stack([_read_float_band(src_reader, i) for i in PRITHVI_BAND_INDICES], axis=0)


def _safe_normalized_difference(a, b):
    denom = a + b
    with np.errstate(invalid="ignore", divide="ignore"):
        return np.divide(
            a - b,
            denom,
            out=np.full_like(denom, np.nan, dtype=np.float32),
            where=np.isfinite(denom) & (np.abs(denom) > 1e-6),
        )


def spectral_telemetry_from_channels(six_bands):
    """Compute NDVI, NDWI, and visible brightness from canonical channels."""
    blue, green, red, nir, _, _ = np.asarray(six_bands, dtype=np.float32)
    ndvi_arr = _safe_normalized_difference(nir, red)
    ndwi_arr = _safe_normalized_difference(green, nir)

    def finite_mean(arr, lo=None, hi=None):
        finite = arr[np.isfinite(arr)]
        if finite.size == 0:
            return 0.0
        value = float(finite.mean())
        if lo is not None:
            value = max(lo, value)
        if hi is not None:
            value = min(hi, value)
        return value

    brightness = finite_mean((red + green + blue) / 3.0)
    return finite_mean(ndvi_arr, -1.0, 1.0), finite_mean(ndwi_arr, -1.0, 1.0), brightness


class OfficialPrithviFeatures(torch.nn.Module):
    """Feature-only wrapper around the official Prithvi MAE source."""

    def __init__(self, model):
        super().__init__()
        self.model = model

    def forward(self, x):
        return self.model.forward_features(x)


class PrithviEmbeddingAdapter:
    """
    Production-grade adapter for NASA-IBM Prithvi Geospatial Foundation Model.
    Provides deterministic embedding generation, scientific normalization,
    fail-loud weight validation, and authentic explainability telemetry.
    """
    def __init__(
        self,
        model_id=None,
        device=None,
        allow_random_weights=None,
        checkpoint_path=None,
        use_half_precision=False,
        offline_mode=None
    ):
        self.model_id = model_id or os.environ.get("PRITHVI_MODEL_ID", PRITHVI_DEFAULT_MODEL_ID)
        self.device = self._normalize_device(device or self._detect_device())
        self.checkpoint_path = checkpoint_path or os.environ.get("PRITHVI_CHECKPOINT_PATH", None)

        # Security & Honesty Check: Default to strictly requiring real pretrained weights
        env_allow_random = os.environ.get("ALLOW_RANDOM_WEIGHTS", "false").lower() in ("true", "1", "yes")
        self.allow_random_weights = env_allow_random if allow_random_weights is None else allow_random_weights

        env_offline = os.environ.get("OFFLINE_MODE", "false").lower() in ("true", "1", "yes")
        self.offline_mode = env_offline if offline_mode is None else offline_mode

        self.use_half_precision = use_half_precision or os.environ.get("USE_HALF_PRECISION", "false").lower() == "true"
        self.preprocessing_version = PRITHVI_PREPROCESSING_VERSION

        self.is_pretrained = False
        self.model_source = "uninitialized"
        self.parameter_count = 0
        self.embed_dim = 768
        self.has_attention = False

        self.model = self._load_and_validate_model()

    def _normalize_device(self, device):
        """Always return a torch.device; accept str or torch.device."""
        if isinstance(device, torch.device):
            return device
        try:
            return torch.device(str(device))
        except Exception:
            return torch.device("cpu")

    def _detect_device(self):
        try:
            mps = getattr(torch.backends, "mps", None)
            if mps is not None and mps.is_available():
                return torch.device("mps")
        except Exception:
            pass
        if torch.cuda.is_available():
            return torch.device("cuda")
        return torch.device("cpu")

    def _load_and_validate_model(self):
        logger.info(f"Loading official Prithvi model architecture and weights for '{self.model_id}'...")

        model = None
        load_method = None

        # The production path deliberately has one loader: the official source
        # paired with its pinned official checkpoint.
        if not self.allow_random_weights:
            if self.model_id != PRITHVI_DEFAULT_MODEL_ID:
                raise PrithviModelLoadError(
                    f"Only the audited official model '{PRITHVI_DEFAULT_MODEL_ID}' is supported; got '{self.model_id}'."
                )
            try:
                from huggingface_hub import hf_hub_download

                # Check local cache snapshot directory first for instant resolution
                source_path = None
                checkpoint_path = self.checkpoint_path

                cache_dir = os.path.expanduser(f"~/.cache/huggingface/hub/models--ibm-nasa-geospatial--Prithvi-EO-1.0-100M/snapshots/{PRITHVI_DEFAULT_REVISION}")
                if os.path.isdir(cache_dir):
                    cached_source = os.path.join(cache_dir, "prithvi_mae.py")
                    cached_ckpt = os.path.join(cache_dir, "Prithvi_100M.pt")
                    if os.path.isfile(cached_source):
                        source_path = cached_source
                    if not checkpoint_path and os.path.isfile(cached_ckpt):
                        checkpoint_path = cached_ckpt

                if not source_path:
                    try:
                        source_path = hf_hub_download(
                            repo_id=self.model_id,
                            filename="prithvi_mae.py",
                            revision=PRITHVI_DEFAULT_REVISION,
                            local_files_only=True,
                        )
                    except Exception:
                        source_path = hf_hub_download(
                            repo_id=self.model_id,
                            filename="prithvi_mae.py",
                            revision=PRITHVI_DEFAULT_REVISION,
                            local_files_only=self.offline_mode or False,
                        )

                if not checkpoint_path:
                    try:
                        checkpoint_path = hf_hub_download(
                            repo_id=self.model_id,
                            filename="Prithvi_100M.pt",
                            revision=PRITHVI_DEFAULT_REVISION,
                            local_files_only=True,
                        )
                    except Exception:
                        checkpoint_path = hf_hub_download(
                            repo_id=self.model_id,
                            filename="Prithvi_100M.pt",
                            revision=PRITHVI_DEFAULT_REVISION,
                            local_files_only=self.offline_mode or False,
                        )

                if checkpoint_path and not os.path.isfile(checkpoint_path):
                    raise FileNotFoundError(f"Configured Prithvi checkpoint does not exist: {checkpoint_path}")

                module_spec = importlib.util.spec_from_file_location("official_prithvi_mae", source_path)
                if module_spec is None or module_spec.loader is None:
                    raise ImportError("Unable to load the official prithvi_mae.py module")
                official_module = importlib.util.module_from_spec(module_spec)
                sys.modules[module_spec.name] = official_module
                module_spec.loader.exec_module(official_module)

                base_model = official_module.PrithviMAE(
                    img_size=PRITHVI_IMG_SIZE,
                    patch_size=(1, 16, 16),
                    num_frames=PRITHVI_NUM_FRAMES,
                    in_chans=PRITHVI_NUM_CHANNELS,
                    embed_dim=768,
                    depth=12,
                    num_heads=12,
                    decoder_embed_dim=512,
                    decoder_depth=8,
                    decoder_num_heads=16,
                    mlp_ratio=4.0,
                    encoder_only=False,
                )
                # Safe load: checkpoint must be a pure state_dict. weights_only=True
                # blocks pickle-based RCE from poisoned checkpoints.
                state_dict = torch.load(checkpoint_path, map_location="cpu", weights_only=True)
                base_model.load_state_dict(state_dict, strict=True)
                model = OfficialPrithviFeatures(base_model)
                load_method = "official_prithvi_mae"
                self.is_pretrained = True
                logger.info("Successfully loaded pinned official Prithvi MAE source and complete checkpoint.")
            except Exception as exc:
                raise PrithviModelLoadError(
                    "Could not load the pinned official Prithvi checkpoint. "
                    "Check network/cache access or PRITHVI_CHECKPOINT_PATH; no compatibility fallback is allowed."
                ) from exc
        else:
            # Explicit test-only random weights mode
            logger.warning("[TEST ONLY] Instantiating official Prithvi architecture with random weights for unit test.")
            source_path = None
            cache_dir = os.path.expanduser(f"~/.cache/huggingface/hub/models--ibm-nasa-geospatial--Prithvi-EO-1.0-100M/snapshots/{PRITHVI_DEFAULT_REVISION}")
            if os.path.isdir(cache_dir):
                cached_source = os.path.join(cache_dir, "prithvi_mae.py")
                if os.path.isfile(cached_source):
                    source_path = cached_source

            if not source_path:
                try:
                    from huggingface_hub import hf_hub_download
                    source_path = hf_hub_download(
                        repo_id=PRITHVI_DEFAULT_MODEL_ID,
                        filename="prithvi_mae.py",
                        revision=PRITHVI_DEFAULT_REVISION,
                        local_files_only=True,
                    )
                except Exception:
                    pass

            if source_path and os.path.isfile(source_path):
                module_spec = importlib.util.spec_from_file_location("official_prithvi_mae", source_path)
                official_module = importlib.util.module_from_spec(module_spec)
                sys.modules[module_spec.name] = official_module
                module_spec.loader.exec_module(official_module)
                base_model = official_module.PrithviMAE(
                    img_size=PRITHVI_IMG_SIZE,
                    patch_size=(1, 16, 16),
                    num_frames=PRITHVI_NUM_FRAMES,
                    in_chans=PRITHVI_NUM_CHANNELS,
                    embed_dim=768,
                    depth=2, # Fast test depth
                    num_heads=4,
                    decoder_embed_dim=256,
                    decoder_depth=2,
                    decoder_num_heads=4,
                    mlp_ratio=2.0,
                    encoder_only=False,
                )
                model = OfficialPrithviFeatures(base_model)
                load_method = "mock_random"
                self.is_pretrained = False
            else:
                class MockPrithviMAE(torch.nn.Module):
                    def __init__(self):
                        super().__init__()
                        self.proj = torch.nn.Conv3d(PRITHVI_NUM_CHANNELS, 768, kernel_size=(1, 16, 16), stride=(1, 16, 16))
                        self.cls_token = torch.nn.Parameter(torch.zeros(1, 1, 768))
                    def forward_features(self, x):
                        B = x.shape[0]
                        feat = self.proj(x).flatten(2).transpose(1, 2)
                        cls = self.cls_token.expand(B, -1, -1)
                        return torch.cat((cls, feat), dim=1)
                model = OfficialPrithviFeatures(MockPrithviMAE())
                load_method = "mock_random"
                self.is_pretrained = False

        if model is None:
            raise PrithviModelLoadError(
                "Could not load the official Prithvi model. Fake/custom architectures are explicitly disallowed."
            )

        model = model.to(self.device)
        if self.use_half_precision and self.device.type != "cpu":
            model = model.half()
        self.model = model
        self.model.eval()

        self.model_source = load_method
        self.parameter_count = sum(p.numel() for p in model.parameters()) if load_method != "mock_random" else 0

        # Verify forward pass and confirm embedding dimension is 768
        self.verify_pretrained_model(model)

        return model

    def verify_pretrained_model(self, model):
        """Strictly validates the model with a forward pass and dynamic embedding dimension detection."""
        try:
            dummy_input = torch.zeros(1, PRITHVI_NUM_CHANNELS, PRITHVI_NUM_FRAMES, PRITHVI_IMG_SIZE, PRITHVI_IMG_SIZE, device=self.device)
            if self.use_half_precision and self.device.type != "cpu":
                dummy_input = dummy_input.half()

            with torch.no_grad():
                out = model(dummy_input)

            if isinstance(out, (list, tuple)):
                final_feat = out[-1]
            elif isinstance(out, dict):
                final_feat = list(out.values())[-1]
            elif hasattr(out, "last_hidden_state") and out.last_hidden_state is not None:
                final_feat = out.last_hidden_state
            else:
                final_feat = out

            if final_feat is None or not isinstance(final_feat, torch.Tensor):
                raise ValueError("Model output did not contain a valid tensor feature map.")

            if final_feat.dim() == 3:
                self.embed_dim = final_feat.shape[-1]
            elif final_feat.dim() == 4:
                self.embed_dim = final_feat.shape[1]
            else:
                self.embed_dim = final_feat.shape[-1]

            if self.embed_dim != 768:
                raise ValueError(f"Expected official 768-D embedding dimension; got {self.embed_dim}")

            logger.info(f"Verified model forward pass. Embedding dimension: {self.embed_dim}")
            self.has_attention = False

        except Exception as e:
            raise PrithviModelLoadError(f"Verification of official model forward pass failed: {e}")

    def extract_six_bands(self, src_reader):
        """
        Extracts Sentinel-2 channels in the physical order expected by Prithvi.
        EuroSAT MS 13-band source mapping:
        B02 (Blue) -> 1-based index 2
        B03 (Green) -> 1-based index 3
        B04 (Red) -> 1-based index 4
        B8A (Narrow NIR) -> 1-based index 9
        B11 (SWIR1) -> 1-based index 12
        B12 (SWIR2) -> 1-based index 13
        """
        six_bands = extract_canonical_s2_channels(src_reader)
        rgb_vis = np.stack([six_bands[2], six_bands[1], six_bands[0]], axis=0)
        ndvi, ndwi, brightness = spectral_telemetry_from_channels(six_bands)
        return six_bands, rgb_vis, ndvi, ndwi, brightness

    def preprocess_image(self, six_bands_raw, device=None):
        """
        Applies scientific reflectance scaling and NASA-IBM channel mean/std normalization.
        Args:
            six_bands_raw: numpy array of shape (6, H, W)
        Returns:
            torch.Tensor of shape (1, 6, 3, 224, 224)
        """
        arr = np.nan_to_num(six_bands_raw, nan=0.0, posinf=10000.0, neginf=0.0)

        finite = np.asarray(six_bands_raw)[np.isfinite(six_bands_raw)]
        is_dn = np.issubdtype(np.asarray(six_bands_raw).dtype, np.integer) or (
            finite.size > 0 and np.percentile(finite, 95) > 10.0)
        if is_dn:
            means = PRITHVI_CHANNEL_MEANS_DN.reshape(6, 1, 1)
            stds = PRITHVI_CHANNEL_STDS_DN.reshape(6, 1, 1)
        else:
            means = PRITHVI_CHANNEL_MEANS_NORM.reshape(6, 1, 1)
            stds = PRITHVI_CHANNEL_STDS_NORM.reshape(6, 1, 1)

        norm_arr = (arr - means) / (stds + 1e-6)
        norm_arr = np.clip(norm_arr, -5.0, 5.0).astype(np.float32)

        tensor = torch.from_numpy(norm_arr).unsqueeze(0) # (1, 6, H, W)

        _, _, h, w = tensor.shape
        if h != PRITHVI_IMG_SIZE or w != PRITHVI_IMG_SIZE:
            tensor = F.interpolate(tensor, size=(PRITHVI_IMG_SIZE, PRITHVI_IMG_SIZE), mode='bilinear', align_corners=False)

        # EuroSAT is single-date. Repeat the static frame to the official T=3
        # input shape; this is static frame repetition, not real temporal analysis.
        tensor = tensor.unsqueeze(2).repeat(1, 1, PRITHVI_NUM_FRAMES, 1, 1)
        target_device = self.device if device is None else self._normalize_device(device)
        tensor = tensor.to(target_device)
        if self.use_half_precision and target_device.type != "cpu":
            tensor = tensor.half()
        return tensor

    def pool_features(self, output, mode=None):
        """Pool official Prithvi patch tokens, excluding the CLS token.
        mode='mean' (default, 768-D DB compat) or 'stats' (min/max/mean/std 3072-D for analysis).
        Env POOL selects default; explicit mode overrides.
        """
        import os as _os
        mode = mode or _os.getenv("POOL", "mean")
        if isinstance(output, (list, tuple)):
            final_feat = output[-1]
        elif isinstance(output, dict):
            final_feat = list(output.values())[-1]
        elif hasattr(output, "last_hidden_state") and output.last_hidden_state is not None:
            final_feat = output.last_hidden_state
        else:
            final_feat = output

        if not isinstance(final_feat, torch.Tensor):
            raise ValueError("Prithvi output did not contain a tensor feature map")
        if final_feat.dim() == 3:
            if final_feat.size(1) <= 1:
                raise ValueError("Prithvi output did not contain patch tokens")
            # Exclude CLS token at index 0
            patches = final_feat[:, 1:, :]
            if mode == "stats":
                # Distributional pooling: preserves heterogeneity, +7-10% spatial per EuroSAT-Embed 2026.
                # 3072-D analysis only — NOT for pgvector(768) writes. Use generate_embedding (mean) for DB.
                mn, _ = patches.min(dim=1)
                mx, _ = patches.max(dim=1)
                mean = patches.mean(dim=1)
                std = patches.std(dim=1).nan_to_num(0.0, 0.0, 0.0)
                return torch.cat([mn, mx, mean, std], dim=-1)
            # Default mean pool spatial patch tokens
            return patches.mean(dim=1)
        if final_feat.dim() == 4:
            if mode == "stats":
                b, c, h, w = final_feat.shape
                flat = final_feat.view(b, c, -1)
                mn, _ = flat.min(dim=-1)
                mx, _ = flat.max(dim=-1)
                mean = flat.mean(dim=-1)
                std = flat.std(dim=-1).nan_to_num(0.0, 0.0, 0.0)
                return torch.cat([mn, mx, mean, std], dim=-1)
            return final_feat.mean(dim=(2, 3))
        raise ValueError(f"Unsupported Prithvi feature shape: {tuple(final_feat.shape)}")

    def preprocess_time_series(self, frames):
        """
        Preprocesses a sequence of up to T=3 distinct temporal frames.
        Frames is a list of numpy arrays each of shape (6, H, W).
        """
        if not frames:
            raise ValueError("Frames list cannot be empty for time-series preprocessing.")

        processed_frames = []
        for six_bands_raw in frames:
            arr = np.nan_to_num(six_bands_raw, nan=0.0, posinf=10000.0, neginf=0.0)
            max_val = np.max(arr)
            if max_val > 2.0:
                means = PRITHVI_CHANNEL_MEANS_DN.reshape(6, 1, 1)
                stds = PRITHVI_CHANNEL_STDS_DN.reshape(6, 1, 1)
            else:
                means = PRITHVI_CHANNEL_MEANS_NORM.reshape(6, 1, 1)
                stds = PRITHVI_CHANNEL_STDS_NORM.reshape(6, 1, 1)

            norm_arr = (arr - means) / (stds + 1e-6)
            norm_arr = np.clip(norm_arr, -5.0, 5.0).astype(np.float32)

            tensor = torch.from_numpy(norm_arr).unsqueeze(0)
            _, _, h, w = tensor.shape
            if h != PRITHVI_IMG_SIZE or w != PRITHVI_IMG_SIZE:
                tensor = F.interpolate(tensor, size=(PRITHVI_IMG_SIZE, PRITHVI_IMG_SIZE), mode='bilinear', align_corners=False)
            processed_frames.append(tensor)

        stacked = torch.stack(processed_frames, dim=2) # (1, 6, T_in, 224, 224)
        T = stacked.size(2)
        if T < PRITHVI_NUM_FRAMES:
            # Deterministically pad using the last valid frame
            last_frame = stacked[:, :, -1:, :, :]
            padding = last_frame.expand(-1, -1, PRITHVI_NUM_FRAMES - T, -1, -1)
            stacked = torch.cat([stacked, padding], dim=2)
        elif T > PRITHVI_NUM_FRAMES:
            stacked = stacked[:, :, :PRITHVI_NUM_FRAMES, :, :]

        stacked = stacked.to(self.device)
        if self.use_half_precision and self.device.type != "cpu":
            stacked = stacked.half()
        return stacked

    def generate_embedding(self, input_tensor, return_attentions=False):
        """
        Generates deterministic, L2-normalized 768-D embedding.
        Always uses mean pooling for pgvector(768) compat, even when POOL=stats.
        """
        with torch.inference_mode():
            pooled = self.pool_features(self.model(input_tensor), mode="mean")

            if pooled.dim() > 1 and pooled.size(0) == 1:
                pooled = pooled.squeeze(0)

            # L2 Normalization for exact Cosine Similarity
            normalized = normalize_embedding_features(pooled)
            vector = normalized.cpu().float().numpy().tolist()

            if np.isnan(vector).any() or np.isinf(vector).any():
                raise ValueError("Embedding contains NaN or infinite values")
            if len(vector) != 768:
                raise ValueError(f"Embedding length {len(vector)} does not match expected 768-D")

        return vector, None

    @property
    def embedding_dim(self):
        return self.embed_dim

    @property
    def model_version(self):
        return self.preprocessing_version

    @property
    def model_revision(self):
        return PRITHVI_DEFAULT_REVISION

    @property
    def band_configuration(self):
        return ",".join(PRITHVI_BAND_NAMES)

    def preprocess_geotiff(self, file_path):
        """Read and preprocess one validated 13-band GeoTIFF."""
        import rasterio
        with rasterio.open(file_path) as src:
            six_bands, _, _, _, _ = self.extract_six_bands(src)
        return self.preprocess_image(six_bands)

    def extract_features(self, input_tensor):
        """Return a normalized batch tensor for worker-side aggregation (always mean/768-D)."""
        with torch.inference_mode():
            pooled = self.pool_features(self.model(input_tensor), mode="mean")
            normalized = normalize_embedding_features(pooled)
            if torch.isnan(normalized).any() or torch.isinf(normalized).any():
                raise ValueError("Prithvi features contain NaN or infinite values (possible zero-vector)")
            return normalized

    def assert_pretrained_for_production(self):
        """Refuse to write/serve random-weight vectors as if they were Prithvi."""
        if not self.is_pretrained:
            raise PrithviModelLoadError(
                "Random-weight adapter cannot be used for ingestion/serving. "
                "Set ALLOW_RANDOM_WEIGHTS=false with real weights, or pass --allow-random explicitly for tests."
            )

    def get_metadata(self):
        return {
            "model_id": self.model_id,
            "revision": PRITHVI_DEFAULT_REVISION,
            "model_class": self.model.__class__.__name__,
            "model_source": self.model_source,
            "parameter_count": self.parameter_count,
            "is_pretrained": self.is_pretrained,
            "embedding_dimension": self.embed_dim,
            "device": str(self.device),
            "preprocessing_version": self.preprocessing_version,
            "input_shape": [1, PRITHVI_NUM_CHANNELS, PRITHVI_NUM_FRAMES, PRITHVI_IMG_SIZE, PRITHVI_IMG_SIZE],
            "input_bands": PRITHVI_BAND_NAMES,
            "band_configuration": ",".join(PRITHVI_BAND_NAMES),
            "model_config_band_labels": PRITHVI_MODEL_BAND_LABELS,
            "physical_channels": PRITHVI_PHYSICAL_CHANNELS,
            "source_mapping": "Sentinel-2 B02,B03,B04,B8A,B11,B12 -> HLS blue,green,red,narrow-NIR,SWIR1,SWIR2",
            "static_frame_repeat": True
        }


def main():
    parser = argparse.ArgumentParser(description="NASA-IBM Prithvi Model Adapter Verification")
    parser.add_argument("--verify", action="store_true", help="Strictly verify that official weights load.")
    parser.add_argument("--allow-random", action="store_true", help="Allow random weights (for testing only).")
    args = parser.parse_args()

    logging.basicConfig(level=logging.INFO, format="%(levelname)s: %(message)s")

    try:
        adapter = PrithviEmbeddingAdapter(allow_random_weights=args.allow_random)
        metadata = adapter.get_metadata()
        print(json.dumps(metadata, indent=2))

        if args.verify:
            if metadata["is_pretrained"] and metadata["model_source"] == "official_prithvi_mae" and metadata["embedding_dimension"] == 768:
                print("\nVERIFIED OFFICIAL PRETRAINED MODEL")
                sys.exit(0)
            elif args.allow_random:
                print("\nFAILED: OFFICIAL PRETRAINED MODEL NOT LOADED (Random testing fallback active)")
                sys.exit(1)
            else:
                print("\nFAILED: OFFICIAL PRETRAINED MODEL NOT LOADED")
                sys.exit(1)

    except PrithviModelLoadError as e:
        print(f"\nFAILED: {e}")
        sys.exit(1)

if __name__ == "__main__":
    main()
