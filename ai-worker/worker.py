import os
import sys

# Ensure ai-worker directory is in sys.path
_current_dir = os.path.dirname(os.path.abspath(__file__))
if _current_dir not in sys.path:
    sys.path.insert(0, _current_dir)

import json
import logging
import time
import gc
import threading
import tempfile
import zipfile
import numpy as np
import pika
import rasterio
import torch
import torch.nn.functional as F
import cv2
from PIL import Image

from prithvi_adapter import (
    PrithviEmbeddingAdapter,
    PrithviModelLoadError,
    extract_canonical_s2_channels,
    normalize_embedding_features,
    spectral_telemetry_from_channels,
)

class JsonFormatter(logging.Formatter):
    def format(self, record):
        log_record = {
            "time": self.formatTime(record, self.datefmt),
            "level": record.levelname,
            "message": record.getMessage()
        }
        if hasattr(record, "metrics"):
            log_record["metrics"] = record.metrics
        if record.exc_info:
            log_record["exc_info"] = self.formatException(record.exc_info)
        return json.dumps(log_record, default=str)

logger = logging.getLogger("worker")
logger.setLevel(logging.INFO)
logger.handlers.clear()
handler = logging.StreamHandler(sys.stdout)
handler.setFormatter(JsonFormatter())
logger.addHandler(handler)
logger.propagate = False

# Asynchronous GPU Memory Flusher State for Mac Swap Prevention
last_activity_time = time.time()
cleanup_needed = False
cleanup_lock = threading.Lock()

def idle_cleanup_worker():
    global last_activity_time, cleanup_needed
    logger.info("Background lazy GPU memory flusher initialized.")
    while True:
        time.sleep(2)
        with cleanup_lock:
            if cleanup_needed and (time.time() - last_activity_time > 10):
                logger.info("Worker idle for 10s. Running lazy GPU cache cleanup...")
                try:
                    mps = getattr(torch, "mps", None)
                    if mps is not None and torch.backends.mps.is_available():
                        mps.empty_cache()
                    elif torch.cuda.is_available():
                        torch.cuda.empty_cache()
                    gc.collect()
                    cleanup_needed = False
                except Exception as e:
                    logger.error(f"Error during memory cleanup: {e}")

RABBITMQ_HOST = os.getenv('RABBITMQ_HOST', 'localhost')
RABBITMQ_PORT = int(os.getenv('RABBITMQ_PORT', '5672'))
RABBITMQ_USER = os.getenv('RABBITMQ_USER', 'guest')
RABBITMQ_PASS = os.getenv('RABBITMQ_PASS', 'guest')
INGEST_QUEUE = os.getenv('INGEST_QUEUE', 'image_ingestion_queue')
RESPONSE_QUEUE = os.getenv('RESPONSE_QUEUE', 'vector_response_queue')
STATUS_QUEUE = os.getenv('STATUS_QUEUE', 'vector_status_queue')
EXCHANGE = os.getenv('GEO_EXCHANGE', 'geo_exchange')
UPLOAD_DIR = os.getenv('UPLOAD_DIR', '/tmp/geo_ingest/')
MAX_TIF_FRAMES = int(os.getenv('MAX_TIF_FRAMES', '8'))
MAX_UPLOAD_BYTES = int(os.getenv('MAX_UPLOAD_BYTES', str(100 * 1024 * 1024)))

_adapter = None
_adapter_lock = threading.Lock()

def get_adapter():
    global _adapter
    if _adapter is None:
        with _adapter_lock:
            if _adapter is None:
                try:
                    mps_avail = getattr(torch.backends, "mps", None) is not None and torch.backends.mps.is_available()
                except Exception:
                    mps_avail = False
                device = 'mps' if mps_avail else ('cuda' if torch.cuda.is_available() else 'cpu')
                logger.info(f"Initializing NASA-IBM Prithvi Foundation Model Adapter on device: {device}...")
                _adapter = PrithviEmbeddingAdapter(device=device)
                # Fail-loud: a random-weight adapter must never serve vectors.
                # Tests construct adapters directly; the worker path always requires real weights.
                _adapter.assert_pretrained_for_production()
                logger.info(f"Prithvi Adapter successfully loaded. Architecture: {_adapter.model_source}, Embedding Dim: {_adapter.embedding_dim}")
    return _adapter

def compute_spectral_indices(image_path):
    with rasterio.open(image_path) as src:
        six = extract_canonical_s2_channels(src)
    return spectral_telemetry_from_channels(six)

