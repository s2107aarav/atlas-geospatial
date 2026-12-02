"""Tier 3 cross-feature pairwise opaque-box E2E tests (T3-01 .. T3-22)."""

from __future__ import annotations

import hashlib
import json
import math
import os
import re
import time
import uuid
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from typing import Any, Dict, List

import psycopg2
import pytest

from helpers.research_checks import check_deployed_results
import requests

from helpers.fixture_helper import (
    create_synthetic_geotiff,
    find_eurosat_png,
    find_sample_image,
)


def _clear_rate_limit_keys(redis_helper) -> None:
    keys = redis_helper.keys("ratelimit:*")
    if keys:
        redis_helper.delete(*keys)


def _align_rate_limit_window(min_remaining_s: float = 4.0) -> None:
    rem = 60.0 - (time.time() % 60.0)
    if rem < min_remaining_s:
        time.sleep(rem + 0.25)


def _insert_synthetic_evidence(
    pg_helper,
    investigation_id: str,
    note: str = "Synthetic training evidence sample",
) -> str:
    eid = str(uuid.uuid4())
    sha = hashlib.sha256(f"{eid}:{note}".encode("utf-8")).hexdigest()
    with psycopg2.connect(pg_helper.dsn) as conn:
        with conn.cursor() as cur:
            cur.execute(
                """
                INSERT INTO evidence (
                    id, investigation_id, source_type, source_uri, publisher,
                    mime, sha256, ingest_method, transform_chain, strength,
                    synthetic, provenance_class, analyst_note, time_precision
                ) VALUES (
                    %s, %s, 'DOCUMENT', 'synthetic-e2e', 'e2e-synthetic-generator',
                    'text/plain', %s, 'DOCUMENT_INTAKE', '["e2e-synthetic"]'::jsonb,
                    'THIRD_PARTY_REPORT', TRUE, 'SYNTHETIC', %s, 'unknown'
                )
                """,
                (eid, investigation_id, sha, note),
            )
        conn.commit()
    return eid


def _wait_for_mission_complete(api_client, task_id: str, timeout: float = 45.0) -> Dict[str, Any]:
    deadline = time.monotonic() + timeout
    last_payload: Dict[str, Any] | None = None
    while time.monotonic() < deadline:
        resp = api_client.get(f"/mission/{task_id}", timeout=10.0)
        if resp.status_code == 200:
            payload = resp.json()
            last_payload = payload
            status = str(payload.get("status", "")).upper()
            if status == "COMPLETED":
                return payload
            if status in ("FAILED", "ERROR"):
                pytest.fail(f"Mission {task_id} failed with status={status}: {payload}")
        time.sleep(0.5)
    pytest.fail(f"Timed out waiting for mission {task_id} completion; last={last_payload}")


# ---------------------------------------------------------------------------
# T3-01 .. T3-04: Security (Auth, RateLimit, RLS, Quarantine, Journal)
# ---------------------------------------------------------------------------


@pytest.mark.tier3
@pytest.mark.mode_live
@pytest.mark.req_r2
def test_t3_01_auth_gate_and_rate_limit_isolation(api_client, redis_helper):
    """T3-01 (F4 x F6): Unauthenticated 401s do not pollute authenticated rate-limit buckets."""
    _align_rate_limit_window()
    _clear_rate_limit_keys(redis_helper)
    try:
        unauth = api_client.without_auth()
        for _ in range(5):
            r = unauth.post("/nlp-search", json={"query": "Locate forests in Germany"})
            assert r.status_code in (401, 403), (
                f"Expected 401/403 without X-API-Key, got {r.status_code}: {r.text}"
            )

        # Authenticated 20 requests must still succeed (limit=20/min for /nlp-search)
        for idx in range(20):
            r = api_client.post("/nlp-search", json={"query": f"Locate forests in Germany #{idx}"})
            assert r.status_code == 200, (
                f"Authenticated request #{idx + 1}/20 failed with {r.status_code}: {r.text}"
            )

        # Request #21 exceeds the 20/min budget and must return 429
        r21 = api_client.post("/nlp-search", json={"query": "Locate forests in Germany #21"})
        assert r21.status_code == 429, f"Expected 429 on 21st request, got {r21.status_code}"

        rl_keys = redis_helper.keys("ratelimit:*")
        assert rl_keys, "Expected ratelimit:* key in Redis after rate-limited requests"
        ttls = [redis_helper.ttl(k) for k in rl_keys]
        assert any(0 < t <= 65 for t in ttls), f"Expected finite positive TTL <= 65s, got {ttls}"
    finally:
        _clear_rate_limit_keys(redis_helper)


@pytest.mark.tier3
@pytest.mark.mode_live
@pytest.mark.req_r2
def test_t3_02_auth_gate_before_rls_promotion_and_link(api_client, pg_helper):
    """T3-02 (F4 x F5): Auth gate protects intake/promote/link before active RLS DB operations."""
    iid = api_client.create_ephemeral_investigation("e2e-t3-02")
    unauth = api_client.without_auth()
    unique_marker = f"e2e-unauth-marker-{uuid.uuid4()}"

    r_unauth = unauth.post(
        "/intake/document",
        json={"investigationId": iid, "text": unique_marker, "publisher": "E2E"},
    )
    assert r_unauth.status_code in (401, 403)
    count_unauth = pg_helper.scalar(
        "SELECT COUNT(*) FROM evidence WHERE analyst_note LIKE %s",
        (f"%{unique_marker}%",),
    )
    assert count_unauth == 0, "Unauthenticated intake must never write to DB"

    doc = api_client.post(
        "/intake/document",
        json={
            "investigationId": iid,
            "text": "Verified harbour observation for RLS promotion test.",
            "publisher": "Port Authority",
        },
    )
    assert doc.status_code == 200, doc.text
    eid = doc.json()["id"]

    r_unauth_prom = unauth.post(
        f"/evidence/{eid}/promote",
        json={"reviewer": "e2e", "justification": "Valid length justification text"},
    )
    assert r_unauth_prom.status_code in (401, 403)

    prom = api_client.post(
        f"/evidence/{eid}/promote",
        json={"reviewer": "e2e-analyst", "justification": "Verified primary harbour log entry"},
    )
    assert prom.status_code == 200, prom.text
    assert prom.json()["tier"] == "REAL"

    hyp = api_client.post(
        f"/investigations/{iid}/hypotheses",
        json={"statement": "Port berth 2 experienced vessel activity.", "status": "OPEN"},
    )
    assert hyp.status_code == 200, hyp.text
    hid = hyp.json()["id"]

    link = api_client.post(
        f"/hypotheses/{hid}/evidence",
        json={"evidenceId": eid, "stance": "SUPPORTS", "analyst": "e2e-analyst"},
    )
    assert link.status_code == 200, link.text

    tier_seen = pg_helper.run_in_role(
        "app_real",
        lambda cur: (
            cur.execute("SELECT provenance_class FROM evidence WHERE id = %s", (eid,)),
            cur.fetchone(),
        )[1],
    )
    assert tier_seen is not None and tier_seen[0] == "REAL"


