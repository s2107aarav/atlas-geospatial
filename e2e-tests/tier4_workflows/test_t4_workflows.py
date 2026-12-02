"""Tier 4 real-world end-to-end researcher/analyst workflow tests (T4-01 .. T4-07)."""

from __future__ import annotations

import copy
import hashlib
import json
import math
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

from helpers.fixture_helper import find_sample_image


def _clear_rate_limit_keys(redis_helper) -> None:
    keys = redis_helper.keys("ratelimit:*")
    if keys:
        redis_helper.delete(*keys)


def _align_rate_limit_window(min_remaining_s: float = 4.0) -> None:
    rem = 60.0 - (time.time() % 60.0)
    if rem < min_remaining_s:
        time.sleep(rem + 0.25)


def _insert_synthetic_evidence(pg_helper, investigation_id: str, note: str) -> str:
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


def _wait_for_mission_complete(api_client, task_id: str, timeout: float = 60.0) -> Dict[str, Any]:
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
                pytest.fail(f"Mission {task_id} failed ({status}): {payload}")
        time.sleep(0.5)
    pytest.fail(f"Mission {task_id} timed out; last={last_payload}")


# ---------------------------------------------------------------------------
# T4-01 .. T4-07: End-to-End Application Workflows
# ---------------------------------------------------------------------------


@pytest.mark.tier4
@pytest.mark.mode_live
@pytest.mark.req_r2
@pytest.mark.req_r4
@pytest.mark.req_r5
def test_t4_01_geospatial_analyst_multispectral_discovery_and_telemetry(
    api_client, nlp_client, pg_helper, redis_helper
):
    """T4-01: Auth -> system/RLS telemetry audit -> HYBRID upload -> SSE -> polygon & preview fetch."""
    _clear_rate_limit_keys(redis_helper)
    try:
        unauth = api_client.without_auth()
        assert unauth.get("/system/status").status_code in (401, 403)

        status_resp = api_client.get("/system/status")
        assert status_resp.status_code == 200, status_resp.text
        status_json = status_resp.json()
        assert status_json["databaseStatus"] == "UP"
        assert status_json["redisStatus"] == "UP"
        assert status_json["rabbitMqStatus"] == "UP"

        rls_resp = api_client.get("/system/rls-status")
        assert rls_resp.status_code == 200, rls_resp.text
        rls = rls_resp.json()
        assert "app_real" in rls.get("rolesPresent", [])
        assert "app_training" in rls.get("rolesPresent", [])
        assert "evidence" in rls.get("forceRlsTables", [])
        assert "hypothesis_evidence" in rls.get("forceRlsTables", [])
        assert "dormant" not in str(rls.get("enforcing", "")).lower()

        max_scan = pg_helper.scalar("SHOW hnsw.max_scan_tuples")
        assert str(max_scan) != "27000"

        db_count = int(pg_helper.scalar("SELECT COUNT(*) FROM tactical_terrain"))
        nlp_health = nlp_client.health().json()
        assert nlp_health.get("status") == "UP"

        tel_resp = api_client.post("/nlp-search", json={"query": "system hardware telemetry"})
        assert tel_resp.status_code == 200, tel_resp.text
        tel = tel_resp.json()
        assert tel.get("intent") == "SYSTEM_TELEMETRY"
        assert tel.get("databaseIndexedVectors") == db_count
        channels_str = json.dumps(tel.get("spectralChannels", ""))
        for band in ("B02", "B03", "B04", "B8A", "B11", "B12"):
            assert band in channels_str

        sample_tif = find_sample_image("Forest_1.tif")
        up = api_client.upload_file(
            "/upload",
            sample_tif,
            params={"searchMode": "HYBRID", "topK": 5},
        )
        assert up.status_code == 202, up.text
        task_id = up.json()["task_id"]

        events = api_client.stream_sse(task_id, max_events=50, timeout=60.0)
        assert events, f"Expected SSE progress events for task {task_id}"

        mission = _wait_for_mission_complete(api_client, task_id, timeout=30.0)
        qstats = mission.get("queryStats") or {}
        assert qstats.get("embeddingDim", qstats.get("embeddingDimension")) == 768
        assert str(qstats.get("bandConfiguration", "")).replace(" ", "") == "B02,B03,B04,B8A,B11,B12"

        results = mission.get("results") or []
        assert 1 <= len(results) <= 5
        for hit in results:
            assert 0.0 <= float(hit["similarityScore"]) <= 1.0
            poly = hit.get("targetPolygon") or []
            for pt in poly:
                assert math.isfinite(float(pt[0])) and -90.0 <= float(pt[0]) <= 90.0
                assert math.isfinite(float(pt[1])) and -180.0 <= float(pt[1]) <= 180.0

        preview = api_client.get(f"/image/{results[0]['filename']}")
        assert preview.status_code == 200
        assert "image/png" in preview.headers.get("Content-Type", "").lower()
        assert preview.content[:4] == b"\x89PNG"
    finally:
        _clear_rate_limit_keys(redis_helper)


