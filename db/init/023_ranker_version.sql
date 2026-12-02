-- 023: versioned ranker. The HYBRID magic weights (0.70/0.15/0.10/0.05) become a
-- cited row instead of literals scattered in code. Penalty rules are named terms
-- with numeric coefficients; RankerService applies them deterministically and
-- returns per-term values with every ranking. Seed preserves current behavior.
CREATE TABLE IF NOT EXISTS ranker_version (
  version TEXT PRIMARY KEY,
  weights JSONB NOT NULL,
  penalties JSONB NOT NULL DEFAULT '[]',
  fitted_on TIMESTAMPTZ DEFAULT CURRENT_TIMESTAMP,
  note TEXT
);
INSERT INTO ranker_version(version, weights, penalties, note) VALUES (
  'hybrid/1',
  '{"prithvi": 0.70, "ndvi": 0.15, "ndwi": 0.10, "albedo": 0.05}',
  '[{"term": "ndvi_range_veto", "kind": "veto", "detail": "result ndvi outside [-1,1] is a data error"},
    {"term": "water_mismatch", "kind": "penalty", "coef": 0.25, "detail": "water-like query vs dry result or inverse"},
    {"term": "albedo_gap", "kind": "penalty", "coef": 0.10, "scale_dn": 10000.0, "detail": "|query - result| brightness scaled"}]',
  'Seed: preserves pre-versioned HYBRID behavior. SCL/cloud veto arrives with L2A scenes.'
) ON CONFLICT (version) DO NOTHING;