@pytest.mark.tier3
@pytest.mark.mode_live
@pytest.mark.req_r2
@pytest.mark.req_r4
def test_t3_03_quarantine_rls_and_journal_chain_integrity(api_client, pg_helper):
    """T3-03 (F5 x F14): SYNTHETIC quarantine rejects 422 while REAL promotion+link updates hash-chained journal."""
    iid = api_client.create_ephemeral_investigation("e2e-t3-03")
    hyp_resp = api_client.post(
        f"/investigations/{iid}/hypotheses",
        json={"statement": "Bridge span sustained structural damage.", "status": "OPEN"},
    )
    assert hyp_resp.status_code == 200, hyp_resp.text
    hid = hyp_resp.json()["id"]

    syn_eid = _insert_synthetic_evidence(pg_helper, iid, "Synthetic bridge damage drill report")

    # Quarantine blocks SYNTHETIC on ANALYST hypothesis (422)
    r_block = api_client.post(
        f"/hypotheses/{hid}/evidence",
        json={"evidenceId": syn_eid, "stance": "SUPPORTS", "analyst": "e2e"},
    )
    assert r_block.status_code == 422, f"Expected 422 quarantine block, got {r_block.status_code}"

    # RLS under app_real hides SYNTHETIC rows
    seen_under_real = pg_helper.run_in_role(
        "app_real",
        lambda cur: (
            cur.execute("SELECT id FROM evidence WHERE id = %s", (syn_eid,)),
            cur.fetchall(),
        )[1],
    )
    assert seen_under_real == [], f"app_real must not see SYNTHETIC row, saw {seen_under_real}"

    # REAL evidence promotion + link appends valid journal chain
    doc = api_client.post(
        "/intake/document",
        json={"investigationId": iid, "text": "Confirmed bridge span imagery.", "publisher": "ESA"},
    )
    assert doc.status_code == 200, doc.text
    real_eid = doc.json()["id"]

    prom = api_client.post(
        f"/evidence/{real_eid}/promote",
        json={"reviewer": "e2e", "justification": "Confirmed Sentinel-2 scene provenance hash"},
    )
    assert prom.status_code == 200, prom.text

    link = api_client.post(
        f"/hypotheses/{hid}/evidence",
        json={"evidenceId": real_eid, "stance": "SUPPORTS", "analyst": "e2e"},
    )
    assert link.status_code == 200, link.text

    j_list = api_client.get(f"/investigations/{iid}/journal")
    assert j_list.status_code == 200
    actions = [entry.get("action") for entry in j_list.json()]
    assert "EVIDENCE_PROMOTED" in actions
    assert "EVIDENCE_LINKED" in actions

    j_ver = api_client.get(f"/investigations/{iid}/journal/verify")
    assert j_ver.status_code == 200
    vbody = j_ver.json()
    assert vbody["valid"] is True
    assert vbody["entries"] >= 2


@pytest.mark.tier3
@pytest.mark.mode_live
@pytest.mark.req_r1
@pytest.mark.req_r2
def test_t3_04_rls_quarantine_analyst_vs_auto_red_team_hypothesis(api_client, pg_helper):
    """T3-04 (F5 x F1): SYNTHETIC blocked from ANALYST (422), allowed on AUTO_RED_TEAM which stays OPEN."""
    iid = api_client.create_ephemeral_investigation("e2e-t3-04")
    analyst_hyp = api_client.post(
        f"/investigations/{iid}/hypotheses",
        json={"statement": "Analyst hypothesis for facility expansion.", "status": "OPEN"},
    )
    assert analyst_hyp.status_code == 200, analyst_hyp.text
    analyst_hid = analyst_hyp.json()["id"]

    red_hyp = api_client.post(
        f"/investigations/{iid}/hypotheses",
        json={
            "statement": "Red-team counter-hypothesis on facility noise.",
            "origin": "AUTO_RED_TEAM",
            "analyst": "red-team-bot",
        },
    )
    assert red_hyp.status_code == 200, red_hyp.text
    red_body = red_hyp.json()
    assert red_body["status"] == "OPEN"
    assert red_body["origin"] == "AUTO_RED_TEAM"
    red_hid = red_body["id"]

    # AUTO_RED_TEAM cannot be concluded
    conclude = api_client.post(
        f"/hypotheses/{red_hid}/status",
        json={"status": "SUPPORTED", "analyst": "e2e"},
    )
    assert conclude.status_code == 400, f"Expected 400 concluding AUTO_RED_TEAM, got {conclude.status_code}"

    syn_eid = _insert_synthetic_evidence(pg_helper, iid, "Synthetic red-team training telemetry")

    # HTTP link onto ANALYST hypothesis must fail 422
    r_analyst = api_client.post(
        f"/hypotheses/{analyst_hid}/evidence",
        json={"evidenceId": syn_eid, "stance": "SUPPORTS", "analyst": "e2e"},
    )
    assert r_analyst.status_code == 422

    # DB-layer trigger under app_training: blocks ANALYST, allows AUTO_RED_TEAM
    def _check_db_quarantine(cur):
        with pytest.raises(psycopg2.Error):
            cur.execute(
                "INSERT INTO hypothesis_evidence(hypothesis_id, evidence_id, stance) "
                "VALUES (%s, %s, 'SUPPORTS')",
                (analyst_hid, syn_eid),
            )

    pg_helper.run_in_role("app_training", _check_db_quarantine)

    def _allow_red_team(cur):
        cur.execute(
            "INSERT INTO hypothesis_evidence(hypothesis_id, evidence_id, stance) "
            "VALUES (%s, %s, 'SUPPORTS')",
            (red_hid, syn_eid),
        )
        return True

    assert pg_helper.run_in_role("app_training", _allow_red_team) is True