@pytest.mark.tier4
@pytest.mark.mode_live
@pytest.mark.req_r2
@pytest.mark.req_r4
def test_t4_02_provenance_quarantine_promotion_circularity_and_grounded_draft(
    api_client, pg_helper
):
    """T4-02: Intake -> attach-check 422 -> short justification 400 -> promote -> circularity -> contradiction -> grounded draft -> journal."""
    iid = api_client.create_ephemeral_investigation("e2e-t4-02")

    doc1 = api_client.post(
        "/intake/document",
        json={
            "investigationId": iid,
            "text": "Satellite imagery confirms bridge deck collapse at North Pier sector.",
            "publisher": "Harbour Authority",
        },
    )
    assert doc1.status_code == 200, doc1.text
    eid1 = doc1.json()["id"]

    doc2 = api_client.post(
        "/intake/document",
        json={
            "investigationId": iid,
            "text": "Satellite imagery confirms bridge deck collapse at North Pier area.",
            "publisher": "Regional Wire",
        },
    )
    assert doc2.status_code == 200, doc2.text
    eid2 = doc2.json()["id"]

    doc3 = api_client.post(
        "/intake/document",
        json={
            "investigationId": iid,
            "text": "Coastal patrol vessel reports North Pier span intact and open to maritime traffic.",
            "publisher": "Coast Guard",
        },
    )
    assert doc3.status_code == 200, doc3.text
    eid3 = doc3.json()["id"]

    syn_eid = _insert_synthetic_evidence(pg_helper, iid, "Synthetic training North Pier bridge collapse")

    # Before promotion, attach-check must deny 422
    chk = api_client.get(f"/evidence/{eid1}/attach-check")
    assert chk.status_code == 422
    assert chk.json()["allowed"] is False

    # Short justification (< 10 chars) must fail 400
    bad_prom = api_client.post(
        f"/evidence/{eid1}/promote",
        json={"reviewer": "e2e", "justification": "ok"},
    )
    assert bad_prom.status_code == 400

    for eid, just in (
        (eid1, "Verified against official Harbour Authority manifest SHA-256"),
        (eid2, "Verified against archived Regional Wire dispatch hash"),
        (eid3, "Verified against Coast Guard VHF patrol log entry"),
    ):
        prom = api_client.post(
            f"/evidence/{eid}/promote",
            json={"reviewer": "e2e-lead", "justification": just},
        )
        assert prom.status_code == 200, prom.text
        assert prom.json()["tier"] == "REAL"

    hyp = api_client.post(
        f"/investigations/{iid}/hypotheses",
        json={"statement": "North Pier bridge deck suffered structural collapse.", "status": "OPEN"},
    )
    assert hyp.status_code == 200, hyp.text
    hid = hyp.json()["id"]

    # SYNTHETIC evidence cannot attach to ANALYST hypothesis
    syn_link = api_client.post(
        f"/hypotheses/{hid}/evidence",
        json={"evidenceId": syn_eid, "stance": "SUPPORTS", "analyst": "e2e"},
    )
    assert syn_link.status_code == 422

    # Embed texts & verify circularity flags the two near-duplicate press docs
    emb = api_client.post(f"/investigations/{iid}/embed-texts", timeout=30.0)
    assert emb.status_code == 200, emb.text

    circ = api_client.get(f"/investigations/{iid}/circularity")
    assert circ.status_code == 200, circ.text
    pairs = circ.json().get("pairs", [])
    assert any({p["a"], p["b"]} == {eid1, eid2} and float(p["cosine"]) >= 0.94 for p in pairs), pairs

    # Link both derivative docs as SUPPORTS -> independentOrigins == 1
    for eid in (eid1, eid2):
        r = api_client.post(
            f"/hypotheses/{hid}/evidence",
            json={"evidenceId": eid, "stance": "SUPPORTS", "analyst": "e2e"},
        )
        assert r.status_code == 200, r.text

    # Link contradicting doc
    r_contra = api_client.post(
        f"/hypotheses/{hid}/evidence",
        json={"evidenceId": eid3, "stance": "CONTRADICTS", "analyst": "e2e"},
    )
    assert r_contra.status_code == 200, r_contra.text

    h_detail = api_client.get(f"/hypotheses/{hid}").json()
    assert h_detail["contradictionDetected"] is True
    assert h_detail["origins"]["independentOrigins"] == 1

    draft = api_client.post(
        f"/investigations/{iid}/copilot/draft",
        json={"hypothesisIds": [hid]},
    )
    assert draft.status_code == 200, draft.text
    sentences = draft.json()["sentences"]
    assert sentences and sentences[0]["tag"] == "SOURCE_FACT"
    cited = set(sentences[0]["evidenceIds"])
    assert {eid1, eid2, eid3}.issubset(cited)

    grounding = api_client.get(f"/investigations/{iid}/copilot/grounding").json()
    assert grounding["invalid"] == 0
    assert float(grounding["citationValidity"]) == 1.0

    journal_verify = api_client.get(f"/investigations/{iid}/journal/verify").json()
    assert journal_verify["valid"] is True


