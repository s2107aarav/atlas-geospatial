"""Bounded ZIP extraction with a single policy for datasets and uploads."""
from pathlib import Path
import zipfile


def extract_zip(zip_path, destination, *, max_entries, max_bytes, max_ratio=200):
    base = Path(destination).resolve()
    base.mkdir(parents=True, exist_ok=True)
    written = 0
    with zipfile.ZipFile(zip_path) as archive:
        members = archive.infolist()
        if len(members) > max_entries:
            raise ValueError(f"ZIP exceeds {max_entries} entries")
        declared = 0
        targets = set()
        for info in members:
            name = info.filename
            if (not name or name.startswith(("/", "\\", "~")) or ".." in name
                    or ":" in name or "\\" in name or "%2e" in name.lower()
                    or "\x00" in name):
                raise ValueError(f"Unsafe path in ZIP: {name!r}")
            kind = (info.external_attr >> 16) & 0o170000
            if kind not in (0, 0o100000, 0o040000):
                raise ValueError(f"Symlink or special file in ZIP: {name!r}")
            target = (base / name).resolve()
            if not target.is_relative_to(base) or target in targets:
                raise ValueError(f"Unsafe or duplicate ZIP destination: {name!r}")
            targets.add(target)
            declared += info.file_size
            if declared > max_bytes or info.file_size / max(info.compress_size, 1) > max_ratio:
                raise ValueError("ZIP uncompressed size or compression ratio exceeds limit")
        for info in members:
            target = (base / info.filename).resolve()
            if not target.is_relative_to(base):
                raise ValueError("ZIP destination escapes extraction directory")
            if info.is_dir():
                target.mkdir(parents=True, exist_ok=True)
                continue
            target.parent.mkdir(parents=True, exist_ok=True)
            # Exclusive creation refuses pre-existing files and symlinks.
            with archive.open(info) as source, target.open("xb") as output:
                while chunk := source.read(64 * 1024):
                    written += len(chunk)
                    if written > max_bytes:
                        raise ValueError("ZIP streamed size exceeds limit")
                    output.write(chunk)
    return base
