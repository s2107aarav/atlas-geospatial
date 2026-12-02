"""PostgreSQL helper for opaque-box E2E DB, RLS, and EXPLAIN assertions."""

from __future__ import annotations

import json
import re
from typing import Any, Callable, List, Optional, Tuple, TypeVar

import psycopg2

T = TypeVar("T")
_ROLE_RE = re.compile(r"^[A-Za-z_][A-Za-z0-9_]{0,62}$")


class PostgresHelper:
    """Wraps psycopg2 connections with safe transaction rollback and RLS helpers."""

    def __init__(self, dsn: str, connect_timeout: int = 3) -> None:
        self.dsn = dsn
        self.connect_timeout = connect_timeout

    def _connect(self) -> psycopg2.extensions.connection:
        return psycopg2.connect(self.dsn, connect_timeout=self.connect_timeout)

    def ping(self) -> bool:
        try:
            with self._connect() as conn:
                with conn.cursor() as cur:
                    cur.execute("SELECT 1")
                    row = cur.fetchone()
                    return bool(row and row[0] == 1)
        except Exception:
            return False

    def fetch_one(
        self, sql: str, params: Optional[Tuple[Any, ...] | dict[str, Any]] = None
    ) -> Optional[Tuple[Any, ...]]:
        with self._connect() as conn:
            with conn.cursor() as cur:
                cur.execute(sql, params)
                return cur.fetchone()

    def fetch_all(
        self, sql: str, params: Optional[Tuple[Any, ...] | dict[str, Any]] = None
    ) -> List[Tuple[Any, ...]]:
        with self._connect() as conn:
            with conn.cursor() as cur:
                cur.execute(sql, params)
                return cur.fetchall()

    def scalar(
        self, sql: str, params: Optional[Tuple[Any, ...] | dict[str, Any]] = None
    ) -> Any:
        row = self.fetch_one(sql, params)
        return row[0] if row is not None else None

    def explain_json(
        self, sql: str, params: Optional[Tuple[Any, ...] | dict[str, Any]] = None
    ) -> List[dict[str, Any]]:
        explain_sql = f"EXPLAIN (FORMAT JSON, ANALYZE FALSE) {sql}"
        with self._connect() as conn:
            conn.autocommit = False
            try:
                with conn.cursor() as cur:
                    cur.execute(explain_sql, params)
                    raw = cur.fetchone()[0]
                    if isinstance(raw, str):
                        return json.loads(raw)
                    return raw
            finally:
                conn.rollback()

    def run_in_role(self, role: str, fn: Callable[[Any], T]) -> T:
        if not _ROLE_RE.match(role):
            raise ValueError(f"Invalid PostgreSQL role name: {role!r}")
        conn = self._connect()
        conn.autocommit = False
        try:
            with conn.cursor() as cur:
                cur.execute(f"SET LOCAL ROLE {role}")
                return fn(cur)
        finally:
            conn.rollback()
            conn.close()

    def execute_rollback(self, fn: Callable[[Any], T]) -> T:
        conn = self._connect()
        conn.autocommit = False
        try:
            with conn.cursor() as cur:
                return fn(cur)
        finally:
            conn.rollback()
            conn.close()

    def cleanup_e2e_rows(self) -> int:
        deleted = 0
        with self._connect() as conn:
            conn.autocommit = False
            try:
                with conn.cursor() as cur:
                    cur.execute("SELECT id FROM investigation WHERE title LIKE 'e2e-%'")
                    ids = [row[0] for row in cur.fetchall()]
                    if not ids:
                        conn.rollback()
                        return 0
                    cur.execute("DELETE FROM investigation WHERE id = ANY(%s)", (ids,))
                    deleted = cur.rowcount
                conn.commit()
            except Exception:
                conn.rollback()
                raise
        return deleted