@pytest.mark.tier4
@pytest.mark.mode_live
@pytest.mark.req_r1
@pytest.mark.req_r2
@pytest.mark.req_r4
def test_t4_03_ach_competing_hypotheses_claims_signoff_and_replay_roundtrip(api_client):
    """T4-03: Requirements + competing/red-team hypotheses + ACH matrix + claims + signoff + replay/2 tamper detection."""
    iid = api_client.create_ephemeral_investigation("e2e-t4-03")

    req = api_client.post(
        f"/investigations/{iid}/requirements",
        json={"code": "PIR-T4-01", "question": "Was thermal flaring active at Sector 4?", "analyst": "e2e"},
    )
    assert req.status_code == 200, req.text

    h1 = api_client.post(
        f"/investigations/{iid}/hypotheses",
        json={"statement": "Industrial flaring occurred at Sector 4.", "status": "OPEN"},
    ).json()["id"]
    h2 = api_client.post(
        f"/investigations/{iid}/hypotheses",
        json={"statement": "Sector 4 exhibited normal ambient solar reflectance.", "status": "OPEN"},
    ).json()["id"]
    h_red = api_client.post(
        f"/investigations/{iid}/hypotheses",
        json={"statement": "Red-team sensor artifact explanation.", "origin": "AUTO_RED_TEAM"},
    )
    assert h_red.status_code == 200, h_red.text
    assert h_red.json()["status"] == "OPEN"

    e1 = api_client.post(
        "/intake/document",
        json={"investigationId": iid, "text": "SWIR band B12 spike recorded over Sector 4.", "publisher": "STAC"},
    ).json()["id"]
    e2 = api_client.post(
        "/intake/observation",
        json={"investigationId": iid, "text": "Ground log shows scheduled maintenance flare.", "analyst": "e2e"},
    ).json()["id"]

    for eid in (e1, e2):
        pr = api_client.post(
            f"/evidence/{eid}/promote",
            json={"reviewer": "e2e", "justification": "Verified primary Sector 4 measurement record"},
        )
        assert pr.status_code == 200, pr.text

    for hid, eid, rating in (
        (h1, e1, "CC"),
        (h1, e2, "C"),
        (h2, e1, "II"),
        (h2, e2, "I"),
    ):
        ar = api_client.post(
            f"/hypotheses/{hid}/ach",
            json={"evidenceId": eid, "rating": rating, "rationale": "ACH diagnostic rating", "analyst": "e2e"},
        )
        assert ar.status_code == 200, ar.text

    matrix = api_client.get(f"/investigations/{iid}/ach/matrix")
    assert matrix.status_code == 200, matrix.text
    mbody = matrix.json()
    assert h1 in mbody["hypotheses"] and h2 in mbody["hypotheses"]
    assert len(mbody["diagnosticity"]) >= 2

    lnk = api_client.post(
        f"/hypotheses/{h1}/evidence",
        json={"evidenceId": e1, "stance": "SUPPORTS", "analyst": "e2e"},
    )
    assert lnk.status_code == 200, lnk.text

    claim = api_client.post(
        f"/investigations/{iid}/claims",
        json={"text": "SWIR spike at Sector 4 aligns with scheduled flaring.", "evidenceIds": [e1, e2], "status": "SUPPORTED"},
    )
    assert claim.status_code == 200, claim.text

    checklist = api_client.get(f"/investigations/{iid}/signoff-checklist")
    assert checklist.status_code == 200, checklist.text

    j_ver = api_client.get(f"/investigations/{iid}/journal/verify")
    assert j_ver.status_code == 200 and j_ver.json()["valid"] is True

    exp = api_client.get(f"/investigations/{iid}/replay/export")
    assert exp.status_code == 200, exp.text
    bundle = exp.json()
    assert bundle["version"] == "replay/2"
    assert bundle.get("bundleHash")

    ver_ok = api_client.post("/replay/verify", json=bundle)
    assert ver_ok.status_code == 200 and ver_ok.json()["valid"] is True

    tampered = copy.deepcopy(bundle)
    tampered["tables"]["evidence"][0]["analyst_note"] = "TAMPERED-E2E-NOTE"
    ver_bad = api_client.post("/replay/verify", json=tampered)
    assert ver_bad.status_code == 200
    assert ver_bad.json()["valid"] is False
    assert len(ver_bad.json()["problems"]) >= 1