def compute_mean_signature(image_path):
    with rasterio.open(image_path) as src:
        six = extract_canonical_s2_channels(src)
        means = []
        for arr in six:
            finite = arr[np.isfinite(arr)]
            means.append(float(finite.mean()) if finite.size else 0.0)
    return means

def _sanitize_task_id(task_id):
    import re
    s = str(task_id or "")
    if not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9_.-]{0,127}", s):
        raise ValueError(f"Invalid taskId: {s!r}")
    if ".." in s or "/" in s or "\\" in s:
        raise ValueError(f"Invalid taskId: {s!r}")
    return s

def create_query_preview(image_path, task_id):
    """Create a small RGB preview for the comparison lens from the uploaded GeoTIFF."""
    task_id = _sanitize_task_id(task_id)
    with rasterio.open(image_path) as src:
        if src.count < 4:
            raise ValueError(f"Expected at least four bands for query preview; received {src.count}")
        # Guard huge rasters: read downsampled overviews when available
        red = src.read(4, out_shape=(min(src.height, 1024), min(src.width, 1024))).astype(np.float32) if max(src.height, src.width) > 1024 else src.read(4).astype(np.float32)
        green = src.read(3, out_shape=(red.shape[0], red.shape[1])).astype(np.float32) if max(src.height, src.width) > 1024 else src.read(3).astype(np.float32)
        blue = src.read(2, out_shape=(red.shape[0], red.shape[1])).astype(np.float32) if max(src.height, src.width) > 1024 else src.read(2).astype(np.float32)

    channels = []
    for band in (red, green, blue):
        finite = band[np.isfinite(band)]
        if finite.size == 0:
            channels.append(np.zeros_like(band, dtype=np.uint8))
            continue
        try:
            low, high = np.nanpercentile(band, (2, 98))
        except Exception:
            low, high = float(np.nanmin(band)), float(np.nanmax(band))
        if not np.isfinite(low) or not np.isfinite(high) or high <= low:
            channels.append(np.zeros_like(band, dtype=np.uint8))
        else:
            channels.append((np.clip((band - low) / (high - low), 0, 1) * 255).astype(np.uint8))

    preview = np.transpose(np.stack(channels, axis=0), (1, 2, 0))
    os.makedirs(UPLOAD_DIR, exist_ok=True)
    Image.fromarray(preview).save(os.path.join(UPLOAD_DIR, f"{task_id}_query.png"), format='PNG')

def extract_safe_time_series_zip(zip_path, extract_to_dir):
    from safe_zip import extract_zip
    extract_zip(zip_path, extract_to_dir, max_entries=64, max_bytes=1024 * 1024 * 1024)

    tif_files = []
    for root, _, files in os.walk(extract_to_dir):
        for f in files:
            if f.lower().endswith(('.tif', '.tiff')) and not f.startswith('._'):
                tif_files.append(os.path.join(root, f))

    tif_files.sort(key=lambda path: (_frame_date_or_none(os.path.basename(path)) is None,
                                     _frame_date_or_none(os.path.basename(path)) or "", path))
    if not tif_files:
        raise ValueError("ZIP archive contains no valid .tif or .tiff GeoTIFF files")
    if len(tif_files) > MAX_TIF_FRAMES:
        raise ValueError(f"ZIP contains {len(tif_files)} frames; max is {MAX_TIF_FRAMES} (set MAX_TIF_FRAMES)")
    return tif_files

def _frame_date_or_none(filename):
    """Read a calendar date prefix; missing or invalid dates remain unknown."""
    import re
    import datetime
    match = re.match(r"^(\d{8}|\d{4}-\d{2}-\d{2})(?:[_\-.]|$)", filename)
    if match is None:
        return None
    try:
        raw = match.group(1)
        return datetime.datetime.strptime(raw, "%Y%m%d" if len(raw) == 8 else "%Y-%m-%d").date().isoformat()
    except ValueError:
        return None


def _read_six_bands(adapter, tif_path):
    import rasterio
    with rasterio.open(tif_path) as src:
        six, _, _, _, _ = adapter.extract_six_bands(src)
    return six


