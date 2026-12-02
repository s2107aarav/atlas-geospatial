# Atlas architecture

Atlas consists of a React interface, a Spring Boot orchestrator, a Python
inference worker, and PostgreSQL with pgvector. Redis stores task state;
RabbitMQ carries ingestion tasks, progress events, and vector responses.

```mermaid
flowchart LR
    Browser[React / MapLibre] -->|API key + HTTP / SSE| API[Spring Boot API]
    API --> DB[(PostgreSQL / pgvector)]
    API --> Redis[(Redis task state)]
    API -->|Task| Queue[RabbitMQ]
    Queue --> Worker[Python inference worker]
    Worker -->|Vector + provenance + timing| Queue
    Queue --> API
    API --> Collectors[Public-source collectors]
    API --> Tiles[TiTiler via guarded raster source]
```

## Component contracts

The API has 29 controllers. `db/init/` contains 38 numbered migrations. JPA
validates the schema at startup. Fresh databases apply the files in order;
existing installations apply missing migrations before starting the application.

Uploads reserve their task UUID atomically in Redis and in the upload directory.
Existing IDs return 409. TIFF signatures and archive contents are checked before
queueing. Redis misses return an unknown-task error. The worker emits original
dispatch and actual embedding-completion timestamps separately. Inference runs
outside the RabbitMQ I/O thread; publishing and acknowledgements return to the
connection thread.

Prithvi image vectors use B02, B03, B04, B8A, B11, B12, mean patch-token pooling
excluding CLS, and L2 normalization to 768 dimensions. Checkpoint, preprocessing,
band order, and dimensionality must match the stored index. GeoRSCLIP text search
uses an independent 512-dimensional space. The default image model is pinned to
revision `f3a9ea7a1723621b0aeceb4de993093704d712c5`.

Hybrid retrieval reranks the union of up to 300 semantic and 300 normalized
spectral nearest neighbors. This is approximate candidate retrieval; it is not
an exhaustive global weighted ranking. Spectral candidates have a separate
three-dimensional HNSW expression index. Geographic and provenance filters apply
before ranking. Rows with incomplete required metrics are excluded.

Archives share streaming path, symlink, entry-count, size, and compression-ratio
guards. Dated frames sort chronologically across directories. Unknown dates stay
unknown. Temporal responses disclose padding and truncation of the joint stack.
The legacy ranking vector still averages all uploaded frames.

## Investigation and evidence

An investigation owns evidence, entities, events, hypotheses, requirements,
collection gaps, actions, assessments, and its journal. Services reject links
and merges across investigations before saving. Events require two distinct
source IDs or an explicit analyst justification.

Evidence has three provenance tiers: `UNVERIFIED`, `REAL`, and `SYNTHETIC`.
Only verified, non-synthetic evidence with a hash and transform history may attach
to real assessments or ACH ratings. Promotion requires a reviewer and reason.
Training hypotheses are explicitly marked and cannot become conclusions.

The datasource enforces `app_real` by default. Synthetic records are hidden by
RLS. Narrowly scoped training-role queries support safety counts and explicitly
synthetic ledger writes; the previous role is restored on exit. Retrieval over
EuroSAT retains synthetic provenance because its display coordinates are synthetic.

The planner proposes actions; an analyst completes parameters and approves or
rejects them. A short locked transaction claims `APPROVED → EXECUTING`; collectors
run without that transaction; a separate transaction records `EXECUTED` or
`FAILED`. Repeated execution and foreign investigation IDs are rejected before
collector calls. An interrupted `EXECUTING` action requires review; automatic
retries could duplicate external collection.

## Integrity and export

Evidence-chain insertions serialize globally. Version-2 commitments include
immutable row metadata, with a recognized legacy anchor for upgraded databases.
The verifier sees all provenance tiers. Promotion events retain their own audit.

Journal appends lock their investigation row. Timestamps increase monotonically;
reads and replay exports order by `(created_at, id)`. Verification checks both
the stored predecessor and recomputed hash.

Generative output passes citation, investigation-membership, and provenance
validation. Its audit commits in a separate transaction, including rejected
attempts. Structural citation validation does not establish semantic entailment.

`replay/2` exports use one repeatable-read snapshot. Child links are filtered
against visible evidence so the export closes its foreign-key references. Bundle
verification checks hashes, references, membership, and journal ordering. Hash
chains are not externally anchored or a substitute for independent source review.

## Network and presentation

API routes require `X-API-Key`; health probes and short-lived opaque tile-source
capabilities are narrowly exempted. A tile capability is created only by an
authenticated tile request and expires after an hour. HTTPS raster requests use
the backend's public-address-pinned transport, including redirects and byte ranges.
S3 access is limited to configured buckets and the configured storage endpoint.

The frontend uses authenticated fetch streams and protected image object URLs.
Live updates wait for authenticated reachability and stop retrying on 401/403.
Each SSE emitter has one FIFO send lane with a bounded queue. Nginx sends the
security headers on both SPA and asset responses. See the
[security runbook](docs/SECURITY_RUNBOOK.md) for deployment settings.