@pytest.mark.tier4
@pytest.mark.mode_live
@pytest.mark.req_r2
@pytest.mark.req_r4
@pytest.mark.req_r5
def test_t4_04_natural_language_and_cross_modal_geospatial_search_workflow(
    api_client, nlp_client, pg_helper, redis_helper
):
    """T4-04: Multi-turn /nlp-search + concurrent /text-search (512-D GeoRSCLIP) + honest telemetry."""
    _clear_rate_limit_keys(redis_helper)
    try:
        t1 = api_client.post("/nlp-search", json={"query": "Locate rivers near Munich"})
        assert t1.status_code == 200, t1.text
        b1 = t1.json()
        assert b1.get("parser")

        t2 = api_client.post(
            "/nlp-search",
            json={
                "query": "Switch to industrial zones",
                "previousLocation": b1.get("locationName"),
                "previousClass": b1.get("terrainClass"),
                "previousMode": b1.get("searchMode"),
            },
        )
        assert t2.status_code == 200, t2.text
        b2 = t2.json()
        assert b2.get("terrainClass") == "Industrial", b2

        db_count = int(pg_helper.scalar("SELECT COUNT(*) FROM tactical_terrain"))
        nlp_device = str(nlp_client.health().json().get("hardwareDevice") or "")

        def _do_text_search(q: str):
            local_client = api_client.with_headers({})
            try:
                return ("text", local_client.post("/text-search", json={"text": q, "topK": 5}, timeout=25.0))
            finally:
                local_client.cleanup()

        def _do_tel_search(q: str):
            local_client = api_client.with_headers({})
            try:
                return ("tel", local_client.post("/nlp-search", json={"query": q}, timeout=20.0))
            finally:
                local_client.cleanup()

        with ThreadPoolExecutor(max_workers=4) as pool:
            futs = [
                pool.submit(_do_text_search, "coastal industrial port"),
                pool.submit(_do_text_search, "dense forest canopy"),
                pool.submit(_do_tel_search, "system status telemetry"),
                pool.submit(_do_tel_search, "hardware gpu diagnostics"),
            ]
            outcomes = [f.result() for f in futs]

        for kind, resp in outcomes:
            assert resp.status_code == 200, f"{kind} failed: {resp.status_code} {resp.text}"
            body = resp.json()
            if kind == "text":
                assert body["realEmbedding"] is True
                assert body["model"]["dim"] == 512
                for hit in body.get("results", []):
                    img = api_client.get(f"/image/{hit['filename']}")
                    assert img.status_code == 200, f"Preview missing for {hit['filename']}"
            else:
                assert body.get("databaseIndexedVectors") == db_count
                if nlp_device:
                    assert body.get("hardwareDevice") == nlp_device or nlp_device.lower() in str(
                        body.get("hardwareDevice", "")
                    ).lower()
    finally:
        _clear_rate_limit_keys(redis_helper)


