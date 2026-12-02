-- Batch 7 (M2): text embeddings beside (never mixed with) image vectors.
-- Separate 384-D table under the same provenance guard pattern: model pinned,
-- revision recorded, random weights refused. Vectors are written/read as
-- "[...]" literals over native SQL only — no JPA type mapping exists anywhere
-- in this codebase, and none is introduced here. HNSW later if corpus justifies.
CREATE TABLE IF NOT EXISTS text_embedding (
    id UUID PRIMARY KEY,
    evidence_id UUID REFERENCES evidence(id) ON DELETE CASCADE,
    model VARCHAR(256) NOT NULL DEFAULT 'sentence-transformers/all-MiniLM-L6-v2',
    model_revision VARCHAR(64),
    dim INTEGER NOT NULL DEFAULT 384,
    embedding vector(384) NOT NULL,
    chunk INTEGER NOT NULL DEFAULT 0,
    text_excerpt TEXT,
    created_at TIMESTAMPTZ DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT text_embedding_chunk_unique UNIQUE (evidence_id, chunk)
);
CREATE INDEX IF NOT EXISTS idx_text_embedding_evidence ON text_embedding(evidence_id);
