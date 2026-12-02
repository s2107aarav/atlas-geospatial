# Atlas — Geospatial Investigation Platform

Created by **Aarav Singh** · [@s2107aarav](https://github.com/s2107aarav)

[![CI](https://github.com/s2107aarav/atlas-geospatial/actions/workflows/ci.yml/badge.svg)](https://github.com/s2107aarav/atlas-geospatial/actions/workflows/ci.yml)
[![License: Apache 2.0](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE)

Atlas is a geospatial investigation workspace for lawful public-source research.
It combines satellite-image retrieval, document intake, evidence review,
hypotheses, collection planning, and cited assessments in one interface.

Evidence retains its source, transformations, model revision, and provenance
tier. Synthetic material is quarantined. Analyst approval is required for
collection, evidence promotion, and assessment adoption.

## Run locally

The supported container setup uses Docker Compose. Local development requires
Java 17+, Maven, Python 3.12, and Node.js 22.13+.

```sh
git clone https://github.com/s2107aarav/atlas-geospatial.git
cd atlas-geospatial
cp .env.example .env
# Edit .env and set a non-empty APP_API_KEY and database/broker passwords.
docker compose up --build
```

Open [Atlas](http://127.0.0.1:5173) and enter the API key. Authentication is required;
an unset key denies API access. The database starts empty. Model weights and
imagery are downloaded or ingested separately, using the commands below.

For services already installed on this Mac:

```sh
(cd geospatial-orchestrator && ./mvnw package)
(cd frontend && npm ci)
scripts/run-local.sh
```

The optional [desktop launcher](docs/ATLAS_PRESENTATION.md) manages local services.
The [guided investigation](docs/DEMO_SCENARIO.md) uses an explicitly synthetic
practice case. Public collectors require network access; NASA FIRMS also requires
`FIRMS_MAP_KEY`. The `live` Compose profile enables MinIO and TiTiler. The `llm`
profile enables Ollama; generative assessment drafts additionally require an
OpenAI-compatible `LLM_ENDPOINT`.

## Prepare the imagery index

Create a Python environment and install `ai-worker/requirements.txt`. Obtain the
EuroSAT multispectral dataset separately under `data/eurosat/EuroSAT_MS`.
The worker requires authentic, pinned model weights and refuses random weights
in production.

```sh
python3 -m venv ai-worker-env
ai-worker-env/bin/pip install -r ai-worker/requirements.txt
ai-worker-env/bin/python ai-worker/prithvi_adapter.py --verify

# Set DATABASE_URL to the intended PostgreSQL database before ingestion.
DATA_DIR=./data ai-worker-env/bin/python ai-worker/ingest_eurosat.py \
  --resume --batch-size 8 --checkpoint-every 256

DATA_DIR=./data GEORSCLIP_DEVICE=cpu ai-worker-env/bin/python \
  ai-worker/backfill_remoteclip.py --batch-size 32
```

Prithvi uses **B02, B03, B04, B8A, B11, B12**, produces 768-dimensional vectors,
and records the checkpoint revision. GeoRSCLIP text retrieval uses a separate
512-dimensional embedding space. The default Prithvi checkpoint is
`ibm-nasa-geospatial/Prithvi-EO-1.0-100M`, revision
`f3a9ea7a1723621b0aeceb4de993093704d712c5`.

EuroSAT coordinates are synthetic display anchors. Retrieval scores represent
similarity, not confidence in an investigative claim. Single-date inputs are
repeated to fit the model's temporal input; this does not establish change.
Measured change requires distinct captures. Spectral angles require measured
six-band spectra for both images.

## Repository

| Directory | Purpose |
|---|---|
| `frontend/` | React and MapLibre analyst interface |
| `geospatial-orchestrator/` | Spring Boot API; 29 controllers |
| `ai-worker/` | Prithvi, text embedding, detection, and change pipelines |
| `db/init/` | 38 numbered migrations, pgvector, RLS, and integrity constraints |
| `scripts/` | Local startup, ingestion, seeding, and export verification |
| `e2e-tests/` | Offline and live workflow checks |
| `research_revision/` | Frozen evaluation protocols, executable experiments, and raw results |
| `sample_images/` | Three small multispectral GeoTIFF examples |

Fresh Compose volumes apply migrations automatically. On existing databases,
back up first and apply only missing files in numeric order. Migrations 037 and
038 fix cross-tier chain verification, planner execution states, investigation
scene uniqueness, and indexed spectral candidates. Apply both before running
this version. Do not reset an existing database to upgrade it.

## Verification

```sh
ai-worker-env/bin/python ai-worker/prepare_test_assets.py
make test
make lint
(cd frontend && npm run build)

# Also exercise actual PostgreSQL roles, transactions, and replay integrity.
# Use a disposable database initialized with every file in db/init/.
cd geospatial-orchestrator
ATLAS_TEST_DB_URL=jdbc:postgresql://127.0.0.1:5432/atlas_test \
  ATLAS_TEST_DB_USER=postgres ATLAS_TEST_DB_PASSWORD=your-password ./mvnw test
```

The test setup downloads the pinned MiniLM checkpoint and Prithvi v2 architecture
source before offline execution. The optional PostgreSQL suite writes fixtures
and requires a disposable database.
CI creates one and applies the complete migration history. Unit tests explicitly
allow random model weights; production inference continues to require authentic
weights. Docker image builds and live TiTiler rendering need a Docker-capable
environment. Full-corpus retrieval measurements are listed in the benchmark guide.

Read [Architecture](ARCHITECTURE.md), [Security and operations](docs/SECURITY_RUNBOOK.md),
[Benchmark results](docs/BENCHMARKS.md), and the
[research reproduction guide](research_revision/README.md) for further detail.
Replay exports use `replay/2`; a valid bundle verifies stored structure and hash
commitments, rather than reexecuting models or proving semantic truth.

Licensed under [Apache 2.0](LICENSE). See [ETHICS.md](ETHICS.md), [NOTICE](NOTICE),
and [CITATION.cff](CITATION.cff) for use boundaries and attribution.
