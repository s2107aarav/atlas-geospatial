-- 026: GeoRSCLIP vision-language vectors beside (never mixed with) Prithvi.
-- 512-D RS-tuned image embeddings for natural-language → imagery retrieval.
-- Model pinned (Zilun/GeoRSCLIP RS5M ViT-B/32 @4920188e); revision recorded
-- per row; NULL = not yet backfilled (never a stub). HNSW later if corpus
-- and latency justify it; brute-force cosine over 27k rows is the baseline.
ALTER TABLE tactical_terrain ADD COLUMN IF NOT EXISTS remoteclip_vec vector(512);
ALTER TABLE tactical_terrain ADD COLUMN IF NOT EXISTS remoteclip_model VARCHAR(256);
ALTER TABLE tactical_terrain ADD COLUMN IF NOT EXISTS remoteclip_revision VARCHAR(64);
ALTER TABLE tactical_terrain ADD COLUMN IF NOT EXISTS remoteclip_preprocessing VARCHAR(64);
