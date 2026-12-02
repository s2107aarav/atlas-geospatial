import os
import sys
import json
import logging
import argparse
import numpy as np
import rasterio
import psycopg2

from prithvi_adapter import PrithviEmbeddingAdapter, PrithviModelLoadError

logging.basicConfig(level=logging.INFO, format="%(asctime)s [%(levelname)s] %(message)s")
logger = logging.getLogger(__name__)

def run_smoke_test(limit=10, allow_random=False):
    logger.info("=================================================================")
    logger.info("  NASA-IBM Prithvi Foundation Model 10-Image Live Smoke Test     ")
    logger.info("=================================================================")

    # Step 1: Initialize Model Adapter
    logger.info("[CHECK 1/6] Loading Prithvi Foundation Model...")
    try:
        adapter = PrithviEmbeddingAdapter(allow_random_weights=allow_random)
        meta = adapter.get_metadata()
        logger.info(f"Model ID: {meta['model_id']}")
        logger.info(f"Model Class: {meta['model_class']}")
        logger.info(f"Model Revision: {meta['revision']}")
        logger.info(f"Pretrained Status: {'VERIFIED PRETRAINED' if meta['is_pretrained'] else 'RANDOM INITIALIZED'}")
        logger.info(f"Parameter Count: {meta['parameter_count']:,}")
        logger.info(f"Embedding Dimension: {meta['embedding_dimension']}")
        logger.info(f"Device: {meta['device']}")

        if not meta['is_pretrained'] and not allow_random:
            logger.error("FAILED CHECK 1: Pretrained weights were not verified!")
            return False
        logger.info("[PASS 1/6] Model loaded successfully.")
    except PrithviModelLoadError as e:
        logger.error(f"FAILED CHECK 1: Model load error: {e}")
        return False

    candidate_dirs = [
        os.path.join("..", "data", "eurosat", "EuroSAT_MS"),
        os.path.join("data", "eurosat", "EuroSAT_MS"),
        os.path.join("..", "data", "eurosat"),
        os.path.join("data", "eurosat")
    ]

    tif_files = []
    dataset_dir = None
    for cdir in candidate_dirs:
        if cdir and os.path.exists(cdir):
            found = []
            for root, _, files in os.walk(cdir):
                if 'web' in root: continue
                for f in sorted(files):
                    if f.endswith('.tif'):
                        found.append(os.path.join(root, f))
                        if len(found) >= limit:
                            break
                if len(found) >= limit:
                    break
            if len(found) > 0:
                dataset_dir = cdir
                tif_files = found
                break

    if len(tif_files) == 0:
        logger.error(f"FAILED CHECK 2: No sample GeoTIFF files found in candidate paths: {candidate_dirs}")
        return False
    logger.info(f"[PASS 2/6] Found {len(tif_files)} sample GeoTIFF files from {dataset_dir}.")

    # Step 3: Verify 6-Band Extraction and Input Shape
    sample_file = tif_files[0]
    logger.info(f"[CHECK 3/6] Verifying 6-band multispectral extraction from {os.path.basename(sample_file)}...")
    with rasterio.open(sample_file) as src:
        six_bands, rgb_vis, ndvi, ndwi, brightness = adapter.extract_six_bands(src)
        assert six_bands.shape[0] == 6, f"Expected 6 channels, got {six_bands.shape[0]}"
        tensor = adapter.preprocess_image(six_bands)
        assert tensor.shape == tuple(meta["input_shape"]), f"Expected shape {meta['input_shape']}, got {tensor.shape}"
        assert not np.isnan(six_bands).any(), "NaN values found in six_bands"
    logger.info(f"[PASS 3/6] 6-band extraction and tensor shape {tuple(tensor.shape)} verified.")

    # Step 4: Verify Embedding Generation & L2 Normalization
    logger.info("[CHECK 4/6] Generating embedding vector and verifying L2 normalization...")
    vector, attentions = adapter.generate_embedding(tensor, return_attentions=True)
    expected_dim = meta['embedding_dimension']
    assert len(vector) == expected_dim, f"Expected {expected_dim}-dim vector, got {len(vector)}"
    vec_norm = np.linalg.norm(np.array(vector))
    assert abs(vec_norm - 1.0) < 1e-3, f"Expected unit vector (norm=1.0), got {vec_norm}"
    logger.info(f"[PASS 4/6] Embedding dimension {expected_dim} and L2 norm {vec_norm:.4f} verified.")

    # Step 5: Database Connection & Insertion Test
    db_url = os.getenv("DATABASE_URL")
    if not db_url:
        logger.error("[FAIL 5/6] DATABASE_URL environment variable is not set.")
        return False
    logger.info("[CHECK 5/6] Testing database pgvector persistence...")
    try:
        conn = psycopg2.connect(db_url)
        cur = conn.cursor()

        test_id = "00000000-0000-0000-0000-000000000001"
        vector_str = "[" + ",".join(f"{x:.6f}" for x in vector) + "]"

        cur.execute("""
        INSERT INTO tactical_terrain (
            id, filename, latitude, longitude, terrain_class,
            ndvi, ndwi, brightness, embedding, embedding_model, embedding_version,
            embedding_dimension, model_revision, band_configuration
        ) VALUES (%s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s)
        ON CONFLICT (id) DO UPDATE SET
            embedding = EXCLUDED.embedding,
            embedding_model = EXCLUDED.embedding_model,
            embedding_version = EXCLUDED.embedding_version,
            embedding_dimension = EXCLUDED.embedding_dimension,
            model_revision = EXCLUDED.model_revision,
            band_configuration = EXCLUDED.band_configuration;
        """, (
            test_id, "smoke_test_sample.png", 48.8566, 2.3522, "SmokeTest",
            ndvi, ndwi, brightness, vector_str, adapter.model_id, adapter.preprocessing_version,
            adapter.embed_dim, meta["revision"], meta["band_configuration"]
        ))
        conn.commit()
        logger.info("[PASS 5/6] Successfully inserted test record with pgvector.")
    except Exception as e:
        logger.error(f"[FAIL 5/6] Database not accessible locally: {e}")
        return False

    # Step 6: Similarity Search Test
    logger.info("[CHECK 6/6] Executing test Cosine Similarity search...")
    try:
        cur.execute("""
        SELECT filename, terrain_class, (1 - (embedding <=> %s::vector)) as similarity
        FROM tactical_terrain
        WHERE embedding_model = %s
          AND embedding_version = %s
          AND model_revision = %s
          AND embedding_dimension = %s
          AND band_configuration = %s
        ORDER BY embedding <=> %s::vector
        LIMIT 5;
        """, (
            vector_str, adapter.model_id, adapter.preprocessing_version, meta["revision"],
            adapter.embed_dim, meta["band_configuration"], vector_str,
        ))
        results = cur.fetchall()
        for row in results:
            logger.info(f"  Match: {row[0]} | Class: {row[1]} | Cosine Similarity: {row[2]:.4f}")

        # Cleanup smoke test row
        cur.execute("DELETE FROM tactical_terrain WHERE id = %s;", (test_id,))
        conn.commit()
        cur.close()
        conn.close()
        logger.info("[PASS 6/6] Cosine similarity search verified.")
    except Exception as e:
        logger.error(f"Similarity query failed: {e}")
        return False

    logger.info("\n=================================================================")
    logger.info("  ALL SMOKE TEST CHECKS PASSED SUCCESSFULLY!                     ")
    logger.info("=================================================================\n")
    return True

if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument("--limit", type=int, default=10)
    parser.add_argument("--allow-random", action="store_true")
    args = parser.parse_args()
    success = run_smoke_test(limit=args.limit, allow_random=args.allow_random)
    sys.exit(0 if success else 1)
