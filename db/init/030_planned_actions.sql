-- 030: Phase 11 planned actions (evidence-sufficiency planner).
-- Lifecycle: PROPOSED -> APPROVED|REJECTED (analyst) -> EXECUTED|FAILED.
-- No other transitions exist. Params are validated per kind before approval
-- and re-validated before execution; result ids + errors are recorded.
CREATE TABLE IF NOT EXISTS planned_action (
  id UUID PRIMARY KEY,
  investigation_id UUID REFERENCES investigation(id),
  kind VARCHAR(32) NOT NULL,
  params JSONB,
  rationale TEXT NOT NULL,
  expected_gain REAL NOT NULL DEFAULT 0.0,
  hypothesis_ids UUID[],
  gap_id UUID REFERENCES collection_gap(id),
  status VARCHAR(16) NOT NULL DEFAULT 'PROPOSED',
  decided_by VARCHAR(256),
  decided_at TIMESTAMPTZ,
  result_evidence_ids UUID[],
  error TEXT,
  created_at TIMESTAMPTZ DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT planned_kind_check CHECK (kind IN ('STAC_SEARCH','GDELT_PULL','WEATHER_PULL',
    'ANALYST_TASK','OVERPASS_QUERY','FIRMS_PULL','ADSB_QUERY','AIS_QUERY')),
  CONSTRAINT planned_status_check CHECK (status IN ('PROPOSED','APPROVED','REJECTED','EXECUTED','FAILED')),
  CONSTRAINT planned_gain_check CHECK (expected_gain >= 0.0 AND expected_gain <= 1.0)
);
CREATE INDEX IF NOT EXISTS idx_planned_investigation ON planned_action(investigation_id);
