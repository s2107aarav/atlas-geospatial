from contextlib import asynccontextmanager
import json
import os
import threading
import time

from fastapi import FastAPI, Request
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import JSONResponse
from starlette.concurrency import run_in_threadpool
from starlette.exceptions import HTTPException as StarletteHTTPException
import uvicorn

from nlp_agent import (
    GeoNLPNeuralAgent,
    PRITHVI_SPECTRAL_CHANNELS,
    detect_hardware_device,
)


class _ThreadedUvicornServer(uvicorn.Server):
    """Uvicorn server subclass that can run safely inside a background thread."""

    def __init__(self, config: uvicorn.Config, suppress_signals: bool = False):
        super().__init__(config)
        self._suppress_signals = suppress_signals

    def install_signal_handlers(self) -> None:
        if self._suppress_signals:
            return
        super().install_signal_handlers()


def _check_content_length(request: Request, max_bytes: int):
    header_val = request.headers.get("content-length")
    if header_val is not None:
        try:
            if int(header_val) > max_bytes:
                return True
        except ValueError:
            pass
    return False


async def _parse_json_body(request: Request, max_bytes: int | None = None):
    if max_bytes is not None and _check_content_length(request, max_bytes):
        return None, JSONResponse(status_code=413, content={"error": "Payload too large"})
    raw = bytearray()
    async for chunk in request.stream():
        if max_bytes is not None and len(raw) + len(chunk) > max_bytes:
            return None, JSONResponse(status_code=413, content={"error": "Payload too large"})
        raw.extend(chunk)
    if max_bytes is not None and len(raw) > max_bytes:
        return None, JSONResponse(status_code=413, content={"error": "Payload too large"})
    if not raw:
        return {}, None
    try:
        payload = json.loads(raw.decode("utf-8"))
    except Exception:
        return None, JSONResponse(status_code=400, content={"error": "Invalid JSON payload"})
    if not isinstance(payload, dict):
        return None, JSONResponse(status_code=400, content={"error": "JSON object payload expected"})
    return payload, None


