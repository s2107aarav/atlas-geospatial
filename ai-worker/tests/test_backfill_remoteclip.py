from pathlib import Path

import backfill_remoteclip
from PIL import Image


def test_find_previews_uses_ingestion_relative_filename(tmp_path, monkeypatch):
    forest = tmp_path / "Forest" / "Forest_1.png"
    river = tmp_path / "River" / "River_1.png"
    forest.parent.mkdir()
    river.parent.mkdir()
    forest.touch()
    river.touch()
    monkeypatch.setattr(backfill_remoteclip, "WEB_DIR", str(tmp_path))

    assert backfill_remoteclip.find_previews() == [
        ("Forest/Forest_1.png", str(forest)),
        ("River/River_1.png", str(river)),
    ]
    assert backfill_remoteclip.find_previews(filenames={"River/River_1.png"}) == [
        ("River/River_1.png", str(river))
    ]


def test_find_inputs_prefers_tiff_sources_and_keeps_database_filename(tmp_path, monkeypatch):
    tiff_root = tmp_path / "EuroSAT_MS"
    tiff = tiff_root / "Forest" / "Forest_1.tif"
    tiff.parent.mkdir(parents=True)
    tiff.touch()
    monkeypatch.setattr(backfill_remoteclip, "TIFF_DIR", str(tiff_root))

    assert backfill_remoteclip.find_inputs() == [("Forest/Forest_1.png", str(tiff))]


def test_load_scene_image_matches_existing_eurosat_preview_pixels():
    import numpy as np

    source = "data/eurosat/EuroSAT_MS/Forest/Forest_1.tif"
    preview = "data/eurosat/web/Forest/Forest_1.png"
    if not (Path(source).is_file() and Path(preview).is_file()):
        return

    generated = np.asarray(backfill_remoteclip.load_scene_image(source))
    existing = np.asarray(Image.open(preview).convert("RGB"))
    assert generated.shape == existing.shape
    assert np.array_equal(generated, existing)
