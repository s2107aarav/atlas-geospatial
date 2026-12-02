-- Batch 3 (E4): append-only analyst journal with hash chaining.
-- No UPDATE/DELETE path exists: corrections are new rows. Verification recomputes
-- sha256(prev_hash || investigation_id || actor || action || detail || created_at).
CREATE TABLE IF NOT EXISTS investigation_journal (
    id UUID PRIMARY KEY,
    investigation_id UUID REFERENCES investigation(id),
    actor VARCHAR(128) NOT NULL,
    action VARCHAR(64) NOT NULL,
    detail TEXT,
    prev_hash VARCHAR(64),
    hash VARCHAR(64) NOT NULL,
    created_at TIMESTAMPTZ DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_journal_investigation ON investigation_journal(investigation_id, created_at);
