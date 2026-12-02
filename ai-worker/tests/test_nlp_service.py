"""Unit & concurrency tests for F17 FastAPI/Uvicorn NLP service & text_embed locking."""
from concurrent.futures import ThreadPoolExecutor
import time

from fastapi.testclient import TestClient
import httpx
import pytest

import clip_branch
import nlp_service
from nlp_agent import PRITHVI_SPECTRAL_CHANNELS, detect_hardware_device
import text_embed


class FakeAgent:
    device = "cpu"

    def __init__(self, delay_sec: float = 0.0):
        self.delay_sec = delay_sec
        self.calls = []

    def parse_directive(
        self,
        query,
        previous_class=None,
        previous_location=None,
        previous_mode=None,
        indexed_vectors_count=None,
    ):
        if self.delay_sec > 0:
            time.sleep(self.delay_sec)
        self.calls.append((query, previous_class, previous_location, previous_mode, indexed_vectors_count))
        return {
            "query": query,
            "intent": "ORBITAL_SEARCH",
            "terrainClass": "River",
            "indexedVectorsCount": indexed_vectors_count,
        }


def test_health_endpoints_and_404_and_options():
    app = nlp_service.create_app(agent=FakeAgent())
    client = TestClient(app)

    for path in ("/health", "/api/v1/nlp/health"):
        resp = client.get(path)
        assert resp.status_code == 200
        body = resp.json()
        assert body["status"] == "UP"
        assert body["device"] == "cpu"
        assert body["hardwareDevice"] == detect_hardware_device()
        assert body["spectralChannels"] == PRITHVI_SPECTRAL_CHANNELS
        assert body["geocoder"] == "OpenStreetMap Nominatim"

    not_found_get = client.get("/nonexistent")
    assert not_found_get.status_code == 404
    assert not_found_get.json() == {"error": "Endpoint not found"}

    not_found_post = client.post("/nonexistent", json={})
    assert not_found_post.status_code == 404
    assert not_found_post.json() == {"error": "Endpoint not found"}

    opt_bare = client.options("/nlp/parse")
    assert opt_bare.status_code == 405
    assert opt_bare.headers.get("access-control-allow-origin") is None

    opt_preflight = client.options(
        "/api/v1/nlp/parse",
        headers={
            "Origin": "http://localhost:5173",
            "Access-Control-Request-Method": "POST",
            "Access-Control-Request-Headers": "Content-Type",
        },
    )
    assert opt_preflight.status_code == 200
    assert opt_preflight.headers.get("access-control-allow-origin") == "http://localhost:5173"


def test_parse_endpoints_and_validation():
    agent = FakeAgent()
    client = TestClient(nlp_service.create_app(agent=agent))

    for path in ("/nlp/parse", "/api/v1/nlp/parse"):
        bad_empty = client.post(path, json={"query": ""})
        assert bad_empty.status_code == 400
        assert bad_empty.json() == {"error": "Query string is required"}

        bad_json = client.post(path, content=b"{bad", headers={"Content-Type": "application/json"})
        assert bad_json.status_code == 400

        ok = client.post(
            path,
            json={
                "query": "locate rivers",
                "previousClass": "Forest",
                "previousLocation": "Bavaria",
                "previousMode": "HYBRID",
                "indexedVectorsCount": 2500,
            },
        )
        assert ok.status_code == 200
        assert ok.json()["terrainClass"] == "River"
        assert ok.json()["indexedVectorsCount"] == 2500

    # Also supports vectorCount query param
    ok_qp = client.post("/api/v1/nlp/parse?vectorCount=99", json={"query": "find forests"})
    assert ok_qp.status_code == 200
    assert ok_qp.json()["indexedVectorsCount"] == 99


def test_embed_endpoints_validation_and_413():
    client = TestClient(nlp_service.create_app(agent=FakeAgent()))

    for path in ("/nlp/embed", "/api/v1/nlp/embed"):
        assert client.post(path, json={"texts": []}).status_code == 400
        assert client.post(path, json={"texts": ["x"] * 33}).status_code == 400

        oversized = b'{"texts":["' + (b"a" * 200_050) + b'"]}'
        too_big = client.post(path, content=oversized, headers={"Content-Type": "application/json"})
        assert too_big.status_code == 413
        assert too_big.json() == {"error": "Payload too large"}

        ok = client.post(path, json={"texts": ["river delta near forest"]})
        assert ok.status_code == 200
        data = ok.json()
        assert data["dim"] == 384
        assert data["isPretrained"] is True
        assert len(data["vectors"]) == 1
        assert len(data["vectors"][0]) == 384


