"""Tier 1 — R4 Backend Concurrency, Search, Grounding & Logic happy-path tests."""

from __future__ import annotations

import json

import pytest

pytestmark = [pytest.mark.tier1, pytest.mark.req_r4]


def _plan_contains_index(plan_node: dict, index_name: str) -> bool:
    if plan_node.get("Index Name") == index_name:
        return True
    for child in plan_node.get("Plans", []) or []:
        if _plan_contains_index(child, index_name):
            return True
    return False


@pytest.mark.mode_live
def test_t1_r4_01_hybrid_vector_query_uses_hnsw_index(pg_helper) -> None:
    idx_count = pg_helper.scalar(
        "SELECT COUNT(*) FROM pg_indexes WHERE tablename = 'tactical_terrain' AND indexname = 'idx_tactical_terrain_embedding'"
    )
    assert idx_count == 1, "Expected HNSW index idx_tactical_terrain_embedding on tactical_terrain"

    row_count = int(pg_helper.scalar("SELECT COUNT(*) FROM tactical_terrain") or 0)
    zero_vec = "[" + ",".join(["0.01"] * 768) + "]"
    query = """
        SELECT filename
        FROM tactical_terrain
        WHERE embedding IS NOT NULL
        ORDER BY embedding <=> CAST(%s AS vector)
        LIMIT 300
    """

    def _explain(cur):
        if row_count < 200:
            cur.execute("SET LOCAL enable_seqscan = off")
        cur.execute(f"EXPLAIN (FORMAT JSON, ANALYZE FALSE) {query}", (zero_vec,))
        raw = cur.fetchone()[0]
        return json.loads(raw) if isinstance(raw, str) else raw

    plan = pg_helper.execute_rollback(_explain)
    root_plan = plan[0]["Plan"]
    assert _plan_contains_index(root_plan, "idx_tactical_terrain_embedding"), (
        f"Expected HNSW index scan in EXPLAIN plan, got: {json.dumps(root_plan, indent=2)}"
    )


@pytest.mark.mode_live
def test_t1_r4_02_hnsw_max_scan_tuples_not_hardcoded_27000(pg_helper) -> None:
    val = str(pg_helper.scalar("SHOW hnsw.max_scan_tuples"))
    assert val.strip() != "27000", f"hnsw.max_scan_tuples must not be hardcoded to 27000 (got {val})"

    db_settings = pg_helper.fetch_all(
        """
        SELECT unnest(setconfig)
        FROM pg_db_role_setting s
        JOIN pg_database d ON d.oid = s.setdatabase
        WHERE d.datname = current_database()
        """
    )
    flat = " ".join(str(r[0]) for r in db_settings)
    assert "max_scan_tuples=27000" not in flat.replace(" ", ""), (
        f"Hardcoded max_scan_tuples=27000 found in pg_db_role_setting: {flat}"
    )


@pytest.mark.mode_live
def test_t1_r4_03_grounded_copilot_draft_and_metrics(api_client, pg_helper) -> None:
    iid = api_client.create_ephemeral_investigation("e2e-t1-r4-03")
    doc_resp = api_client.post(
        "/intake/document",
        json={
            "investigationId": iid,
            "text": "Port facility crane collapse observed at dock 4 on 2026-08-01.",
            "publisher": "Port-Operations-Log",
        },
    )
    assert doc_resp.status_code == 200, doc_resp.text
    ev_id = doc_resp.json()["id"]

    promo = api_client.post(
        f"/evidence/{ev_id}/promote",
        json={
            "reviewer": "e2e-analyst",
            "justification": "Verified port operations log with matching timestamp.",
        },
    )
    assert promo.status_code == 200, promo.text

    hyp_resp = api_client.post(
        f"/investigations/{iid}/hypotheses",
        json={"statement": "Crane collapse disrupted operations at dock 4", "status": "OPEN"},
    )
    assert hyp_resp.status_code == 200, hyp_resp.text
    hyp_id = hyp_resp.json()["id"]

    link = api_client.post(
        f"/hypotheses/{hyp_id}/evidence",
        json={
            "evidenceId": ev_id,
            "stance": "SUPPORTS",
            "strength": "STRONG",
            "analyst": "e2e-analyst",
            "note": "Direct port operations report",
        },
    )
    assert link.status_code == 200, link.text

    draft = api_client.post(
        f"/investigations/{iid}/copilot/draft",
        json={"hypothesisIds": [hyp_id]},
    )
    assert draft.status_code == 200, f"copilot/draft failed: {draft.status_code} {draft.text}"
    sentences = draft.json().get("sentences") or []
    assert len(sentences) >= 1

    grounding = api_client.get(f"/investigations/{iid}/copilot/grounding")
    assert grounding.status_code == 200, grounding.text
    g_data = grounding.json()
    assert g_data.get("invalid", 0) == 0
    assert float(g_data.get("citationValidity", 0.0)) == pytest.approx(1.0)


