-- 022: measured change registry. One row per tile per ordered date-set:
-- stack embedding over the T=3 window + per-date embeddings summarized as
-- drift = 1 - cos(e_first, e_last) in [0,2]. Filled by series_ingest.py from
-- explicitly dated rasters (YYYYMMDD_*.tif); live Copernicus scenes later.
-- Read-only for analysts; writers are the ingest service role.
CREATE TABLE IF NOT EXISTS scene_series (
  id UUID PRIMARY KEY,
  tile_key TEXT NOT NULL,
  t0 DATE NOT NULL,
  t1 DATE,
  t2 DATE NOT NULL,
  scene_ids JSONB NOT NULL DEFAULT '[]',
  model_id VARCHAR(256) NOT NULL DEFAULT 'ibm-nasa-geospatial/Prithvi-EO-1.0-100M',
  model_revision VARCHAR(64),
  drift REAL NOT NULL,
  cloud_fracs JSONB NOT NULL DEFAULT '[]',
  created_at TIMESTAMPTZ DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT scene_series_drift_check CHECK (drift >= 0.0 AND drift <= 2.0),
  CONSTRAINT scene_series_order_check CHECK (t0 <= t2 AND (t1 IS NULL OR (t0 <= t1 AND t1 <= t2))),
  CONSTRAINT scene_series_unique_window UNIQUE (tile_key, t0, t2)
);
CREATE INDEX IF NOT EXISTS idx_scene_series_tile ON scene_series(tile_key);
CREATE INDEX IF NOT EXISTS idx_scene_series_drift ON scene_series(drift DESC);
