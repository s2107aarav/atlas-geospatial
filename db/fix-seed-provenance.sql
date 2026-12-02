-- One-off backfill for stale seed dumps (seed_data.sql / seed_eurosat.sql predate
-- the provenance columns). The search query filters on the full pinned triple,
-- so rows with NULL revision/dimension/bands are silently excluded (0 results).
-- Idempotent — safe to re-run after reloading a seed dump.
UPDATE tactical_terrain
SET model_revision = 'f3a9ea7a1723621b0aeceb4de993093704d712c5',
    embedding_dimension = 768,
    band_configuration = 'B02,B03,B04,B05,B06,B07'
WHERE model_revision IS NULL OR model_revision = ''
   OR embedding_dimension IS NULL
   OR band_configuration IS NULL OR band_configuration = '';
