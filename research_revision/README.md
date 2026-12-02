# Reproducible experiments

This directory retains executable evaluation protocols and raw measurements for
Atlas. Large model weights and datasets are downloaded separately and excluded
from source control.

- [Protocols](experiments/protocols.md) define datasets, exclusions, and metrics.
- `experiments/retrieval/` evaluates Prithvi and GeoRSCLIP retrieval.
- `experiments/integrity/` checks database evidence commitments.
- `experiments/ablation/` tests evidence gates through the deployed API.
- `experiments/case_study/` builds and verifies a public-imagery case.
- `results/raw/` and `results/case_study/` preserve the corresponding measurements.

Use the Python environment described in the [project README](../README.md).
Run a deployed workflow check against a disposable local instance with:

```sh
APP_API_KEY=your-local-key \
E2E_API_URL=http://127.0.0.1:8080/api/v1/intelligence \
  ai-worker-env/bin/python research_revision/experiments/ablation/ablation_integration.py \
  --out /tmp/atlas-workflow-results.json
```

These checks create investigation fixtures. The published benchmark figures
retain their original experiment scope; they are not a claim that every model,
collector, or deployment has been reevaluated. See the
[benchmark guide](../docs/BENCHMARKS.md) before quoting the results.
