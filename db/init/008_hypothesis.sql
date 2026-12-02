-- Item 3: hypothesis/contradiction/gap model. Status is always analyst-set;
-- the system surfaces sides and conflicts but never concludes (see service).
CREATE TABLE IF NOT EXISTS hypothesis (
    id UUID PRIMARY KEY,
    investigation_id UUID REFERENCES investigation(id),
    statement TEXT NOT NULL,
    status VARCHAR(32) NOT NULL DEFAULT 'OPEN',
    analyst VARCHAR(128),
    created_at TIMESTAMPTZ DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT hypothesis_status_check CHECK (status IN ('OPEN','SUPPORTED','CONTRADICTED','INSUFFICIENT_EVIDENCE'))
);
CREATE TABLE IF NOT EXISTS hypothesis_evidence (
    hypothesis_id UUID REFERENCES hypothesis(id) ON DELETE CASCADE,
    evidence_id UUID REFERENCES evidence(id) ON DELETE CASCADE,
    stance VARCHAR(16) NOT NULL,
    note TEXT,
    analyst VARCHAR(128),
    created_at TIMESTAMPTZ DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (hypothesis_id, evidence_id),
    CONSTRAINT he_stance_check CHECK (stance IN ('SUPPORTS','CONTRADICTS','NEUTRAL'))
);
CREATE TABLE IF NOT EXISTS collection_gap (
    id UUID PRIMARY KEY,
    investigation_id UUID REFERENCES investigation(id),
    description TEXT NOT NULL,
    needed_type VARCHAR(64),
    needed_timeframe VARCHAR(128),
    needed_location VARCHAR(256),
    status VARCHAR(16) NOT NULL DEFAULT 'OPEN',
    created_at TIMESTAMPTZ DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT gap_status_check CHECK (status IN ('OPEN','ADDRESSED'))
);
CREATE INDEX IF NOT EXISTS idx_hypothesis_investigation ON hypothesis(investigation_id);
CREATE INDEX IF NOT EXISTS idx_gap_investigation ON collection_gap(investigation_id);
-- Hypotheses with evidence on both sides: surface, never auto-resolve.
CREATE OR REPLACE VIEW v_hypothesis_conflicts AS
SELECT hypothesis_id,
       COUNT(*) FILTER (WHERE stance = 'SUPPORTS') AS supports,
       COUNT(*) FILTER (WHERE stance = 'CONTRADICTS') AS contradicts
FROM hypothesis_evidence
GROUP BY hypothesis_id
HAVING COUNT(*) FILTER (WHERE stance = 'SUPPORTS') > 0
   AND COUNT(*) FILTER (WHERE stance = 'CONTRADICTS') > 0;
