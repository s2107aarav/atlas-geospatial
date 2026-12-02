-- Item 4: intake support. No new tables: documents, structured files, URLs and
-- analyst observations all land in evidence with distinct ingest_method values.
-- Vocabulary: UPLOAD, STAC_INGEST, DOCUMENT_INTAKE, STRUCTURED_INTAKE, URL_FETCH,
-- ANALYST_CREATED, PIPELINE. Source types add DOCUMENT, STRUCTURED, WEB_DOCUMENT.
CREATE INDEX IF NOT EXISTS idx_evidence_source ON evidence(source_type);
CREATE INDEX IF NOT EXISTS idx_evidence_ingest ON evidence(ingest_method);
