#!/usr/bin/env python3
"""Own Atlas local service processes for the macOS presentation launcher."""
from __future__ import annotations

import getpass
import json
import os
import secrets
import signal
import socket
import subprocess
import sys
import time
import glob
from pathlib import Path
from urllib.parse import quote


ROOT = Path(sys.argv[1]).resolve()
APP_SUPPORT = Path.home() / "Library" / "Application Support" / "Atlas"
APP_SUPPORT.mkdir(parents=True, exist_ok=True)
STATUS_FILE = APP_SUPPORT / "runtime-status.json"
LOG_DIR = APP_SUPPORT / "logs"
LOG_DIR.mkdir(parents=True, exist_ok=True)
LOG_FILE = LOG_DIR / "atlas-runtime.log"
PATH_EXTRA = "/opt/homebrew/bin:/opt/homebrew/sbin:/usr/local/bin:/usr/bin:/bin:/usr/sbin:/sbin"
os.environ["PATH"] = PATH_EXTRA + ":" + os.environ.get("PATH", "")
PARENT_PID = os.getppid()

children: list[tuple[str, subprocess.Popen, object]] = []
owned_brew: list[str] = []
stopping = False
startup_error = ""
log_handle = LOG_FILE.open("a", buffering=1)


def log(line: str) -> None:
    now = time.strftime("%Y-%m-%d %H:%M:%S")
    log_handle.write(f"[{now}] {line}\n")


def status(phase: str, message: str, ready: bool = False, error: bool = False) -> None:
    payload = {"phase": phase, "message": message, "ready": ready, "error": error, "updated": time.time()}
    tmp = STATUS_FILE.with_suffix(".tmp")
    tmp.write_text(json.dumps(payload))
    tmp.replace(STATUS_FILE)
    log(message)


def run(args: list[str], *, timeout: int = 60, env=None, check=True):
    result = subprocess.run(args, cwd=ROOT, env=env or os.environ.copy(), text=True,
                            stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=timeout)
    if result.stdout:
        for line in result.stdout.splitlines():
            log(line)
    if check and result.returncode:
        raise RuntimeError(f"Command failed ({result.returncode}): {Path(args[0]).name} {args[1] if len(args)>1 else ''}")
    return result


def load_env_file() -> None:
    env_file = ROOT / ".env"
    if not env_file.exists():
        return
    for line in env_file.read_text(errors="replace").splitlines():
        line = line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, value = line.split("=", 1)
        key = key.strip()
        value = value.strip().strip("\"'")
        if key and key.replace("_", "").isalnum():
            os.environ.setdefault(key, value)


def port_ready(port: int) -> bool:
    try:
        with socket.create_connection(("127.0.0.1", port), timeout=0.6):
            return True
    except OSError:
        return False


SERVICE = {
    "postgresql@15": (5432, ["pg_isready", "-h", "localhost", "-p", "5432"]),
    "rabbitmq": (5672, ["rabbitmq-diagnostics", "-q", "ping"]),
    "redis": (6379, ["redis-cli", "-h", "localhost", "-p", "6379", "ping"]),
}


def ensure_brew_service(name: str) -> None:
    port, probe = SERVICE[name]
    if port_ready(port):
        log(f"Found existing service on port {port}; this launcher will leave it running on exit.")
        return
    brew = "/opt/homebrew/bin/brew"
    if not Path(brew).exists():
        raise RuntimeError("Homebrew is missing. Install Homebrew and the project services first.")
    result = run([brew, "services", "start", name], timeout=120, check=False)
    if result.returncode:
        raise RuntimeError(f"Could not start {name}; see the Atlas runtime log.")
    owned_brew.append(name)
    deadline = time.time() + 90
    while time.time() < deadline:
        try:
            if port_ready(port) and run(probe, timeout=4, check=False).returncode == 0:
                return
        except (OSError, subprocess.TimeoutExpired):
            pass
        time.sleep(1)
    raise RuntimeError(f"{name} did not become ready on port {port}.")


