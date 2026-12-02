-- Spectral neighbors supplement semantic HNSW candidates before weighted reranking.
CREATE INDEX IF NOT EXISTS idx_tactical_spectral_hnsw ON tactical_terrain
USING hnsw ((CAST(ARRAY[ndvi / 2.0, ndwi / 2.0, brightness / 10000.0] AS vector(3))) vector_l2_ops)
WHERE latitude IS NOT NULL AND longitude IS NOT NULL
  AND ndvi IS NOT NULL AND ndwi IS NOT NULL AND brightness IS NOT NULL;
