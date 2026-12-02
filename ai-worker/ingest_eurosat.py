import os
import sys
import zipfile
import uuid
import time
import json
import argparse
import logging
import hashlib
import numpy as np
import torch
from torch.utils.data import Dataset, DataLoader
from torch.utils.data._utils.collate import default_collate
import rasterio
from PIL import Image
import psycopg2
import psycopg2.extras

from prithvi_adapter import PrithviEmbeddingAdapter, PrithviModelLoadError, normalize_embedding_features

logging.basicConfig(level=logging.INFO, format="%(asctime)s [%(levelname)s] %(message)s")
logger = logging.getLogger(__name__)

DATA_DIR = os.getenv("DATA_DIR", "./data")
ZIP_PATH = os.getenv("ZIP_PATH", "./EuroSAT_MS.zip")
EXTRACT_DIR = os.path.join(DATA_DIR, "eurosat")
WEB_DIR = os.path.join(EXTRACT_DIR, "web")
INGEST_ADVISORY_LOCK = 0x4555524F534154

# EuroSAT 10 Classes with synthetic demographic anchor coordinates
CLASS_COORDINATES = {
    "AnnualCrop": (48.8566, 2.3522),       # France (Paris Basin)
    "Forest": (47.5162, 14.5501),          # Austria (Alps)
    "HerbaceousVegetation": (41.8719, 12.5674), # Italy (Rome countryside)
    "Highway": (51.1657, 10.4515),         # Germany (Autobahn)
    "Industrial": (52.5200, 13.4050),      # Germany (Berlin Industrial)
    "Pasture": (53.4808, -2.2426),         # UK (Manchester Rural)
    "PermanentCrop": (39.3999, -8.2245),   # Portugal (Olive/Vineyard)
    "Residential": (50.8503, 4.3517),      # Belgium (Brussels)
    "River": (50.1109, 8.6821),            # Germany (Rhine/Main)
    "SeaLake": (46.2044, 6.1432)           # Switzerland (Lake Geneva)
}

class EuroSATDataset(Dataset):
    def __init__(self, root_dir, adapter, limit=None, resume_set=None):
        self.samples = []
        self.adapter = adapter
        self.failed_files = []
        self.attempted = 0

        # Read only the ten immediate EuroSAT class folders. Walking DATA_DIR
        # recursively pulled unrelated imagery into the benchmark index.
        found = []
        for category in sorted(CLASS_COORDINATES):
            class_dir = os.path.join(root_dir, category)
            if not os.path.isdir(class_dir):
                continue
            for file in sorted(os.listdir(class_dir)):
                if not file.lower().endswith((".tif", ".tiff")):
                    continue
                rel_id = f"{category}/{file}"
                rel_key = f"{category}/{os.path.splitext(file)[0]}"
                if resume_set and (rel_id in resume_set or rel_key in resume_set):
                    continue
                found.append((os.path.join(class_dir, file), category))

        if limit:
            self.samples = found[:limit]
        else:
            self.samples = found

        logger.info(f"Loaded {len(self.samples)} images for processing (total candidate files: {len(found)}).")

    def __len__(self):
        return len(self.samples)

    def __getitem__(self, idx):
        file_path, category = self.samples[idx]
        self.attempted += 1
        try:
            with rasterio.open(file_path) as src:
                six_bands, rgb_vis, ndvi, ndwi, brightness = self.adapter.extract_six_bands(src)
                # Keep decode/resampling on CPU and move one complete batch to
                # the accelerator. Per-image MPS transfers serialize this path.
                input_tensor = self.adapter.preprocess_image(six_bands, device="cpu").squeeze(0) # (6, 3, 224, 224)

                # Normalize RGB for thumbnail PNG (0-1)
                norm_rgb = np.zeros_like(rgb_vis, dtype=np.float32)
                for i in range(rgb_vis.shape[0]):
                    band = rgb_vis[i]
                    p2, p98 = np.percentile(band, (2, 98))
                    if p98 - p2 == 0:
                        norm_rgb[i] = 0
                    else:
                        norm_rgb[i] = np.clip((band - p2) / (p98 - p2), 0, 1)

                if brightness > 10000: brightness = 10000.0
                return input_tensor, file_path, category, norm_rgb, ndvi, ndwi, brightness
        except Exception as e:
            logger.error(f"Error reading file {file_path}: {e}")
            self.failed_files.append({"file": file_path, "error": str(e)})
            return None