def build_temporal_block(adapter, tif_files, precomputed_features=None, precomputed_six=None):
    """Phase 3: per-frame vectors + joint stack + ordered dates.

    Ranking vector stays the legacy mean-of-frames (back-compat); this block
    carries the real temporal representation alongside it. single-frame ZIPs
    report mode single-frame (no fake sequence). 2-frame stacks are last-frame
    padded by preprocess_time_series — reported, not hidden.
    """
    dated = [(_frame_date_or_none(os.path.basename(p)), p) for p in tif_files]
    use_precomputed_feat = precomputed_features is not None and len(precomputed_features) == len(tif_files)
    use_precomputed_six = precomputed_six is not None and len(precomputed_six) == len(tif_files)
    frame_vecs, six_list, dates = [], [], []
    for idx, (d, p) in enumerate(dated):
        six = precomputed_six[idx] if use_precomputed_six else _read_six_bands(adapter, p)
        if use_precomputed_feat:
            feat = precomputed_features[idx]
        else:
            tensor = adapter.preprocess_image(six) if use_precomputed_six else adapter.preprocess_geotiff(p)
            feat = adapter.extract_features(tensor)
        frame_vecs.append(feat.squeeze().tolist())
        six_list.append(six)
        dates.append(d)
    block = {
        "mode": "single-frame" if len(tif_files) == 1 else "mean-of-frames-legacy",
        "numFrames": len(tif_files),
        "dates": dates,
        "frameVectors": frame_vecs,
        "stackVector": None,
        "stackPadded": False,
        "stackTruncated": len(tif_files) > 3,
        "stackFrameDates": dates[:3],
        "ordering": "chronological" if all(dates) else "dated-first-then-filename",
    }
    if len(tif_files) >= 2:
        stacked = adapter.preprocess_time_series(six_list)
        with torch.inference_mode():
            pooled = adapter.pool_features(adapter.model(stacked), mode="mean")
            normed = normalize_embedding_features(pooled)
            block["stackVector"] = normed.squeeze().tolist()
        block["stackPadded"] = len(tif_files) < 3
    return block


def build_response_payload(task_id, vector_list, ndvi, ndwi, brightness,
                           spectral_signature, adapter, temporal=None, dispatched_at=None, completed_at=None):
    """Pure payload builder (E3): preprocessing provenance travels with the
    vector so the backend ledger can record HOW each number was produced.
    Extra keys are ignored by older backends (@JsonIgnoreProperties)."""
    vec_arr = np.asarray(vector_list, dtype=np.float32)
    if vec_arr.shape != (768,) or not np.all(np.isfinite(vec_arr)):
        raise ValueError("Generated embedding is not a finite 768-D vector")
    device = getattr(adapter, "device", "unknown")
    payload = {
        "taskId": task_id,
        "vector": [float(x) for x in vector_list],
        "ndvi": float(ndvi),
        "ndwi": float(ndwi),
        "brightness": float(brightness),
        "spectralSignature": [float(x) for x in spectral_signature],
        "modelId": adapter.model_id,
        "modelVersion": adapter.model_version,
        "modelRevision": adapter.model_revision,
        "bandConfiguration": adapter.band_configuration,
        "embeddingDim": adapter.embedding_dim,
        "isPretrained": adapter.is_pretrained,
        "pooling": "mean-excl-cls",
        "normalization": "reflectance-dn",
        "device": str(device),
        "dispatchedAt": int(dispatched_at if dispatched_at is not None else time.time() * 1000),
        "embeddingCompletedAt": int(completed_at if completed_at is not None else time.time() * 1000)
    }
    if temporal is not None:
        payload["temporal"] = temporal
    return payload


