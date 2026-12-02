# Security and operations

Atlas is a single-tenant research tool. Bind it to loopback for local use. Shared
hosting needs user-level authentication, TLS, and an access policy in front of
the API; a shared API key does not provide per-user authorization.

## Configuration

- Set a non-empty `APP_API_KEY`; an unset key denies protected requests. Keep it
  out of frontend bundles and source control. The UI stores a supplied key in
  tab-local session storage. The development proxy accepts only local requests.
- Set database and RabbitMQ credentials in `.env`. Do not expose PostgreSQL,
  Redis, RabbitMQ management, TiTiler, or model services directly to the internet.
- Limit `CORS_ALLOWED_ORIGINS` to the intended UI origins. The NLP service applies
  its own origin allowlist and streaming body limits.
- Set absolute `DATA_DIR` and `UPLOAD_DIR` values. Worker and API container users
  share UID 10001 for the upload volume. Existing volumes may require an owner
  adjustment before switching from older root-running containers.
- `BLOCKLIST_BBOXES` accepts `minLat,maxLat,minLon,maxLon` areas separated by
  semicolons. Invalid configuration aborts startup. An unbounded query overlaps
  every configured blocked area.
- `TITILER_BASE_URL` identifies TiTiler. `TITILER_SOURCE_BASE_URL` must be the
  backend address reachable by TiTiler; Compose sets `http://backend:8080`.
  Local installations should use `http://127.0.0.1:8080`.
- S3 tile sources require the `titiler.s3-allowlist` bucket list. The storage
  endpoint and credentials are administrator configuration, never request input.
- Set `FIRMS_MAP_KEY` to enable NASA FIRMS collection. Keep optional model and
  collector credentials outside the repository.

## Database upgrade

Back up an existing database. Apply missing migrations in numeric order through
038 using the schema setup role. The chain trigger and verifier are security-definer functions owned by that trusted role, which must see all evidence tiers.
Use separate application credentials with membership in the intended RLS roles;
do not expose setup credentials to untrusted users.

Application connections assume `app_real` by default and reset their role before
returning to the pool. `app_training` is used explicitly for training writes and
safety counts. Check `/api/v1/intelligence/system/rls-status` with authentication.
Disabling `app.rls.enabled` removes this application boundary.

## Input and network boundaries

Uploads enforce a 100 MB request limit, TIFF/ZIP signatures, and bounded archive
inspection. Worker and dataset extraction reject traversal, symlinks, special
files, duplicate destinations, high compression ratios, and oversized content.
The shared extractor streams into exclusively created files. Existing task UUIDs
return 409 and cannot overwrite an earlier task.

Document URL fetching permits public HTTP(S) targets only. Each connection uses
validated pinned addresses with TLS hostname checking; redirects repeat the
same checks. Responses are streamed with a 2 MB limit. Binary PDF ingestion is
rejected; text notes strip NUL characters before database insertion.

HTTPS COG requests use the same guarded backend transport. TiTiler receives a
random, one-hour source capability instead of the original external URL. The
capability grants read access only to that source; range responses are capped at
32 MB. Avoid logging capability URLs in shared access logs.

Assessment citations, ACH ratings, entity merges, evidence links, and planner
actions are checked against their investigation before mutation. Synthetic
material stays quarantined. Safety counts intentionally see hidden synthetic
records. Rejected drafts retain a separately committed audit record.

## Operation and recovery

SSE queues and threads are bounded; slow subscribers disconnect and reconnect.
Authentication errors stop frontend stream retries. Unknown tasks return 404.
Unhealthy service responses are not cached for the healthy-status cache interval.

Review worker failures and dead-letter queues before retrying an ingestion.
Review planner actions left `EXECUTING` after a process interruption; automatic
reexecution could duplicate collection. Run journal and replay verification
before distributing an assessment. Hash chains detect internal inconsistencies
but have no external timestamp or signature anchor.

Container builds run as non-root users and include healthchecks. Java and frontend
builds run their tests; CI gates worker image builds on the Python suite and runs
PostgreSQL-backed integration tests. Use the commands in the [README](../README.md) to run local verification.
Container builds and live TiTiler rendering require Docker.