# ---------------------------------------------------------------------------
# T3-05 .. T3-08: Search, HNSW, Polygon Scaling, NLP Concurrency & Telemetry
# ---------------------------------------------------------------------------


@pytest.mark.tier3
@pytest.mark.mode_live
@pytest.mark.req_r4
def test_t3_05_hybrid_upload_hnsw_index_and_dynamic_scan_cap(api_client, pg_helper):
    """T3-05 (F10 x F15): HYBRID upload completes cleanly, HNSW index is usable, max_scan_tuples != 27000."""
    max_scan = pg_helper.scalar("SHOW hnsw.max_scan_tuples")
    assert str(max_scan) != "27000", f"hnsw.max_scan_tuples must not be hardcoded 27000, got {max_scan!r}"

    # Verify HYBRID pgvector cosine pre-filter query uses idx_tactical_terrain_embedding
    sample_vec = "[" + ",".join(["0.01"] * 768) + "]"

    def _explain_hybrid(cur):
        cur.execute("SET LOCAL enable_seqscan = off")
        cur.execute(
            "EXPLAIN (FORMAT JSON, ANALYZE FALSE) "
            "SELECT t.filename, (1 - (t.embedding <=> CAST(%s AS vector))) AS vitScore "
            "FROM tactical_terrain t "
            "WHERE t.embedding IS NOT NULL "
            "ORDER BY t.embedding <=> CAST(%s AS vector) LIMIT 300",
            (sample_vec, sample_vec),
        )
        raw = cur.fetchone()[0]
        return json.loads(raw) if isinstance(raw, str) else raw

    plan = pg_helper.execute_rollback(_explain_hybrid)
    plan_txt = json.dumps(plan)
    assert "idx_tactical_terrain_embedding" in plan_txt, (
        f"Expected HNSW index scan in HYBRID EXPLAIN plan, got: {plan_txt[:500]}"
    )

    sample_tif = find_sample_image("Forest_1.tif")
    up = api_client.upload_file(
        "/upload",
        sample_tif,
        params={"searchMode": "HYBRID", "topK": 5},
    )
    assert up.status_code == 202, up.text
    task_id = up.json()["task_id"]
    state = _wait_for_mission_complete(api_client, task_id, timeout=60.0)
    results = state.get("results") or []
    assert len(results) <= 5
    for hit in results:
        assert 0.0 <= float(hit["similarityScore"]) <= 1.0


@pytest.mark.tier3
@pytest.mark.mode_live
@pytest.mark.req_r4
@pytest.mark.req_r5
def test_t3_06_hybrid_upload_and_cosine_lat_target_polygon(api_client, e2e_config, isolated_workspace):
    """T3-06 (F10 x F18): HYBRID preserves the synthetic georeference label and optional polygons have valid coordinates."""
    sample_tif = find_sample_image("Highway_1.tif")
    up = api_client.upload_file(
        "/upload",
        sample_tif,
        params={"searchMode": "HYBRID", "topK": 5},
    )
    assert up.status_code == 202, up.text
    task_id = up.json()["task_id"]
    state = _wait_for_mission_complete(api_client, task_id, timeout=60.0)
    results = state.get("results") or []
    assert len(results) >= 1, "Expected at least 1 HYBRID result from seeded catalog"

    polys = [r.get("targetPolygon") for r in results if r.get("targetPolygon")]
    assert all(hit.get("georefQuality") == "synthetic" for hit in results)
    for poly in polys:
        assert len(poly) >= 3
        for pt in poly:
            lat, lon = float(pt[0]), float(pt[1])
            assert math.isfinite(lat) and -90.0 <= lat <= 90.0
            assert math.isfinite(lon) and -180.0 <= lon <= 180.0

    # Verify cosine-latitude scaling directly via extract_polygon.py CLI
    png_path = find_eurosat_png("Highway", 1)
    cat = png_path.parent.name
    fname = png_path.name
    payload = json.dumps(
        [
            {"category": cat, "filename": fname, "lat": 0.0, "lon": 10.0},
            {"category": cat, "filename": fname, "lat": 60.0, "lon": 10.0},
        ]
    )
    proc = isolated_workspace.run(
        [str(e2e_config.ai_python), str(e2e_config.repo_root / "ai-worker" / "extract_polygon.py")],
        cwd=e2e_config.repo_root,
        env={"DATA_DIR": str(e2e_config.repo_root / "data")},
        stdin_text=payload,
        timeout=20,
    )
    assert proc.returncode == 0, proc.stderr
    out = json.loads(proc.stdout)
    span_eq = max(p[1] for p in out[0]["targetPolygon"]) - min(p[1] for p in out[0]["targetPolygon"])
    span_60 = max(p[1] for p in out[1]["targetPolygon"]) - min(p[1] for p in out[1]["targetPolygon"])
    assert span_eq > 0
    ratio = span_60 / span_eq
    assert abs(ratio - 2.0) <= 0.05, f"Expected ~2.0x lon span at 60N (1/cos(60)), got {ratio:.4f}"


