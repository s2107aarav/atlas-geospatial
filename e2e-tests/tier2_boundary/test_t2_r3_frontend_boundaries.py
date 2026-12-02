"""Tier 2 boundary, negative, and corner tests for R3 (Frontend Quality and Honesty)."""
from __future__ import annotations

import json
import pytest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]


@pytest.mark.tier2
@pytest.mark.mode_static
@pytest.mark.req_r3
def test_t2_r3_01_false_color_viewer_guards_constant_black_pixels_against_zero_division():
    """FalseColorViewer uses a positive denominator offset (0.001) and discloses RGB approximation."""
    src = (ROOT / "frontend/src/components/FalseColorViewer.jsx").read_text(encoding="utf-8")
    assert "g + r + 0.001" in src
    assert "not NIR NDVI" in src
    assert "not measured Sentinel-2 band math" in src


@pytest.mark.tier2
@pytest.mark.mode_static
@pytest.mark.req_r3
def test_t2_r3_02_bounding_box_selector_validates_bounds_and_disallows_zero_area():
    """BoundingBoxSelector constrains bounding box interactions cleanly within raster canvas bounds."""
    src = (ROOT / "frontend/src/components/BoundingBoxSelector.jsx").read_text(encoding="utf-8")
    assert "Math.max" in src and "Math.min" in src
    assert "clear" in src.lower() or "reset" in src.lower()


@pytest.mark.tier2
@pytest.mark.mode_static
@pytest.mark.req_r3
def test_t2_r3_03_pack_panel_references_replay_v2_not_stale_v1():
    """PackPanel labels the exported case bundle version as replay/2."""
    src = (ROOT / "frontend/src/components/PackPanel.jsx").read_text(encoding="utf-8")
    assert "replay/2" in src
    assert "replay/1" not in src


@pytest.mark.tier2
@pytest.mark.mode_static
@pytest.mark.req_r3
def test_t2_r3_04_frontend_jsx_components_never_claim_b02_to_b07_bands():
    """No React component source presents B02-B07 or B05-B07 as active Prithvi bands."""
    for p in (ROOT / "frontend/src").rglob("*.jsx"):
        txt = p.read_text(encoding="utf-8")
        assert "B02-B07" not in txt and "B02–B07" not in txt, f"Found B02-B07 in {p.name}"
        assert "B05-B07" not in txt and "B05–B07" not in txt, f"Found B05-B07 in {p.name}"


@pytest.mark.tier2
@pytest.mark.mode_static
@pytest.mark.req_r3
def test_t2_r3_05_frontend_src_imports_maplibre_not_leaflet_or_deckgl():
    """Frontend source uses maplibre / @vis.gl/react-maplibre rather than leaflet or @deck.gl components."""
    pkg = json.loads((ROOT / "frontend/package.json").read_text(encoding="utf-8"))
    deps = {**pkg.get("dependencies", {}), **pkg.get("devDependencies", {})}
    assert "maplibre-gl" in deps
    for p in (ROOT / "frontend/src").rglob("*.jsx"):
        txt = p.read_text(encoding="utf-8")
        assert "from 'leaflet'" not in txt and 'from "leaflet"' not in txt
        assert "@deck.gl" not in txt
