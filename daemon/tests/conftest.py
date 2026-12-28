from __future__ import annotations

import asyncio
import json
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
        workspace_dir=tmp_path / "workspace",
        db_path=home / "state" / "daemon.sqlite",
    )


@pytest.fixture
async def mock_llama_app() -> web.Application:
    async def health(_request: web.Request) -> web.Response:
        return web.Response(text="ok")

    async def metrics(_request: web.Request) -> web.Response:
        return web.Response(
            text="llamacpp:predicted_tokens_seconds 42.5\nllamacpp:prompt_tokens_seconds 175\n"
        )

    async def chat(request: web.Request) -> web.StreamResponse:
        body = await request.json()
        messages = body.get("messages", [])
        last_user = messages[-1]["content"] if messages else ""

        if not body.get("stream"):
            assert body["cache_prompt"] is False
            if body.get("tools"):
                assert body["tool_choice"] == "required"
                return web.json_response(
                    {"choices": [{"message": {"tool_calls": [{"function": {"name": "device_status"}}]}}]}
                )
            return web.json_response(
                {
                    "timings": {
                        "prompt_per_second": 180,
                        "predicted_per_second": 36,
                        "prompt_ms": 120,
                        "predicted_per_token_ms": 28,
                    }
                }
            )
        if last_user == "fail":
            return web.Response(status=400, text="context exceeded")
        if last_user == "follow up":
            assert messages[-2]["content"] == "Echo: first"

        resp = web.StreamResponse(status=200, headers={"Content-Type": "text/event-stream"})
        await resp.prepare(request)

        if body.get("ignore_eos"):
            assert body["cache_prompt"] is False
            await resp.write(b'data: {"choices":[{"delta":{"content":"hi"}}]}\n\n')
            await resp.write(b'data: {"timings":{"prompt_per_second":180,"predicted_per_second":36}}\n\n')
            await resp.write(b"data: [DONE]\n\n")
            return resp
        if last_user == "pause":
            await resp.write(b'data: {"choices":[{"delta":{"reasoning_content":"thinking"}}]}\n\n')
            while request.transport and not request.transport.is_closing():
                await asyncio.sleep(0.01)
            return resp
        if any("bad_args" in (m.get("content") or "") for m in messages if m.get("role") == "user"):
            tool_msgs = [m for m in messages if m.get("role") == "tool"]
            if not tool_msgs:
                # Truncated JSON arguments, as small local models sometimes emit.
                chunk = {
                    "choices": [
                        {
                            "delta": {
                                "tool_calls": [
                                    {
                                        "index": 0,
                                        "id": "call_bad",
                                        "function": {"name": "read_file", "arguments": '{"path": "notes.txt"'},
                                    }
                                ]
                            }
                        }
                    ]
                }
            elif "Invalid JSON" in (tool_msgs[-1].get("content") or ""):
                prior = [m for m in messages if m.get("role") == "assistant" and m.get("tool_calls")]
                # The replayed assistant tool call must carry valid JSON arguments.
                json.loads(prior[-1]["tool_calls"][0]["function"]["arguments"])
                assert tool_msgs[-1].get("tool_call_id") == "call_bad"
                chunk = {
                    "choices": [
                        {
                            "delta": {
                                "tool_calls": [
                                    {
                                        "index": 0,
                                        "id": "call_ok",
                                        "function": {"name": "list_dir", "arguments": "{}"},
                                    }
                                ]
                            }
                        }
                    ]
                }
            else:
                chunk = {"choices": [{"delta": {"content": "Recovered after bad arguments."}}]}
            await resp.write(f"data: {json.dumps(chunk)}\n\n".encode())
            await resp.write(b"data: [DONE]\n\n")
            return resp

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
            await resp.write(f"data: {json.dumps(chunk)}\n\n".encode())
            await resp.write(b"data: [DONE]\n\n")
            return resp

        if any(m.get("role") == "tool" for m in messages):
            chunk = {"choices": [{"delta": {"content": "Tool result acknowledged."}}]}
            await resp.write(f"data: {json.dumps(chunk)}\n\n".encode())
            await resp.write(b"data: [DONE]\n\n")
            return resp

        chunk = {"choices": [{"delta": {"content": f"Echo: {last_user}"}}]}
        await resp.write(f"data: {json.dumps(chunk)}\n\n".encode())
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

    monkeypatch.setattr(astra.llama, "stop", _stop)

    server = TestServer(astra.create_app())
    await server.start_server()
    client = TestClient(server)
    await client.start_server()
    yield client
    await client.close()
    await server.close()
    await llama_server.close()
