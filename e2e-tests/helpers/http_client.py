"""HTTP clients for Atlas Spring Boot orchestrator and Python NLP service."""

from __future__ import annotations

import json
import time
from pathlib import Path
from typing import Any, Dict, List, Optional

import requests


def _join_url(base: str, path: str) -> str:
    if path.startswith("http://") or path.startswith("https://"):
        return path
    base_clean = base.rstrip("/")
    if not path:
        return base_clean
    if not path.startswith("/"):
        path = "/" + path
    return base_clean + path


class AtlasApiClient:
    """Opaque-box HTTP client for /api/v1/intelligence (and actuator URLs)."""

    def __init__(
        self,
        base_url: str,
        api_key: Optional[str] = None,
        timeout: float = 15.0,
        extra_headers: Optional[Dict[str, str]] = None,
    ) -> None:
        self.base_url = base_url.rstrip("/")
        self.api_key = api_key
        self.timeout = timeout
        self.extra_headers: Dict[str, str] = dict(extra_headers or {})
        self.session = requests.Session()
        self.created_investigations: List[str] = []
        self._apply_headers()

    def _apply_headers(self) -> None:
        self.session.headers.clear()
        if self.api_key is not None and self.api_key != "":
            self.session.headers["X-API-Key"] = self.api_key
        elif self.api_key == "":
            # Allow explicit blank X-API-Key header when explicitly cloned via with_api_key("")
            pass
        for k, v in self.extra_headers.items():
            self.session.headers[k] = v

    def without_auth(self) -> "AtlasApiClient":
        clone = AtlasApiClient(
            self.base_url,
            api_key=None,
            timeout=self.timeout,
            extra_headers=self.extra_headers,
        )
        clone.session.headers.pop("X-API-Key", None)
        return clone

    def with_api_key(self, key: Optional[str]) -> "AtlasApiClient":
        clone = AtlasApiClient(
            self.base_url,
            api_key=key,
            timeout=self.timeout,
            extra_headers=self.extra_headers,
        )
        if key is not None:
            clone.session.headers["X-API-Key"] = key
        else:
            clone.session.headers.pop("X-API-Key", None)
        return clone

    def with_headers(self, extra_headers: Dict[str, str]) -> "AtlasApiClient":
        merged = dict(self.extra_headers)
        merged.update(extra_headers)
        clone = AtlasApiClient(
            self.base_url,
            api_key=self.api_key,
            timeout=self.timeout,
            extra_headers=merged,
        )
        if "X-API-Key" in self.session.headers and "X-API-Key" not in merged:
            clone.session.headers["X-API-Key"] = self.session.headers["X-API-Key"]
        return clone

    def get(self, path: str, **kw: Any) -> requests.Response:
        kw.setdefault("timeout", self.timeout)
        return self.session.get(_join_url(self.base_url, path), **kw)

    def post(self, path: str, json: Any = None, **kw: Any) -> requests.Response:
        kw.setdefault("timeout", self.timeout)
        return self.session.post(_join_url(self.base_url, path), json=json, **kw)

    def patch(self, path: str, json: Any = None, **kw: Any) -> requests.Response:
        kw.setdefault("timeout", self.timeout)
        return self.session.patch(_join_url(self.base_url, path), json=json, **kw)

    def upload_file(
        self,
        path: str,
        file_path: Path | str,
        field_name: str = "file",
        data: Optional[Dict[str, Any]] = None,
        params: Optional[Dict[str, Any]] = None,
        **kw: Any,
    ) -> requests.Response:
        kw.setdefault("timeout", max(self.timeout, 30.0))
        fpath = Path(file_path)
        with fpath.open("rb") as fh:
            files = {field_name: (fpath.name, fh, "application/octet-stream")}
            return self.session.post(
                _join_url(self.base_url, path),
                files=files,
                data=data,
                params=params,
                **kw,
            )

    def stream_sse(
        self,
        task_id: str,
        max_events: int = 50,
        timeout: float = 45.0,
    ) -> List[Dict[str, Any]]:
        url = _join_url(self.base_url, f"/stream/{task_id}")
        events: List[Dict[str, Any]] = []
        deadline = time.monotonic() + timeout
        current_event = "message"
        data_lines: List[str] = []

        with self.session.get(url, stream=True, timeout=timeout) as resp:
            resp.raise_for_status()
            for raw_line in resp.iter_lines(decode_unicode=True):
                if time.monotonic() > deadline:
                    break
                if raw_line is None:
                    continue
                line = raw_line.strip("\r")
                if line == "":
                    if data_lines:
                        raw_data = "\n".join(data_lines)
                        try:
                            parsed: Any = json.loads(raw_data)
                        except json.JSONDecodeError:
                            parsed = raw_data
                        events.append({"event": current_event, "data": parsed})
                        data_lines.clear()
                        current_event = "message"
                        if isinstance(parsed, dict) and parsed.get("status") in (
                            "COMPLETED",
                            "FAILED",
                            "ERROR",
                        ):
                            break
                        if len(events) >= max_events:
                            break
                    continue
                if line.startswith(":"):
                    continue
                if line.startswith("event:"):
                    current_event = line[len("event:") :].strip()
                elif line.startswith("data:"):
                    data_lines.append(line[len("data:") :].strip())

        if data_lines and len(events) < max_events:
            raw_data = "\n".join(data_lines)
            try:
                parsed = json.loads(raw_data)
            except json.JSONDecodeError:
                parsed = raw_data
            events.append({"event": current_event, "data": parsed})
        return events

    def create_investigation(self, title: str, question: str) -> str:
        resp = self.post("/investigations", json={"title": title, "question": question})
        resp.raise_for_status()
        body = resp.json()
        iid = str(body["id"])
        self.created_investigations.append(iid)
        return iid

    def create_ephemeral_investigation(self, prefix: str = "e2e") -> str:
        ts = int(time.time() * 1000)
        return self.create_investigation(
            title=f"{prefix}-case-{ts}",
            question=f"Automated opaque-box verification question ({prefix}-{ts})?",
        )

    def cleanup(self) -> None:
        self.session.close()


class NlpServiceClient:
    """Opaque-box HTTP client for Python AI worker NLP/CLIP service (:5001)."""

    def __init__(self, base_url: str, timeout: float = 10.0) -> None:
        self.base_url = base_url.rstrip("/")
        self.timeout = timeout
        self.session = requests.Session()

    def get(self, path: str, **kw: Any) -> requests.Response:
        kw.setdefault("timeout", self.timeout)
        return self.session.get(_join_url(self.base_url, path), **kw)

    def post(self, path: str, json: Any = None, **kw: Any) -> requests.Response:
        kw.setdefault("timeout", self.timeout)
        return self.session.post(_join_url(self.base_url, path), json=json, **kw)

    def health(self, **kw: Any) -> requests.Response:
        return self.get("/health", **kw)

    def parse(self, query: str, **kw: Any) -> requests.Response:
        payload: Dict[str, Any] = {"query": query}
        payload.update(kw)
        return self.post("/api/v1/nlp/parse", json=payload)

    def embed(self, texts: List[str], **kw: Any) -> requests.Response:
        return self.post("/api/v1/nlp/embed", json={"texts": texts}, **kw)

    def clip_embed_text(self, text: str, **kw: Any) -> requests.Response:
        return self.post("/api/v1/clip/embed-text", json={"text": text}, **kw)

    def close(self) -> None:
        self.session.close()
