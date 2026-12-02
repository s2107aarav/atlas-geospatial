from pathlib import Path

from ingest_eurosat import CLASS_COORDINATES, EuroSATDataset, is_eurosat_root


def test_dataset_reads_only_the_ten_eurosat_class_directories(tmp_path):
    root = tmp_path / "EuroSAT_MS"
    for category in CLASS_COORDINATES:
        class_dir = root / category
        class_dir.mkdir(parents=True)
        (class_dir / f"{category}_1.tif").touch()

    # A parent data directory and nested TIFFs are not part of the EuroSAT index.
    nested_dir = root / "Forest" / "nested"
    nested_dir.mkdir()
    (nested_dir / "nested.tif").touch()
    (tmp_path / "OtherDataset").mkdir()
    (tmp_path / "OtherDataset" / "scene.tif").touch()

    assert is_eurosat_root(root)
    assert not is_eurosat_root(tmp_path)
    dataset = EuroSATDataset(str(root), adapter=object())

    assert len(dataset) == len(CLASS_COORDINATES)
    assert {category for _, category in dataset.samples} == set(CLASS_COORDINATES)
    assert all(Path(path).parent.name == category for path, category in dataset.samples)


def test_eurosat_root_requires_all_ten_classes(tmp_path):
    (tmp_path / "Forest").mkdir()
    (tmp_path / "Forest" / "Forest_1.tif").touch()

    assert not is_eurosat_root(tmp_path)
