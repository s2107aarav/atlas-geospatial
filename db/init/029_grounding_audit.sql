-- 029: Phase 10 grounding audit. One row per validated generative output
-- batch (draft call, LLM call, assessment). Counts only — the statements
-- themselves live in copilot_output / the response. Rates are computed from
-- stored rows, never asserted without data.
CREATE TABLE IF NOT EXISTS grounding_audit (
  id UUID PRIMARY KEY,
  investigation_id UUID REFERENCES investigation(id),
  source VARCHAR(32) NOT NULL,
  statements INTEGER NOT NULL DEFAULT 0,
  cited INTEGER NOT NULL DEFAULT 0,
  refused INTEGER NOT NULL DEFAULT 0,
  invalid INTEGER NOT NULL DEFAULT 0,
  created_at TIMESTAMPTZ DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT grounding_source_check CHECK (source IN ('DRAFT','LLM','ASSESSMENT','CHAT')),
  CONSTRAINT grounding_counts_check CHECK (statements >= 0 AND cited >= 0
    AND refused >= 0 AND invalid >= 0 AND cited + refused + invalid <= statements)
);
CREATE INDEX IF NOT EXISTS idx_grounding_investigation ON grounding_audit(investigation_id);
