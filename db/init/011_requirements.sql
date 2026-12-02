-- Item 6: intelligence requirements (PIRs). Analyst-owned states; the system
-- never auto-advances a requirement — it only reports the underlying counts.
CREATE TABLE IF NOT EXISTS requirement (
    id UUID PRIMARY KEY,
    investigation_id UUID REFERENCES investigation(id),
    code VARCHAR(16) NOT NULL,
    question TEXT NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'OPEN',
    analyst VARCHAR(128),
    created_at TIMESTAMPTZ DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT requirement_status_check CHECK (status IN ('OPEN','PARTIAL','ANSWERED','CONTRADICTED')),
    CONSTRAINT requirement_code_unique UNIQUE (investigation_id, code)
);
CREATE INDEX IF NOT EXISTS idx_requirement_investigation ON requirement(investigation_id);
