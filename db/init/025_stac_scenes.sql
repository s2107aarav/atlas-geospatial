-- 025: CDSE Sentinel-2 scene ledger (Phase 1: real imagery substrate).
-- One row per acquired STAC item. Field-for-field compatible with a STAC
-- Feature so rows import into pgSTAC later without transformation
-- (item_id, collection, datetime, bbox, geometry, eo:cloud_cover, assets).
-- Scenes are REAL publisher data (ESA Copernicus), default UNVERIFIED tier —
-- promotion to REAL follows the signed path in 018. No COG bytes stored here;
-- band assets live in CDSE S3 (credentialed) and thumbnails over public https.
CREATE TABLE IF NOT EXISTS stac_scene (
  id UUID PRIMARY KEY,
  investigation_id UUID REFERENCES investigation(id),
  collection VARCHAR(64) NOT NULL DEFAULT 'sentinel-2-l2a',
  item_id VARCHAR(256) NOT NULL,
  acquired_at TIMESTAMPTZ,
  time_precision VARCHAR(16) NOT NULL DEFAULT 'exact',
  bbox JSONB,
  geometry JSONB,
  cloud_cover REAL,
  mgrs_tile VARCHAR(16),
  platform VARCHAR(32),
  visual_asset TEXT,
  thumbnail_asset TEXT,
  product_asset TEXT,
  self_url TEXT,
  tileable BOOLEAN NOT NULL DEFAULT FALSE,
  tileable_reason TEXT,
  content_hash VARCHAR(64),
  created_at TIMESTAMPTZ DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT stac_scene_item_unique UNIQUE (collection, item_id),
  CONSTRAINT stac_scene_cloud_check CHECK (cloud_cover IS NULL OR (cloud_cover >= 0.0 AND cloud_cover <= 100.0))
);
CREATE INDEX IF NOT EXISTS idx_stac_scene_investigation ON stac_scene(investigation_id);
CREATE INDEX IF NOT EXISTS idx_stac_scene_acquired ON stac_scene(acquired_at);