@pytest.mark.tier3
@pytest.mark.mode_live
@pytest.mark.req_r5
def test_t3_07_concurrent_nlp_search_and_real_telemetry(api_client, nlp_client, pg_helper, redis_helper):
    """T3-07 (F16 x F17): 8 concurrent /nlp-search calls succeed with real DB vector count and real device."""
    _clear_rate_limit_keys(redis_helper)
    try:
        db_count = int(pg_helper.scalar("SELECT COUNT(*) FROM tactical_terrain"))
        nlp_health = nlp_client.health().json()
        expected_device = str(nlp_health.get("hardwareDevice") or nlp_health.get("device") or "")

        queries = [
            "system hardware telemetry diagnostics",
            "Locate forests in Germany",
            "gpu status and indexed vector telemetry",
            "Find industrial complexes in France",
            "health specs and parameters diagnostic",
            "Scan for rivers near Munich",
            "telemetry hardware device check",
            "Search highway corridors in Europe",
        ]

        def _call(q: str):
            local_client = api_client.with_headers({})
            try:
                return local_client.post("/nlp-search", json={"query": q}, timeout=20.0)
            finally:
                local_client.cleanup()

        with ThreadPoolExecutor(max_workers=8) as pool:
            responses = list(pool.map(_call, queries))

        for resp in responses:
            assert resp.status_code == 200, f"Concurrent /nlp-search failed: {resp.status_code} {resp.text}"
            body = resp.json()
            if body.get("intent") == "SYSTEM_TELEMETRY":
                assert body.get("databaseIndexedVectors") == db_count, (
                    f"Expected real DB count {db_count}, got {body.get('databaseIndexedVectors')}"
                )
                dev = str(body.get("hardwareDevice") or body.get("device") or "")
                assert dev, "Expected non-empty hardwareDevice in telemetry"
                if expected_device:
                    assert dev == expected_device or expected_device.lower() in dev.lower()
    finally:
        _clear_rate_limit_keys(redis_helper)


@pytest.mark.tier3
@pytest.mark.mode_live
@pytest.mark.req_r4
@pytest.mark.req_r5
def test_t3_08_nlp_search_intents_and_physical_band_contract(api_client, redis_helper):
    """T3-08 (F13 x F16): SEARCH and SYSTEM_TELEMETRY intents obey allowlists and physical 6-band contract."""
    _clear_rate_limit_keys(redis_helper)
    try:
        r_search = api_client.post("/nlp-search", json={"query": "Find rivers in France"})
        assert r_search.status_code == 200, r_search.text
        s_body = r_search.json()
        assert s_body.get("parser"), "Expected non-empty parser provenance"
        allowed_classes = {
            "AnnualCrop", "Forest", "HerbaceousVegetation", "Highway",
            "Industrial", "Pasture", "PermanentCrop", "Residential", "River", "SeaLake",
        }
        if s_body.get("terrainClass") is not None:
            assert s_body["terrainClass"] in allowed_classes

        r_tel = api_client.post(
            "/nlp-search",
            json={"query": "hardware diagnostics and spectral channels"},
        )
        assert r_tel.status_code == 200, r_tel.text
        t_body = r_tel.json()
        assert t_body.get("intent") == "SYSTEM_TELEMETRY"
        channels_str = json.dumps(t_body.get("spectralChannels", ""))
        for band in ("B02", "B03", "B04", "B8A", "B11", "B12"):
            assert band in channels_str, f"Missing physical band {band} in {channels_str}"
        assert "B05" not in channels_str and "B07" not in channels_str
    finally:
        _clear_rate_limit_keys(redis_helper)


# ---------------------------------------------------------------------------
# T3-09 .. T3-12: Grounding, Circularity, RLS, Concurrent MiniLM + GeoRSCLIP
# ---------------------------------------------------------------------------


@pytest.mark.tier3
@pytest.mark.mode_live
@pytest.mark.req_r4
def test_t3_09_grounding_audit_and_journal_integrity(api_client):
    """T3-09 (F11 x F14): copilot/draft persists grounding_audit counts and preserves journal integrity."""
    iid = api_client.create_ephemeral_investigation("e2e-t3-09")
    doc = api_client.post(
        "/intake/document",
        json={
            "investigationId": iid,
            "text": "Port crane structural collapse confirmed at dock 4 on August 1.",
            "publisher": "Port Safety Bulletin",
        },
    )
    assert doc.status_code == 200, doc.text
    eid = doc.json()["id"]

    prom = api_client.post(
        f"/evidence/{eid}/promote",
        json={"reviewer": "e2e", "justification": "Verified official harbour bulletin source"},
    )
    assert prom.status_code == 200, prom.text

    hyp_sup = api_client.post(
        f"/investigations/{iid}/hypotheses",
        json={"statement": "Crane structural collapse occurred at dock 4.", "status": "OPEN"},
    )
    assert hyp_sup.status_code == 200, hyp_sup.text
    hid_sup = hyp_sup.json()["id"]

    link = api_client.post(
        f"/hypotheses/{hid_sup}/evidence",
        json={"evidenceId": eid, "stance": "SUPPORTS", "analyst": "e2e"},
    )
    assert link.status_code == 200, link.text

    hyp_empty = api_client.post(
        f"/investigations/{iid}/hypotheses",
        json={"statement": "Unverified auxiliary berth closure occurred.", "status": "OPEN"},
    )
    assert hyp_empty.status_code == 200, hyp_empty.text
    hid_empty = hyp_empty.json()["id"]

    draft = api_client.post(
        f"/investigations/{iid}/copilot/draft",
        json={"hypothesisIds": [hid_sup, hid_empty]},
    )
    assert draft.status_code == 200, draft.text
    tags = [s["tag"] for s in draft.json()["sentences"]]
    assert "SOURCE_FACT" in tags
    assert "INSUFFICIENT_EVIDENCE" in tags

    grounding = api_client.get(f"/investigations/{iid}/copilot/grounding")
    assert grounding.status_code == 200, grounding.text
    g = grounding.json()
    assert g["batches"] >= 1
    assert g["statements"] >= 2
    assert g["cited"] >= 1
    assert g["refused"] >= 1
    assert g["invalid"] == 0
    assert float(g["citationValidity"]) == 1.0

    j_ver = api_client.get(f"/investigations/{iid}/journal/verify")
    assert j_ver.status_code == 200
    assert j_ver.json()["valid"] is True


