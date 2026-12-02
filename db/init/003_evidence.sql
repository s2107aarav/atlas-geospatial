-- Phase 2: OSINT evidence + audit, nullable so existing 27k rows keep working.
-- The default compose image is pgvector/pgvector and does not ship PostGIS.
-- Install the optional geometry column only when the extension is available;
-- latitude/longitude remain the portable baseline.
DO $$
BEGIN
  IF EXISTS (SELECT 1 FROM pg_available_extensions WHERE name = 'postgis') THEN
    CREATE EXTENSION IF NOT EXISTS postgis;
  END IF;
END $$;

ALTER TABLE tactical_terrain
ADD COLUMN IF NOT EXISTS observed_at TIMESTAMPTZ,
ADD COLUMN IF NOT EXISTS sensor VARCHAR(32) DEFAULT 'S2-MSI',
ADD COLUMN IF NOT EXISTS cloud_pct REAL,
ADD COLUMN IF NOT EXISTS georef_quality VARCHAR(16) DEFAULT 'synthetic',
ADD COLUMN IF NOT EXISTS confidence VARCHAR(16) DEFAULT 'Unverified',
ADD COLUMN IF NOT EXISTS source_hash VARCHAR(64);

CREATE INDEX IF NOT EXISTS idx_tactical_terrain_observed ON tactical_terrain(observed_at);

DO $$
BEGIN
  IF EXISTS (SELECT 1 FROM pg_extension WHERE extname = 'postgis') THEN
    EXECUTE 'ALTER TABLE tactical_terrain ADD COLUMN IF NOT EXISTS geom geometry(Point, 4326)';
    EXECUTE 'CREATE INDEX IF NOT EXISTS idx_tactical_terrain_geom ON tactical_terrain USING GIST (geom)';
    EXECUTE 'UPDATE tactical_terrain SET geom = ST_SetSRID(ST_MakePoint(longitude, latitude), 4326)
      WHERE geom IS NULL AND latitude IS NOT NULL AND longitude IS NOT NULL';
  END IF;
END $$;

-- Mission audit: who queried what bbox/mode (write-only, no PII)
CREATE TABLE IF NOT EXISTS mission_audit (
    task_id UUID PRIMARY KEY,
    created_at TIMESTAMPTZ DEFAULT CURRENT_TIMESTAMP,
    search_mode VARCHAR(32),
    top_k INTEGER,
    min_lat DOUBLE PRECISION,
    max_lat DOUBLE PRECISION,
    min_lon DOUBLE PRECISION,
    max_lon DOUBLE PRECISION,
    terrain_class VARCHAR(100)
);
CREATE INDEX IF NOT EXISTS idx_mission_audit_created ON mission_audit(created_at);