def callback(ch, method, properties, body):
    t_start = time.time()

    try:
        if isinstance(body, bytes):
            body = body.decode('utf-8')
        data = json.loads(body)
        if isinstance(data, str):
            data = json.loads(data)

        task_id = _sanitize_task_id(data.get('taskId'))
        file_path = data.get('filePath')

        logger.info(f"Received task: {task_id}")

        # Step 1: Optical Ingestion & Radiometric Prep
        t_before_prep = time.time()
        emit_status(ch, task_id, "OPTICAL_INGESTION", "Optical Ingestion & Radiometric Prep", "Reading 6 Sentinel-2 HLS spectral channels (B02, B03, B04, B8A, B11, B12)")

        if not isinstance(file_path, str) or not file_path:
            raise ValueError("Missing filePath in task payload")
        # Constrain to upload dir or /tmp: realpath + commonpath (symlink-aware).
        # abspath+startswith is bypassable via /tmp->/private/tmp and prefix tricks.
        upload_base = os.path.realpath(UPLOAD_DIR)
        tmp_base = os.path.realpath(tempfile.gettempdir())
        abs_path = os.path.realpath(file_path)
        if os.path.commonpath([abs_path, upload_base]) != upload_base \
                and os.path.commonpath([abs_path, tmp_base]) != tmp_base:
            raise ValueError(f"filePath outside allowed upload dir: {file_path}")
        if not os.path.isfile(abs_path):
            raise FileNotFoundError(f"Uploaded file not found at path: {file_path}")
        if os.path.getsize(abs_path) > MAX_UPLOAD_BYTES:
            raise ValueError(f"File exceeds {MAX_UPLOAD_BYTES} bytes limit")
        if not abs_path.lower().endswith(('.tif', '.tiff', '.zip')):
            raise ValueError("Only .tif/.tiff/.zip payloads are supported")
        file_path = abs_path

        adapter = get_adapter()

        logger.info(f"Preprocessing file: {file_path}")

        if file_path.lower().endswith('.zip'):
            with tempfile.TemporaryDirectory() as tmpdir:
                tif_files = extract_safe_time_series_zip(file_path, tmpdir)
                logger.info(f"Extracted {len(tif_files)} temporal frames from ZIP archive.")
                create_query_preview(tif_files[0], task_id)

                six_list = [_read_six_bands(adapter, tif_f) for tif_f in tif_files]
                ndvi, ndwi, brightness = spectral_telemetry_from_channels(six_list[0])
                spectral_signature = []
                for arr in six_list[0]:
                    finite = arr[np.isfinite(arr)]
                    spectral_signature.append(float(finite.mean()) if finite.size else 0.0)
                t_after_prep = time.time()

                t_before_infer = time.time()
                features_list = []
                for six in six_list:
                    tensor = adapter.preprocess_image(six)
                    feat = adapter.extract_features(tensor)
                    features_list.append(feat)

                combined_feat = torch.stack(features_list).mean(dim=0)
                combined_feat = normalize_embedding_features(combined_feat)
                vector_list = combined_feat.squeeze().tolist()

                # temporal block travels alongside the legacy ranking
                # vector (unchanged). Per-frame vecs + joint stack + dates.
                try:
                    temporal_block = build_temporal_block(
                        adapter,
                        tif_files,
                        precomputed_features=features_list,
                        precomputed_six=six_list,
                    )
                except Exception as e:
                    logger.warning(f"Temporal block failed (ranking vector unaffected): {e}")
                    temporal_block = {"mode": "unavailable", "reason": str(e)[:200]}
                t_after_infer = time.time()
        else:
            temporal_block = None
            create_query_preview(file_path, task_id)
            tensor = adapter.preprocess_geotiff(file_path)
            ndvi, ndwi, brightness = compute_spectral_indices(file_path)
            spectral_signature = compute_mean_signature(file_path)

            t_after_prep = time.time()

            # Step 2: 3D ViT Patch Embedding
            emit_status(ch, task_id, "PATCH_EMBEDDING", "3D ViT Patch Embedding & Linear Projection", "Decomposing 224x224 spectral array into 196 spatial tokens")

            # Step 3: Prithvi Encoder Transformer Forward Pass
            t_before_infer = time.time()
            emit_status(ch, task_id, "TRANSFORMER_FORWARD", "NASA-IBM Prithvi Transformer Forward Pass", "Executing 12-layer Multi-Head Self-Attention across 768-D latent space")

            features = adapter.extract_features(tensor)
            t_after_infer = time.time()
            vector_list = features.squeeze().tolist()

        # Step 4: Token Pooling & L2 Normalization
        emit_status(ch, task_id, "MEAN_POOLING", "Spatial Mean Pooling & L2 Normalization", "Averaging patch tokens (excluding CLS) and projecting to unit hypersphere")

        # Step 5: Explainability Heatmap (XAI)
        emit_status(ch, task_id, "ATTENTION_HEATMAP", "Prithvi Multi-Band Explainability Engine", "Extracting multi-spectral false-color and spectral response profile")

        logger.info("Official Prithvi backbone does not expose attention maps in this configuration. XAI heatmap skipped.")

        # Validate vector has no NaN/Inf before publish (fail-loud, don't poison pgvector).
        # Provenance travels in the payload via build_response_payload (E3).
        response_payload = build_response_payload(
            task_id, vector_list, ndvi, ndwi, brightness, spectral_signature, adapter,
            temporal=temporal_block if file_path.lower().endswith('.zip') else None,
            dispatched_at=data.get('dispatchedAt') or int(t_start * 1000),
            completed_at=int(t_after_infer * 1000))

        # Step 6: Dispatch Vector Response with complete provenance metadata
        t_before_pub = time.time()

        ch.basic_publish(
            exchange=EXCHANGE,
            routing_key='ai.response',
            body=json.dumps(response_payload),
            properties=pika.BasicProperties(
                delivery_mode=2,
                content_type='application/json'
            )
        )
        t_after_pub = time.time()

        logger.info(f"Successfully processed and published Prithvi vector for task: {task_id}")

        ch.basic_ack(delivery_tag=method.delivery_tag)

        global last_activity_time, cleanup_needed
        with cleanup_lock:
            last_activity_time = time.time()
            cleanup_needed = True

        t_end = time.time()

        metrics = {
            "task_id": task_id,
            "prep_ms": (t_after_prep - t_before_prep) * 1000,
            "infer_ms": (t_after_infer - t_before_infer) * 1000,
            "pub_ms": (t_after_pub - t_before_pub) * 1000,
            "total_ms": (t_end - t_start) * 1000
        }
        logger.info(f"Task {task_id} completed successfully.", extra={"metrics": metrics})

    except Exception as e:
        # Log with traceback for real debugging (JsonFormatter drops exc_info otherwise)
        import traceback
        logger.error(f"Error processing message: {str(e)}\n{traceback.format_exc()}")
        try:
            ch.basic_reject(delivery_tag=method.delivery_tag, requeue=False)
        except Exception:
            pass

