from __future__ import annotations

import asyncio
from pathlib import Path

import pytest
from aiohttp import web
from aiohttp.test_utils import TestClient, TestServer

from astra_daemon.app import AstraApp
from astra_daemon.config import DaemonConfig


@pytest.fixture
def cfg(tmp_path: Path) -> DaemonConfig:
    home = tmp_path / "astra"
    (home / "models").mkdir(parents=True)
    (home / "state").mkdir(parents=True)
    (home / "logs").mkdir(parents=True)
    return DaemonConfig(
        host="127.0.0.1",
        port=8765,
        bearer_token="",
        llama_server_url="http://127.0.0.1:8080",
        models_dir=home / "models",
        astra_home=home,
        db_path=home / "state" / "daemon.sqlite",
    )


@pytest.fixture
async def mock_llama_app() -> web.Application:
    async def health(_request: web.Request) -> web.Response:
        return web.Response(text="ok")

    async def metrics(_request: web.Request) -> web.Response:
        return web.Response(text="tokens_per_second 42.5\n")

    async def chat(request: web.Request) -> web.StreamResponse:
        body = await request.json()
        messages = body.get("messages", [])
        last_user = messages[-1]["content"] if messages else ""

        resp = web.StreamResponse(status=200, headers={"Content-Type": "text/event-stream"})
        await resp.prepare(request)

        if "use_tool" in last_user:
            chunk = {
                "choices": [
                    {
                        "delta": {
                            "tool_calls": [
                                {
                                    "index": 0,
                                    "id": "call_1",
                                    "function": {"name": "device_status", "arguments": "{}"},
                                }
                            ]
                        }
                    }
                ]
            }
            await resp.write(f"data: {__import__('json').dumps(chunk)}\n\n".encode())
            await resp.write(b"data: [DONE]\n\n")
            return resp

        if any(m.get("role") == "tool" for m in messages):
            chunk = {"choices": [{"delta": {"content": "Tool result acknowledged."}}]}
            await resp.write(f"data: {__import__('json').dumps(chunk)}\n\n".encode())
            await resp.write(b"data: [DONE]\n\n")
            return resp

        chunk = {"choices": [{"delta": {"content": f"Echo: {last_user}"}}]}
        await resp.write(f"data: {__import__('json').dumps(chunk)}\n\n".encode())
        await resp.write(b"data: [DONE]\n\n")
        return resp

    app = web.Application()
    app.router.add_get("/health", health)
    app.router.add_get("/metrics", metrics)
    app.router.add_post("/v1/chat/completions", chat)
    return app


@pytest.fixture
async def astra_client(cfg: DaemonConfig, mock_llama_app: web.Application, monkeypatch: pytest.MonkeyPatch):
    llama_server = TestServer(mock_llama_app)
    await llama_server.start_server()
    cfg.llama_server_url = str(llama_server.make_url(""))

    astra = AstraApp(cfg)

    async def fake_start(self, model, backend=None, ctx_size=None, kv_cache=None):  # type: ignore[no-untyped-def]
        self.state.running = True
        self.state.pid = 4242
        self.state.model = model
        self.state.backend = backend or cfg.default_backend
        return self.state

    monkeypatch.setattr(astra.llama, "start", fake_start.__get__(astra.llama, type(astra.llama)))
    async def _stop() -> None:
        astra.llama.state.running = False
        astra.llama.state.pid = None

    async def _health() -> bool:
        return True

    monkeypatch.setattr(astra.llama, "stop", _stop)
    monkeypatch.setattr(astra.llama, "health", _health)

    server = TestServer(astra.create_app())
    await server.start_server()
    client = TestClient(server)
    await client.start_server()
    yield client
    await client.close()
    await server.close()
    await llama_server.close()