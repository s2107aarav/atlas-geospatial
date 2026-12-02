-- Batch 2 (T1 + E7): three-time model on evidence; source registry with licenses.
-- observed_at is retained as the OBSERVATION time (documented mapping).
ALTER TABLE evidence ADD COLUMN IF NOT EXISTS event_time TIMESTAMPTZ;
ALTER TABLE evidence ADD COLUMN IF NOT EXISTS report_time TIMESTAMPTZ;
ALTER TABLE evidence ADD COLUMN IF NOT EXISTS temporal_quality VARCHAR(16) DEFAULT 'unknown';
ALTER TABLE evidence DROP CONSTRAINT IF EXISTS evidence_temporal_quality_check;
ALTER TABLE evidence ADD CONSTRAINT evidence_temporal_quality_check
    CHECK (temporal_quality IN ('exact','date_only','inferred','unknown'));

CREATE TABLE IF NOT EXISTS source_registry (
    name VARCHAR(128) PRIMARY KEY,
    type VARCHAR(64) NOT NULL,
    access_method VARCHAR(256),
    license VARCHAR(256),
    tos_url TEXT,
    rate_limit VARCHAR(128),
    retention_rule VARCHAR(256),
    allowed_uses TEXT,
    reliability_note TEXT
);
INSERT INTO source_registry(name, type, access_method, license, tos_url, rate_limit, retention_rule, allowed_uses, reliability_note)
VALUES
 ('EuroSAT-MS', 'SATELLITE_OPTICAL', 'bundled benchmark zip', 'See Helber et al. 2019 (research use)', null, 'n/a (local)', 'keep', 'class-prototype hints and eval only; synthetic geolocation, never positions', 'Benchmark labels; coordinates synthetic by construction'),
 ('Sentinel-2 L2A', 'SATELLITE_OPTICAL', 'Copernicus Data Space / STAC (planned)', 'Copernicus free and open', 'https://dataspace.copernicus.eu/', 'per-account quotas', 'per investigation need', 'real footprints, dates, cloud masks once wired', 'Gold standard open optical; not yet wired'),
 ('Sentinel-1 GRD', 'SATELLITE_SAR', 'Copernicus Data Space / STAC (planned)', 'Copernicus free and open', 'https://dataspace.copernicus.eu/', 'per-account quotas', 'per investigation need', 'intensity-change heuristic only until SLC pairs processed', 'All-weather; our change math is heuristic, not coherence'),
 ('NASA FIRMS', 'THERMAL_ANOMALY', 'FIRMS API (key required, not configured)', 'NASA open, key required', 'https://firms.modaps.eosdis.nasa.gov/api/', 'per-key limits', 'detections only', 'independent thermal corroboration once keyed', 'Authoritative active-fire; confidence = FIRMS own categories only'),
 ('GDELT', 'REPORTED_EVENT', 'GDELT 2.1 API (planned)', 'GDELT open for research', 'https://www.gdeltproject.org/', 'rate-limited', 'records only', 'report-time anchors, never facts', 'Noisy geocoding; feed precision recorded verbatim'),
 ('Open-Meteo', 'CONTEXT_SERIES', 'open-meteo.com API (no key)', 'CC-BY 4.0 (attribute)', 'https://open-meteo.com/en/terms', 'fair use', 'series only', 'precipitation/temperature plausibility context', 'Forecast-grade; plausibility only, not evidence of ground truth'),
 ('OSM/Nominatim', 'GAZETTEER', 'nominatim.openstreetmap.org (planned)', 'ODbL', 'https://operations.osmfoundation.org/policies/nominatim/', '1 req/s', 'records only', 'place resolution candidates', 'Community data; confirm before asserting'),
 ('Analyst intake', 'DOCUMENT', 'in-app intake', 'analyst-provided; rights stay with source', null, 'n/a', 'per investigation', 'pasted excerpts, uploads, notes; rights must be stated', 'As reliable as its stated provenance')
ON CONFLICT (name) DO NOTHING;
