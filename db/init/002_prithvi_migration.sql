-- Migration: Add Prithvi Model Provenance and Metadata columns to tactical_terrain
ALTER TABLE tactical_terrain
ADD COLUMN IF NOT EXISTS target_polygon TEXT,
ADD COLUMN IF NOT EXISTS embedding_model VARCHAR(100) DEFAULT 'ibm-nasa-geospatial/Prithvi-EO-1.0-100M',
ADD COLUMN IF NOT EXISTS embedding_version VARCHAR(50) DEFAULT '1.0.0-s2-6band',
ADD COLUMN IF NOT EXISTS model_revision VARCHAR(50) DEFAULT 'main',
ADD COLUMN IF NOT EXISTS embedding_dimension INTEGER DEFAULT 768,
ADD COLUMN IF NOT EXISTS band_configuration VARCHAR(100) DEFAULT 'B02,B03,B04,B05,B06,B07',
ADD COLUMN IF NOT EXISTS ingested_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP;

-- Phase 1 fix: DO NOT widen embedding to unbounded `vector` (removes the
-- 768-D constraint from 001 and forces a full table rewrite + HNSW rebuild).
-- Multi-model support lands in Phase 4 with a new column, not an ALTER TYPE.
-- (Removed: ALTER TABLE tactical_terrain ALTER COLUMN embedding TYPE vector;)

CREATE INDEX IF NOT EXISTS idx_tactical_terrain_model ON tactical_terrain(embedding_model);

-- Migration: Add model provenance and precision/recall to evaluation_runs
ALTER TABLE evaluation_runs
ADD COLUMN IF NOT EXISTS model_id VARCHAR(100) DEFAULT 'ibm-nasa-geospatial/Prithvi-EO-1.0-100M',
ADD COLUMN IF NOT EXISTS dataset_version VARCHAR(50) DEFAULT 'EuroSAT-MS',
ADD COLUMN IF NOT EXISTS precision_at_k REAL,
ADD COLUMN IF NOT EXISTS recall_at_k REAL,
ADD COLUMN IF NOT EXISTS ndcg_at_k REAL;
