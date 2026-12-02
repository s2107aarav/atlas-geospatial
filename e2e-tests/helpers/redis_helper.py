"""Pure-Python stdlib RESP2 TCP Redis client with redis-cli fallback."""

from __future__ import annotations

import shutil
import socket
import subprocess
from typing import List, Optional, Tuple


class RedisError(RuntimeError):
    """Raised on Redis protocol or connection failure."""


class _RespReader:
    def __init__(self, sock: socket.socket) -> None:
        self._sock = sock
        self._buf = bytearray()

    def _read_line(self) -> bytes:
        while True:
            idx = self._buf.find(b"\r\n")
            if idx != -1:
                line = bytes(self._buf[:idx])
                del self._buf[: idx + 2]
                return line
            chunk = self._sock.recv(4096)
            if not chunk:
                raise RedisError("Unexpected EOF from Redis socket")
            self._buf.extend(chunk)

    def _read_exact(self, n: int) -> bytes:
        while len(self._buf) < n:
            chunk = self._sock.recv(max(4096, n - len(self._buf)))
            if not chunk:
                raise RedisError("Unexpected EOF reading bulk string")
            self._buf.extend(chunk)
        data = bytes(self._buf[:n])
        del self._buf[:n]
        return data

    def read_value(self):
        line = self._read_line()
        if not line:
            raise RedisError("Empty RESP line")
        prefix = chr(line[0])
        payload = line[1:]
        if prefix == "+":
            return payload.decode("utf-8", errors="replace")
        if prefix == "-":
            raise RedisError(payload.decode("utf-8", errors="replace"))
        if prefix == ":":
            return int(payload)
        if prefix == "$":
            length = int(payload)
            if length == -1:
                return None
            data = self._read_exact(length)
            crlf = self._read_exact(2)
            if crlf != b"\r\n":
                raise RedisError("Malformed RESP bulk terminator")
            return data.decode("utf-8", errors="replace")
        if prefix == "*":
            count = int(payload)
            if count == -1:
                return None
            return [self.read_value() for _ in range(count)]
        raise RedisError(f"Unsupported RESP prefix: {prefix!r}")


def _encode_cmd(*args: str | bytes | int) -> bytes:
    parts = [f"*{len(args)}\r\n".encode("ascii")]
    for arg in args:
        raw = arg if isinstance(arg, bytes) else str(arg).encode("utf-8")
        parts.append(f"${len(raw)}\r\n".encode("ascii"))
        parts.append(raw + b"\r\n")
    return b"".join(parts)


class RedisHelper:
    """Zero-dependency Redis RESP2 helper for E2E tests."""

    def __init__(self, host: str = "127.0.0.1", port: int = 6379, timeout: float = 3.0) -> None:
        self.host = host
        self.port = int(port)
        self.timeout = timeout

    def _execute_resp(self, *args: str | bytes | int):
        with socket.create_connection((self.host, self.port), timeout=self.timeout) as sock:
            sock.settimeout(self.timeout)
            sock.sendall(_encode_cmd(*args))
            reader = _RespReader(sock)
            return reader.read_value()

    def _execute_cli(self, *args: str) -> str:
        cli = shutil.which("redis-cli") or "/opt/homebrew/bin/redis-cli"
        proc = subprocess.run(
            [cli, "-h", self.host, "-p", str(self.port), "--raw", *[str(a) for a in args]],
            capture_output=True,
            text=True,
            timeout=self.timeout + 2,
            check=False,
        )
        if proc.returncode != 0:
            raise RedisError(proc.stderr.strip() or f"redis-cli exited {proc.returncode}")
        return proc.stdout.strip()

    def execute(self, *args: str | bytes | int):
        try:
            return self._execute_resp(*args)
        except OSError:
            return self._execute_cli(*[str(a) for a in args])

    def ping(self) -> str:
        val = self.execute("PING")
        return str(val)

    def ttl(self, key: str) -> int:
        val = self.execute("TTL", key)
        return int(val)

    def get(self, key: str) -> Optional[str]:
        val = self.execute("GET", key)
        if val is None or val == "":
            return val
        return str(val)

    def set(self, key: str, value: str, ex: Optional[int] = None) -> bool:
        if ex is not None:
            res = self.execute("SET", key, value, "EX", int(ex))
        else:
            res = self.execute("SET", key, value)
        return str(res).upper() == "OK"

    def keys(self, pattern: str = "*") -> List[str]:
        cursor = "0"
        found: List[str] = []
        try:
            while True:
                res = self._execute_resp("SCAN", cursor, "MATCH", pattern, "COUNT", 200)
                if not isinstance(res, list) or len(res) != 2:
                    break
                next_cursor, batch = str(res[0]), res[1] or []
                found.extend(str(item) for item in batch)
                if next_cursor == "0":
                    break
                cursor = next_cursor
            return sorted(set(found))
        except OSError:
            out = self._execute_cli("KEYS", pattern)
            return sorted(line for line in out.splitlines() if line)

    def delete(self, *keys: str) -> int:
        if not keys:
            return 0
        val = self.execute("DEL", *keys)
        return int(val) if val is not None and str(val).lstrip("-").isdigit() else 0
