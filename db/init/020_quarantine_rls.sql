-- 020: DB-level quarantine enforcement + RLS roles (idempotent).
-- Service-layer 422 stays; this closes the direct-SQL bypass the audit flagged.
-- Rule v1: hypothesis_evidence may reference ONLY evidence.provenance_class='REAL'.
-- (021 relaxes exactly one exception: SYNTHETIC allowed for AUTO_RED_TEAM training hypotheses.)

-- Roles: no login; app SET ROLEs into them. Safe to re-run.
DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'app_real') THEN
    CREATE ROLE app_real NOLOGIN;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'app_training') THEN
    CREATE ROLE app_training NOLOGIN;
  END IF;
END $$;

-- Ensure hypothesis.origin exists before creating hypothesis_evidence RLS policies
-- (021_ach_claims.sql also runs ADD COLUMN IF NOT EXISTS + adds constraints idempotently).
ALTER TABLE hypothesis ADD COLUMN IF NOT EXISTS origin VARCHAR(16) NOT NULL DEFAULT 'ANALYST';

-- Grant schema, table/view, and sequence access for existing (001..020) and future (021..035+) objects.
GRANT USAGE ON SCHEMA public TO app_real, app_training;
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO app_real, app_training;
GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA public TO app_real, app_training;
ALTER DEFAULT PRIVILEGES IN SCHEMA public
  GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO app_real, app_training;
ALTER DEFAULT PRIVILEGES IN SCHEMA public
  GRANT USAGE, SELECT ON SEQUENCES TO app_real, app_training;

-- RLS: FORCE so even table owners (docker postgres superuser) are constrained.
ALTER TABLE evidence ENABLE ROW LEVEL SECURITY;
ALTER TABLE evidence FORCE ROW LEVEL SECURITY;
ALTER TABLE hypothesis_evidence ENABLE ROW LEVEL SECURITY;
ALTER TABLE hypothesis_evidence FORCE ROW LEVEL SECURITY;

-- evidence policies:
--   app_real: can read/insert/update REAL and UNVERIFIED (for triage & promotion); SYNTHETIC is blocked.
--   app_training: can read/insert/update all provenance classes.
--   DELETE: intentionally no FOR DELETE policy (blocked by both RLS default-deny and trg_evidence_chain).
DROP POLICY IF EXISTS evidence_real_only ON evidence;
CREATE POLICY evidence_real_only ON evidence
  FOR SELECT TO app_real
  USING (provenance_class IN ('REAL', 'UNVERIFIED'));

DROP POLICY IF EXISTS evidence_training_all ON evidence;
CREATE POLICY evidence_training_all ON evidence
  FOR SELECT TO app_training
  USING (true);

DROP POLICY IF EXISTS evidence_write_real ON evidence;
CREATE POLICY evidence_write_real ON evidence
  FOR INSERT TO app_real
  WITH CHECK (provenance_class IN ('REAL', 'UNVERIFIED'));

DROP POLICY IF EXISTS evidence_update_real ON evidence;
CREATE POLICY evidence_update_real ON evidence
  FOR UPDATE TO app_real
  USING (provenance_class IN ('REAL', 'UNVERIFIED'))
  WITH CHECK (provenance_class IN ('REAL', 'UNVERIFIED'));

DROP POLICY IF EXISTS evidence_write_training ON evidence;
CREATE POLICY evidence_write_training ON evidence
  FOR INSERT TO app_training
  WITH CHECK (true);

DROP POLICY IF EXISTS evidence_update_training ON evidence;
CREATE POLICY evidence_update_training ON evidence
  FOR UPDATE TO app_training
  USING (true)
  WITH CHECK (true);

-- hypothesis_evidence policies (SELECT, INSERT, and UPDATE are required for INSERT ... ON CONFLICT DO UPDATE):
--   app_real: may read/attach/update links ONLY to REAL evidence.
--   app_training: may read all links; may attach/update REAL evidence or SYNTHETIC evidence on AUTO_RED_TEAM hypotheses.
DROP POLICY IF EXISTS hypothesis_evidence_select_real ON hypothesis_evidence;
CREATE POLICY hypothesis_evidence_select_real ON hypothesis_evidence
  FOR SELECT TO app_real
  USING (
    EXISTS (
      SELECT 1 FROM evidence e
      WHERE e.id = hypothesis_evidence.evidence_id
        AND e.provenance_class = 'REAL'
    )
  );

