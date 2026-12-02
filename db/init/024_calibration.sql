-- 024: calibration ledger. relevance_verdict records analyst relevance calls with
-- the score shown at decision time; ece is computed from stored rows only —
-- never asserted without data. calibration_model seeds uncalibrated fixed bands;
-- a fitted isotonic row replaces them once n is sufficient (see service).
CREATE TABLE IF NOT EXISTS relevance_verdict (
  id UUID PRIMARY KEY,
  query_fingerprint VARCHAR(64) NOT NULL,
  result_filename VARCHAR(255) NOT NULL,
  score_at_verdict REAL NOT NULL,
  relevant BOOLEAN NOT NULL,
  analyst VARCHAR(128),
  created_at TIMESTAMPTZ DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT relevance_score_check CHECK (score_at_verdict >= 0.0 AND score_at_verdict <= 1.0)
);
CREATE INDEX IF NOT EXISTS idx_verdict_score ON relevance_verdict(score_at_verdict);

CREATE TABLE IF NOT EXISTS calibration_model (
  version TEXT PRIMARY KEY,
  method VARCHAR(32) NOT NULL,
  bands JSONB NOT NULL,
  ece REAL,
  n INTEGER NOT NULL DEFAULT 0,
  fitted_on TIMESTAMPTZ DEFAULT CURRENT_TIMESTAMP,
  note TEXT
);
INSERT INTO calibration_model(version, method, bands, ece, n, note) VALUES (
  'calib/1', 'fixed-bands',
  '[{"band":"HIGH","min":0.8},{"band":"MEDIUM","min":0.6},{"band":"LOW","min":0.0}]',
  NULL, 0,
  'Uncalibrated display bands. Intervals appear only after a fitted row lands.'
) ON CONFLICT (version) DO NOTHING;
