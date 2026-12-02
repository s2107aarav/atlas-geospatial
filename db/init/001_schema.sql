-- Base schema for the Hybrid Multispectral Retrieval Engine (NASA-IBM Prithvi Foundation Model)
CREATE EXTENSION IF NOT EXISTS vector;

-- Core geospatial dataset table
CREATE TABLE IF NOT EXISTS tactical_terrain (
    id UUID PRIMARY KEY,
    filename VARCHAR(255) NOT NULL,
    latitude DOUBLE PRECISION,
    longitude DOUBLE PRECISION,
    terrain_class VARCHAR(100),
    ndvi REAL,
    ndwi REAL,
    brightness REAL,
    target_polygon TEXT,
    embedding vector(768),
    embedding_model VARCHAR(150) DEFAULT 'ibm-nasa-geospatial/Prithvi-EO-1.0-100M',
    embedding_version VARCHAR(100) DEFAULT '1.0.0-s2-6band',
    embedding_dimension INTEGER,
    model_revision VARCHAR(64),
    band_configuration VARCHAR(100),
    ingested_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

-- `CREATE TABLE IF NOT EXISTS` does not evolve an existing Docker volume.
-- Keep this migration idempotent so both fresh and existing local databases
-- receive the provenance columns required by the ingestion/search contract.
ALTER TABLE tactical_terrain ADD COLUMN IF NOT EXISTS embedding_dimension INTEGER;
ALTER TABLE tactical_terrain ADD COLUMN IF NOT EXISTS model_revision VARCHAR(64);
ALTER TABLE tactical_terrain ADD COLUMN IF NOT EXISTS band_configuration VARCHAR(100);

-- Performance metrics per individual task
CREATE TABLE IF NOT EXISTS task_metrics (
    task_id UUID PRIMARY KEY,
    dispatched_at BIGINT,
    embedding_completed_at BIGINT,
    db_search_started_at BIGINT,
    completed_at BIGINT,
    total_time_ms BIGINT,
    embedding_time_ms BIGINT,
    db_search_time_ms BIGINT,
    queue_time_ms BIGINT
);

-- Aggregated evaluation benchmark runs
CREATE TABLE IF NOT EXISTS evaluation_runs (
    id UUID PRIMARY KEY,
    run_date TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    mode VARCHAR(50),
    model_id VARCHAR(100) DEFAULT 'ibm-nasa-geospatial/Prithvi-EO-1.0-100M',
    dataset_version VARCHAR(50) DEFAULT 'EuroSAT-MS',
    top1_accuracy REAL,
    top3_accuracy REAL,
    top5_accuracy REAL,
    mrr REAL,
    average_latency_ms REAL,
    precision_at_k REAL,
    recall_at_k REAL,
    ndcg_at_k REAL
);

-- Individual evaluation query outcomes
CREATE TABLE IF NOT EXISTS evaluation_results (
    id UUID PRIMARY KEY,
    run_id UUID REFERENCES evaluation_runs(id),
    query_filename VARCHAR(255),
    query_class VARCHAR(100),
    predicted_class VARCHAR(100),
    is_correct_top1 BOOLEAN,
    latency_ms REAL
);

-- Indexes for optimized hybrid searching
CREATE INDEX IF NOT EXISTS idx_tactical_terrain_class ON tactical_terrain(terrain_class);
CREATE INDEX IF NOT EXISTS idx_tactical_terrain_ndvi ON tactical_terrain(ndvi);
CREATE INDEX IF NOT EXISTS idx_tactical_terrain_ndwi ON tactical_terrain(ndwi);
CREATE INDEX IF NOT EXISTS idx_tactical_terrain_model ON tactical_terrain(embedding_model);
CREATE INDEX IF NOT EXISTS idx_tactical_terrain_provenance
ON tactical_terrain(embedding_model, embedding_version, model_revision, embedding_dimension, band_configuration);

-- HNSW Vector Index for fast semantic nearest-neighbor search
CREATE INDEX IF NOT EXISTS idx_tactical_terrain_embedding
ON tactical_terrain USING hnsw (embedding vector_cosine_ops)
WITH (m = 16, ef_construction = 64);