def collate_valid_samples(batch):
    """Drop corrupt GeoTIFFs while allowing the remaining batch to commit."""
    valid_samples = [sample for sample in batch if sample is not None]
    return default_collate(valid_samples) if valid_samples else None

def create_png_thumbnail(norm_arr, out_path):
    arr_255 = (norm_arr * 255).astype(np.uint8)
    arr_hwc = np.transpose(arr_255, (1, 2, 0))
    img = Image.fromarray(arr_hwc)
    os.makedirs(os.path.dirname(out_path), exist_ok=True)
    img.save(out_path, format="PNG")

def extract_zip_safely(zip_path, extract_dir, max_entries=35000, max_uncompressed_bytes=4 * 1024 * 1024 * 1024):
    """Extract the dataset using the same streaming guards as time-series uploads."""
    from safe_zip import extract_zip
    extract_zip(zip_path, extract_dir, max_entries=max_entries, max_bytes=max_uncompressed_bytes)

def is_eurosat_root(path):
    """Require all ten EuroSAT classes before accepting a data directory."""
    if not os.path.isdir(path):
        return False
    for category in CLASS_COORDINATES:
        class_dir = os.path.join(path, category)
        if not os.path.isdir(class_dir):
            return False
        if not any(name.lower().endswith((".tif", ".tiff")) for name in os.listdir(class_dir)):
            return False
    return True

def deterministic_coordinates(category, filename):
    """Return stable display coordinates for EuroSAT's non-geolocated patches."""
    base_lat, base_lon = CLASS_COORDINATES.get(category, (48.8566, 2.3522))
    digest = hashlib.sha256(f"{category}/{filename}".encode("utf-8")).digest()
    lat_offset = (int.from_bytes(digest[:8], "big") / 2**64 - 0.5) * 0.01
    lon_offset = (int.from_bytes(digest[8:16], "big") / 2**64 - 0.5) * 0.01
    return base_lat + lat_offset, base_lon + lon_offset

def process_batch(adapter, tensors, file_paths, categories, norm_arrays, ndvis, ndwis, brightnesses, data_rows, write_thumbnails=True):
    tensors = tensors.to(adapter.device)
    if adapter.use_half_precision and adapter.device.type != "cpu":
        tensors = tensors.half()

    with torch.inference_mode():
        # Force mean pooling: POOL=stats yields 3072-D and would corrupt pgvector(768).
        normalized = normalize_embedding_features(adapter.pool_features(adapter.model(tensors), mode="mean"))
        if normalized.shape[-1] != 768:
            raise ValueError(f"Refusing ingest: embedding dim {normalized.shape[-1]} != 768 (POOL must be mean)")
        vectors = normalized.cpu().float().numpy()

    for i in range(len(file_paths)):
        file_path = file_paths[i]
        category = categories[i]
        norm_arr = norm_arrays[i].numpy()
        ndvi_val = float(ndvis[i])
        ndwi_val = float(ndwis[i])
        brightness_val = float(brightnesses[i])
        vector = vectors[i].tolist()

        filename_only = os.path.basename(file_path)
        png_name = os.path.splitext(filename_only)[0] + ".png"
        png_path = os.path.join(WEB_DIR, category, png_name)
        if write_thumbnails and not os.path.isfile(png_path):
            create_png_thumbnail(norm_arr, png_path)

        relative_db_path = f"{category}/{png_name}"
        jitter_lat, jitter_lon = deterministic_coordinates(category, filename_only)

        # Generate deterministic UUIDv5 based on relative filepath to ensure idempotent re-ingestion
        record_id = str(uuid.uuid5(uuid.NAMESPACE_URL, f"eurosat://{category}/{filename_only}"))
        vector_str = "[" + ",".join(f"{x:.6f}" for x in vector) + "]"

        data_rows.append((
            record_id,
            relative_db_path,
            jitter_lat,
            jitter_lon,
            category,
            ndvi_val,
            ndwi_val,
            brightness_val,
            vector_str,
            adapter.model_id,
            adapter.preprocessing_version,
            adapter.embed_dim,
            adapter.get_metadata()["revision"],
            adapter.get_metadata()["band_configuration"]
        ))

