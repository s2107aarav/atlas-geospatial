"""Tier 1 — R2 Security & Authentication Hardening happy-path tests."""

from __future__ import annotations

import json
import uuid

import pytest
import requests
import yaml

pytestmark = [pytest.mark.tier1, pytest.mark.req_r2]


@pytest.mark.mode_live
def test_t1_r2_01_public_health_and_authenticated_api(e2e_config, live_backend) -> None:
    health = requests.get(f"{e2e_config.actuator_base_url}/health", timeout=5.0)
    assert health.status_code == 200

    info = requests.get(f"{e2e_config.actuator_base_url}/info", timeout=5.0)
    assert info.status_code == 200

    assert e2e_config.api_key, "APP_API_KEY must be configured (non-empty) for fail-closed auth"
    authed = requests.get(
        f"{e2e_config.api_base_url}/investigations",
        headers={"X-API-Key": e2e_config.api_key},
        timeout=10.0,
    )
    assert authed.status_code == 200, f"Expected 200 with valid X-API-Key, got {authed.status_code}"


@pytest.mark.mode_live
def test_t1_r2_02_actuator_metrics_and_prometheus_authenticated(e2e_config, live_backend) -> None:
    assert e2e_config.api_key, "APP_API_KEY must be configured"
    headers = {"X-API-Key": e2e_config.api_key}

    metrics = requests.get(f"{e2e_config.actuator_base_url}/metrics", headers=headers, timeout=5.0)
    assert metrics.status_code == 200, f"/actuator/metrics returned {metrics.status_code}"

    prom = requests.get(f"{e2e_config.actuator_base_url}/prometheus", headers=headers, timeout=5.0)
    assert prom.status_code == 200, f"/actuator/prometheus returned {prom.status_code}"


@pytest.mark.mode_live
def test_t1_r2_03_rls_status_endpoint_active(api_client, pg_helper) -> None:
    resp = api_client.get("/system/rls-status")
    assert resp.status_code == 200, f"rls-status failed: {resp.status_code} {resp.text}"
    body = resp.json()

    roles = body.get("rolesPresent") or []
    assert "app_real" in roles and "app_training" in roles, f"Unexpected rolesPresent: {body}"

    force_tables = body.get("forceRlsTables") or []
    assert "evidence" in force_tables and "hypothesis_evidence" in force_tables, (
        f"FORCE RLS missing on required tables: {body}"
    )

    enforcing = body.get("enforcing")
    assert enforcing not in (None, False, "dormant", "false", ""), (
        f"RLS must be actively enforced, got: {body}"
    )


@pytest.mark.mode_live
def test_t1_r2_04_rls_app_real_role_allows_valid_ops(api_client, pg_helper) -> None:
    iid = api_client.create_ephemeral_investigation("e2e-t1-r2-04")
    doc_resp = api_client.post(
        "/intake/document",
        json={
            "investigationId": iid,
            "text": "Verified harbour satellite observation for RLS happy path.",
            "publisher": "E2E-Harbour-Authority",
        },
    )
    assert doc_resp.status_code == 200, doc_resp.text
    ev_id = doc_resp.json()["id"]

    promo = api_client.post(
        f"/evidence/{ev_id}/promote",
        json={
            "reviewer": "e2e-analyst",
            "justification": "Corroborated official harbour authority source for RLS verification.",
        },
    )
    assert promo.status_code == 200, promo.text

    hyp_resp = api_client.post(
        f"/investigations/{iid}/hypotheses",
        json={"statement": "Harbour berth remained operational", "status": "OPEN"},
    )
    assert hyp_resp.status_code == 200, hyp_resp.text
    hyp_id = hyp_resp.json()["id"]

    new_unverified_id = str(uuid.uuid4())
    transform_json = json.dumps([{"step": "e2e_test", "ts": "2026-11-24T00:00:00Z"}])

    def _probe(cur) -> tuple[str, int]:
        cur.execute("SELECT provenance_class FROM evidence WHERE id = %s", (ev_id,))
        row = cur.fetchone()
        assert row is not None and row[0] == "REAL"

        cur.execute(
            """
            INSERT INTO evidence (
                id, investigation_id, source_type, ingest_method, strength,
                synthetic, provenance_class, sha256, transform_chain
            ) VALUES (%s, %s, 'DOCUMENT', 'DOCUMENT_INTAKE', 'THIRD_PARTY_REPORT',
                      FALSE, 'UNVERIFIED', %s, %s::jsonb)
            """,
            (new_unverified_id, iid, "a" * 64, transform_json),
        )
        cur.execute(
            """
            INSERT INTO hypothesis_evidence (hypothesis_id, evidence_id, stance, analyst)
            VALUES (%s, %s, 'SUPPORTS', 'e2e-analyst')
            """,
            (hyp_id, ev_id),
        )
        return (row[0], cur.rowcount)

    tier, inserted_links = pg_helper.run_in_role("app_real", _probe)
    assert tier == "REAL"
    assert inserted_links == 1


@pytest.mark.mode_live
def test_t1_r2_05_rate_limit_redis_atomic_ttl(api_client, redis_helper) -> None:
    # Clear any leftover ratelimit keys so our 3+3 requests succeed cleanly
    existing = redis_helper.keys("ratelimit:*")
    if existing:
        redis_helper.delete(*existing)

    iid = api_client.create_ephemeral_investigation("e2e-t1-r2-05")
    for idx in range(3):
        r_doc = api_client.post(
            "/intake/document",
            json={
                "investigationId": iid,
                "text": f"Rate limit happy check document {idx}",
                "publisher": "E2E-Test",
            },
        )
        assert r_doc.status_code == 200, f"Document intake failed: {r_doc.status_code} {r_doc.text}"

        r_nlp = api_client.post("/nlp-search", json={"query": f"Locate forests query {idx}"})
        assert r_nlp.status_code == 200, f"NLP search failed: {r_nlp.status_code} {r_nlp.text}"

    keys = redis_helper.keys("ratelimit:*")
    assert len(keys) >= 1, "Expected active ratelimit:* keys in Redis after API requests"
    ttls = [redis_helper.ttl(k) for k in keys]
    assert all(0 < t <= 120 for t in ttls), f"Expected finite positive TTLs, got {dict(zip(keys, ttls))}"


@pytest.mark.mode_static
def test_t1_r2_06_docker_compose_disallows_blank_api_key(e2e_config) -> None:
    compose_path = e2e_config.repo_root / "docker-compose.yml"
    compose = yaml.safe_load(compose_path.read_text(encoding="utf-8"))
    backend_env = compose["services"]["backend"]["environment"]

    if isinstance(backend_env, list):
        env_entries = [str(item) for item in backend_env]
        api_key_entries = [e for e in env_entries if e.startswith("APP_API_KEY=")]
        assert api_key_entries, "APP_API_KEY must be declared in docker-compose backend environment"
        val = api_key_entries[0].split("=", 1)[1]
    else:
        assert "APP_API_KEY" in backend_env
        val = str(backend_env["APP_API_KEY"] or "")

    assert val != "", "APP_API_KEY must not be empty string in docker-compose.yml"
    assert val != "${APP_API_KEY:-}", (
        "docker-compose.yml must not default APP_API_KEY=${APP_API_KEY:-} to silent open-access"
    )