def create_app(agent=None) -> FastAPI:
    agent_init_lock = threading.Lock()

    def _get_or_init_agent_sync(state):
        if state.agent is not None:
            return state.agent
        with agent_init_lock:
            if state.agent is None:
                state.agent = GeoNLPNeuralAgent()
        return state.agent

    @asynccontextmanager
    async def lifespan(fastapi_app: FastAPI):
        if fastapi_app.state.agent is None:
            await run_in_threadpool(_get_or_init_agent_sync, fastapi_app.state)
        yield

    fastapi_app = FastAPI(title="Atlas Neural NLP Service", lifespan=lifespan)
    fastapi_app.state.agent = agent

    fastapi_app.add_middleware(
        CORSMiddleware,
        allow_origins=[origin.strip() for origin in os.getenv(
            "CORS_ALLOWED_ORIGINS", "http://localhost:5173,http://127.0.0.1:5173"
        ).split(",") if origin.strip() and origin.strip() != "*"],
        allow_methods=["GET", "POST", "OPTIONS"],
        allow_headers=["Content-Type"],
    )

    @fastapi_app.exception_handler(StarletteHTTPException)
    async def http_exception_handler(_request: Request, exc: StarletteHTTPException):
        if exc.status_code == 404:
            return JSONResponse(status_code=404, content={"error": "Endpoint not found"})
        return JSONResponse(status_code=exc.status_code, content={"error": str(exc.detail)})

    @fastapi_app.get("/health")
    @fastapi_app.get("/api/v1/nlp/health")
    async def health(request: Request):
        current_agent = request.app.state.agent
        return {
            "status": "UP",
            "model": "sentence-transformers/all-MiniLM-L6-v2",
            "device": str(current_agent.device) if current_agent else "unknown",
            "hardwareDevice": detect_hardware_device(),
            "spectralChannels": PRITHVI_SPECTRAL_CHANNELS,
            "geocoder": "OpenStreetMap Nominatim",
        }

    @fastapi_app.post("/clip/embed-text")
    @fastapi_app.post("/api/v1/clip/embed-text")
    async def clip_embed_text(request: Request):
        try:
            payload, err_resp = await _parse_json_body(request, max_bytes=16_000)
            if err_resp is not None:
                return err_resp
            text = str(payload.get("text", ""))
            if not text.strip():
                return JSONResponse(status_code=400, content={"error": "text required"})

            from clip_branch import embed_text, model_provenance, DIM, RemoteCLIPUnavailable
            try:
                vector, _ = await run_in_threadpool(embed_text, text[:512])
            except RemoteCLIPUnavailable as e:
                return JSONResponse(
                    status_code=503,
                    content={"error": str(e), "unavailable": True},
                )
            prov = model_provenance()
            return {
                "vector": vector,
                "dim": DIM,
                "isPretrained": True,
                "model": prov["model"],
                "revision": prov["revision"],
                "preprocessing": prov["preprocessing"],
            }
        except Exception as e:
            return JSONResponse(
                status_code=500,
                content={"error": f"CLIP embedding failed: {str(e)}"},
            )

    @fastapi_app.post("/nlp/embed")
    @fastapi_app.post("/api/v1/nlp/embed")
    async def nlp_embed(request: Request):
        try:
            payload, err_resp = await _parse_json_body(request, max_bytes=200_000)
            if err_resp is not None:
                return err_resp
            texts = payload.get("texts", [])
            if not isinstance(texts, list) or not texts or len(texts) > 32:
                return JSONResponse(
                    status_code=400,
                    content={"error": "texts must be a non-empty list of at most 32 strings"},
                )
            truncated = [str(t)[:4000] for t in texts]
            from text_embed import embed_texts, MODEL_ID
            vectors, dim, pretrained = await run_in_threadpool(embed_texts, truncated)
            return {
                "vectors": vectors,
                "dim": dim,
                "isPretrained": pretrained,
                "model": MODEL_ID,
            }
        except Exception as e:
            return JSONResponse(
                status_code=500,
                content={"error": f"Embedding failed: {str(e)}"},
            )

    @fastapi_app.post("/nlp/parse")
    @fastapi_app.post("/api/v1/nlp/parse")
    async def nlp_parse(request: Request):
        try:
            payload, err_resp = await _parse_json_body(request, max_bytes=65_536)
            if err_resp is not None:
                return err_resp

            query = payload.get("query", "")
            if not isinstance(query, str) or not query.strip():
                return JSONResponse(
                    status_code=400,
                    content={"error": "Query string is required"},
                )

            if len(query) > 4000:
                return JSONResponse(status_code=400, content={"error": "Query exceeds 4000 characters"})

            prev_class = payload.get("previousClass")
            prev_loc = payload.get("previousLocation")
            prev_mode = payload.get("previousMode")

            raw_count = None
            for key in ("indexedVectorsCount", "vectorCount", "indexed_vectors_count"):
                if payload.get(key) is not None:
                    raw_count = payload.get(key)
                    break
            if raw_count is None:
                for qkey in ("indexedVectorsCount", "vectorCount", "indexed_vectors_count", "vector_count"):
                    if request.query_params.get(qkey) is not None:
                        raw_count = request.query_params.get(qkey)
                        break
            indexed_count = None
            if raw_count is not None:
                try:
                    indexed_count = int(raw_count)
                except (TypeError, ValueError):
                    return JSONResponse(
                        status_code=400,
                        content={"error": "indexedVectorsCount must be an integer"},
                    )

            active_agent = await run_in_threadpool(_get_or_init_agent_sync, request.app.state)
            result = await run_in_threadpool(
                active_agent.parse_directive,
                query=query,
                previous_class=prev_class,
                previous_location=prev_loc,
                previous_mode=prev_mode,
                indexed_vectors_count=indexed_count,
            )
            return result
        except Exception as e:
            return JSONResponse(
                status_code=500,
                content={"error": f"Parsing failed: {str(e)}"},
            )

    return fastapi_app


app = create_app()


def start_nlp_server(host=None, port=None, background=True, agent=None):
    host = host or os.getenv("NLP_SERVICE_HOST", "127.0.0.1")
    port = int(port) if port is not None else int(os.getenv("NLP_SERVICE_PORT", "5001"))
    print(f"[NLPService] Initializing Neural NLP Agent on {host}:{port}...", flush=True)
    active_agent = agent if agent is not None else GeoNLPNeuralAgent()
    fastapi_app = create_app(agent=active_agent)
    config = uvicorn.Config(
        fastapi_app,
        host=host,
        port=port,
        log_level="warning",
        access_log=False,
    )
    server = _ThreadedUvicornServer(config, suppress_signals=bool(background))
    print(f"[NLPService] Neural NLP Agent ASGI Server starting on http://{host}:{port}/api/v1/nlp/parse", flush=True)

    if background:
        thread = threading.Thread(target=server.run, daemon=True)
        thread.start()
        deadline = time.monotonic() + 10.0
        while not server.started and thread.is_alive() and time.monotonic() < deadline:
            time.sleep(0.05)
        if not server.started:
            raise RuntimeError(f"NLP Uvicorn server failed to start on {host}:{port}")
        return server, thread

    server.run()
    return server, None


if __name__ == "__main__":
    start_nlp_server(background=False)
