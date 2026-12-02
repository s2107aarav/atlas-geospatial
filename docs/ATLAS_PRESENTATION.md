# Atlas presentation launcher

Atlas is a local geospatial analysis workspace. The Desktop app starts the API,
image worker, web interface, PostgreSQL, RabbitMQ, and Redis, then opens the
workspace in your browser. Quit Atlas from the menu or close its status window
to stop the processes and services it started. Services that were already
running before Atlas opened are left alone.

## Prepare this Mac once

The working installation needs the EuroSAT GeoTIFFs and GeoRSCLIP checkpoint;
these large caches are excluded from source control.
The worker also needs the pinned NASA/IBM Prithvi checkpoint in the local Hugging
Face cache. From the project folder, run:

```sh
ai-worker-env/bin/python - <<'PY'
from huggingface_hub import hf_hub_download
from huggingface_hub import snapshot_download

prithvi_revision = "f3a9ea7a1723621b0aeceb4de993093704d712c5"
prithvi_repo = "ibm-nasa-geospatial/Prithvi-EO-1.0-100M"
for filename in ("prithvi_mae.py", "Prithvi_100M.pt"):
    print("Preparing", filename)
    hf_hub_download(repo_id=prithvi_repo, filename=filename, revision=prithvi_revision)

minilm_revision = "1110a243fdf4706b3f48f1d95db1a4f5529b4d41"
snapshot_download(
    repo_id="sentence-transformers/all-MiniLM-L6-v2",
    revision=minilm_revision,
    allow_patterns=["config.json", "model.safetensors", "pytorch_model.bin",
                    "tokenizer.json", "tokenizer_config.json", "special_tokens_map.json",
                    "vocab.txt", "sentence_bert_config.json", "modules.json",
                    "config_sentence_transformers.json"],
)
print("Prepared the pinned local MiniLM text model")
PY
```

The model files are several hundred megabytes. Keep network access available
until the command finishes. Then install the Desktop app:

```sh
./scripts/install-desktop-app.sh
```

The installer creates `~/Desktop/Atlas.app`. Open it to start Atlas. Wait for
“Atlas is ready,” then choose **Open Atlas** if the browser did not open
automatically. The first startup can take a couple of minutes while services
and the API initialize.

## Real-image walkthrough

Use an image already in `sample_images/`, such as `Forest_1.tif`. In the Atlas
workspace, open the imagery ingest flow, select the GeoTIFF, and submit the
analysis. The worker checks the image’s multispectral bands, runs the pinned
Prithvi model, and reports the job status back through the API. Wait for the
completed result before navigating away. The sample files in this folder are
small real GeoTIFFs suitable for a live walkthrough.

A fresh database has no imagery vectors. Run the ingestion and GeoRSCLIP
backfill commands in the project README before presenting corpus search. The
scene browser reads local TIFF files; successful retrieval also requires the
matching database vectors and pinned model weights. Check system status and run
one image before the presentation.

EuroSAT coordinates are synthetic display anchors. Present matches as similarity
candidates and review their source provenance before using them in an assessment.
The spectral inspector reports an angle only when both measured spectra exist.

## Stop and troubleshoot

- Close the Atlas status window or choose **Atlas → Quit Atlas** to shut down
  everything that Atlas started. A browser tab may remain open, but its local
  server will be stopped.
- Atlas writes startup and shutdown details to
  `~/Library/Application Support/Atlas/logs/atlas-runtime.log`. Separate API,
  worker, and interface logs are in the same `logs` folder.
- If Atlas reports a missing Prithvi file, rerun the model preparation command
  above. It must complete before launch because the worker runs offline.
- If a local service cannot start, check ports 5432 (PostgreSQL), 5672
  (RabbitMQ), and 6379 (Redis). The app will not stop an existing service it did
  not start.
- If the project has been moved, rebuild the Desktop app with the installer so
  its bundle points at the current folder.

## Local stack details

The launcher uses the checked-in Java API jar at
`geospatial-orchestrator/target/geospatial-orchestrator-0.0.1-SNAPSHOT.jar`,
the project Python environment at `ai-worker-env`, and the frontend's Vite
development server. It initializes the checked-in SQL migrations only when the
local project schema is absent. It does not load the large precomputed SQL
dataset or enable random model weights.
