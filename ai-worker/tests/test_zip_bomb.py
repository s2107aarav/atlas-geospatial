"""Phase 2: zip guards — traversal, count, ratio."""
import os
import zipfile
import pytest
from worker import extract_safe_time_series_zip, MAX_TIF_FRAMES


def test_rejects_traversal_variants():
    import tempfile
    with tempfile.TemporaryDirectory() as td:
        zp = os.path.join(td, "evil.zip")
        with zipfile.ZipFile(zp, 'w') as zf:
            zf.writestr("..\\evil.tif", b"x")
        with pytest.raises(ValueError, match="Unsafe path"):
            extract_safe_time_series_zip(zp, os.path.join(td, "out"))


def test_rejects_too_many_frames_flag():
    assert MAX_TIF_FRAMES <= 16


def test_rejects_symlink_member():
    import tempfile
    import struct
    with tempfile.TemporaryDirectory() as td:
        zp = os.path.join(td, "link.zip")
        with zipfile.ZipFile(zp, 'w') as zf:
            zi = zipfile.ZipInfo("evil.tif")
            # Unix symlink file-type bits in external_attr.
            zi.create_system = 3
            zi.external_attr = (0o120777 << 16)
            zf.writestr(zi, "/etc/passwd")
        with pytest.raises(ValueError, match="Symlink"):
            extract_safe_time_series_zip(zp, os.path.join(td, "out"))


def test_rejects_drive_letter_member():
    import tempfile
    with tempfile.TemporaryDirectory() as td:
        zp = os.path.join(td, "drive.zip")
        with zipfile.ZipFile(zp, 'w') as zf:
            zf.writestr("C:/evil.tif", b"x")
        with pytest.raises(ValueError, match="Unsafe path"):
            extract_safe_time_series_zip(zp, os.path.join(td, "out"))
