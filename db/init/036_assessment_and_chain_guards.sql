-- Writable claims must cite case-local REAL evidence. The trigger guards both
-- HTTP writes and other clients of the database without rewriting historic rows.
CREATE OR REPLACE FUNCTION assessment_claim_citations_guard() RETURNS trigger
LANGUAGE plpgsql SET search_path = pg_catalog, public AS $$
BEGIN
  IF NEW.investigation_id IS NULL OR btrim(NEW.text) = '' THEN
    RAISE EXCEPTION 'assessment claim requires an investigation and text' USING ERRCODE = '23514';
  END IF;
  IF (NEW.status = 'SUPPORTED' AND cardinality(NEW.evidence_ids) = 0)
      OR cardinality(NEW.evidence_ids) <> (
          SELECT count(DISTINCT id) FROM unnest(NEW.evidence_ids) AS cited(id)
      ) THEN
    RAISE EXCEPTION 'assessment claim requires distinct evidence ids and supported claims need at least one'
      USING ERRCODE = '23514';
  END IF;
  IF EXISTS (
    SELECT 1 FROM unnest(NEW.evidence_ids) AS cited(id)
    LEFT JOIN evidence e ON e.id = cited.id
    WHERE e.investigation_id IS DISTINCT FROM NEW.investigation_id
       OR e.provenance_class IS DISTINCT FROM 'REAL'
  ) THEN
    RAISE EXCEPTION 'assessment claim cites evidence outside the investigation or outside the REAL tier'
      USING ERRCODE = '23514';
  END IF;
  RETURN NEW;
END;
$$;

DROP TRIGGER IF EXISTS trg_assessment_claim_citations ON assessment_claim;
CREATE TRIGGER trg_assessment_claim_citations
  BEFORE INSERT OR UPDATE ON assessment_claim
  FOR EACH ROW EXECUTE FUNCTION assessment_claim_citations_guard();

-- The global predecessor must be selected with the same visibility for both
-- application roles. The migration owner must be able to see every tier even
-- under FORCE ROW LEVEL SECURITY, as is the case for the Compose init owner.
ALTER FUNCTION evidence_chain_trigger() SECURITY DEFINER;
ALTER FUNCTION evidence_chain_trigger() SET search_path = pg_catalog, public;
REVOKE EXECUTE ON FUNCTION evidence_chain_trigger() FROM PUBLIC;