DROP POLICY IF EXISTS hypothesis_evidence_insert_real ON hypothesis_evidence;
CREATE POLICY hypothesis_evidence_insert_real ON hypothesis_evidence
  FOR INSERT TO app_real
  WITH CHECK (
    EXISTS (
      SELECT 1 FROM evidence e
      WHERE e.id = hypothesis_evidence.evidence_id
        AND e.provenance_class = 'REAL'
    )
  );

DROP POLICY IF EXISTS hypothesis_evidence_update_real ON hypothesis_evidence;
CREATE POLICY hypothesis_evidence_update_real ON hypothesis_evidence
  FOR UPDATE TO app_real
  USING (
    EXISTS (
      SELECT 1 FROM evidence e
      WHERE e.id = hypothesis_evidence.evidence_id
        AND e.provenance_class = 'REAL'
    )
  )
  WITH CHECK (
    EXISTS (
      SELECT 1 FROM evidence e
      WHERE e.id = hypothesis_evidence.evidence_id
        AND e.provenance_class = 'REAL'
    )
  );

DROP POLICY IF EXISTS hypothesis_evidence_select_training ON hypothesis_evidence;
CREATE POLICY hypothesis_evidence_select_training ON hypothesis_evidence
  FOR SELECT TO app_training
  USING (true);

DROP POLICY IF EXISTS hypothesis_evidence_insert_training ON hypothesis_evidence;
CREATE POLICY hypothesis_evidence_insert_training ON hypothesis_evidence
  FOR INSERT TO app_training
  WITH CHECK (
    EXISTS (
      SELECT 1 FROM evidence e
      JOIN hypothesis h ON h.id = hypothesis_evidence.hypothesis_id
      WHERE e.id = hypothesis_evidence.evidence_id
        AND (e.provenance_class = 'REAL'
             OR (e.provenance_class = 'SYNTHETIC' AND h.origin = 'AUTO_RED_TEAM'))
    )
  );

DROP POLICY IF EXISTS hypothesis_evidence_update_training ON hypothesis_evidence;
CREATE POLICY hypothesis_evidence_update_training ON hypothesis_evidence
  FOR UPDATE TO app_training
  USING (true)
  WITH CHECK (
    EXISTS (
      SELECT 1 FROM evidence e
      JOIN hypothesis h ON h.id = hypothesis_evidence.hypothesis_id
      WHERE e.id = hypothesis_evidence.evidence_id
        AND (e.provenance_class = 'REAL'
             OR (e.provenance_class = 'SYNTHETIC' AND h.origin = 'AUTO_RED_TEAM'))
    )
  );

-- DB trigger: the invariant, enforced for every writer including superuser bypass of RLS.
-- Preserve 021_ach_claims.sql v2 function (AUTO_RED_TEAM exception) when 020 is re-applied idempotently.
DO $$
BEGIN
  IF NOT EXISTS (
    SELECT 1 FROM pg_proc
    WHERE proname = 'hypothesis_evidence_quarantine'
      AND prosrc LIKE '%AUTO_RED_TEAM%'
  ) THEN
    CREATE OR REPLACE FUNCTION hypothesis_evidence_quarantine() RETURNS trigger AS $fn$
    DECLARE
      tier TEXT;
    BEGIN
      SELECT provenance_class INTO tier FROM evidence WHERE id = NEW.evidence_id;
      IF NOT FOUND THEN
        RAISE EXCEPTION 'hypothesis_evidence: evidence % not found', NEW.evidence_id;
      END IF;
      IF tier IS DISTINCT FROM 'REAL' THEN
        RAISE EXCEPTION 'quarantined: % tier evidence cannot link to real hypothesis (evidence %)', tier, NEW.evidence_id;
      END IF;
      RETURN NEW;
    END;
    $fn$ LANGUAGE plpgsql;
  END IF;
END $$;

DROP TRIGGER IF EXISTS trg_hypothesis_evidence_quarantine ON hypothesis_evidence;
CREATE TRIGGER trg_hypothesis_evidence_quarantine
  BEFORE INSERT OR UPDATE ON hypothesis_evidence
  FOR EACH ROW EXECUTE FUNCTION hypothesis_evidence_quarantine();