@pytest.mark.mode_live
def test_t1_r4_04_circularity_detects_derivative_candidates(
    api_client, nlp_client, pg_helper
) -> None:
    iid = api_client.create_ephemeral_investigation("e2e-t1-r4-04")
    shared_text = (
        "Satellite imagery and municipal flood gauges confirm Bridge Alpha sustained "
        "structural pier damage during Tuesday morning peak discharge."
    )
    doc_ids = []
    for pub in ("Regional-Wire-A", "Syndicated-Mirror-B"):
        resp = api_client.post(
            "/intake/document",
            json={"investigationId": iid, "text": shared_text, "publisher": pub},
        )
        assert resp.status_code == 200, resp.text
        ev_id = resp.json()["id"]
        promo = api_client.post(
            f"/evidence/{ev_id}/promote",
            json={
                "reviewer": "e2e-analyst",
                "justification": "Promoted for derivative circularity test verification.",
            },
        )
        assert promo.status_code == 200, promo.text
        doc_ids.append(ev_id)

    embed = api_client.post(f"/investigations/{iid}/embed-texts")
    assert embed.status_code == 200, f"embed-texts failed: {embed.status_code} {embed.text}"

    circ = api_client.get(f"/investigations/{iid}/circularity")
    assert circ.status_code == 200, f"circularity failed: {circ.status_code} {circ.text}"
    body = circ.json()
    pairs = body.get("pairs") or []
    assert len(pairs) >= 1, f"Expected derivative candidate pair, got: {body}"
    assert pairs[0]["verdict"] == "DERIVATIVE_CANDIDATE"
    assert float(pairs[0]["cosine"]) >= 0.94


@pytest.mark.mode_live
def test_t1_r4_05_journal_chain_and_copilot_model_status(api_client, pg_helper) -> None:
    iid = api_client.create_ephemeral_investigation("e2e-t1-r4-05")
    doc_resp = api_client.post(
        "/intake/document",
        json={
            "investigationId": iid,
            "text": "Timber clearing observed along northern forestry access road.",
            "publisher": "Field-Report",
        },
    )
    assert doc_resp.status_code == 200, doc_resp.text
    ev_id = doc_resp.json()["id"]

    promo = api_client.post(
        f"/evidence/{ev_id}/promote",
        json={
            "reviewer": "e2e-analyst",
            "justification": "Verified field imagery and forestry access logs.",
        },
    )
    assert promo.status_code == 200, promo.text

    hyp_resp = api_client.post(
        f"/investigations/{iid}/hypotheses",
        json={"statement": "Logging road expansion occurred", "status": "OPEN"},
    )
    assert hyp_resp.status_code == 200, hyp_resp.text
    hyp_id = hyp_resp.json()["id"]

    link = api_client.post(
        f"/hypotheses/{hyp_id}/evidence",
        json={
            "evidenceId": ev_id,
            "stance": "SUPPORTS",
            "strength": "MODERATE",
            "analyst": "e2e-analyst",
        },
    )
    assert link.status_code == 200, link.text

    journal = api_client.get(f"/investigations/{iid}/journal")
    assert journal.status_code == 200
    assert len(journal.json()) >= 2

    verify = api_client.get(f"/investigations/{iid}/journal/verify")
    assert verify.status_code == 200
    v_body = verify.json()
    assert v_body.get("valid") is True
    assert v_body.get("entries", 0) >= 2

    model_status = api_client.get(f"/investigations/{iid}/copilot/model-status")
    assert model_status.status_code == 200
    assert model_status.json().get("deterministicCopilot") is True


@pytest.mark.mode_live
def test_t1_r4_06_system_status_and_telemetry_match_live_db_count(
    api_client, pg_helper
) -> None:
    db_count = int(pg_helper.scalar("SELECT COUNT(*) FROM tactical_terrain"))

    status_resp = api_client.get("/system/status")
    assert status_resp.status_code == 200, status_resp.text
    status_body = status_resp.json()
    assert status_body.get("totalVectors") == db_count, (
        f"/system/status totalVectors={status_body.get('totalVectors')} != live DB count={db_count}"
    )

    nlp_resp = api_client.post("/nlp-search", json={"query": "system status telemetry"})
    assert nlp_resp.status_code == 200, nlp_resp.text
    nlp_body = nlp_resp.json()
    if "databaseIndexedVectors" in nlp_body and nlp_body["databaseIndexedVectors"] is not None:
        assert int(nlp_body["databaseIndexedVectors"]) == db_count
