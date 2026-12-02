"""Configuration loader for E2E tests."""

from __future__ import annotations

import os
import shutil
import subprocess
import urllib.error
import urllib.request
from dataclasses import dataclass
from pathlib import Path
from typing import Dict


def _parse_dotenv(dotenv_path: Path) -> Dict[str, str]:
    values: Dict[str, str] = {}
    if not dotenv_path.is_file():
        return values
    for raw_line in dotenv_path.read_text(encoding="utf-8", errors="replace").splitlines():
        line = raw_line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, val = line.split("=", 1)
        key = key.strip()
        val = val.strip()
        if (val.startswith('"') and val.endswith('"')) or (
            val.startswith("'") and val.endswith("'")
        ):
            val = val[1:-1]
        values[key] = val
    return values


def _discover_system_python() -> str:
    candidates = [
        "/Library/Frameworks/Python.framework/Versions/3.12/bin/python3",
        "/Library/Frameworks/Python.framework/Versions/12/bin/python3",
        shutil.which("python3") or "",
        "/usr/bin/python3",
    ]
    for candidate in candidates:
        if not candidate or not os.path.isfile(candidate):
            continue
        try:
            proc = subprocess.run(
                [candidate, "-c", "import docx"],
                capture_output=True,
                timeout=5,
                check=False,
            )
            if proc.returncode == 0:
                return candidate
        except OSError:
            continue
    return shutil.which("python3") or "python3"


def _probe_ui_url(explicit: str | None) -> str:
    if explicit:
        return explicit.rstrip("/")
    for port in (4173, 5173):
        url = f"http://localhost:{port}"
        try:
            with urllib.request.urlopen(url, timeout=1.5) as resp:
                if 200 <= resp.status < 400:
                    return url
        except Exception:
            continue
    return "http://localhost:4173"


@dataclass(frozen=True)
class E2EConfig:
    repo_root: Path
    api_base_url: str
    actuator_base_url: str
    nlp_base_url: str
    ui_base_url: str
    api_key: str
    db_dsn: str
    redis_host: str
    redis_port: int
    ai_python: Path
    system_python: str


def load_config(repo_root: Path | None = None) -> E2EConfig:
    root = (repo_root or Path(__file__).resolve().parents[2]).resolve()
    dotenv = _parse_dotenv(root / ".env")

    def env_or_dotenv(name: str, default: str = "") -> str:
        val = os.environ.get(name)
        if val is not None:
            return val
        return dotenv.get(name, default)

    api_base_url = env_or_dotenv(
        "E2E_API_URL", "http://localhost:8080/api/v1/intelligence"
    ).rstrip("/")
    actuator_base_url = env_or_dotenv(
        "E2E_ACTUATOR_URL", "http://localhost:8080/actuator"
    ).rstrip("/")
    nlp_base_url = env_or_dotenv("E2E_NLP_URL", "http://localhost:5001").rstrip("/")
    ui_base_url = _probe_ui_url(os.environ.get("E2E_UI_URL"))
    api_key = env_or_dotenv("APP_API_KEY", "")
    db_dsn = env_or_dotenv(
        "E2E_DB_DSN",
        env_or_dotenv("DATABASE_URL", "postgresql://postgres:password@localhost:5432/postgres"),
    )
    redis_host = env_or_dotenv(
        "REDIS_HOST", env_or_dotenv("SPRING_REDIS_HOST", "127.0.0.1")
    )
    redis_port_str = env_or_dotenv(
        "REDIS_PORT", env_or_dotenv("SPRING_REDIS_PORT", "6379")
    )
    try:
        redis_port = int(redis_port_str)
    except ValueError:
        redis_port = 6379

    ai_python = root / "ai-worker-env" / "bin" / "python"
    system_python = _discover_system_python()

    return E2EConfig(
        repo_root=root,
        api_base_url=api_base_url,
        actuator_base_url=actuator_base_url,
        nlp_base_url=nlp_base_url,
        ui_base_url=ui_base_url,
        api_key=api_key,
        db_dsn=db_dsn,
        redis_host=redis_host,
        redis_port=redis_port,
        ai_python=ai_python,
        system_python=system_python,
    )
