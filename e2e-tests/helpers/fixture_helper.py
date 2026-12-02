"""Fixture locators and deterministic synthetic artifact generators."""

from __future__ import annotations

import csv
from pathlib import Path
from typing import Iterable, Optional, Sequence

import numpy as np
import rasterio
from PIL import Image
from rasterio.transform import from_bounds


def _repo_root() -> Path:
    return Path(__file__).resolve().parents[2]


def find_sample_image(name: str = "Forest_1.tif") -> Path:
    path = _repo_root() / "sample_images" / name
    if not path.is_file():
        raise FileNotFoundError(f"Sample image missing: {path}")
    return path


def find_eurosat_png(category: str = "Forest", index: int = 1) -> Path:
    base = _repo_root() / "data" / "eurosat" / "web" / category
    exact = base / f"{category}_{index}.png"
    if exact.is_file():
        return exact
    matches = sorted(base.glob("*.png"))
    if not matches:
        raise FileNotFoundError(f"No EuroSAT PNG fixtures in {base}")
    return matches[min(max(index - 1, 0), len(matches) - 1)]


def find_eurosat_tif(category: str = "Forest", index: int = 1) -> Path:
    base = _repo_root() / "data" / "eurosat" / "EuroSAT_MS" / category
    exact = base / f"{category}_{index}.tif"
    if exact.is_file():
        return exact
    matches = sorted(base.glob("*.tif"))
    if not matches:
        raise FileNotFoundError(f"No EuroSAT TIFF fixtures in {base}")
    return matches[min(max(index - 1, 0), len(matches) - 1)]


def create_synthetic_geotiff(
    dest_path: Path | str,
    bands: int = 6,
    width: int = 64,
    height: int = 64,
) -> Path:
    out = Path(dest_path)
    out.parent.mkdir(parents=True, exist_ok=True)
    rng = np.random.default_rng(42)
    data = rng.integers(300, 3500, size=(bands, height, width), dtype=np.uint16)
    transform = from_bounds(11.50, 48.10, 11.51, 48.11, width, height)
    with rasterio.open(
        out,
        "w",
        driver="GTiff",
        height=height,
        width=width,
        count=bands,
        dtype=np.uint16,
        crs="EPSG:4326",
        transform=transform,
    ) as dst:
        dst.write(data)
    return out


def create_corrupt_file(
    dest_path: Path | str,
    content: bytes = b"NOT_A_TIFF",
) -> Path:
    out = Path(dest_path)
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_bytes(content)
    return out


def create_structured_csv(
    dest_path: Path | str,
    rows: Optional[Sequence[Iterable[str]]] = None,
) -> Path:
    out = Path(dest_path)
    out.parent.mkdir(parents=True, exist_ok=True)
    default_rows = [
        ["timestamp", "location", "observation", "confidence"],
        ["2026-08-01T10:00:00Z", "Dock-4", "Crane collapse confirmed by harbour authority", "high"],
        ["2026-08-02T12:00:00Z", "Dock-4", "Berth closure notice published", "high"],
    ]
    to_write = list(rows) if rows is not None else default_rows
    with out.open("w", newline="", encoding="utf-8") as fh:
        writer = csv.writer(fh)
        writer.writerows(to_write)
    return out


def create_blank_png(
    dest_path: Path | str,
    width: int = 64,
    height: int = 64,
) -> Path:
    out = Path(dest_path)
    out.parent.mkdir(parents=True, exist_ok=True)
    img = Image.new("RGB", (width, height), color=(0, 0, 0))
    img.save(out, format="PNG")
    return out