class ThreadsafeChannel:
    def __init__(self, channel):
        self.channel = channel

    def _invoke(self, name, **kwargs):
        from concurrent.futures import Future
        done = Future()
        def perform():
            try:
                done.set_result(getattr(self.channel, name)(**kwargs))
            except Exception as exc:
                done.set_exception(exc)
        self.channel.connection.add_callback_threadsafe(perform)
        return done.result(timeout=30)

    def basic_publish(self, **kwargs):
        return self._invoke("basic_publish", **kwargs)

    def basic_ack(self, **kwargs):
        return self._invoke("basic_ack", **kwargs)

    def basic_reject(self, **kwargs):
        return self._invoke("basic_reject", **kwargs)


def emit_status(ch, task_id, status_code, name, desc):
    try:
        status_payload = {
            "taskId": task_id,
            "status": status_code,
            "name": name,
            "desc": desc
        }
        ch.basic_publish(
            exchange=EXCHANGE,
            routing_key='ai.status',
            body=json.dumps(status_payload),
            properties=pika.BasicProperties(
                delivery_mode=2,
                content_type='application/json'
            )
        )
    except Exception as e:
        logger.error(f"Failed to emit status {status_code}: {e}")

def main():
    flusher_thread = threading.Thread(target=idle_cleanup_worker, daemon=True)
    flusher_thread.start()

    # Start Neural NLP Copilot Server on port 5001
    try:
        from nlp_service import start_nlp_server
        start_nlp_server(background=True)
    except Exception as e:
        logger.warning(f"Could not start Neural NLP HTTP server: {e}")

    adapter = get_adapter()

    credentials = pika.PlainCredentials(RABBITMQ_USER, RABBITMQ_PASS)
    params = pika.ConnectionParameters(
        host=RABBITMQ_HOST, port=RABBITMQ_PORT, credentials=credentials,
        heartbeat=30, blocked_connection_timeout=60,
        connection_attempts=12, retry_delay=5,
    )
    connection = pika.BlockingConnection(params)
    channel = connection.channel()

    # Declare DLQ queue itself so dead-lettered messages are retained, not dropped
    channel.queue_declare(queue='image_ingestion_dlq', durable=True)
    channel.queue_declare(queue=INGEST_QUEUE, durable=True, arguments={
        "x-dead-letter-exchange": "",
        "x-dead-letter-routing-key": "image_ingestion_dlq"
    })

    channel.basic_qos(prefetch_count=1)
    from concurrent.futures import ThreadPoolExecutor
    inference = ThreadPoolExecutor(max_workers=1, thread_name_prefix="inference")
    def dispatch(ch, method, properties, body):
        inference.submit(callback, ThreadsafeChannel(ch), method, properties, body)
    channel.basic_consume(queue=INGEST_QUEUE, on_message_callback=dispatch)

    logger.info(f'Prithvi AI Worker initialized with {adapter.model_id}. Waiting for tasks...')
    sys.stdout.flush()
    try:
        channel.start_consuming()
    finally:
        inference.shutdown(wait=False, cancel_futures=True)
        if connection.is_open:
            connection.close()

if __name__ == '__main__':
    main()
