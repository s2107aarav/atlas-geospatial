-- Item 5: every copilot output persisted as its own MODEL_INFERENCE row.
-- Never merged into analyst prose; drafts cite evidence ids or say INSUFFICIENT_EVIDENCE.
CREATE TABLE IF NOT EXISTS copilot_output (
    id UUID PRIMARY KEY,
    investigation_id UUID REFERENCES investigation(id),
    kind VARCHAR(32) NOT NULL,
    body TEXT NOT NULL,
    created_at TIMESTAMPTZ DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT copilot_kind_check CHECK (kind IN ('SUMMARY','GAP_PROPOSALS','HYPOTHESIS_PROPOSALS','ASSESSMENT_DRAFT'))
);
CREATE INDEX IF NOT EXISTS idx_copilot_investigation ON copilot_output(investigation_id);
