-- GeoRSCLIP text searches need an ANN index once the complete EuroSAT corpus
-- is backfilled. The query orders directly by cosine distance so pgvector can
-- use this index instead of scoring every 512-D vector for every request.
SET maintenance_work_mem = '256MB';
CREATE INDEX IF NOT EXISTS idx_tactical_terrain_remoteclip_hnsw
ON tactical_terrain USING hnsw (remoteclip_vec vector_cosine_ops)
WITH (m = 16, ef_construction = 64);

-- Continue the ANN scan through class/score filters so filtered searches still
-- fill the requested result count. This is supported by the pinned local
-- pgvector 0.8.x extension.
DO $$ BEGIN EXECUTE format('ALTER DATABASE %I SET hnsw.ef_search = 128', current_database()); END $$;
DO $$ BEGIN EXECUTE format('ALTER DATABASE %I SET hnsw.iterative_scan = ''relaxed_order''', current_database()); END $$;
DO $$ BEGIN EXECUTE format('ALTER DATABASE %I SET hnsw.max_scan_tuples = 100000', current_database()); END $$;
SELECT pg_catalog.set_config('hnsw.ef_search', '128', false);
SELECT pg_catalog.set_config('hnsw.iterative_scan', 'relaxed_order', false);

ANALYZE tactical_terrain;