def checkpoint_metadata(adapter):
    metadata = adapter.get_metadata()
    return {
        "model_id": metadata["model_id"],
        "revision": metadata["revision"],
        "preprocessing_version": metadata["preprocessing_version"],
        "embedding_dimension": metadata["embedding_dimension"],
        "band_configuration": metadata["band_configuration"],
    }

def write_checkpoint(checkpoint_file, adapter, ingested_files):
    """Atomically record only rows that have already committed to PostgreSQL."""
    payload = {
        "metadata": checkpoint_metadata(adapter),
        "ingested_files": sorted(ingested_files),
        "timestamp": time.time(),
    }
    os.makedirs(os.path.dirname(checkpoint_file) or ".", exist_ok=True)
    temp_file = f"{checkpoint_file}.tmp"
    with open(temp_file, "w", encoding="utf-8") as handle:
        json.dump(payload, handle)
    os.replace(temp_file, checkpoint_file)

def persist_rows(connection, rows):
    """Commit a single idempotent ingestion batch and roll it back on failure."""
    if not rows:
        return
    insert_query = """
    INSERT INTO tactical_terrain (
        id, filename, latitude, longitude, terrain_class,
        ndvi, ndwi, brightness, embedding, embedding_model, embedding_version,
        embedding_dimension, model_revision, band_configuration
    ) VALUES %s
    ON CONFLICT (id) DO UPDATE SET
        filename = EXCLUDED.filename,
        latitude = EXCLUDED.latitude,
        longitude = EXCLUDED.longitude,
        terrain_class = EXCLUDED.terrain_class,
        ndvi = EXCLUDED.ndvi,
        ndwi = EXCLUDED.ndwi,
        brightness = EXCLUDED.brightness,
        embedding = EXCLUDED.embedding,
        embedding_model = EXCLUDED.embedding_model,
        embedding_version = EXCLUDED.embedding_version,
        embedding_dimension = EXCLUDED.embedding_dimension,
        model_revision = EXCLUDED.model_revision,
        band_configuration = EXCLUDED.band_configuration,
        ingested_at = CURRENT_TIMESTAMP;
    """
    try:
        with connection.cursor() as cursor:
            psycopg2.extras.execute_values(cursor, insert_query, rows, page_size=min(500, len(rows)))
        connection.commit()
    except Exception:
        connection.rollback()
        raise

def indexed_source_files(connection, adapter):
    """Return EuroSAT paths already present with the active embedding contract."""
    metadata = adapter.get_metadata()
    with connection.cursor() as cursor:
        cursor.execute(
            """SELECT filename FROM tactical_terrain
               WHERE embedding IS NOT NULL
                 AND embedding_model = %s
                 AND embedding_version = %s
                 AND model_revision = %s
                 AND embedding_dimension = %s
                 AND band_configuration = %s""",
            (
                metadata["model_id"],
                metadata["preprocessing_version"],
                metadata["revision"],
                metadata["embedding_dimension"],
                metadata["band_configuration"],
            ),
        )
        rows = cursor.fetchall()
    indexed = set()
    for (filename,) in rows:
        category, _, preview = str(filename).partition("/")
        stem = os.path.splitext(preview)[0]
        indexed.add(f"{category}/{stem}")
    return indexed

