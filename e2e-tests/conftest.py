"""Pytest configuration, fail-loud live service fixtures, and native JSON reporter."""

from __future__ import annotations

import json
import time
import urllib.request
from datetime import datetime, timezone
from pathlib import Path
from typing import Any, Dict, List

import pytest
import requests

from helpers.config import E2EConfig, load_config
from helpers.db_helper import PostgresHelper
from helpers.http_client import AtlasApiClient, NlpServiceClient
from helpers.redis_helper import RedisHelper
from helpers.workspace_helper import IsolatedWorkspace


def pytest_addoption(parser: pytest.Parser) -> None:
    group = parser.getgroup("e2e")
    group.addoption(
        "--json-report-path",
        action="store",
        default=None,
        help="Write native E2E JSON summary report to this file path.",
    )
    group.addoption(
        "--e2e-mode",
        action="store",
        default="all",
        choices=("all", "static", "live"),
        help="Execution mode used for strict zero-skip enforcement.",
    )
    group.addoption(
        "--e2e-tier",
        action="store",
        default="all",
        help="Tier label recorded in native JSON report.",
    )


def pytest_configure(config: pytest.Config) -> None:
    config._e2e_start_time = time.monotonic()  # type: ignore[attr-defined]
    config._e2e_records: Dict[str, Dict[str, Any]] = {}  # type: ignore[attr-defined]
    config._e2e_markers: Dict[str, List[str]] = {}  # type: ignore[attr-defined]


def pytest_collection_modifyitems(
    session: pytest.Session, config: pytest.Config, items: List[pytest.Item]
) -> None:
    markers_map: Dict[str, List[str]] = getattr(config, "_e2e_markers", {})
    for item in items:
        markers_map[item.nodeid] = [m.name for m in item.iter_markers()]


def _extract_meta(marker_names: List[str]) -> Dict[str, Any]:
    tier = "unknown"
    for candidate in ("tier1", "tier2", "tier3", "tier4", "harness_self_check"):
        if candidate in marker_names:
            tier = candidate
            break
    mode = "unknown"
    for candidate in ("mode_static", "mode_live"):
        if candidate in marker_names:
            mode = candidate
            break
    reqs = sorted(
        m.replace("req_", "").upper()
        for m in marker_names
        if m.startswith("req_r")
    )
    return {"tier": tier, "mode": mode, "requirements": reqs}


@pytest.hookimpl(hookwrapper=True)
def pytest_runtest_makereport(item: pytest.Item, call: pytest.CallInfo[Any]):
    outcome = yield
    rep = outcome.get_result()
    records: Dict[str, Dict[str, Any]] = getattr(item.config, "_e2e_records", {})
    markers_map: Dict[str, List[str]] = getattr(item.config, "_e2e_markers", {})
    meta = _extract_meta(markers_map.get(item.nodeid, [m.name for m in item.iter_markers()]))

    rec = records.setdefault(
        item.nodeid,
        {
            "nodeid": item.nodeid,
            "tier": meta["tier"],
            "mode": meta["mode"],
            "requirements": meta["requirements"],
            "outcome": "passed",
            "duration_s": 0.0,
            "error": None,
        },
    )

    if rep.when == "setup":
        rec["duration_s"] += float(getattr(rep, "duration", 0.0))
        if rep.failed:
            rec["outcome"] = "error"
            rec["error"] = str(rep.longrepr)
        elif rep.skipped:
            rec["outcome"] = "skipped"
            rec["error"] = str(rep.longrepr)
    elif rep.when == "call":
        rec["duration_s"] += float(getattr(rep, "duration", 0.0))
        if rep.failed:
            rec["outcome"] = "failed"
            rec["error"] = str(rep.longrepr)
        elif rep.skipped:
            rec["outcome"] = "skipped"
            rec["error"] = str(rep.longrepr)
        else:
            rec["outcome"] = "passed"
    elif rep.when == "teardown":
        rec["duration_s"] += float(getattr(rep, "duration", 0.0))
        if rep.failed and rec["outcome"] == "passed":
            rec["outcome"] = "error"
            rec["error"] = str(rep.longrepr)


def pytest_sessionfinish(session: pytest.Session, exitstatus: int) -> None:
    config = session.config
    records: Dict[str, Dict[str, Any]] = getattr(config, "_e2e_records", {})
    start_time: float = getattr(config, "_e2e_start_time", time.monotonic())
    duration_s = round(max(0.0, time.monotonic() - start_time), 4)

    tests_list = []
    passed = failed = skipped = errors = 0
    for rec in records.values():
        entry = dict(rec)
        entry["duration_s"] = round(float(entry["duration_s"]), 4)
        tests_list.append(entry)
        out = entry["outcome"]
        if out == "passed":
            passed += 1
        elif out == "failed":
            failed += 1
        elif out == "skipped":
            skipped += 1
        else:
            errors += 1

    e2e_mode = config.getoption("--e2e-mode", default="all")
    e2e_tier = config.getoption("--e2e-tier", default="all")

    if e2e_mode in ("all", "live") and skipped > 0:
        terminal = config.pluginmanager.get_plugin("terminalreporter")
        if terminal is not None:
            terminal.write_line(
                f"[FAIL-LOUD] Strict zero-skip policy violated: {skipped} skipped test(s) in mode '{e2e_mode}'.",
                red=True,
                bold=True,
            )
        session.exitstatus = 1

    report_path_raw = config.getoption("--json-report-path", default=None)
    if report_path_raw:
        report_path = Path(report_path_raw)
        if not report_path.is_absolute():
            report_path = (Path(__file__).resolve().parent.parent / report_path).resolve()
        report_path.parent.mkdir(parents=True, exist_ok=True)
        payload = {
            "schema_version": "1.0",
            "timestamp_utc": datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
            "tier": str(e2e_tier),
            "mode": str(e2e_mode),
            "summary": {
                "total": len(tests_list),
                "passed": passed,
                "failed": failed,
                "skipped": skipped,
                "errors": errors,
                "duration_s": duration_s,
            },
            "tests": tests_list,
        }
        report_path.write_text(json.dumps(payload, indent=2), encoding="utf-8")