def db_args() -> tuple[list[str], dict[str, str], str, str]:
    user_config = os.environ.get("SPRING_DATASOURCE_USERNAME", "postgres")
    pass_config = os.environ.get("SPRING_DATASOURCE_PASSWORD", "")
    candidates = [(user_config, pass_config), (getpass.getuser(), "")]
    for username, password in candidates:
        env = os.environ.copy()
        env["PGPASSWORD"] = password
        args = ["psql", "-h", "localhost", "-p", "5432", "-U", username, "-d", "postgres", "-X", "-q", "-v", "ON_ERROR_STOP=1"]
        check = subprocess.run(args + ["-Atqc", "SELECT 1"], env=env, text=True, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
        if check.returncode == 0:
            return args, env, username, password
    raise RuntimeError("PostgreSQL is running, but neither the configured nor local account can connect. Check .env and local PostgreSQL access.")


def prepare_database() -> tuple[str, str]:
    args, env, username, password = db_args()
    result = run(args + ["-Atqc", "SELECT count(*) FROM pg_available_extensions WHERE name='vector'"] , env=env)
    if result.stdout.strip() == "0":
        raise RuntimeError("PostgreSQL's pgvector extension is missing. See docs/ATLAS_PRESENTATION.md for setup.")
    run(args + ["-c", "CREATE EXTENSION IF NOT EXISTS vector"], env=env)
    exists = run(args + ["-Atqc", "SELECT to_regclass('public.tactical_terrain') IS NOT NULL"], env=env).stdout.strip() == "t"
    if not exists:
        status("database", "Preparing the project database schema…")
        for migration in sorted((ROOT / "db" / "init").glob("*.sql")):
            run(args + ["-f", str(migration)], env=env, timeout=120)
    else:
        rls_ready = run(args + [
            "-Atqc",
            "SELECT (EXISTS (SELECT 1 FROM pg_policies WHERE schemaname='public' AND tablename='evidence' AND policyname='evidence_update_real') "
            "AND EXISTS (SELECT 1 FROM pg_policies WHERE schemaname='public' AND tablename='hypothesis_evidence'))",
        ], env=env).stdout.strip() == "t"
        if not rls_ready:
            status("database", "Updating database quarantine RLS policies…")
            run(args + ["-f", str(ROOT / "db" / "init" / "020_quarantine_rls.sql")], env=env, timeout=120)
        remoteclip_ready = run(args + [
            "-Atqc",
            "SELECT EXISTS (SELECT 1 FROM information_schema.columns "
            "WHERE table_schema='public' AND table_name='tactical_terrain' AND column_name='remoteclip_vec')",
        ], env=env).stdout.strip() == "t"
        remoteclip_indexed = run(args + [
            "-Atqc",
            "SELECT to_regclass('public.idx_tactical_terrain_remoteclip_hnsw') IS NOT NULL",
        ], env=env).stdout.strip() == "t"
        if remoteclip_ready and not remoteclip_indexed:
            status("database", "Preparing the EuroSAT text-search index…")
            migration = ROOT / "db" / "init" / "035_remoteclip_hnsw.sql"
            run(args + ["-f", str(migration)], env=env, timeout=300)
    return username, password


def spawn(name: str, command: list[str], env: dict[str, str], cwd: Path) -> None:
    log_path = LOG_DIR / f"{name}.log"
    output = log_path.open("a", buffering=1)
    proc = subprocess.Popen(command, cwd=cwd, env=env, stdin=subprocess.DEVNULL,
                            stdout=output, stderr=subprocess.STDOUT, start_new_session=True)
    children.append((name, proc, output))
    log(f"Started {name} as PID {proc.pid}; log: {log_path}")


def wait_http(url: str, seconds: int = 150, api_key: str = "") -> None:
    import urllib.error
    import urllib.request

    deadline = time.time() + seconds
    last_error = "no response"
    while time.time() < deadline:
        if stopping:
            raise RuntimeError("Startup stopped.")
        if any(proc.poll() is not None for _, proc, _ in children):
            died = next(name for name, proc, _ in children if proc.poll() is not None)
            raise RuntimeError(f"{died} exited during startup. See its log in {LOG_DIR}.")
        try:
            request = urllib.request.Request(url, headers={"X-API-Key": api_key} if api_key else {})
            with urllib.request.urlopen(request, timeout=4) as response:
                if response.status == 200:
                    return
                last_error = f"HTTP {response.status}"
        except Exception as exc:  # readiness probe intentionally handles network errors
            last_error = str(exc)
        time.sleep(2)
    raise RuntimeError(f"Backend did not become ready: {last_error}. See {LOG_DIR}.")


def stop_runtime(*_args) -> None:
    global stopping
    if stopping:
        return
    stopping = True
    status("stopping", "Stopping Atlas services…")
    for name, proc, _ in reversed(children):
        if proc.poll() is None:
            log(f"Stopping {name} process group {proc.pid}.")
            try:
                os.killpg(proc.pid, signal.SIGTERM)
            except ProcessLookupError:
                pass
    for name, proc, _ in reversed(children):
        try:
            proc.wait(timeout=15)
        except subprocess.TimeoutExpired:
            log(f"Force-stopping {name}.")
            try:
                os.killpg(proc.pid, signal.SIGKILL)
            except ProcessLookupError:
                pass
    for _, _, output in children:
        output.close()
    for service in reversed(owned_brew):
        try:
            run(["/opt/homebrew/bin/brew", "services", "stop", service], timeout=45, check=False)
        except Exception as exc:
            log(f"Could not stop {service}: {exc}")
    if startup_error:
        status("error", startup_error, error=True)
    else:
        status("stopped", "Atlas has stopped. Services started by Atlas were shut down.")


def main() -> int:
    signal.signal(signal.SIGTERM, stop_runtime)
    signal.signal(signal.SIGINT, stop_runtime)
    load_env_file()
    try:
        status("checking", "Checking local services…")
        for service in SERVICE:
            ensure_brew_service(service)

        status("database", "Checking the project database…")
        db_user, db_password = prepare_database()

        api_key = os.environ.get("APP_API_KEY", "").strip()
        if not api_key:
            api_key = secrets.token_urlsafe(32)
            log("APP_API_KEY unset/blank; generated ephemeral session API key for local Atlas runtime.")

        frontend_env = os.environ.copy()
        frontend_env.update({
            "VITE_API_URL": "/api/v1/intelligence",
            "VITE_API_KEY": "",
            "ATLAS_PROXY_API_KEY": api_key,
        })
        backend_env = os.environ.copy()
        backend_env.update({
            "SPRING_DATASOURCE_URL": "jdbc:postgresql://localhost:5432/postgres",
            "SPRING_DATASOURCE_USERNAME": db_user,
            "SPRING_DATASOURCE_PASSWORD": db_password,
            "SPRING_RABBITMQ_HOST": "localhost", "SPRING_RABBITMQ_PORT": "5672",
            "SPRING_REDIS_HOST": "localhost", "SPRING_REDIS_PORT": "6379",
            "DATA_DIR": str(ROOT / "data"), "UPLOAD_DIR": "/tmp/geo_ingest/",
            "CORS_ALLOWED_ORIGINS": "http://localhost:5173,http://127.0.0.1:5173",
            "APP_API_KEY": api_key, "SERVER_ADDRESS": "127.0.0.1",
            "TITILER_SOURCE_BASE_URL": "http://127.0.0.1:8080",
        })

        status("backend", "Starting the API…")
        jar = ROOT / "geospatial-orchestrator" / "target" / "geospatial-orchestrator-0.0.1-SNAPSHOT.jar"
        if not jar.exists():
            raise RuntimeError("The API jar is missing. Build with ./mvnw -f geospatial-orchestrator/pom.xml package first.")
        spawn("backend", ["java", "-Djava.net.preferIPv4Stack=true", "-jar", str(jar)], backend_env, ROOT)

        status("worker", "Starting the image analysis worker…")
        worker_python = ROOT / "ai-worker-env" / "bin" / "python"
        if not worker_python.exists():
            raise RuntimeError("Python inference dependencies are missing. Run the setup steps in docs/ATLAS_PRESENTATION.md first.")
        revision = "f3a9ea7a1723621b0aeceb4de993093704d712c5"
        prithvi_dir = Path.home() / ".cache/huggingface/hub/models--ibm-nasa-geospatial--Prithvi-EO-1.0-100M/snapshots" / revision
        if not (prithvi_dir / "prithvi_mae.py").is_file() or not (prithvi_dir / "Prithvi_100M.pt").is_file():
            raise RuntimeError("The pinned Prithvi model is not cached. See docs/ATLAS_PRESENTATION.md to prepare it before launch.")
        if not (ROOT / "data/models/georsclip/ckpt/RS5M_ViT-B-32.pt").is_file():
            raise RuntimeError("The GeoRSCLIP model weights are missing from data/models/georsclip/ckpt.")
        nlp_id = os.environ.get("NLP_MODEL_ID", "sentence-transformers/all-MiniLM-L6-v2")
        nlp_revision = os.environ.get("NLP_MODEL_REVISION", "1110a243fdf4706b3f48f1d95db1a4f5529b4d41")
        nlp_repo = Path.home() / ".cache/huggingface/hub" / f"models--{nlp_id.replace('/', '--')}"
        nlp_commit = nlp_revision
        if not (nlp_repo / "snapshots" / nlp_commit).is_dir():
            ref_file = nlp_repo / "refs" / nlp_revision
            if ref_file.is_file():
                nlp_commit = ref_file.read_text().strip()
        nlp_dir = nlp_repo / "snapshots" / nlp_commit
        if not ((nlp_dir / "config.json").is_file()
                and (nlp_dir / "tokenizer.json").is_file()
                and ((nlp_dir / "model.safetensors").is_file() or (nlp_dir / "pytorch_model.bin").is_file())):
            raise RuntimeError("The pinned local MiniLM text model is not cached. See docs/ATLAS_PRESENTATION.md to prepare it before launch.")
        worker_env = os.environ.copy()
        worker_env.update({
            "RABBITMQ_HOST": "localhost", "RABBITMQ_PORT": "5672",
            "RABBITMQ_USER": "guest", "RABBITMQ_PASS": "guest",
            "DATA_DIR": str(ROOT / "data"), "UPLOAD_DIR": "/tmp/geo_ingest/",
            "HF_HUB_OFFLINE": "1", "ALLOW_RANDOM_WEIGHTS": "false",
            # Match the full EuroSAT index and reduce MPS memory/latency for live queries.
            "USE_HALF_PRECISION": "true",
            "NLP_MODEL_LOCAL_ONLY": "true", "TEXT_SEARCH": "true",
            "NLP_MODEL_REVISION": nlp_revision,
            "DATABASE_URL": f"postgresql://{quote(db_user, safe='')}:{quote(db_password, safe='')}@localhost:5432/postgres",
        })
        spawn("worker", [str(worker_python), "worker.py"], worker_env, ROOT / "ai-worker")

        status("frontend", "Starting the Atlas interface…")
        npm = "/opt/homebrew/bin/npm"
        if not Path(npm).exists():
            candidates = glob.glob(str(Path.home() / ".nvm/versions/node/*/bin/npm"))
            def node_version(candidate: str) -> tuple[int, ...]:
                version = Path(candidate).parents[1].name.lstrip("v")
                return tuple(int(part) for part in version.split(".") if part.isdigit())
            npm = max(candidates, key=node_version) if candidates else ""
        if not Path(npm).exists():
            raise RuntimeError("Node.js/npm is missing. Install Node.js 22 or newer.")
        frontend_env["PATH"] = str(Path(npm).parent) + os.pathsep + frontend_env.get("PATH", "")
        spawn("frontend", [npm, "run", "dev", "--", "--host", "127.0.0.1", "--port", "5173", "--strictPort"], frontend_env, ROOT / "frontend")

        status("checking", "Waiting for the API and interface…")
        wait_http("http://127.0.0.1:8080/api/v1/intelligence/system/status", api_key=backend_env["APP_API_KEY"])
        wait_http("http://127.0.0.1:5173/api/v1/intelligence/system/status")
        status("ready", "Atlas is ready. The project window will open automatically.", ready=True)
        while not stopping:
            if os.getppid() != PARENT_PID:
                raise RuntimeError("The Atlas desktop launcher exited; cleaning up its services.")
            failed = [(name, proc.returncode) for name, proc, _ in children if proc.poll() is not None]
            if failed:
                name, code = failed[0]
                raise RuntimeError(f"{name} stopped unexpectedly (exit {code}). See {LOG_DIR}/{name}.log.")
            time.sleep(1)
    except Exception as exc:
        global startup_error
        startup_error = str(exc)
        log(f"Startup failure: {exc}")
        status("error", str(exc), error=True)
        time.sleep(2)
        stop_runtime()
        return 1
    finally:
        stop_runtime()
    return 0


if __name__ == "__main__":
    sys.exit(main())