def test_clip_embed_text_endpoints(monkeypatch):
    client = TestClient(nlp_service.create_app(agent=FakeAgent()))

    for path in ("/clip/embed-text", "/api/v1/clip/embed-text"):
        assert client.post(path, json={"text": "   "}).status_code == 400
        oversized = b'{"text":"' + (b"z" * 16_050) + b'"}'
        assert client.post(path, content=oversized, headers={"Content-Type": "application/json"}).status_code == 413

    # 503 when weights unavailable
    monkeypatch.setenv("GEORSCLIP_CHECKPOINT_PATH", "/nonexistent/RS5M_ViT-B-32.pt")
    monkeypatch.setattr(clip_branch, "_model", None)
    resp_503 = client.post("/api/v1/clip/embed-text", json={"text": "industrial port"})
    assert resp_503.status_code == 503
    assert resp_503.json()["unavailable"] is True

    # 200 when embed_text succeeds
    fake_vec = [1.0 / (512 ** 0.5)] * 512
    monkeypatch.setattr(clip_branch, "embed_text", lambda text: (fake_vec, clip_branch.model_provenance()))
    resp_200 = client.post("/clip/embed-text", json={"text": "industrial port"})
    assert resp_200.status_code == 200
    body = resp_200.json()
    assert body["dim"] == 512
    assert body["isPretrained"] is True
    assert len(body["vector"]) == 512


def test_concurrent_fastapi_requests_and_text_embed():
    client = TestClient(nlp_service.create_app(agent=FakeAgent()))

    def call_parse(idx):
        r = client.post("/api/v1/nlp/parse", json={"query": f"find forest {idx}"})
        assert r.status_code == 200
        return r.json()

    with ThreadPoolExecutor(max_workers=8) as pool:
        results = list(pool.map(call_parse, range(16)))
    assert len(results) == 16

    def call_embed(idx):
        vecs, dim, pretrained = text_embed.embed_texts([f"satellite imagery tile {idx}"])
        assert dim == 384 and pretrained is True and len(vecs) == 1
        return vecs[0]

    with ThreadPoolExecutor(max_workers=6) as pool:
        emb_results = list(pool.map(call_embed, range(12)))
    assert len(emb_results) == 12


def test_start_nlp_server_real_socket_nonblocking_concurrency():
    slow_agent = FakeAgent(delay_sec=0.5)
    server, thread = nlp_service.start_nlp_server(
        host="127.0.0.1",
        port=0,
        background=True,
        agent=slow_agent,
    )
    try:
        bound_port = server.servers[0].sockets[0].getsockname()[1]
        base_url = f"http://127.0.0.1:{bound_port}"

        def send_slow_parse():
            with httpx.Client(timeout=5.0) as hc:
                return hc.post(f"{base_url}/api/v1/nlp/parse", json={"query": "locate rivers"})

        with ThreadPoolExecutor(max_workers=2) as pool:
            slow_future = pool.submit(send_slow_parse)
            time.sleep(0.1)
            t0 = time.monotonic()
            with httpx.Client(timeout=2.0) as hc:
                health_resp = hc.get(f"{base_url}/health")
            health_elapsed = time.monotonic() - t0
            parse_resp = slow_future.result(timeout=5.0)

        assert health_resp.status_code == 200
        assert health_elapsed < 0.35, f"/health blocked behind slow parse ({health_elapsed:.3f}s)"
        assert parse_resp.status_code == 200
        assert parse_resp.json()["terrainClass"] == "River"
    finally:
        server.should_exit = True
        thread.join(timeout=5.0)


def test_parse_body_and_query_limits_and_disallowed_cors():
    client = TestClient(nlp_service.create_app(agent=FakeAgent()))
    assert client.post("/nlp/parse", content=b"x" * 65537).status_code == 413
    assert client.post("/nlp/parse", json={"query": "x" * 4001}).status_code == 400
    response = client.options("/nlp/parse", headers={"Origin": "https://untrusted.example", "Access-Control-Request-Method": "POST"})
    assert response.status_code == 400
    assert "access-control-allow-origin" not in response.headers
    chunks = [b'{"query":"', b"x" * 40000, b"x" * 40000, b'"}']
    assert client.post("/nlp/parse", content=iter(chunks)).status_code == 413
