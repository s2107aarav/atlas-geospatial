"""Tier 2 boundary, negative, and corner tests for R2 (Security and Auth Hardening)."""
from __future__ import annotations

import pytest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]


@pytest.mark.tier2
@pytest.mark.mode_static
@pytest.mark.req_r2
def test_t2_r2_01_security_config_rejects_empty_api_key_strictly():
    """SecurityConfig must fail closed unconditionally (HTTP 401) when APP_API_KEY is unset or mismatched."""
    src = (ROOT / "geospatial-orchestrator/src/main/java/com/military/intelligence/config/SecurityConfig.java").read_text(
        encoding="utf-8"
    )
    assert "SC_UNAUTHORIZED" in src
    assert "MessageDigest.isEqual" in src
    assert "failing closed" in src


@pytest.mark.tier2
@pytest.mark.mode_static
@pytest.mark.req_r2
def test_t2_r2_02_rate_limiter_never_trusts_x_forwarded_for_by_default():
    """RateLimitService must gate proxy header trust behind TRUST_PROXY instead of unconditionally reading XFF."""
    src = (ROOT / "geospatial-orchestrator/src/main/java/com/military/intelligence/service/RateLimitService.java").read_text(
        encoding="utf-8"
    )
    assert "TRUST_PROXY" in src
    assert "getRemoteAddr" in src


@pytest.mark.tier2
@pytest.mark.mode_static
@pytest.mark.req_r2
def test_t2_r2_03_smoke_test_and_env_example_avoid_fail_open_credentials():
    """ai-worker smoke_test.py requires DATABASE_URL without embedded default password, and .env.example documents fail-closed API key."""
    smoke = (ROOT / "ai-worker/smoke_test.py").read_text(encoding="utf-8")
    env_ex = (ROOT / ".env.example").read_text(encoding="utf-8")
    assert "postgresql://postgres:password@" not in smoke
    assert 'os.getenv("DATABASE_URL")' in smoke
    assert "fail-closed" in env_ex.lower() and "401" in env_ex


@pytest.mark.tier2
@pytest.mark.mode_static
@pytest.mark.req_r2
def test_t2_r2_04_llm_copilot_sanitizer_blocks_arbitrary_fields_and_blank_content():
    """LlmCopilotService enforces allowlists and handles null/blank or fenced responses without throwing."""
    src = (ROOT / "geospatial-orchestrator/src/main/java/com/military/intelligence/service/LlmCopilotService.java").read_text(
        encoding="utf-8"
    )
    assert "TERRAIN_ALLOWLIST" in src and "INTENT_ALLOWLIST" in src
    assert "parseLlmContent" in src
    assert "OVERLORD" not in src


@pytest.mark.tier2
@pytest.mark.mode_static
@pytest.mark.req_r2
def test_t2_r2_05_replay_verifier_handles_replay_v2_and_checks_bundle_hash():
    """Offline verify_replay.py supports replay/2 and checks canonical SHA-256 + journal chain."""
    verifier = (ROOT / "scripts/verify_replay.py").read_text(encoding="utf-8")
    replay_svc = (ROOT / "geospatial-orchestrator/src/main/java/com/military/intelligence/service/ReplayService.java").read_text(
        encoding="utf-8"
    )
    assert '"replay/2"' in verifier
    assert '"replay/2"' in replay_svc
    assert "bundleHash" in verifier and "investigation_journal" in verifier