@pytest.mark.tier3
@pytest.mark.mode_live
@pytest.mark.req_r4
def test_t3_10_circularity_independent_origins_and_grounded_draft(api_client):
    """T3-10 (F11 x F12): Derivative press copies collapse to 1 independent origin while draft grounds cleanly."""
    iid = api_client.create_ephemeral_investigation("e2e-t3-10")
    texts = [
        "Flooding at Bridge Alpha closed Highway 9 this morning after heavy rain.",
        "Flooding at Bridge Alpha closed Highway 9 earlier today after heavy rain.",
    ]
    eids: List[str] = []
    for idx, txt in enumerate(texts):
        doc = api_client.post(
            "/intake/document",
            json={"investigationId": iid, "text": txt, "publisher": f"Outlet-{idx}"},
        )
        assert doc.status_code == 200, doc.text
        eid = doc.json()["id"]
        prom = api_client.post(
            f"/evidence/{eid}/promote",
            json={"reviewer": "e2e", "justification": f"Verified syndicate bulletin #{idx}"},
        )
        assert prom.status_code == 200, prom.text
        eids.append(eid)

    emb = api_client.post(f"/investigations/{iid}/embed-texts", timeout=30.0)
    assert emb.status_code == 200, emb.text

    circ = api_client.get(f"/investigations/{iid}/circularity")
    assert circ.status_code == 200, circ.text
    pairs = circ.json().get("pairs", [])
    assert len(pairs) >= 1, f"Expected derivative pair for near-identical texts, got {circ.json()}"
    assert pairs[0]["verdict"] == "DERIVATIVE_CANDIDATE"
    assert float(pairs[0]["cosine"]) >= 0.94

    hyp = api_client.post(
        f"/investigations/{iid}/hypotheses",
        json={"statement": "Flooding at Bridge Alpha closed Highway 9.", "status": "OPEN"},
    )
    assert hyp.status_code == 200, hyp.text
    hid = hyp.json()["id"]
    for eid in eids:
        lnk = api_client.post(
            f"/hypotheses/{hid}/evidence",
            json={"evidenceId": eid, "stance": "SUPPORTS", "analyst": "e2e"},
        )
        assert lnk.status_code == 200, lnk.text

    detail = api_client.get(f"/hypotheses/{hid}").json()
    assert detail.get("origins", {}).get("independentOrigins") == 1, detail

    draft = api_client.post(
        f"/investigations/{iid}/copilot/draft",
        json={"hypothesisIds": [hid]},
    )
    assert draft.status_code == 200, draft.text
    assert draft.json()["sentences"][0]["tag"] == "SOURCE_FACT"


@pytest.mark.tier3
@pytest.mark.mode_live
@pytest.mark.req_r2
@pytest.mark.req_r4
def test_t3_11_circularity_excludes_synthetic_evidence(api_client, pg_helper):
    """T3-11 (F12 x F5): SYNTHETIC copy is excluded from real circularity analysis."""
    iid = api_client.create_ephemeral_investigation("e2e-t3-11")
    shared_text = "Thermal anomaly detected at northern industrial storage tank."

    doc = api_client.post(
        "/intake/document",
        json={"investigationId": iid, "text": shared_text, "publisher": "Real Sensor Log"},
    )
    assert doc.status_code == 200, doc.text
    real_eid = doc.json()["id"]
    prom = api_client.post(
        f"/evidence/{real_eid}/promote",
        json={"reviewer": "e2e", "justification": "Confirmed thermal sensor ingestion log"},
    )
    assert prom.status_code == 200, prom.text

    _insert_synthetic_evidence(pg_helper, iid, shared_text)

    emb = api_client.post(f"/investigations/{iid}/embed-texts", timeout=30.0)
    assert emb.status_code == 200, emb.text

    circ = api_client.get(f"/investigations/{iid}/circularity")
    assert circ.status_code == 200, circ.text
    assert circ.json()["pairs"] == [], (
        f"SYNTHETIC row must be excluded from circularity pairs, got {circ.json()}"
    )


@pytest.mark.tier3
@pytest.mark.mode_live
@pytest.mark.req_r4
@pytest.mark.req_r5
def test_t3_12_concurrent_minilm_embed_and_georsclip_text_search(api_client, pg_helper):
    """T3-12 (F17 x F11): Parallel MiniLM /embed-text and GeoRSCLIP /text-search remain thread-safe."""
    iid = api_client.create_ephemeral_investigation("e2e-t3-12")
    eids: List[str] = []
    for i in range(5):
        doc = api_client.post(
            "/intake/document",
            json={
                "investigationId": iid,
                "text": f"Observation #{i}: river bridge and industrial port terminal inspection.",
                "publisher": f"Publisher-{i}",
            },
        )
        assert doc.status_code == 200, doc.text
        eids.append(doc.json()["id"])

    def _run_embed(eid: str):
        local_client = api_client.with_headers({})
        try:
            return ("embed", local_client.post(f"/evidence/{eid}/embed-text", timeout=30.0))
        finally:
            local_client.cleanup()

    def _run_clip(q: str):
        local_client = api_client.with_headers({})
        try:
            return ("clip", local_client.post("/text-search", json={"text": q, "topK": 3}, timeout=30.0))
        finally:
            local_client.cleanup()

    with ThreadPoolExecutor(max_workers=7) as pool:
        futures = [pool.submit(_run_embed, eid) for eid in eids]
        futures.append(pool.submit(_run_clip, "river bridge"))
        futures.append(pool.submit(_run_clip, "industrial port"))
        results = [f.result() for f in futures]

    for kind, resp in results:
        assert resp.status_code == 200, f"{kind} failed: {resp.status_code} {resp.text}"
        body = resp.json()
        if kind == "embed":
            assert body["chunks"] >= 1
        else:
            assert body["realEmbedding"] is True
            assert body["model"]["dim"] == 512

    dims = pg_helper.fetch_all(
        "SELECT vector_dims(embedding) FROM text_embedding WHERE evidence_id = ANY(%s::uuid[])",
        (eids,),
    )
    assert len(dims) >= 5
    assert all(row[0] == 384 for row in dims)


