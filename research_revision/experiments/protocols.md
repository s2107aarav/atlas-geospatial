# Frozen Experimental Protocols

Protocol freeze date: 2026-10-08 (Asia/Kolkata)

These protocols were written after the initial code and manuscript audit and before collecting the revised-paper results. Any later deviation must be recorded in the result artifact.

## P1 Controlled integrity benchmark

- Population: 50 internally constructed cases spanning valid ingestion, byte tampering, protected-metadata edits, chain edits, deletion, reordering, provenance promotion, quarantine, replay edits, missing evidence, irrelevant but structurally valid evidence, contradictory evidence, and concurrent inserts.
- Unit: one attempted operation or verification case.
- Ground truth: expected accept, reject, or outside-threat-model status recorded before execution.
- Primary metrics: TP, FP, TN, FN, precision, recall, F1, false-rejection rate, and unsupported-evidence acceptance rate, with raw denominators.
- Baselines: application-only policy checks where they can be instantiated without a database; database trigger and replay verification for the full supported workflow.
- Important limitation: internally constructed cases are regression-style evidence, not an independent user study. Semantically false metadata supplied before ingestion is outside cryptographic detection unless contradicted by another source.

## P2 Workflow ablation

- Population: the same held-fixed scenario definitions as P1, grouped by invalid evidence, unsupported claims, contradictions, and valid controls.
- Configurations: A0 citation/retrieval presence only; A1 provenance and quarantine; A2 A1 plus deterministic contradiction rules; A3 A2 plus implemented citation existence and case-membership checks plus replay verification.
- Outcomes: invalid evidence accepted, unsupported claims accepted, expected contradictions surfaced, valid controls rejected, justified abstentions, lineage completeness, and replay success.
- No semantic-entailment component is credited because none is implemented.

### Deployed workflow follow-up on 2026-11-27

The API experiment was redefined to measure one deployed configuration.
It includes eight valid promotions, eight synthetic promotion attempts,
four conflicting stances and four matched controls, and eight invalid
claim citations spread across four reference errors. Fixtures are local and
labeled. Each JSON case records its expected and observed outcome. Gate
subsets remain the scope of the separate rule-level experiment.

## P3 GeoRSCLIP cross-modal retrieval

- Dataset: official RSITMD test split in `data/eval/rsitmd/dataset_RSITMD.json`, 452 images and five captions per image.
- Model: local GeoRSCLIP RS5M ViT-B/32 checkpoint with repository revision recorded by the evaluator.
- Similarity: L2-normalized dot product.
- Metrics: text-to-image and image-to-text Recall@1, Recall@5, Recall@10, plus arithmetic mean recall.
- Relevance: only the five dataset captions paired to each image are relevant. No same-category proxy is used.
- Exclusions: no tuning, no filename labels, and no query image in a text-to-image candidate identity shortcut.

## P4 Prithvi contract and proxy retrieval

- Contract test: verify the pinned checkpoint produces finite, unit-normalized 768-dimensional vectors and fails closed on missing or incompatible weights.
- Source mapping: Sentinel-2/EuroSAT source bands B02, B03, B04, B8A, B11, B12 map to physical channels Blue, Green, Red, narrow NIR, SWIR1, SWIR2. Legacy rows produced from EuroSAT B02-B07 are incompatible and excluded.
- If compute permits, evaluate a deterministic stratified subset of EuroSAT with leave-one-out same-class retrieval. This is a land-cover category proxy, not investigative relevance.
- Modes: exact embedding cosine, spectral-only, and the configured hybrid score. Query identity is excluded. No test-set weight tuning is permitted.

## P5 Replay verification

- Cases: untouched bundle, edited row, missing row, reordered row, altered hash, incompatible version, broken foreign key, and modified journal chain.
- Guarantee measured: structural and cryptographic verification of the exported state. Model inference reexecution is reported separately and is not implied by a valid bundle hash.

## P6 Database search performance

- Corpus: actual live row count and embedding contract reported at execution time.
- Exact baseline: PostgreSQL cosine ordering with index scans disabled where feasible.
- HNSW: `ef_search` values 16, 32, 64, and 128; Recall@5 against exact top-5.
- Timing: 10 warmups followed by at least 50 measured queries; report p50 and p95. If the corrected physical-band corpus is unavailable, performance results are labeled infrastructure-only and not retrieval-quality evidence.

## P7 Change detection

- Preserve the existing frozen CVA/Otsu configuration and test split.
- Do not retune thresholds on the test split.
- Report the existing reproducible result only if the evaluator reruns successfully; otherwise retain it as a historical artifact with that status.
