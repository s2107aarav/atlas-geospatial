-- Phase 4: standing queries (NSILI-like watch) + evidence export log.
CREATE TABLE IF NOT EXISTS standing_watches (
    id UUID PRIMARY KEY,
    created_at TIMESTAMPTZ DEFAULT CURRENT_TIMESTAMP,
    name VARCHAR(128),
    min_lat DOUBLE PRECISION NOT NULL,
    max_lat DOUBLE PRECISION NOT NULL,
    min_lon DOUBLE PRECISION NOT NULL,
    max_lon DOUBLE PRECISION NOT NULL,
    change_threshold REAL DEFAULT 0.3,
    firms_radius_km REAL DEFAULT 5.0,
    active BOOLEAN DEFAULT TRUE
);
CREATE INDEX IF NOT EXISTS idx_watches_active ON standing_watches(active);
