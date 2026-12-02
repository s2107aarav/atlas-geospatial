-- 021: ACH matrix + claim ledger + red-team origin (additive, idempotent).
-- ACH: analyst ratings per hypothesis×evidence cell; diagnosticity derived in service.
-- Claim ledger: constrained-draft sentences, each citable or struck.
-- Origin: AUTO_RED_TEAM hypotheses train on SYNTHETIC but can never conclude.

ALTER TABLE hypothesis ADD COLUMN IF NOT EXISTS origin VARCHAR(16) NOT NULL DEFAULT 'ANALYST';
DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'hypothesis_origin_check') THEN
    ALTER TABLE hypothesis ADD CONSTRAINT hypothesis_origin_check
      CHECK (origin IN ('ANALYST','AUTO_RED_TEAM'));
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'hypothesis_redteam_open_check') THEN
    ALTER TABLE hypothesis ADD CONSTRAINT hypothesis_redteam_open_check
      CHECK (origin != 'AUTO_RED_TEAM' OR status = 'OPEN');
  END IF;
END $$;
CREATE INDEX IF NOT EXISTS idx_hypothesis_origin ON hypothesis(origin);

CREATE TABLE IF NOT EXISTS ach_cell (
  hypothesis_id UUID REFERENCES hypothesis(id) ON DELETE CASCADE,
  evidence_id UUID REFERENCES evidence(id) ON DELETE CASCADE,
  rating VARCHAR(8) NOT NULL DEFAULT 'N',
  rationale TEXT,
  analyst VARCHAR(128),
  rated_at TIMESTAMPTZ DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (hypothesis_id, evidence_id),
  CONSTRAINT ach_rating_check CHECK (rating IN ('CC','C','N','I','II'))
);
CREATE INDEX IF NOT EXISTS idx_ach_evidence ON ach_cell(evidence_id);

CREATE TABLE IF NOT EXISTS assessment_claim (
  id UUID PRIMARY KEY,
  investigation_id UUID REFERENCES investigation(id) ON DELETE CASCADE,
  text TEXT NOT NULL,
  evidence_ids UUID[] NOT NULL DEFAULT '{}',
  nli_score REAL,
  status VARCHAR(16) NOT NULL DEFAULT 'UNVERIFIED',
  created_at TIMESTAMPTZ DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT claim_status_check CHECK (status IN ('SUPPORTED','UNVERIFIED','STRUCK'))
);
CREATE INDEX IF NOT EXISTS idx_claim_investigation ON assessment_claim(investigation_id);

-- v2 quarantine trigger: same REAL-only rule, except SYNTHETIC may link to
-- AUTO_RED_TEAM hypotheses (training only). UNVERIFIED still never links.
CREATE OR REPLACE FUNCTION hypothesis_evidence_quarantine() RETURNS trigger AS $$
DECLARE
  tier TEXT;
  h_origin TEXT;
BEGIN
  SELECT provenance_class INTO tier FROM evidence WHERE id = NEW.evidence_id;
  IF NOT FOUND THEN
    RAISE EXCEPTION 'hypothesis_evidence: evidence % not found', NEW.evidence_id;
  END IF;
  SELECT origin INTO h_origin FROM hypothesis WHERE id = NEW.hypothesis_id;
  IF NOT FOUND THEN
    RAISE EXCEPTION 'hypothesis_evidence: hypothesis % not found', NEW.hypothesis_id;
  END IF;
  IF tier = 'REAL' THEN
    RETURN NEW;
  END IF;
  IF tier = 'SYNTHETIC' AND h_origin = 'AUTO_RED_TEAM' THEN
    RETURN NEW;
  END IF;
  RAISE EXCEPTION 'quarantined: % tier evidence cannot link to % hypothesis (evidence %)', tier, h_origin, NEW.evidence_id;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_hypothesis_evidence_quarantine ON hypothesis_evidence;
CREATE TRIGGER trg_hypothesis_evidence_quarantine
  BEFORE INSERT OR UPDATE ON hypothesis_evidence
  FOR EACH ROW EXECUTE FUNCTION hypothesis_evidence_quarantine();
