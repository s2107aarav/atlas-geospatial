-- 028: Phase 9 source reliability (Admiralty-style, analyst-set, auditable).
-- reliability A (reliable) .. F (cannot be judged); NULL = ungraded.
-- Grades are set by analysts with a reason, never auto-computed. Track
-- records (corroborated/contradicted/used) are computed live per case by
-- SourceReliabilityService — no global counters to go stale and lie.
ALTER TABLE source_registry ADD COLUMN IF NOT EXISTS reliability VARCHAR(1);
ALTER TABLE source_registry ADD COLUMN IF NOT EXISTS reliability_set_by VARCHAR(256);
ALTER TABLE source_registry ADD COLUMN IF NOT EXISTS reliability_set_at TIMESTAMPTZ;
ALTER TABLE source_registry ADD COLUMN IF NOT EXISTS reliability_reason TEXT;
DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'source_reliability_check') THEN
    ALTER TABLE source_registry ADD CONSTRAINT source_reliability_check
      CHECK (reliability IS NULL OR reliability IN ('A','B','C','D','E','F'));
  END IF;
END $$;
