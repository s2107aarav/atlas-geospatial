-- Batch 6: sign-off is an analyst action with the checklist frozen at decision
-- time. Failing checklists require a journaled override reason; the override
-- is part of the record, not a bypass around it.
CREATE TABLE IF NOT EXISTS signoff (
    id UUID PRIMARY KEY,
    investigation_id UUID REFERENCES investigation(id),
    analyst VARCHAR(128) NOT NULL,
    decision VARCHAR(32) NOT NULL,
    checklist JSONB NOT NULL,
    override_reason TEXT,
    created_at TIMESTAMPTZ DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT signoff_decision_check CHECK (decision IN ('APPROVED','APPROVED_WITH_OVERRIDE','REJECTED'))
);
CREATE INDEX IF NOT EXISTS idx_signoff_investigation ON signoff(investigation_id);
