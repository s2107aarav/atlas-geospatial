-- Item 1: evidence ledger + quarantine audit. No PostGIS (local PG lacks it;
-- geometry arrives with pgSTAC work). Docker pgSTAC profile may add geom later.
CREATE TABLE IF NOT EXISTS investigation (
    id UUID PRIMARY KEY,
    title VARCHAR(256) NOT NULL,
    question TEXT NOT NULL,
    status VARCHAR(32) NOT NULL DEFAULT 'OPEN',
    created_at TIMESTAMPTZ DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS evidence (
    id UUID PRIMARY KEY,
    investigation_id UUID REFERENCES investigation(id),
    source_type VARCHAR(64) NOT NULL,
    source_uri TEXT,
    publisher VARCHAR(256),
    collected_at TIMESTAMPTZ DEFAULT CURRENT_TIMESTAMP,
    observed_at TIMESTAMPTZ,
    time_precision VARCHAR(16) NOT NULL DEFAULT 'unknown',
    mime VARCHAR(128),
    sha256 VARCHAR(64),
    ingest_method VARCHAR(64) NOT NULL,
    transform_chain JSONB,
    model_id VARCHAR(256),
    model_revision VARCHAR(64),
    strength VARCHAR(32) NOT NULL DEFAULT 'THIRD_PARTY_REPORT',
    synthetic BOOLEAN NOT NULL DEFAULT FALSE,
    task_id UUID,
    tactical_terrain_id UUID,
    analyst_note TEXT,
    created_at TIMESTAMPTZ DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT evidence_strength_check CHECK (strength IN ('DIRECT_OBSERVATION','DERIVED_MODEL_OUTPUT','THIRD_PARTY_REPORT','ANALYST_JUDGMENT')),
    CONSTRAINT evidence_time_precision_check CHECK (time_precision IN ('exact','day','week','month','unknown'))
);
CREATE INDEX IF NOT EXISTS idx_evidence_investigation ON evidence(investigation_id);
CREATE INDEX IF NOT EXISTS idx_evidence_task ON evidence(task_id);
CREATE INDEX IF NOT EXISTS idx_evidence_synthetic ON evidence(synthetic);

-- Quarantine audit: non-synthetic evidence missing verifiability basics.
-- hypothesis_evidence join rule lands with the hypothesis model (item 3) as a
-- service-layer check plus an extended audit query; this view covers the base case.
CREATE OR REPLACE VIEW v_quarantine_violations AS
SELECT id, investigation_id, source_type,
       CASE WHEN sha256 IS NULL THEN 'missing-hash' ELSE 'missing-transform' END AS reason
FROM evidence
WHERE synthetic = FALSE AND (sha256 IS NULL OR transform_chain IS NULL);
