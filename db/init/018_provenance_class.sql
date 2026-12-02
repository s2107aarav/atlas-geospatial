-- 018: provenance tiers + tamper-evident hash chain (additive, idempotent).
-- Replaces boolean `synthetic` polarity (default FALSE = "real") with
-- provenance_class ENUM-as-TEXT: REAL | UNVERIFIED | SYNTHETIC, default UNVERIFIED.
-- Old rows: synthetic=TRUE -> SYNTHETIC, else UNVERIFIED (never auto-REAL).
-- Also adds prior_hash/chain_hash for pgcrypto chain (trigger lands in 019),
-- plus evidence_promotion audit for human-signed REAL promotion.

-- pgcrypto needed for digest() in 019 trigger; safe if already present.
CREATE EXTENSION IF NOT EXISTS pgcrypto;

ALTER TABLE evidence ADD COLUMN IF NOT EXISTS provenance_class VARCHAR(16) NOT NULL DEFAULT 'UNVERIFIED';
ALTER TABLE evidence ADD COLUMN IF NOT EXISTS prior_hash VARCHAR(64);
ALTER TABLE evidence ADD COLUMN IF NOT EXISTS chain_hash VARCHAR(64);

-- Backfill once: SYNTHETIC where legacy flag true, else UNVERIFIED.
UPDATE evidence SET provenance_class = 'SYNTHETIC' WHERE synthetic = TRUE AND provenance_class = 'UNVERIFIED';
-- Any legacy FALSE rows stay UNVERIFIED (deliberate: unverified upload != real).

DO $$
BEGIN
  IF NOT EXISTS (
    SELECT 1 FROM pg_constraint WHERE conname = 'evidence_provenance_check'
  ) THEN
    ALTER TABLE evidence ADD CONSTRAINT evidence_provenance_check
      CHECK (provenance_class IN ('REAL','UNVERIFIED','SYNTHETIC'));
  END IF;
END $$;

CREATE INDEX IF NOT EXISTS idx_evidence_provenance ON evidence(provenance_class);
CREATE INDEX IF NOT EXISTS idx_evidence_investigation_provenance ON evidence(investigation_id, provenance_class);

-- Human-signed promotion to REAL: the only path UNVERIFIED -> REAL.
CREATE TABLE IF NOT EXISTS evidence_promotion (
  evidence_id UUID PRIMARY KEY REFERENCES evidence(id) ON DELETE CASCADE,
  reviewer VARCHAR(256) NOT NULL,
  justification TEXT NOT NULL,
  promoted_at TIMESTAMPTZ DEFAULT CURRENT_TIMESTAMP,
  CHECK (char_length(justification) >= 10)
);

-- Extended quarantine view: base verifiability + tier rule.
-- REAL assessment eligibility = REAL tier + hash + transform chain.
CREATE OR REPLACE VIEW v_quarantine_violations AS
SELECT id, investigation_id, source_type,
       CASE
         WHEN provenance_class = 'SYNTHETIC' THEN 'synthetic-tier'
         WHEN provenance_class != 'REAL' THEN 'unverified-tier'
         WHEN sha256 IS NULL THEN 'missing-hash'
         ELSE 'missing-transform'
       END AS reason
FROM evidence
WHERE provenance_class != 'REAL' OR sha256 IS NULL OR transform_chain IS NULL;
