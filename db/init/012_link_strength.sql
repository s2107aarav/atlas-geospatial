-- Batch 1: analyst strength word per hypothesis-evidence link.
-- Existing NULLs stay NULL = ungraded (honest); new links default MODERATE in service.
ALTER TABLE hypothesis_evidence ADD COLUMN IF NOT EXISTS strength VARCHAR(16);
ALTER TABLE hypothesis_evidence DROP CONSTRAINT IF EXISTS he_strength_check;
ALTER TABLE hypothesis_evidence ADD CONSTRAINT he_strength_check
    CHECK (strength IS NULL OR strength IN ('STRONG','MODERATE','WEAK'));
