-- 027: Phase 6 joint entity resolution adds REJECTED.
-- REJECTED = confidently different (far apart + disjoint time, or near-zero
-- name similarity with zero shared signals). It is a verdict like the other
-- grades: analyst-visible, reasoned, never a silent merge or silent drop.
ALTER TABLE entity DROP CONSTRAINT IF EXISTS entity_resolution_check;
ALTER TABLE entity ADD CONSTRAINT entity_resolution_check
  CHECK (resolution IN ('CONFIRMED','PROBABLE','POSSIBLE','UNRESOLVED','REJECTED'));
