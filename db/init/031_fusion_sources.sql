-- 031: Phase 12 fusion sources. Overpass becomes a live row; FIRMS access
-- reflects the keyed path; ADS-B/AIS are registered as documented-
-- unavailable (no movement-data access) so the UI can state that honestly
-- instead of implying coverage.
UPDATE source_registry SET access_method = 'firms.modaps.eosdis.nasa.gov API (FIRMS_MAP_KEY)',
  reliability_note = 'Authoritative active-fire; key-gated, explicit unavailable without it'
  WHERE name = 'NASA FIRMS';
INSERT INTO source_registry(name, type, access_method, license, tos_url, rate_limit,
  retention_rule, allowed_uses, reliability_note) VALUES
 ('Overpass/OSM', 'GEO_FEATURE', 'overpass-api.de (fair use, 2s client interval)',
  'ODbL (attribute OpenStreetMap contributors)', 'https://operations.osmfoundation.org/policies/',
  'fair use + client 2s interval', 'features only',
  'facility/infrastructure candidate features; current-state mapping, unknown observation time',
  'Community mapping; tag allowlist enforced; confirm before asserting'),
 ('ADS-B (unavailable)', 'TRACK', 'no movement-data access', 'n/a', null, 'n/a',
  'n/a', 'none until access exists', 'UNAVAILABLE: no feed; planner refuses ADSB_QUERY explicitly'),
 ('AIS (unavailable)', 'TRACK', 'no movement-data access', 'n/a', null, 'n/a', 'n/a',
  'none until access exists', 'UNAVAILABLE: no feed; planner refuses AIS_QUERY explicitly')
ON CONFLICT (name) DO NOTHING;