@pytest.mark.tier4
@pytest.mark.mode_live
@pytest.mark.req_r1
@pytest.mark.req_r6
def test_t4_05_scientific_reproducibility_and_ablation_workflow(
    e2e_config, isolated_workspace, redis_helper, tmp_path
):
    """T4-05: Execute and validate the live deployed-workflow protocol in an isolated workspace."""
    _clear_rate_limit_keys(redis_helper)
    try:
        ws = isolated_workspace.create("ablation-live")
        isolated_workspace.copy_tree("research_revision")

        ablation_script = ws / "research_revision" / "experiments" / "ablation" / "ablation_integration.py"
        ab_json_path = ws / "deployed-workflow.json"
        ablation_proc = isolated_workspace.run(
            [str(e2e_config.ai_python), str(ablation_script), "--out", str(ab_json_path)],
            cwd=ws,
            env={
                "APP_API_KEY": e2e_config.api_key,
                "E2E_API_URL": e2e_config.api_base_url,
            },
            timeout=240,
        )
        assert ablation_proc.returncode == 0, (
            f"ablation_integration.py failed:\nSTDOUT:\n{ablation_proc.stdout}\nSTDERR:\n{ablation_proc.stderr}"
        )

        ab_data = json.loads(ab_json_path.read_text(encoding="utf-8"))
        check_deployed_results(ab_data)

    finally:
        _clear_rate_limit_keys(redis_helper)


@pytest.mark.tier4
@pytest.mark.mode_static
@pytest.mark.req_r3
@pytest.mark.req_r6
def test_t4_06_frontend_quality_build_honesty_and_docs_gate_workflow(
    e2e_config, isolated_workspace, tmp_path
):
    """T4-06: Vitest + ESLint + make lint + Vite build + UI honesty + docs/repo parity."""
    root = e2e_config.repo_root
    fe_dir = root / "frontend"
    dist_out = tmp_path / "fe_dist"

    for cmd, cwd in (
        (["npm", "test"], fe_dir),
        (["npm", "run", "lint"], fe_dir),
        (["npx", "eslint", "."], fe_dir),
        (["npm", "run", "build", "--", "--outDir", str(dist_out)], fe_dir),
    ):
        proc = isolated_workspace.run(cmd, cwd=cwd, timeout=60)
        assert proc.returncode == 0, f"{' '.join(cmd)} failed:\n{proc.stdout}\n{proc.stderr}"
    assert (dist_out / "index.html").is_file()

    make_dry = isolated_workspace.run(["make", "-n", "lint"], cwd=root, timeout=15)
    assert make_dry.returncode == 0
    assert "|| true" not in make_dry.stdout
    make_lint = isolated_workspace.run(["make", "lint"], cwd=root, timeout=45)
    assert make_lint.returncode == 0, make_lint.stderr

    false_color = (fe_dir / "src" / "components" / "FalseColorViewer.jsx").read_text(encoding="utf-8")
    assert "RGB" in false_color and ("approx" in false_color.lower() or "client-side" in false_color.lower())
    explain_panel = (fe_dir / "src" / "components" / "ExplainabilityPanel.jsx").read_text(encoding="utf-8")
    assert "B02, B03, B04, B8A, B11, B12" in explain_panel
    assert "B02-B07" not in explain_panel

    actual_controllers = len(
        list((root / "geospatial-orchestrator" / "src" / "main" / "java" / "com" / "military" / "intelligence" / "controller").glob("*Controller.java"))
    )
    actual_migrations = len(list((root / "db" / "init").glob("*.sql")))
    assert actual_controllers == 29
    assert actual_migrations >= 38

    for rel in ("README.md", "ARCHITECTURE.md"):
        txt = (root / rel).read_text(encoding="utf-8")
        assert "temporalSim.js" not in txt, f"Stale temporalSim.js found in {rel}"
        assert "B02-B07" not in txt and "B05-B07" not in txt, f"Stale band range found in {rel}"
        assert "B8A" in txt and "B11" in txt and "B12" in txt, f"Missing physical bands in {rel}"

    readme_txt = (root / "README.md").read_text(encoding="utf-8")
    arch_txt = (root / "ARCHITECTURE.md").read_text(encoding="utf-8")
    assert "replay/2" in readme_txt
    assert str(actual_migrations) in readme_txt and str(actual_migrations) in arch_txt
    assert "29" in arch_txt




