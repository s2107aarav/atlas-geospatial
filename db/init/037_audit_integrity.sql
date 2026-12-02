-- Preserve existing chain commitments while verifying every provenance tier.
BEGIN;
CREATE OR REPLACE FUNCTION evidence_chain_trigger() RETURNS trigger AS $$
DECLARE
  prev_hash TEXT;
  payload TEXT;
  old_payload JSONB;
  new_payload JSONB;
BEGIN
  IF TG_OP = 'INSERT' THEN
    PERFORM pg_advisory_xact_lock(hashtext('evidence_chain_v2'));
    NEW.chain_version := 2;
    NEW.chain_sequence := nextval('evidence_chain_sequence_seq');
    SELECT chain_hash INTO prev_hash FROM evidence
      WHERE chain_version = 2 AND chain_hash IS NOT NULL
      ORDER BY chain_sequence DESC NULLS LAST, created_at DESC, id DESC LIMIT 1;
    IF prev_hash IS NULL THEN
      SELECT chain_hash INTO prev_hash FROM evidence
        WHERE chain_version = 1 AND chain_hash IS NOT NULL
        ORDER BY chain_sequence DESC NULLS LAST, created_at DESC, id DESC LIMIT 1;
    END IF;
    NEW.prior_hash := COALESCE(prev_hash, 'GENESIS');
    payload := (to_jsonb(NEW) - 'chain_hash' - 'prior_hash' - 'provenance_class')::text;
    NEW.chain_hash := encode(digest(NEW.prior_hash || '|' || payload, 'sha256'), 'hex');
    RETURN NEW;
  ELSIF TG_OP = 'UPDATE' THEN
    old_payload := to_jsonb(OLD) - 'provenance_class';
    new_payload := to_jsonb(NEW) - 'provenance_class';
    IF old_payload IS DISTINCT FROM new_payload THEN
      RAISE EXCEPTION 'immutable evidence metadata, chain fields, or content changed';
    END IF;
    IF OLD.provenance_class IS DISTINCT FROM NEW.provenance_class THEN
      IF NOT (OLD.provenance_class = 'UNVERIFIED' AND NEW.provenance_class = 'REAL'
              AND EXISTS (SELECT 1 FROM evidence_promotion p WHERE p.evidence_id = OLD.id)) THEN
        RAISE EXCEPTION 'invalid provenance transition % -> %', OLD.provenance_class, NEW.provenance_class;
      END IF;
    END IF;
    RETURN NEW;
  ELSE
    RAISE EXCEPTION 'evidence rows are append-only (no DELETE)';
  END IF;
END;
$$ LANGUAGE plpgsql;

ALTER FUNCTION evidence_chain_trigger() SECURITY DEFINER;
ALTER FUNCTION evidence_chain_trigger() SET search_path = public, pg_temp;
REVOKE EXECUTE ON FUNCTION evidence_chain_trigger() FROM PUBLIC;

CREATE OR REPLACE FUNCTION evidence_chain_failures()
RETURNS TABLE(evidence_id UUID, reason TEXT) AS $$
DECLARE
  r evidence%ROWTYPE;
  expected_prior TEXT := 'GENESIS';
  expected_hash TEXT;
  payload TEXT;
BEGIN
  SELECT prior_hash INTO expected_prior FROM evidence
    WHERE chain_version = 2 ORDER BY chain_sequence LIMIT 1;
  IF expected_prior IS NOT NULL AND expected_prior IS DISTINCT FROM 'GENESIS' AND NOT EXISTS (
      SELECT 1 FROM evidence WHERE chain_version = 1 AND chain_hash = expected_prior
  ) THEN
    evidence_id := NULL;
    reason := 'invalid-legacy-anchor';
    RETURN NEXT;
  END IF;
  expected_prior := COALESCE(expected_prior, 'GENESIS');
  FOR r IN SELECT * FROM evidence WHERE chain_version = 2 ORDER BY chain_sequence LOOP
    IF r.prior_hash IS DISTINCT FROM expected_prior THEN
      evidence_id := r.id;
      reason := 'prior-hash-mismatch';
      RETURN NEXT;
    END IF;
    payload := (to_jsonb(r) - 'chain_hash' - 'prior_hash' - 'provenance_class')::text;
    expected_hash := encode(digest(expected_prior || '|' || payload, 'sha256'), 'hex');
    IF r.chain_hash IS DISTINCT FROM expected_hash THEN
      evidence_id := r.id;
      reason := 'chain-hash-mismatch';
      RETURN NEXT;
    END IF;
    expected_prior := r.chain_hash;
  END LOOP;
END;
$$ LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = public, pg_temp;

REVOKE EXECUTE ON FUNCTION evidence_chain_failures() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION evidence_chain_failures() TO app_real, app_training;

ALTER TABLE planned_action DROP CONSTRAINT IF EXISTS planned_status_check;
ALTER TABLE planned_action ADD CONSTRAINT planned_status_check
  CHECK (status IN ('PROPOSED','APPROVED','REJECTED','EXECUTING','EXECUTED','FAILED'));

ALTER TABLE stac_scene DROP CONSTRAINT IF EXISTS stac_scene_item_unique;
ALTER TABLE stac_scene ADD CONSTRAINT stac_scene_item_unique
  UNIQUE (investigation_id, collection, item_id);

CREATE INDEX IF NOT EXISTS idx_journal_order
  ON investigation_journal(investigation_id, created_at, id);

DO $$ BEGIN
  EXECUTE format('ALTER DATABASE %I SET hnsw.ef_search = 128', current_database());
  EXECUTE format('ALTER DATABASE %I SET hnsw.iterative_scan = ''relaxed_order''', current_database());
  EXECUTE format('ALTER DATABASE %I SET hnsw.max_scan_tuples = 100000', current_database());
END $$;
COMMIT;
