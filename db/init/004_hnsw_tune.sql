-- Phase 3: HNSW tuning for 27kx768-D. ef_search is per-session; set default for new sessions.
-- m=16 ef_construction=128 balances recall/build; ef_search=64 balances p99/recall.
DROP INDEX IF EXISTS idx_tactical_terrain_embedding;
CREATE INDEX IF NOT EXISTS idx_tactical_terrain_embedding
ON tactical_terrain USING hnsw (embedding vector_cosine_ops)
WITH (m = 16, ef_construction = 128);
DO $$ BEGIN EXECUTE format('ALTER DATABASE %I SET hnsw.ef_search = 64', current_database()); END $$;
SELECT pg_catalog.set_config('hnsw.ef_search', '64', false);
VACUUM (ANALYZE) tactical_terrain;
