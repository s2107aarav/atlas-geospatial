"""Isolated temporary workspace helper to guarantee zero repo mutation."""

from __future__ import annotations

import os
import shutil
import subprocess
import uuid
from pathlib import Path
from typing import Dict, List, Optional, Sequence


class IsolatedWorkspace:
    """Creates ephemeral temp workspaces with selective copies and symlinks."""

    def __init__(self, base_dir: Path, repo_root: Path) -> None:
        self.base_dir = Path(base_dir)
        self.repo_root = Path(repo_root).resolve()
        self.root: Optional[Path] = None

    def create(self, name: str = "ws") -> Path:
        unique_name = f"{name}-{uuid.uuid4().hex[:8]}"
        ws = (self.base_dir / unique_name).resolve()
        ws.mkdir(parents=True, exist_ok=True)
        self.root = ws
        return ws

    def _ensure_root(self) -> Path:
        if self.root is None:
            return self.create()
        return self.root

    def copy_tree(self, rel_path: str) -> Path:
        ws = self._ensure_root()
        src = (self.repo_root / rel_path).resolve()
        dst = ws / rel_path
        dst.parent.mkdir(parents=True, exist_ok=True)
        if src.is_file():
            shutil.copy2(src, dst)
            return dst

        def _ignore(directory: str, names: List[str]) -> List[str]:
            ignored: List[str] = []
            for n in names:
                if n in ("node_modules", ".git", "dist", "coverage", "__pycache__", ".pytest_cache"):
                    ignored.append(n)
            return ignored

        shutil.copytree(src, dst, ignore=_ignore, dirs_exist_ok=True)
        # Symlink node_modules if copying frontend so Vitest/ESLint/Vite run fast without mutating repo
        src_nm = src / "node_modules"
        dst_nm = dst / "node_modules"
        if src_nm.is_dir() and not dst_nm.exists():
            os.symlink(src_nm, dst_nm)
        return dst

    def symlink_rel(self, rel_path: str) -> Path:
        ws = self._ensure_root()
        src = (self.repo_root / rel_path).resolve()
        dst = ws / rel_path
        dst.parent.mkdir(parents=True, exist_ok=True)
        if dst.exists() or dst.is_symlink():
            if dst.is_symlink() or dst.is_file():
                dst.unlink()
            else:
                shutil.rmtree(dst)
        os.symlink(src, dst)
        return dst

    def run(
        self,
        cmd: Sequence[str] | str,
        cwd: Optional[Path] = None,
        env: Optional[Dict[str, str]] = None,
        timeout: int = 60,
        shell: bool = False,
        stdin_text: Optional[str] = None,
    ) -> subprocess.CompletedProcess[str]:
        ws = self._ensure_root()
        run_env = os.environ.copy()
        if env:
            run_env.update(env)
        return subprocess.run(
            cmd,
            cwd=str(cwd or ws),
            env=run_env,
            capture_output=True,
            text=True,
            input=stdin_text,
            timeout=timeout,
            shell=shell,
            check=False,
        )
