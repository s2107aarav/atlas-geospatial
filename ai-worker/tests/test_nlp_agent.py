"""Unit tests for F16-Python & thread-safety in ai-worker/nlp_agent.py."""
from concurrent.futures import ThreadPoolExecutor
import io
import json
import types
import urllib.request

import pytest
import torch

import nlp_agent
from nlp_agent import (
    GeoNLPNeuralAgent,
    PRITHVI_SPECTRAL_CHANNELS,
    detect_hardware_device,
    detect_torch_device,
)


@pytest.fixture(scope="module")
def agent():
    return GeoNLPNeuralAgent(device="cpu")


def test_device_detection_cuda_mps_cpu(monkeypatch):
    # CUDA takes precedence
    monkeypatch.setattr(torch.cuda, "is_available", lambda: True)
    monkeypatch.setattr(torch.cuda, "get_device_name", lambda idx: "NVIDIA A100")
    assert detect_torch_device() == "cuda"
    assert detect_hardware_device() == "CUDA GPU (NVIDIA A100)"

    # MPS next when CUDA unavailable
    monkeypatch.setattr(torch.cuda, "is_available", lambda: False)
    fake_mps = types.SimpleNamespace(is_available=lambda: True)
    monkeypatch.setattr(torch.backends, "mps", fake_mps, raising=False)
    assert detect_torch_device() == "mps"
    assert detect_hardware_device() == "Apple Silicon MPS (Metal Performance Shaders)"

    # CPU fallback
    fake_mps_off = types.SimpleNamespace(is_available=lambda: False)
    monkeypatch.setattr(torch.backends, "mps", fake_mps_off, raising=False)
    monkeypatch.setattr(nlp_agent.platform, "machine", lambda: "arm64")
    assert detect_torch_device() == "cpu"
    assert detect_hardware_device() == "CPU (arm64)"


def test_telemetry_no_hardcoded_db_or_stale_bands(agent, monkeypatch):
    monkeypatch.delenv("DATABASE_URL", raising=False)
    res = agent.parse_directive("system spectral channels telemetry")
    assert res["intent"] == "SYSTEM_TELEMETRY"
    assert res["databaseIndexedVectors"] is None
    assert res["spectralChannels"] == PRITHVI_SPECTRAL_CHANNELS
    assert "B8A" in res["spectralChannels"]
    assert "B11" in res["spectralChannels"]
    assert "B12" in res["spectralChannels"]

    serialized = json.dumps(res)
    for forbidden in ("27010", "27,010", "RedEdge", "B05", "B06", "B07"):
        assert forbidden not in serialized
    assert "unknown (live DB not connected)" in serialized
    assert res["hardwareDevice"] == detect_hardware_device()


def test_telemetry_accepts_indexed_vectors_count_and_db_query(agent, monkeypatch):
    monkeypatch.delenv("DATABASE_URL", raising=False)
    res = agent.parse_directive("foundation model status check", indexed_vectors_count=1234)
    assert res["intent"] == "SYSTEM_TELEMETRY"
    assert res["databaseIndexedVectors"] == 1234
    assert any("1,234" in step for step in res["executionPlan"])

    # Mock psycopg2 live query when DATABASE_URL is configured
    monkeypatch.setenv("DATABASE_URL", "postgresql://postgres:password@localhost:5432/postgres")
    closed = {"cur": False, "conn": False}

    class FakeCursor:
        def execute(self, sql):
            assert "tactical_terrain" in sql

        def fetchone(self):
            return (4321,)

        def close(self):
            closed["cur"] = True

    class FakeConn:
        def cursor(self):
            return FakeCursor()

        def close(self):
            closed["conn"] = True

    fake_psycopg2 = types.SimpleNamespace(connect=lambda url, connect_timeout=2: FakeConn())
    monkeypatch.setitem(__import__("sys").modules, "psycopg2", fake_psycopg2)

    res_db = agent.parse_directive("system diagnostic telemetry")
    assert res_db["databaseIndexedVectors"] == 4321
    assert any("4,321" in step for step in res_db["executionPlan"])
    assert closed == {"cur": True, "conn": True}


def test_spectral_explain_and_orbital_search_bands(agent, monkeypatch):
    monkeypatch.delenv("DATABASE_URL", raising=False)
    monkeypatch.setattr(agent, "geocode", lambda name: None)

    spectral = agent.parse_directive("explain NDVI and NDWI spectral band wavelengths")
    assert spectral["intent"] == "SPECTRAL_EXPLAIN"
    insight = spectral["spectralInsight"]
    assert "B8A" in insight
    assert "(B8A - B04) / (B8A + B04)" in insight
    assert "(B03 - B8A) / (B03 + B8A)" in insight
    for forbidden in ("RedEdge", "B05", "B06", "B07", "B08"):
        assert forbidden not in insight

    search = agent.parse_directive("scan for forest areas", indexed_vectors_count=500)
    assert search["intent"] == "ORBITAL_SEARCH"
    plan_text = "\n".join(search["executionPlan"])
    assert "B02, B03, B04, B8A, B11, B12" in plan_text
    assert "500" in plan_text
    assert "27,010" not in plan_text
    assert "B02-B07" not in plan_text


def test_concurrent_geocode_and_parse_directive(agent, monkeypatch):
    calls = {"count": 0}

    def fake_urlopen(req, timeout=4):
        calls["count"] += 1
        payload = [{
            "boundingbox": ["47.27", "50.56", "8.97", "13.84"],
            "display_name": "Bavaria, Germany",
        }]
        return io.BytesIO(json.dumps(payload).encode("utf-8"))

    monkeypatch.setattr(urllib.request, "urlopen", fake_urlopen)
    agent.geocode_cache.clear()

    def run_geocode(idx):
        place = f"Region_{idx % 4}"
        return agent.geocode(place)

    with ThreadPoolExecutor(max_workers=8) as pool:
        geo_results = list(pool.map(run_geocode, range(24)))

    assert all(r is not None and r["isCoveredByDataset"] is True for r in geo_results)
    assert len(agent.geocode_cache) == 4
    assert calls["count"] >= 4

    def run_parse(i):
        return agent.parse_directive(
            f"locate rivers near Region_{i % 4}",
            indexed_vectors_count=100 + i,
        )

    with ThreadPoolExecutor(max_workers=6) as pool:
        parse_results = list(pool.map(run_parse, range(12)))

    assert len(parse_results) == 12
    assert all(r["intent"] == "ORBITAL_SEARCH" and r["terrainClass"] == "River" for r in parse_results)
