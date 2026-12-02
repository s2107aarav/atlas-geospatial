import zipfile

from ingest_eurosat import extract_zip_safely


def test_safe_extractor_accepts_full_dataset_scale_archives(tmp_path):
    archive = tmp_path / "eurosat.zip"
    extract_dir = tmp_path / "extracted"
    with zipfile.ZipFile(archive, "w", compression=zipfile.ZIP_STORED) as handle:
        for index in range(6001):
            handle.writestr(f"Forest/Forest_{index}.tif", b"tif")

    extract_zip_safely(str(archive), str(extract_dir))

    assert (extract_dir / "Forest" / "Forest_6000.tif").read_bytes() == b"tif"


def test_safe_extractor_still_rejects_path_traversal(tmp_path):
    archive = tmp_path / "unsafe.zip"
    with zipfile.ZipFile(archive, "w") as handle:
        handle.writestr("../outside.txt", b"no")

    try:
        extract_zip_safely(str(archive), str(tmp_path / "extracted"))
    except ValueError as error:
        assert "Unsafe path" in str(error)
    else:
        raise AssertionError("unsafe ZIP path should have been rejected")