def main():
    parser = argparse.ArgumentParser(description="NASA-IBM Prithvi EuroSAT Dataset Ingestion Engine")
    parser.add_argument("--dry-run", action="store_true", help="Run sample verification without writing to DB")
    parser.add_argument("--limit", type=int, default=None, help="Limit number of images to ingest")
    parser.add_argument("--batch-size", type=int, default=32, help="Batch size for model inference")
    parser.add_argument("--checkpoint-every", type=int, default=256, help="Persist the resume checkpoint after this many additional committed files")
    parser.add_argument("--resume", action="store_true", help="Resume only rows committed under the same model provenance")
    parser.add_argument("--full-reindex", action="store_true", help="Regenerate every EuroSAT embedding and ignore any checkpoint")
    parser.add_argument("--checkpoint-file", default=None, help="Optional persistent checkpoint file path")
    parser.add_argument("--failure-report", default="ingest_failures.json", help="Path to save failed file report")
    parser.add_argument("--allow-random", action="store_true", help="Allow random weights for testing")
    args = parser.parse_args()

    if args.resume and args.full_reindex:
        parser.error("--resume and --full-reindex cannot be used together")
    if args.limit is not None and args.limit < 1:
        parser.error("--limit must be at least 1")
    if args.batch_size < 1:
        parser.error("--batch-size must be at least 1")
    if args.checkpoint_every < 1:
        parser.error("--checkpoint-every must be at least 1")

    if args.dry_run and not args.limit:
        args.limit = 10

    global EXTRACT_DIR, WEB_DIR
    data_root = os.getenv("DATA_DIR", "./data")
    candidate_dirs = [
        os.path.join(data_root, "eurosat", "EuroSAT_MS"),
        os.path.join(data_root, "EuroSAT_MS"),
        os.path.join("data", "eurosat", "EuroSAT_MS"),
        os.path.join("..", "data", "eurosat", "EuroSAT_MS"),
        data_root,
    ]

    resolved_extract_dir = None
    seen_candidates = set()
    for cdir in candidate_dirs:
        normalized = os.path.abspath(cdir) if cdir else ""
        if normalized and normalized not in seen_candidates and is_eurosat_root(normalized):
            resolved_extract_dir = normalized
            break
        seen_candidates.add(normalized)

    if not resolved_extract_dir and os.path.exists(ZIP_PATH):
        logger.info(f"Extracting {ZIP_PATH} to {EXTRACT_DIR}...")
        extract_zip_safely(ZIP_PATH, EXTRACT_DIR)
        nested_root = os.path.join(EXTRACT_DIR, "EuroSAT_MS")
        resolved_extract_dir = nested_root if is_eurosat_root(nested_root) else EXTRACT_DIR
        if not is_eurosat_root(resolved_extract_dir):
            resolved_extract_dir = None

    if not resolved_extract_dir:
        logger.error(f"EuroSAT dataset not found at {ZIP_PATH} or candidate directories: {candidate_dirs}")
        sys.exit(1)

    EXTRACT_DIR = resolved_extract_dir
    WEB_DIR = os.path.join(EXTRACT_DIR, "web")

    try:
        adapter = PrithviEmbeddingAdapter(allow_random_weights=args.allow_random)
        logger.info(f"Initialized Prithvi Model Adapter for ingestion: {adapter.model_id}")
        if not adapter.is_pretrained and not args.allow_random:
            logger.critical("FATAL: adapter has random weights but --allow-random was not given. Refusing to poison index.")
            sys.exit(1)
        if not adapter.is_pretrained and not args.dry_run:
            logger.critical("FATAL: random weights require --dry-run or explicit test intent. Refusing DB write.")
            sys.exit(1)
    except PrithviModelLoadError as e:
        logger.critical(f"FATAL: {e}")
        sys.exit(1)

    checkpoint_file = args.checkpoint_file or os.path.join(EXTRACT_DIR, ".prithvi_eurosat_ingestion_checkpoint.json")

    if args.full_reindex and os.path.exists(checkpoint_file):
        logger.info("Flag --full-reindex supplied: removing previous checkpoint.")
        try:
            os.remove(checkpoint_file)
        except OSError:
            pass

    resume_set = set()
    if args.resume and os.path.exists(checkpoint_file):
        try:
            with open(checkpoint_file, "r", encoding="utf-8") as f:
                checkpoint_data = json.load(f)
            if checkpoint_data.get("metadata") != checkpoint_metadata(adapter):
                raise ValueError("checkpoint provenance does not match the active pinned Prithvi configuration")
            resume_set = set(checkpoint_data.get("ingested_files", []))
            logger.info(f"Resuming ingestion: {len(resume_set)} files already completed in checkpoint.")
        except Exception as e:
            logger.critical(f"Cannot safely resume from {checkpoint_file}: {e}")
            sys.exit(1)

    connection = None
    if not args.dry_run:
        db_url = os.getenv("DATABASE_URL", "postgresql://postgres:postgres@localhost:5432/postgres")
        logger.info("Connecting to PostgreSQL for transactional batch ingestion...")
        try:
            connection = psycopg2.connect(db_url)
        except Exception as exc:
            logger.critical(f"Unable to connect to PostgreSQL: {exc}")
            sys.exit(1)
        try:
            with connection.cursor() as cursor:
                cursor.execute("SELECT pg_try_advisory_lock(%s)", (INGEST_ADVISORY_LOCK,))
                acquired = bool(cursor.fetchone()[0])
            if not acquired:
                connection.close()
                logger.critical("Another EuroSAT Prithvi ingestion process is already running; refusing a duplicate index job.")
                sys.exit(2)
        except Exception as exc:
            connection.close()
            logger.critical("Unable to acquire the EuroSAT ingestion lock: %s", exc)
            sys.exit(1)
        if args.resume:
            try:
                database_files = indexed_source_files(connection, adapter)
                if database_files:
                    logger.info("Resume found %s already indexed files in PostgreSQL.", len(database_files))
                resume_set.update(database_files)
            except Exception as exc:
                connection.close()
                logger.critical("Unable to inspect the existing EuroSAT index: %s", exc)
                sys.exit(1)

    dataset = EuroSATDataset(EXTRACT_DIR, adapter=adapter, limit=args.limit, resume_set=resume_set)
    if len(dataset) == 0:
        if connection is not None:
            connection.close()
        logger.info("No new EuroSAT GeoTIFFs to process. Ingestion complete.")
        return

    dataloader = DataLoader(dataset, batch_size=args.batch_size, shuffle=False, num_workers=0, collate_fn=collate_valid_samples)
    start_time = time.time()
    processed = 0
    committed = 0
    total = len(dataset)
    ingested_files = set(resume_set)
    last_checkpoint_count = len(ingested_files)

    logger.info(f"Starting ingestion of {total} images (batch size {args.batch_size})...")

    try:
        for batch in dataloader:
            if batch is None:
                continue
            tensors, file_paths, categories, norm_arrays, ndvis, ndwis, brightnesses = batch
            data_rows = []
            process_batch(
                adapter, tensors, file_paths, categories, norm_arrays, ndvis, ndwis, brightnesses,
                data_rows, write_thumbnails=not args.dry_run,
            )
            processed = dataset.attempted

            if args.dry_run:
                committed += len(data_rows)
            else:
                persist_rows(connection, data_rows)
                committed += len(data_rows)
                ingested_files.update(f"{cat}/{os.path.basename(fp)}" for fp, cat in zip(file_paths, categories))
                if len(ingested_files) - last_checkpoint_count >= args.checkpoint_every:
                    write_checkpoint(checkpoint_file, adapter, ingested_files)
                    last_checkpoint_count = len(ingested_files)

            elapsed = time.time() - start_time
            rate = processed / elapsed if elapsed > 0 else 0
            logger.info(
                "Progress: %s/%s (%.1f%%) | committed=%s | failed=%s | %.1f img/s",
                processed, total, processed / total * 100, committed, len(dataset.failed_files), rate,
            )
    except Exception as exc:
        logger.exception("Ingestion halted. Previously committed batches remain safe; rerun with --resume: %s", exc)
        sys.exit(1)
    finally:
        if connection is not None:
            connection.close()
        if dataset.failed_files:
            with open(args.failure_report, "w", encoding="utf-8") as f:
                json.dump(dataset.failed_files, f, indent=2)
            logger.warning(f"Saved {len(dataset.failed_files)} failure records to {args.failure_report}")

    if args.dry_run:
        logger.info("[DRY RUN COMPLETE] Successfully embedded %s samples; %s failed input validation.", committed, len(dataset.failed_files))
    else:
        write_checkpoint(checkpoint_file, adapter, ingested_files)
        logger.info(
            "[INGESTION COMPLETE] Committed %s records; %s files failed input validation. Checkpoint: %s",
            committed, len(dataset.failed_files), checkpoint_file,
        )

    return 1 if dataset.failed_files else 0


if __name__ == '__main__':
    raise SystemExit(main())
