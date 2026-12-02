-- 019: tamper-evident hash chain on evidence (pgcrypto, advisory-lock serialized).
-- chain_hash = sha256(prior_hash || content_sha256 || transform_chain || created_at || provenance_class)
-- prior_hash = previous max(chain_hash) at insert time, serialized per-table.
-- UPDATE/DELETE on evidence chain columns blocked; journal immutability lands separately.

CREATE EXTENSION IF NOT EXISTS pgcrypto;

CREATE OR REPLACE FUNCTION evidence_chain_trigger() RETURNS trigger AS $$
DECLARE
  prev_hash TEXT;
  content TEXT;
BEGIN
  -- Serialize chain-head computation to avoid forks under concurrent inserts.
  PERFORM pg_advisory_xact_lock(hashtext('evidence_chain'));

  IF TG_OP = 'INSERT' THEN
    SELECT chain_hash INTO prev_hash FROM evidence
      WHERE chain_hash IS NOT NULL ORDER BY created_at DESC, id DESC LIMIT 1;
    IF prev_hash IS NULL THEN
      prev_hash := 'GENESIS';
    END IF;
    NEW.prior_hash := prev_hash;
    content := COALESCE(prev_hash,'GENESIS')
      || '|' || COALESCE(NEW.sha256,'')
      || '|' || COALESCE(NEW.transform_chain::text,'')
      || '|' || COALESCE(NEW.created_at::text, CURRENT_TIMESTAMP::text)
      || '|' || COALESCE(NEW.provenance_class,'UNVERIFIED');
    NEW.chain_hash := encode(digest(content, 'sha256'), 'hex');
    RETURN NEW;
  ELSIF TG_OP = 'UPDATE' THEN
    IF OLD.chain_hash IS DISTINCT FROM NEW.chain_hash
       OR OLD.prior_hash IS DISTINCT FROM NEW.prior_hash THEN
      RAISE EXCEPTION 'evidence chain columns are immutable (use new row + supersedes link)';
    END IF;
    RETURN NEW;
  ELSE
    RAISE EXCEPTION 'evidence rows are append-only (no DELETE)';
  END IF;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_evidence_chain ON evidence;
CREATE TRIGGER trg_evidence_chain
  BEFORE INSERT OR UPDATE OR DELETE ON evidence
  FOR EACH ROW EXECUTE FUNCTION evidence_chain_trigger();