@pytest.mark.tier4
@pytest.mark.mode_live
@pytest.mark.req_r2
@pytest.mark.req_r5
@pytest.mark.req_r6
def test_t4_07_fullstack_security_preflight_and_multisuites_workflow(
    api_client, pg_helper, redis_helper, live_frontend, e2e_config, isolated_workspace
):
    """T4-07: Missing-JAR preflight -> fail-closed auth -> atomic Redis rate-limit -> RLS -> live UI -> Java & Python suites."""
    # 1. Missing-JAR startup preflight in isolated workspace
    ws = isolated_workspace.create("preflight-missing-jar")
    isolated_workspace.copy_tree("scripts/run-local.sh")
    (ws / "geospatial-orchestrator" / "target").mkdir(parents=True, exist_ok=True)
    bin_dir = ws / "bin"
    bin_dir.mkdir()
    curl_shim = bin_dir / "curl"
    curl_shim.write_text("#!/bin/zsh\nexit 1\n", encoding="utf-8")
    curl_shim.chmod(0o755)
    preflight = isolated_workspace.run(
        ["zsh", str(ws / "scripts" / "run-local.sh")],
        cwd=ws,
        env={
            "PATH": f"{bin_dir}:{e2e_config.repo_root / 'bin'}:/usr/bin:/bin",
            "APP_API_KEY": e2e_config.api_key or "e2e-preflight-key",
        },
        timeout=15,
    )
    assert preflight.returncode != 0, "run-local.sh must fail cleanly when JAR is missing"
    assert "jar" in (preflight.stderr + preflight.stdout).lower(), (
        f"Expected missing-JAR error message, got: {preflight.stderr}\n{preflight.stdout}"
    )

    # 2. Fail-closed auth
    assert api_client.without_auth().get("/investigations").status_code in (401, 403)
    assert api_client.without_auth().post("/nlp-search", json={"query": "forest"}).status_code in (401, 403)
    assert api_client.get("/investigations").status_code == 200

    # 3. Atomic Redis rate-limit
    _align_rate_limit_window()
    _clear_rate_limit_keys(redis_helper)
    try:
        hit_429 = False
        for i in range(25):
            r = api_client.post("/nlp-search", json={"query": f"Locate forests #{i}"})
            if r.status_code == 429:
                hit_429 = True
                break
            assert r.status_code == 200
        assert hit_429, "Expected 429 after exceeding /nlp-search 20/min budget"
        rl_keys = redis_helper.keys("ratelimit:*")
        assert rl_keys and any(0 < redis_helper.ttl(k) <= 65 for k in rl_keys)
    finally:
        _clear_rate_limit_keys(redis_helper)

    # 4. PostgreSQL RLS active enforcement
    iid = api_client.create_ephemeral_investigation("e2e-t4-07")
    syn_eid = _insert_synthetic_evidence(pg_helper, iid, "Synthetic RLS probe")
    seen_real = pg_helper.run_in_role(
        "app_real",
        lambda cur: (
            cur.execute("SELECT id FROM evidence WHERE id = %s", (syn_eid,)),
            cur.fetchall(),
        )[1],
    )
    assert seen_real == []

    # 5. Live Frontend serving
    ui_resp = requests.get(live_frontend, timeout=5.0)
    assert ui_resp.status_code == 200 and "<html" in ui_resp.text.lower()

    # 6. Backend Java & AI-Worker Python test suites pass cleanly
    mvn = isolated_workspace.run(
        ["./mvnw", "test", "-q"],
        cwd=e2e_config.repo_root / "geospatial-orchestrator",
        timeout=240,
    )
    assert mvn.returncode == 0, f"mvn test failed:\n{mvn.stdout}\n{mvn.stderr}"

    py_tests = isolated_workspace.run(
        [str(e2e_config.ai_python), "-m", "pytest", "ai-worker/tests", "-q"],
        cwd=e2e_config.repo_root,
        env={"ALLOW_RANDOM_WEIGHTS": "true"},
        timeout=180,
    )
    assert py_tests.returncode == 0, f"ai-worker pytest failed:\n{py_tests.stdout}\n{py_tests.stderr}"
