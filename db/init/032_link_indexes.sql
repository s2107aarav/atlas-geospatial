-- 032: Phase 18 reverse-lookup indexes on link tables. Forward lookups
-- (by entity/event/hypothesis) use the composite pkeys; evidence-side joins
-- (quarantine audits, metrics, graph loads filtering by evidence) did not.
CREATE INDEX IF NOT EXISTS idx_entity_evidence_evidence ON entity_evidence(evidence_id);
CREATE INDEX IF NOT EXISTS idx_event_evidence_evidence ON event_evidence(evidence_id);
CREATE INDEX IF NOT EXISTS idx_hypothesis_evidence_evidence ON hypothesis_evidence(evidence_id);
