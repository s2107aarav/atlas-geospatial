# Benchmark results

These are frozen research measurements, not guarantees for every scene or
runtime. The protocols and raw output are in `research_revision/`. Retrieval
scores and evidence-validation checks measure different properties.

| Evaluation | Measurement | Source |
|---|---|---|
| Prithvi, EuroSAT 500-scene same-category proxy | R@1 67.60% | `research_revision/results/raw/prithvi_eurosat_500.json` |
| Weighted hybrid, same EuroSAT protocol | R@1 55.60% | Same file; hybrid underperformed the image embedding baseline |
| GeoRSCLIP, RSITMD text-to-image retrieval | R@1 12.35% | `research_revision/results/raw/georsclip_rsitmd_regenerated.json` |
| CVA/Otsu, LEVIR-CD+ 348-pair test | See recorded precision, recall, F1, and IoU | `research_revision/results/raw/cva_levir_cdplus.json` |
| Evidence integrity, controlled fixtures | 33 invalid cases and 17 controls | `research_revision/results/raw/integrity_benchmark.json` |
| Entity resolution | 30 controlled pairs | `geospatial-orchestrator/src/test/resources/benchmarks/entity_bench_v1.json` |
| Temporal relations | 12 controlled pairs | `geospatial-orchestrator/src/test/resources/benchmarks/temporal_bench_v1.json` |

EuroSAT coordinates are synthetic display anchors. Same-category retrieval is a
proxy task; it does not demonstrate geographic generalization or cross-modal
retrieval. A single repeated frame is not a temporal sequence. The classical
change detector is a baseline, and detections are model outputs requiring review.

The bounded semantic/spectral candidate strategy introduced with migration 038
has regression coverage for query correctness and index availability. Its recall
and p99 latency on the full 27,000-scene corpus have not been remeasured; the
frozen hybrid result above predates this candidate strategy.

Read the [reproduction guide](../research_revision/README.md),
[frozen protocols](../research_revision/experiments/protocols.md) before quoting results.