# ---------------------------------------------------------------------------
# T3-13 .. T3-17: Scripts, Auth, Scientific Artifacts, Frontend Gates
# ---------------------------------------------------------------------------


@pytest.mark.tier3
@pytest.mark.mode_live
@pytest.mark.req_r1
@pytest.mark.req_r2
def test_t3_13_auth_enforced_on_lahaina_case_script(e2e_config, isolated_workspace, tmp_path):
    """T3-13 (F4 x F3): persist_lahaina_case.py fails closed without valid APP_API_KEY and succeeds with it."""
    script = e2e_config.repo_root / "research_revision" / "experiments" / "case_study" / "persist_lahaina_case.py"
    result_json = e2e_config.repo_root / "research_revision" / "results" / "case_study" / "lahaina" / "result.json"
    base_root = e2e_config.api_base_url.rsplit("/api/v1/intelligence", 1)[0]

    fail_out = tmp_path / "lahaina_fail.json"
    bad_proc = isolated_workspace.run(
        [
            str(e2e_config.ai_python),
            str(script),
            "--base-url",
            base_root,
            "--result",
            str(result_json),
            "--out",
            str(fail_out),
        ],
        cwd=e2e_config.repo_root,
        env={"APP_API_KEY": "wrong-key-e2e-fail-closed"},
        timeout=30,
    )
    assert bad_proc.returncode != 0, "persist_lahaina_case.py must fail closed with invalid APP_API_KEY"

    ok_out = tmp_path / "lahaina_ok.json"
    ok_proc = isolated_workspace.run(
        [
            str(e2e_config.ai_python),
            str(script),
            "--base-url",
            base_root,
            "--result",
            str(result_json),
            "--out",
            str(ok_out),
        ],
        cwd=e2e_config.repo_root,
        env={"APP_API_KEY": e2e_config.api_key},
        timeout=60,
    )
    assert ok_proc.returncode == 0, f"persist_lahaina_case.py failed: {ok_proc.stderr}\n{ok_proc.stdout}"
    data = json.loads(ok_out.read_text(encoding="utf-8"))
    assert data.get("investigation_id")
    assert data.get("replay", {}).get("verify", {}).get("valid") is True


@pytest.mark.tier3
@pytest.mark.mode_static
@pytest.mark.req_r1
def test_t3_14_reproducibility_guide_points_to_executable_workflow(e2e_config):
    root = e2e_config.repo_root
    result = json.loads((root / "research_revision/results/case_study/ablation_results.json").read_text())
    check_deployed_results(result)
    guide = (root / "research_revision/README.md").read_text()
    assert "experiments/ablation/ablation_integration.py" in guide
    assert (root / "research_revision/experiments/ablation/ablation_integration.py").is_file()


@pytest.mark.tier3
@pytest.mark.mode_static
@pytest.mark.req_r3
def test_t3_15_frontend_chained_quality_gate(e2e_config, isolated_workspace, tmp_path):
    """T3-15 (F7 x F8): Chained npm test, npm run lint, npx eslint ., and npm run build exit 0."""
    fe_dir = e2e_config.repo_root / "frontend"
    out_dist = tmp_path / "dist"
    cmd = (
        f"npm test && npm run lint && npx eslint . && "
        f"npm run build -- --outDir '{out_dist}'"
    )
    proc = isolated_workspace.run(cmd, cwd=fe_dir, shell=True, timeout=90)
    assert proc.returncode == 0, f"Frontend chained gate failed:\nSTDOUT:\n{proc.stdout}\nSTDERR:\n{proc.stderr}"
    assert (out_dist / "index.html").is_file(), "Expected built index.html in temp dist dir"


@pytest.mark.tier3
@pytest.mark.mode_live
@pytest.mark.req_r3
@pytest.mark.req_r5
def test_t3_16_frontend_and_worker_band_contract_alignment(api_client, nlp_client, live_frontend, e2e_config, redis_helper):
    """T3-16 (F9 x F19): Frontend ExplainabilityPanel/bundle and worker/backend report identical 6-band contract."""
    ui_resp = requests.get(live_frontend, timeout=5.0)
    assert ui_resp.status_code == 200
    explain_src = (e2e_config.repo_root / "frontend" / "src" / "components" / "ExplainabilityPanel.jsx").read_text(
        encoding="utf-8"
    )
    expected_bands = ("B02", "B03", "B04", "B8A", "B11", "B12")
    for b in expected_bands:
        assert b in explain_src, f"ExplainabilityPanel.jsx missing {b}"
    assert "B02-B07" not in explain_src and "B05" not in explain_src

    nlp_h = nlp_client.health().json()
    worker_bands = json.dumps(nlp_h.get("spectralChannels", ""))
    for b in expected_bands:
        assert b in worker_bands, f"NLP /health missing {b}: {worker_bands}"

    _clear_rate_limit_keys(redis_helper)
    response = api_client.post("/nlp-search", json={"query": "system spectral channels telemetry"})
    assert response.status_code == 200, response.text
    tel = response.json()
    tel_bands = json.dumps(tel.get("spectralChannels", ""))
    for b in expected_bands:
        assert b in tel_bands, f"Backend /nlp-search telemetry missing {b}: {tel_bands}"


