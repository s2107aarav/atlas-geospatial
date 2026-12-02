-- 034: evidence commitment v2 and append-only provenance transition record.
--
-- v1 committed only content hash, transform JSON, creation time and the then
-- current provenance class. Promotion later changed provenance_class, making
-- the formula impossible to recompute. v2 commits every immutable evidence
-- column through PostgreSQL's canonical jsonb text, excludes the mutable
-- provenance projection, and gives inserts a serialized sequence.

ALTER TABLE evidence ADD COLUMN IF NOT EXISTS chain_sequence BIGSERIAL;
ALTER TABLE evidence ADD COLUMN IF NOT EXISTS chain_version SMALLINT NOT NULL DEFAULT 1;
ALTER TABLE evidence ALTER COLUMN chain_version SET DEFAULT 2;
-- Sequence allocation must occur after the advisory lock. A column default is
-- evaluated before the trigger and can disagree with lock acquisition order.
ALTER TABLE evidence ALTER COLUMN chain_sequence DROP DEFAULT;
DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'evidence_synthetic_tier_consistency') THEN
    ALTER TABLE evidence ADD CONSTRAINT evidence_synthetic_tier_consistency
      CHECK (synthetic = (provenance_class = 'SYNTHETIC'));
  END IF;
END $$;
CREATE UNIQUE INDEX IF NOT EXISTS idx_evidence_chain_sequence
  ON evidence(chain_sequence) WHERE chain_sequence IS NOT NULL;
GRANT USAGE, SELECT ON SEQUENCE evidence_chain_sequence_seq TO app_real, app_training;

ALTER TABLE evidence_promotion ADD COLUMN IF NOT EXISTS previous_class VARCHAR(16);
ALTER TABLE evidence_promotion ADD COLUMN IF NOT EXISTS new_class VARCHAR(16);
ALTER TABLE evidence_promotion ADD COLUMN IF NOT EXISTS event_hash VARCHAR(64);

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
      WHERE chain_hash IS NOT NULL
      ORDER BY chain_sequence DESC NULLS LAST, created_at DESC, id DESC LIMIT 1;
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

CREATE OR REPLACE FUNCTION evidence_promotion_guard() RETURNS trigger AS $$
DECLARE
  tier TEXT;
  is_synthetic BOOLEAN;
  content_hash TEXT;
  transforms JSONB;
BEGIN
  IF TG_OP <> 'INSERT' THEN
    RAISE EXCEPTION 'evidence promotion events are append-only';
  END IF;
  SELECT provenance_class, synthetic, sha256, transform_chain
    INTO tier, is_synthetic, content_hash, transforms
    FROM evidence WHERE id = NEW.evidence_id FOR UPDATE;
  IF NOT FOUND THEN
    RAISE EXCEPTION 'evidence promotion target not found: %', NEW.evidence_id;
  END IF;
  IF tier <> 'UNVERIFIED' OR is_synthetic THEN
    RAISE EXCEPTION 'only non-synthetic UNVERIFIED evidence can be promoted';
  END IF;
  IF content_hash IS NULL OR transforms IS NULL THEN
    RAISE EXCEPTION 'promotion requires content hash and transform chain';
  END IF;
  NEW.previous_class := 'UNVERIFIED';
  NEW.new_class := 'REAL';
  NEW.event_hash := encode(digest(
    NEW.evidence_id::text || '|' || NEW.previous_class || '|' || NEW.new_class || '|'
    || NEW.reviewer || '|' || NEW.justification || '|' || NEW.promoted_at::text,
    'sha256'), 'hex');
  RETURN NEW;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_evidence_promotion_guard ON evidence_promotion;
CREATE TRIGGER trg_evidence_promotion_guard
  BEFORE INSERT OR UPDATE OR DELETE ON evidence_promotion
  FOR EACH ROW EXECUTE FUNCTION evidence_promotion_guard();

-- Returns one row per v2 chain failure. An empty result verifies the v2 chain.
CREATE OR REPLACE FUNCTION evidence_chain_failures()
RETURNS TABLE(evidence_id UUID, reason TEXT) AS $$
DECLARE
  r evidence%ROWTYPE;
  expected_prior TEXT := 'GENESIS';
  expected_hash TEXT;
  payload TEXT;
BEGIN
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
$$ LANGUAGE plpgsql STABLE;
