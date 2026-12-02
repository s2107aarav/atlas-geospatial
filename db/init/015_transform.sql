-- Batch 5 (E3-lite): persisted pipeline derivation ledger. Answers
-- "how did you get this number" per mission: each step names its tool,
-- parameters, input hash and output hash. Steps are backend-observed
-- (upload/preprocess/infer/search); worker-internal math stays in worker logs.
CREATE TABLE IF NOT EXISTS transform_step (
    id UUID PRIMARY KEY,
    task_id UUID,
    investigation_id UUID REFERENCES investigation(id),
    step VARCHAR(64) NOT NULL,
    tool VARCHAR(256),
    params TEXT,
    input_hash VARCHAR(64),
    output_hash VARCHAR(64),
    created_at TIMESTAMPTZ DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_transform_task ON transform_step(task_id);