@pytest.mark.tier3
@pytest.mark.mode_static
@pytest.mark.req_r2
@pytest.mark.req_r5
def test_t3_17_run_local_propagates_api_key_in_isolated_workspace(isolated_workspace):
    """T3-17 (F19 x F4): scripts/run-local.sh preserves APP_API_KEY and validates JAR cleanly."""
    ws = isolated_workspace.create("run-local-auth")
    isolated_workspace.copy_tree("scripts/run-local.sh")
    (ws / "geospatial-orchestrator" / "target").mkdir(parents=True, exist_ok=True)
    (ws / "geospatial-orchestrator" / "target" / "geospatial-orchestrator-0.0.1-SNAPSHOT.jar").write_bytes(b"JAR")
    (ws / "ai-worker").mkdir(parents=True, exist_ok=True)
    (ws / "ai-worker" / "worker.py").write_text("print('stub')\n", encoding="utf-8")
    (ws / "frontend").mkdir(parents=True, exist_ok=True)
    (ws / "data").mkdir(parents=True, exist_ok=True)

    env_log = ws / "java_env.log"
    bin_dir = ws / "bin"
    bin_dir.mkdir()
    for tool in ("curl", "pgrep", "npm", "nohup"):
        shim = bin_dir / tool
        if tool == "curl":
            shim.write_text("#!/bin/zsh\nif [[ \"$*\" == *\"-w\"* ]]; then echo 200; exit 0; fi\nexit 1\n", encoding="utf-8")
        elif tool == "pgrep":
            shim.write_text("#!/bin/zsh\nexit 1\n", encoding="utf-8")
        elif tool == "nohup":
            shim.write_text("#!/bin/zsh\n\"$@\"\n", encoding="utf-8")
        else:
            shim.write_text("#!/bin/zsh\nexit 0\n", encoding="utf-8")
        shim.chmod(0o755)

    java_shim = bin_dir / "java"
    java_shim.write_text(
        f"#!/bin/zsh\necho \"APP_API_KEY=$APP_API_KEY\" > '{env_log}'\nexit 0\n",
        encoding="utf-8",
    )
    java_shim.chmod(0o755)

    py_shim = bin_dir / "python3"
    py_shim.write_text("#!/bin/zsh\nexit 0\n", encoding="utf-8")
    py_shim.chmod(0o755)

    (ws / ".env").write_text("APP_API_KEY=e2e-propagated-secret-123\n", encoding="utf-8")
    proc = isolated_workspace.run(
        ["zsh", str(ws / "scripts" / "run-local.sh")],
        cwd=ws,
        env={
            "PATH": f"{bin_dir}:{os.environ.get('PATH', '')}",
            "APP_API_KEY": "e2e-propagated-secret-123",
            "PYTHON_BIN": str(py_shim),
            "HF_HUB_OFFLINE": "0",
        },
        timeout=20,
    )
    assert proc.returncode == 0, f"run-local.sh failed: {proc.stderr}\n{proc.stdout}"
    assert env_log.is_file(), f"Java shim was not invoked; stdout={proc.stdout} stderr={proc.stderr}"
    assert "APP_API_KEY=e2e-propagated-secret-123" in env_log.read_text(encoding="utf-8")

    # Verify fail-closed when APP_API_KEY is empty
    (ws / ".env").write_text("APP_API_KEY=\n", encoding="utf-8")
    proc_empty = isolated_workspace.run(
        ["zsh", str(ws / "scripts" / "run-local.sh")],
        cwd=ws,
        env={
            "PATH": f"{bin_dir}:{os.environ.get('PATH', '')}",
            "APP_API_KEY": "",
            "PYTHON_BIN": str(py_shim),
        },
        timeout=20,
    )
    assert proc_empty.returncode != 0, "run-local.sh must fail closed when APP_API_KEY is empty"


# ---------------------------------------------------------------------------
# T3-18 .. T3-22: Async Worker Provenance, Redis Task State, Replay, Docs, BBox
# ---------------------------------------------------------------------------


@pytest.mark.tier3
@pytest.mark.mode_live
@pytest.mark.req_r4
@pytest.mark.req_r5
def test_t3_18_prithvi_upload_async_worker_physical_provenance(api_client):
    """T3-18 (F10 x F19): PRITHVI_ONLY upload + AMQP worker reports physical 6-band 768-D provenance."""
    sample_tif = find_sample_image("River_1.tif")
    up = api_client.upload_file(
        "/upload",
        sample_tif,
        params={"searchMode": "PRITHVI_ONLY", "topK": 5},
    )
    assert up.status_code == 202, up.text
    task_id = up.json()["task_id"]

    events = api_client.stream_sse(task_id, max_events=50, timeout=60.0)
    assert events, f"Expected SSE events for task {task_id}"
    state = _wait_for_mission_complete(api_client, task_id, timeout=30.0)
    qstats = state.get("queryStats") or {}
    assert qstats.get("embeddingDim", qstats.get("embeddingDimension")) == 768
    assert qstats.get("isPretrained") is True
    assert qstats.get("modelVersion") == "1.1.0-s2-hls6-physical"
    bands = str(qstats.get("bandConfiguration", "")).replace(" ", "")
    assert bands == "B02,B03,B04,B8A,B11,B12", f"Unexpected bands: {bands!r}"


@pytest.mark.tier3
@pytest.mark.mode_live
@pytest.mark.req_r2
@pytest.mark.req_r4
def test_t3_19_upload_rate_limit_preserves_redis_task_state(api_client, redis_helper, tmp_path):
    """T3-19 (F6 x F10): Bursting /upload triggers 429 without corrupting Redis task:<uuid> state."""
    _align_rate_limit_window()
    _clear_rate_limit_keys(redis_helper)
    try:
        tif_path = create_synthetic_geotiff(tmp_path / "burst.tif", bands=6, width=64, height=64)
        first = api_client.upload_file(
            "/upload",
            tif_path,
            params={"searchMode": "HYBRID", "topK": 3},
        )
        assert first.status_code == 202, first.text
        first_task_id = first.json()["task_id"]
        initial_redis_val = redis_helper.get(f"task:{first_task_id}")
        assert initial_redis_val is not None

        hit_429 = False
        for _ in range(25):
            r = api_client.upload_file(
                "/upload",
                tif_path,
                params={"searchMode": "HYBRID", "topK": 3},
            )
            if r.status_code == 429:
                hit_429 = True
                break
            assert r.status_code in (202, 429), f"Unexpected /upload status {r.status_code}: {r.text}"

        assert hit_429, "Expected 429 Too Many Requests within 25 /upload bursts (limit 20/min)"
        rl_keys = redis_helper.keys("ratelimit:*")
        assert rl_keys
        assert any(0 < redis_helper.ttl(k) <= 65 for k in rl_keys)

        # First task state must remain intact and queryable
        assert redis_helper.get(f"task:{first_task_id}") is not None
        mission = api_client.get(f"/mission/{first_task_id}")
        assert mission.status_code == 200
    finally:
        _clear_rate_limit_keys(redis_helper)


