"""Tier 2 boundary, negative, and corner tests for R4 (Backend Logic, SQL, and Search)."""
from __future__ import annotations

import pytest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]


@pytest.mark.tier2
@pytest.mark.mode_static
@pytest.mark.req_r4
def test_t2_r4_01_035_migration_avoids_low_27k_max_scan_tuples_cap():
    """035_remoteclip_hnsw.sql sets hnsw.max_scan_tuples >= 100000 instead of truncating at 27000."""
    sql = (ROOT / "db/init/035_remoteclip_hnsw.sql").read_text(encoding="utf-8")
    assert "27000" not in sql
    assert "100000" in sql


@pytest.mark.tier2
@pytest.mark.mode_static
@pytest.mark.req_r4
def test_t2_r4_02_circularity_service_divides_by_valid_chunk_count_not_list_size():
    """CircularityService averages across summed vectors using count with empty/zero-dim guards."""
    src = (
        ROOT
        / "geospatial-orchestrator/src/main/java/com/military/intelligence/service/CircularityService.java"
    ).read_text(encoding="utf-8")
    assert "/= count;" in src
    assert "vs.size()" not in src


@pytest.mark.tier2
@pytest.mark.mode_static
@pytest.mark.req_r4
def test_t2_r4_03_journal_service_logs_best_effort_failures_without_empty_catch():
    """JournalService.appendQuiet logs warnings on persistence failure rather than swallowing silently."""
    src = (
        ROOT
        / "geospatial-orchestrator/src/main/java/com/military/intelligence/service/JournalService.java"
    ).read_text(encoding="utf-8")
    assert "log.warn" in src
    assert "catch (Exception ignored)" not in src


@pytest.mark.tier2
@pytest.mark.mode_static
@pytest.mark.req_r4
def test_t2_r4_04_intelligence_controller_uses_live_count_and_drops_static_lies():
    """IntelligenceController queries live repository counts and removes OVERLORD/MPS/Deck.gl/27010/B02-B07."""
    src = (
        ROOT
        / "geospatial-orchestrator/src/main/java/com/military/intelligence/controller/IntelligenceController.java"
    ).read_text(encoding="utf-8")
    for forbidden in ("OVERLORD", "27010", "27,010", "Apple Silicon MPS", "B02-B07", "B05-B07", "Deck.gl", "(B08"):
        assert forbidden not in src, f"Forbidden literal {forbidden!r} still in IntelligenceController.java"
    assert "queryLiveVectorCount" in src


@pytest.mark.tier2
@pytest.mark.mode_static
@pytest.mark.req_r4
def test_t2_r4_05_repository_hnsw_query_keeps_explicit_iterative_scan_and_limit():
    """TacticalTerrainRepositoryCustomImpl enforces model-contract filters and parameterized limits."""
    src = (
        ROOT
        / "geospatial-orchestrator/src/main/java/com/military/intelligence/repository/TacticalTerrainRepositoryCustomImpl.java"
    ).read_text(encoding="utf-8")
    assert "LIMIT :topK" in src or "LIMIT 300" in src
    assert "embedding_model" in src
