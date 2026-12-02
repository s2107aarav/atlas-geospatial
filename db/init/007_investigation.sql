-- Item 2: investigation/entity/event model. No PERSON kind exists by design
-- (schema allowlist + ingest-time guard, not just policy).
-- The "event needs >=2 evidence or justification" rule is enforced in EventService
-- plus the v_event_link_gaps audit below; Postgres cannot express it as pure DDL.
CREATE TABLE IF NOT EXISTS entity (
    id UUID PRIMARY KEY,
    investigation_id UUID REFERENCES investigation(id),
    kind VARCHAR(32) NOT NULL,
    canonical_name VARCHAR(256) NOT NULL,
    resolution VARCHAR(16) NOT NULL DEFAULT 'UNRESOLVED',
    resolution_reason TEXT,
    merged_into UUID REFERENCES entity(id),
    created_at TIMESTAMPTZ DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT entity_kind_check CHECK (kind IN ('LOCATION','FACILITY','VESSEL','ORGANIZATION')),
    CONSTRAINT entity_resolution_check CHECK (resolution IN ('CONFIRMED','PROBABLE','POSSIBLE','UNRESOLVED'))
);
CREATE TABLE IF NOT EXISTS entity_alias (
    entity_id UUID REFERENCES entity(id) ON DELETE CASCADE,
    alias VARCHAR(256) NOT NULL,
    PRIMARY KEY (entity_id, alias)
);
CREATE TABLE IF NOT EXISTS entity_evidence (
    entity_id UUID REFERENCES entity(id) ON DELETE CASCADE,
    evidence_id UUID REFERENCES evidence(id) ON DELETE CASCADE,
    relation VARCHAR(64) NOT NULL DEFAULT 'MENTIONS',
    analyst VARCHAR(128),
    created_at TIMESTAMPTZ DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (entity_id, evidence_id)
);
CREATE INDEX IF NOT EXISTS idx_entity_investigation ON entity(investigation_id);
CREATE TABLE IF NOT EXISTS event (
    id UUID PRIMARY KEY,
    investigation_id UUID REFERENCES investigation(id),
    title VARCHAR(256) NOT NULL,
    observed_at TIMESTAMPTZ,
    time_precision VARCHAR(16) NOT NULL DEFAULT 'unknown',
    analyst_justification TEXT,
    created_at TIMESTAMPTZ DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT event_time_precision_check CHECK (time_precision IN ('exact','day','week','month','unknown'))
);
CREATE TABLE IF NOT EXISTS event_evidence (
    event_id UUID REFERENCES event(id) ON DELETE CASCADE,
    evidence_id UUID REFERENCES evidence(id) ON DELETE CASCADE,
    role VARCHAR(64) NOT NULL DEFAULT 'SUPPORTS',
    PRIMARY KEY (event_id, evidence_id)
);
CREATE INDEX IF NOT EXISTS idx_event_investigation ON event(investigation_id);
CREATE OR REPLACE VIEW v_event_link_gaps AS
SELECT e.id, e.investigation_id, e.title, COUNT(ee.evidence_id) AS links
FROM event e LEFT JOIN event_evidence ee ON ee.event_id = e.id
GROUP BY e.id
HAVING COUNT(ee.evidence_id) < 2
   AND (e.analyst_justification IS NULL OR e.analyst_justification = '');
