"""Config lock: Prithvi-EO-1.0 physical-channel mapping guard.

The pinned config uses HLS/Landsat labels B02--B07, whose last three physical
channels are narrow NIR, SWIR1, and SWIR2. EuroSAT uses Sentinel-2 ordering,
where those physical channels are B8A, B11, and B12. The source mapping must
therefore not read Sentinel-2 red-edge B05--B07 into the HLS slots.

  bands: [B02, B03, B04, B05, B06, B07]
  data_mean: [775.2290211, 1080.9927804, 1228.5855250, 2497.2022621, 2204.2139148, 1610.8324823]
  data_std:  [1281.5261399, 1270.0297975, 1399.4805643, 1368.3446144, 1291.6764009, 1154.5056835]

Source: https://huggingface.co/ibm-nasa-geospatial/Prithvi-EO-1.0-100M/raw/main/config.yaml
Fetched 2026-09-06. If upstream config ever changes, update EXPECTED_* here
deliberately in a reviewed PR — never "fix" bands to B8A/B11/B12.

This test intentionally does NOT import torch/rasterio: it parses
prithvi_adapter.py via AST so it runs in lightweight CI and with system python.
"""

import ast
import os
import pathlib

ADAPTER_PATH = pathlib.Path(__file__).parent.parent / "prithvi_adapter.py"

# Official pinned values from config.yaml (see module docstring).
EXPECTED_BANDS = ["B02", "B03", "B04", "B8A", "B11", "B12"]
EXPECTED_INDICES = [2, 3, 4, 9, 12, 13]  # 1-based rasterio indices into 13-band EuroSAT
EXPECTED_MEANS = [775.2290211, 1080.9927804, 1228.5855250, 2497.2022621, 2204.2139148, 1610.8324823]
EXPECTED_STDS = [1281.5261399, 1270.0297975, 1399.4805643, 1368.3446144, 1291.6764009, 1154.5056835]

# The physically wrong direct use of Sentinel-2 red-edge B05--B07.
FORBIDDEN_INDICES = [2, 3, 4, 5, 6, 7]


def _load_assignments():
    src = ADAPTER_PATH.read_text(encoding="utf-8")
    tree = ast.parse(src)
    assigns = {}
    for node in tree.body:
        if isinstance(node, ast.Assign) and len(node.targets) == 1:
            target = node.targets[0]
            if isinstance(target, ast.Name):
                try:
                    assigns[target.id] = ast.literal_eval(node.value)
                    continue
                except Exception:
                    pass
                # Handle np.array([...], dtype=...) wrappers used for stats.
                try:
                    val = node.value
                    if isinstance(val, ast.Call) and val.args:
                        assigns[target.id] = ast.literal_eval(val.args[0])
                except Exception:
                    continue
    return assigns


def test_adapter_file_exists():
    assert ADAPTER_PATH.is_file(), f"missing {ADAPTER_PATH}"


def test_band_names_match_official_config():
    assigns = _load_assignments()
    assert assigns.get("PRITHVI_BAND_NAMES") == EXPECTED_BANDS, (
        f"PRITHVI_BAND_NAMES={assigns.get('PRITHVI_BAND_NAMES')} != official {EXPECTED_BANDS}. "
        "See the HLS-to-Sentinel-2 physical mapping in the module docstring."
    )


def test_band_indices_match_eurosat_layout():
    assigns = _load_assignments()
    assert assigns.get("PRITHVI_BAND_INDICES") == EXPECTED_INDICES, (
        f"PRITHVI_BAND_INDICES={assigns.get('PRITHVI_BAND_INDICES')} != {EXPECTED_INDICES}"
    )


def test_normalization_stats_match_official_config():
    assigns = _load_assignments()
    means = list(assigns.get("PRITHVI_CHANNEL_MEANS_DN", []))
    stds = list(assigns.get("PRITHVI_CHANNEL_STDS_DN", []))
    assert len(means) == 6 and len(stds) == 6
    for got, exp in zip(means, EXPECTED_MEANS):
        assert abs(float(got) - exp) < 1e-3, f"mean {got} != official {exp}"
    for got, exp in zip(stds, EXPECTED_STDS):
        assert abs(float(got) - exp) < 1e-3, f"std {got} != official {exp}"


def test_red_edge_substitution_absent():
    src = ADAPTER_PATH.read_text(encoding="utf-8")
    assigns = _load_assignments()
    assert assigns.get("PRITHVI_BAND_INDICES") != FORBIDDEN_INDICES


def test_preprocessing_version_pinned():
    assigns = _load_assignments()
    assert assigns.get("PRITHVI_PREPROCESSING_VERSION") == "1.1.0-s2-hls6-physical"
    assert assigns.get("PRITHVI_NUM_CHANNELS") == 6
