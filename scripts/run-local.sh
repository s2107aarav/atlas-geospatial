#!/bin/zsh
# Local run (no Docker): backend :8080, worker, dist+api proxy :4173.
# Idempotent — skips anything already listening. Logs in /tmp.
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
DATA_DIR="$ROOT/data"

# Load .env safely without overwriting already-exported environment variables
ENV_FILE="$ROOT/.env"
if [ -f "$ENV_FILE" ]; then
  while IFS= read -r line || [ -n "$line" ]; do
    line="${line#"${line%%[![:space:]]*}"}"
    line="${line%"${line##*[![:space:]]}"}"
    [ -z "$line" ] && continue
    case "$line" in
      \#*) continue ;;
    esac
    case "$line" in
      *=*)
        key="${line%%=*}"
        val="${line#*=}"
        key="${key#"${key%%[![:space:]]*}"}"
        key="${key%"${key##*[![:space:]]}"}"
        val="${val#"${val%%[![:space:]]*}"}"
        val="${val%"${val##*[![:space:]]}"}"
        if [[ "$val" == \"*\" && "$val" == *\" ]]; then
          val="${val#\"}"
          val="${val%\"}"
        elif [[ "$val" == \'*\' && "$val" == *\' ]]; then
          val="${val#\'}"
          val="${val%\'}"
        fi
        if [[ "$key" =~ ^[A-Za-z_][A-Za-z0-9_]*$ ]]; then
          if [ -z "${(P)key+x}" ]; then
            export "$key=$val"
          fi
        fi
        ;;
    esac
  done < "$ENV_FILE"
fi

# Fail closed if APP_API_KEY is missing or empty
if [ -z "${APP_API_KEY:-}" ]; then
  echo "ERROR: APP_API_KEY must be set in environment or $ROOT/.env (fail-closed auth)." >&2
  exit 1
fi

JAR_PATH="$ROOT/geospatial-orchestrator/target/geospatial-orchestrator-0.0.1-SNAPSHOT.jar"
if ! curl -sf --max-time 3 -H "X-API-Key: $APP_API_KEY" http://localhost:8080/api/v1/intelligence/system/status >/dev/null; then
  if [ ! -f "$JAR_PATH" ]; then
    echo "ERROR: Compiled backend JAR not found at $JAR_PATH" >&2
    echo "Build it first with: ./mvnw -f \"$ROOT/geospatial-orchestrator/pom.xml\" package" >&2
    exit 1
  fi
  echo "starting backend..."
  cd "$ROOT/geospatial-orchestrator"
  APP_API_KEY="$APP_API_KEY" \
  SERVER_ADDRESS="${SERVER_ADDRESS:-127.0.0.1}" \
  SPRING_DATASOURCE_URL="${SPRING_DATASOURCE_URL:-jdbc:postgresql://localhost:5432/postgres}" \
  SPRING_DATASOURCE_USERNAME="${SPRING_DATASOURCE_USERNAME:-postgres}" \
  SPRING_DATASOURCE_PASSWORD="${SPRING_DATASOURCE_PASSWORD:-password}" \
  SPRING_RABBITMQ_HOST="${SPRING_RABBITMQ_HOST:-127.0.0.1}" SPRING_RABBITMQ_PORT="${SPRING_RABBITMQ_PORT:-5672}" SPRING_RABBITMQ_USERNAME="${SPRING_RABBITMQ_USERNAME:-${RABBITMQ_USER:-guest}}" SPRING_RABBITMQ_PASSWORD="${SPRING_RABBITMQ_PASSWORD:-${RABBITMQ_PASSWORD:-guest}}" \
  SPRING_REDIS_HOST=localhost SPRING_REDIS_PORT=6379 DATA_DIR="$DATA_DIR" UPLOAD_DIR=/tmp/geo_ingest/ TITILER_BASE_URL=http://localhost:8000 TITILER_SOURCE_BASE_URL=http://127.0.0.1:8080 \
  nohup java -Djava.net.preferIPv4Stack=true -jar "$JAR_PATH" > /tmp/backend.log 2>&1 < /dev/null &
else
  echo "backend already up"
fi

if [ -n "$PYTHON_BIN" ] && [ -x "$PYTHON_BIN" ]; then
  WORKER_PY="$PYTHON_BIN"
elif [ -x "$ROOT/ai-worker-env/bin/python" ]; then
  WORKER_PY="$ROOT/ai-worker-env/bin/python"
elif [ -x "/tmp/geoworker-env/bin/python" ]; then
  WORKER_PY="/tmp/geoworker-env/bin/python"
else
  WORKER_PY="$(which python3)"
fi

# Validate HuggingFace snapshots and GeoRSCLIP weights before setting offline flags
HF_HUB_DIR="${HF_HUB_CACHE:-${HF_HOME:-$HOME/.cache/huggingface}/hub}"
PRITHVI_REV="f3a9ea7a1723621b0aeceb4de993093704d712c5"
PRITHVI_DIR="$HF_HUB_DIR/models--ibm-nasa-geospatial--Prithvi-EO-1.0-100M/snapshots/$PRITHVI_REV"

NLP_ID="${NLP_MODEL_ID:-sentence-transformers/all-MiniLM-L6-v2}"
NLP_REV="${NLP_MODEL_REVISION:-1110a243fdf4706b3f48f1d95db1a4f5529b4d41}"
NLP_REPO="$HF_HUB_DIR/models--${NLP_ID//\//--}"
NLP_COMMIT="$NLP_REV"
if [ ! -d "$NLP_REPO/snapshots/$NLP_COMMIT" ] && [ -f "$NLP_REPO/refs/$NLP_REV" ]; then
  NLP_COMMIT="$(tr -d '[:space:]' < "$NLP_REPO/refs/$NLP_REV")"
fi
NLP_DIR="$NLP_REPO/snapshots/$NLP_COMMIT"

GEORSCLIP_CKPT="${GEORSCLIP_CHECKPOINT_PATH:-$DATA_DIR/models/georsclip/ckpt/RS5M_ViT-B-32.pt}"

HF_CACHE_VALID=true
if [ ! -f "$PRITHVI_DIR/prithvi_mae.py" ] || [ ! -f "$PRITHVI_DIR/Prithvi_100M.pt" ]; then
  echo "WARNING: Pinned Prithvi-EO-1.0-100M snapshot missing from HF cache ($PRITHVI_DIR)." >&2
  HF_CACHE_VALID=false
fi
if [ ! -f "$NLP_DIR/config.json" ] || [ ! -f "$NLP_DIR/tokenizer.json" ] || { [ ! -f "$NLP_DIR/model.safetensors" ] && [ ! -f "$NLP_DIR/pytorch_model.bin" ]; }; then
  echo "WARNING: Pinned MiniLM snapshot missing from HF cache ($NLP_DIR)." >&2
  HF_CACHE_VALID=false
fi
if [ ! -f "$GEORSCLIP_CKPT" ]; then
  echo "WARNING: GeoRSCLIP weights missing at $GEORSCLIP_CKPT (CLIP text/image branch will report unavailable)." >&2
fi

if [ "$HF_CACHE_VALID" = true ]; then
  WORKER_HF_OFFLINE="${HF_HUB_OFFLINE:-1}"
  WORKER_NLP_LOCAL="${NLP_MODEL_LOCAL_ONLY:-true}"
else
  if [ "${HF_HUB_OFFLINE:-}" = "1" ]; then
    echo "ERROR: HF_HUB_OFFLINE=1 requested, but required HuggingFace snapshots (Prithvi-EO-1.0-100M / MiniLM) are missing from $HF_HUB_DIR." >&2
    echo "Cache the pinned models first or unset HF_HUB_OFFLINE." >&2
    exit 1
  fi
  echo "WARNING: Disabling offline HF mode (HF_HUB_OFFLINE=0, NLP_MODEL_LOCAL_ONLY=false) due to missing local cache." >&2
  WORKER_HF_OFFLINE=0
  WORKER_NLP_LOCAL=false
fi

if ! pgrep -f "ai-worker/worker.py" >/dev/null; then
  echo "starting worker..."
  mkdir -p /tmp/geo_ingest
  cd "$ROOT/ai-worker"
  RABBITMQ_HOST="${RABBITMQ_HOST:-127.0.0.1}" RABBITMQ_PORT="${RABBITMQ_PORT:-5672}" RABBITMQ_USER="${RABBITMQ_USER:-guest}" RABBITMQ_PASS="${RABBITMQ_PASS:-${RABBITMQ_PASSWORD:-guest}}" DATA_DIR="$DATA_DIR" UPLOAD_DIR=/tmp/geo_ingest/ \
  DATABASE_URL="${DATABASE_URL:-postgresql://postgres:password@localhost:5432/postgres}" \
  HF_HUB_OFFLINE="$WORKER_HF_OFFLINE" ALLOW_RANDOM_WEIGHTS=false NLP_MODEL_LOCAL_ONLY="$WORKER_NLP_LOCAL" \
  nohup "$WORKER_PY" "$ROOT/ai-worker/worker.py" > /tmp/worker.log 2>&1 < /dev/null &
else
  echo "worker already running"
fi

if ! curl -s --max-time 3 http://127.0.0.1:4173/ >/dev/null; then
  echo "starting dist proxy..."
  cd "$ROOT/frontend"
  VITE_API_URL=/api/v1/intelligence VITE_API_KEY= npm run build || exit 1
  ATLAS_PROXY_API_KEY="$APP_API_KEY" nohup npm run preview -- --port 4173 --host 127.0.0.1 --strictPort > /tmp/dist-serve.log 2>&1 < /dev/null &
else
  echo "proxy already up"
fi

sleep 2
echo "--- backend ---"; curl -sf --max-time 5 -H "X-API-Key: $APP_API_KEY" http://localhost:8080/api/v1/intelligence/system/status | head -c 200; echo
echo "--- ui ---"; curl -s -o /dev/null -w "%{http_code}\n" --max-time 5 http://127.0.0.1:4173/