@pytest.mark.tier3
@pytest.mark.mode_live
@pytest.mark.req_r1
@pytest.mark.req_r4
def test_t3_20_replay_export_verify_with_journal_and_claims(api_client):
    """T3-20 (F14 x F3): Multi-step investigation exports replay/2 bundle passing /replay/verify + journal."""
    iid = api_client.create_ephemeral_investigation("e2e-t3-20")
    doc = api_client.post(
        "/intake/document",
        json={"investigationId": iid, "text": "Observed ship mooring at pier 7.", "publisher": "AIS Log"},
    )
    assert doc.status_code == 200, doc.text
    eid = doc.json()["id"]

    prom = api_client.post(
        f"/evidence/{eid}/promote",
        json={"reviewer": "e2e", "justification": "Cross-checked AIS log signature and timestamp"},
    )
    assert prom.status_code == 200, prom.text

    hyp = api_client.post(
        f"/investigations/{iid}/hypotheses",
        json={"statement": "Vessel moored at pier 7.", "status": "OPEN"},
    )
    assert hyp.status_code == 200, hyp.text
    hid = hyp.json()["id"]

    link = api_client.post(
        f"/hypotheses/{hid}/evidence",
        json={"evidenceId": eid, "stance": "SUPPORTS", "analyst": "e2e"},
    )
    assert link.status_code == 200, link.text

    claim = api_client.post(
        f"/investigations/{iid}/claims",
        json={"text": "Vessel moored at pier 7 per AIS log.", "evidenceIds": [eid], "status": "SUPPORTED"},
    )
    assert claim.status_code == 200, claim.text

    j_ver = api_client.get(f"/investigations/{iid}/journal/verify")
    assert j_ver.status_code == 200
    assert j_ver.json()["valid"] is True

    exp = api_client.get(f"/investigations/{iid}/replay/export")
    assert exp.status_code == 200, exp.text
    bundle = exp.json()
    assert bundle["version"] == "replay/2"
    assert bundle["counts"]["evidence"] >= 1
    assert bundle["counts"]["assessment_claim"] >= 1
    assert bundle["counts"]["investigation_journal"] >= 2

    ver = api_client.post("/replay/verify", json=bundle)
    assert ver.status_code == 200, ver.text
    vbody = ver.json()
    assert vbody["valid"] is True, vbody
    assert vbody["problems"] == []


@pytest.mark.tier3
@pytest.mark.mode_static
@pytest.mark.req_r1
@pytest.mark.req_r6
def test_t3_21_documented_benchmarks_match_raw_measurements(e2e_config):
    root = e2e_config.repo_root
    geors = json.loads((root / "research_revision/results/raw/georsclip_rsitmd_regenerated.json").read_text())
    prithvi = json.loads((root / "research_revision/results/raw/prithvi_eurosat_500.json").read_text())
    guide = (root / "docs/BENCHMARKS.md").read_text()
    assert f"{geors['text_to_image']['R@1']:.2f}%" in guide
    for name in ("embedding_only", "hybrid_0.70_0.15_0.10_0.05"):
        mode = next(row for row in prithvi["modes"] if row["mode"] == name)
        assert f"{mode['R@1']:.2f}%" in guide


@pytest.mark.tier3
@pytest.mark.mode_live
@pytest.mark.req_r3
@pytest.mark.req_r5
def test_t3_22_spatial_bbox_upload_polygon_and_preview_image(api_client, pg_helper):
    """T3-22 (F18 x F9): BBox-filtered HYBRID upload yields geo-bounded polygons and 200 PNG previews."""
    # Determine valid bounds present in catalog (prefer [45..55, 5..15] if populated)
    cnt_eu = pg_helper.scalar(
        "SELECT COUNT(*) FROM tactical_terrain "
        "WHERE latitude BETWEEN 45.0 AND 55.0 AND longitude BETWEEN 5.0 AND 15.0"
    )
    if cnt_eu and int(cnt_eu) > 0:
        min_lat, max_lat, min_lon, max_lon = 45.0, 55.0, 5.0, 15.0
    else:
        row = pg_helper.fetch_one(
            "SELECT latitude, longitude FROM tactical_terrain WHERE embedding IS NOT NULL LIMIT 1"
        )
        assert row is not None, "Expected at least 1 row in tactical_terrain"
        min_lat, max_lat = float(row[0]) - 2.0, float(row[0]) + 2.0
        min_lon, max_lon = float(row[1]) - 2.0, float(row[1]) + 2.0

    sample_tif = find_sample_image("Forest_1.tif")
    up = api_client.upload_file(
        "/upload",
        sample_tif,
        params={
            "searchMode": "HYBRID",
            "topK": 5,
            "minLat": min_lat,
            "maxLat": max_lat,
            "minLon": min_lon,
            "maxLon": max_lon,
        },
    )
    assert up.status_code == 202, up.text
    task_id = up.json()["task_id"]
    state = _wait_for_mission_complete(api_client, task_id, timeout=60.0)
    results = state.get("results") or []
    assert len(results) >= 1, "Expected at least 1 bbox-filtered result"

    for hit in results:
        assert min_lat <= float(hit["latitude"]) <= max_lat
        assert min_lon <= float(hit["longitude"]) <= max_lon
        poly = hit.get("targetPolygon") or []
        if poly:
            for pt in poly:
                assert -90.0 <= float(pt[0]) <= 90.0
                assert -180.0 <= float(pt[1]) <= 180.0

    first_fname = results[0]["filename"]
    img_resp = api_client.get(f"/image/{first_fname}")
    assert img_resp.status_code == 200, f"Preview fetch failed for {first_fname}: {img_resp.status_code}"
    assert "image/png" in img_resp.headers.get("Content-Type", "").lower()
    assert img_resp.content[:4] == b"\x89PNG"