@pytest.fixture(scope="session")
def e2e_config() -> E2EConfig:
    return load_config()


@pytest.fixture(scope="session")
def live_backend(e2e_config: E2EConfig) -> str:
    url = f"{e2e_config.actuator_base_url}/health"
    try:
        resp = requests.get(url, timeout=3.0)
    except Exception as exc:
        pytest.fail(
            f"[FAIL-LOUD] Required live service 'backend' at {url} is unreachable: {exc}",
            pytrace=False,
        )
    if resp.status_code != 200:
        pytest.fail(
            f"[FAIL-LOUD] Required live service 'backend' at {url} returned HTTP {resp.status_code}: {resp.text[:200]}",
            pytrace=False,
        )
    return e2e_config.api_base_url


@pytest.fixture(scope="session")
def live_postgres(e2e_config: E2EConfig) -> str:
    helper = PostgresHelper(e2e_config.db_dsn, connect_timeout=3)
    if not helper.ping():
        pytest.fail(
            f"[FAIL-LOUD] Required live service 'postgres' at {e2e_config.db_dsn} is unreachable.",
            pytrace=False,
        )
    return e2e_config.db_dsn


@pytest.fixture(scope="session")
def live_redis(e2e_config: E2EConfig) -> str:
    helper = RedisHelper(e2e_config.redis_host, e2e_config.redis_port, timeout=3.0)
    try:
        pong = helper.ping()
    except Exception as exc:
        pytest.fail(
            f"[FAIL-LOUD] Required live service 'redis' at {e2e_config.redis_host}:{e2e_config.redis_port} is unreachable: {exc}",
            pytrace=False,
        )
    if pong.upper() != "PONG":
        pytest.fail(
            f"[FAIL-LOUD] Required live service 'redis' returned unexpected PING response: {pong!r}",
            pytrace=False,
        )
    return f"{e2e_config.redis_host}:{e2e_config.redis_port}"


@pytest.fixture(scope="session")
def live_nlp(e2e_config: E2EConfig) -> str:
    url = f"{e2e_config.nlp_base_url}/health"
    try:
        resp = requests.get(url, timeout=3.0)
    except Exception as exc:
        pytest.fail(
            f"[FAIL-LOUD] Required live service 'nlp' at {url} is unreachable: {exc}",
            pytrace=False,
        )
    if resp.status_code != 200:
        pytest.fail(
            f"[FAIL-LOUD] Required live service 'nlp' at {url} returned HTTP {resp.status_code}: {resp.text[:200]}",
            pytrace=False,
        )
    return e2e_config.nlp_base_url


@pytest.fixture(scope="session")
def live_frontend(e2e_config: E2EConfig) -> str:
    candidates = [e2e_config.ui_base_url]
    for fallback in ("http://localhost:4173", "http://localhost:5173"):
        if fallback not in candidates:
            candidates.append(fallback)
    last_err = "connection refused"
    for url in candidates:
        try:
            with urllib.request.urlopen(url, timeout=2.5) as resp:
                if 200 <= resp.status < 400:
                    return url.rstrip("/")
                last_err = f"HTTP {resp.status}"
        except Exception as exc:
            last_err = str(exc)
    pytest.fail(
        f"[FAIL-LOUD] Required live service 'frontend' at {candidates} is unreachable: {last_err}",
        pytrace=False,
    )


@pytest.fixture
def api_client(e2e_config: E2EConfig, live_backend: str) -> AtlasApiClient:
    client = AtlasApiClient(e2e_config.api_base_url, api_key=e2e_config.api_key)
    try:
        yield client
    finally:
        client.cleanup()


@pytest.fixture
def nlp_client(e2e_config: E2EConfig, live_nlp: str) -> NlpServiceClient:
    client = NlpServiceClient(e2e_config.nlp_base_url)
    try:
        yield client
    finally:
        client.close()


@pytest.fixture
def pg_helper(e2e_config: E2EConfig, live_postgres: str) -> PostgresHelper:
    return PostgresHelper(e2e_config.db_dsn)


@pytest.fixture
def redis_helper(e2e_config: E2EConfig, live_redis: str) -> RedisHelper:
    return RedisHelper(e2e_config.redis_host, e2e_config.redis_port)


@pytest.fixture
def isolated_workspace(tmp_path: Path, e2e_config: E2EConfig) -> IsolatedWorkspace:
    return IsolatedWorkspace(base_dir=tmp_path, repo_root=e2e_config.repo_root)
