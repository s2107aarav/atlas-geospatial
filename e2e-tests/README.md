# Atlas (GROSPATIAL MODEL) Opaque-Box E2E Test Suite

Self-contained, requirement-driven 4-tier E2E suite verifying **R1–R6** (`F1–F20`).

## Quick Start

```bash
# 1. Offline harness self-check (syntax, matrix counts, fixtures, helper unit tests)
./e2e-tests/run_e2e.sh --self-check --json-report

# 2. Run offline/static tests only
./e2e-tests/run_e2e.sh --mode static

# 3. Run full M7 E2E verification against live stack (fail-loud, 0 skips allowed)
./e2e-tests/run_e2e.sh --tier all --mode all --json-report
```

## CLI Options

- `--tier 1|2|3|4|all` — Select test tier(s) (default: `all`)
- `--mode static|live|all` — Select execution mode (default: `all`)
- `--self-check` — Verify shell/Python syntax, test collection, matrix coverage, fixtures, and helper unit tests
- `--json-report [PATH]` — Write JSON summary report (defaults to `e2e-tests/.reports/e2e_report.json`)
- `-k EXPR` — Forward pytest `-k` expression
- `-h, --help` — Show help

## Environment Variables

- `E2E_API_URL` (default `http://localhost:8080/api/v1/intelligence`)
- `E2E_ACTUATOR_URL` (default `http://localhost:8080/actuator`)
- `E2E_NLP_URL` (default `http://localhost:5001`)
- `E2E_UI_URL` (default probes `http://localhost:4173` then `http://localhost:5173`)
- `APP_API_KEY` (resolved from env or `.env`)
- `E2E_DB_DSN` / `DATABASE_URL` (default `postgresql://postgres:password@localhost:5432/postgres`)
- `REDIS_HOST` / `SPRING_REDIS_HOST` (default `127.0.0.1`)
- `REDIS_PORT` / `SPRING_REDIS_PORT` (default `6379`)
