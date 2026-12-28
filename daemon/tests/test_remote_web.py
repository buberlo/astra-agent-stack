import asyncio
import errno
import json
import re
import stat
from types import SimpleNamespace
from unittest.mock import AsyncMock, MagicMock

import aiohttp
import pytest
from aiohttp import web
from aiohttp.test_utils import TestClient, TestServer
from yarl import URL

from astra_daemon import remote
from astra_daemon.app import AstraApp, turn_options
from astra_daemon.config import DaemonConfig
from astra_daemon.tasks import AgentWorker


def test_remote_config(cfg, monkeypatch):
    monkeypatch.setenv("ASTRA_HOME", str(cfg.astra_home))
    path = cfg.astra_home / "config/daemon.json"
    first = DaemonConfig.load()
    assert not first.remote_access_enabled and first.bind_host == "127.0.0.1"
    assert re.fullmatch(r"[A-Za-z0-9_-]{32}", first.remote_token)
    assert stat.S_IMODE(path.parent.stat().st_mode) == 0o700
    assert stat.S_IMODE(path.stat().st_mode) == 0o600
    path.write_text(json.dumps({"extra": 42, "remote_token": first.remote_token}))
    path.chmod(0o644)
    first.save_remote_config(True, first.remote_token)
    assert stat.S_IMODE(path.stat().st_mode) == 0o600
    assert json.loads(path.read_text())["extra"] == 42
    second = DaemonConfig.load()
    assert second.bind_host == "0.0.0.0" and second.remote_token == first.remote_token
    monkeypatch.setenv("ASTRA_REMOTE_TOKEN", "override")
    monkeypatch.setenv("ASTRA_REMOTE_ACCESS", "off")
    overridden = DaemonConfig.load()
    assert not overridden.remote_access_enabled and overridden.remote_token == "override"


@pytest.mark.parametrize("ip", ["127.0.0.1", "127.2.3.4", "::1", "::ffff:127.0.0.1"])
def test_loopback(ip):
    request = SimpleNamespace(remote=ip, transport=None)
    assert remote.is_loopback(request)
    request.transport = MagicMock()
    request.transport.get_extra_info.return_value = ("192.168.1.1", 3333)
    assert not remote.is_loopback(request)


def test_discovery(cfg, monkeypatch):
    monkeypatch.setattr(remote.subprocess, "check_output", lambda *a, **kw:
                        "inet 192.168.5.1/24 inet 192.168.5.1/24 inet 100.64.0.3/32 inet 127.0.0.1/8")
    monkeypatch.setattr(remote.Path, "read_text", lambda self: "|-- 100.127.0.1\n /32 host LOCAL")
    monkeypatch.setattr(remote.socket, "socket", MagicMock(side_effect=OSError))
    info = remote.info(cfg)
    assert info["urls"] == ["http://192.168.5.1:8765"]
    assert info["tailscale_urls"] == ["http://100.64.0.3:8765", "http://100.127.0.1:8765"]
    assert info["openai_base_urls"] == [url + "/v1" for url in info["urls"] + info["tailscale_urls"]]


async def test_local_and_testserver_config(astra_client, cfg):
    client = astra_client
    assert (await client.get("/api/remote/info", headers={"Host": "foreign.example"})).status == 403
    data = await (await client.get("/api/remote/info")).json()
    assert data["token"] == cfg.remote_token and not data["enabled"]
    for value in (1, "true", None):
        assert (await client.post("/api/remote/config", json={"enabled": value})).status == 400
    result = await client.post("/api/remote/config", json={"enabled": True})
    assert (await result.json())["host"] == "0.0.0.0"
    assert cfg.remote_access_enabled
    assert json.loads((cfg.astra_home / "config/daemon.json").read_text())["remote_access_enabled"]
    assert (await client.post("/api/remote/config", json={"enabled": False},
                              headers={"Origin": "http://other.example"})).status == 403
    cfg.bearer_token = "legacy"
    assert (await client.get("/api/health")).status == 401
    assert (await client.get("/api/health", headers={"Authorization": "Bearer legacy"})).status == 200


async def test_auth(astra_client, cfg, monkeypatch):
    client = astra_client
    monkeypatch.setattr(remote, "is_loopback", lambda request: False)
    for path in ("/", "/web/app.js", "/api/health", "/v1/models", "/unknown"):
        response = await client.get(path)
        assert response.status == 403 and await response.json() == {"error": "Remote access is disabled"}
    cfg.remote_access_enabled = True
    for path in ("/", "/web/styles.css", "/favicon.ico"):
        assert (await client.get(path)).status in (200, 204)
    token = cfg.remote_token
    login = "/api/remote/login"
    info = "/api/remote/info"
    for path in (info, "/api/health", "/v1/models", "/api/logs/stream"):
        denied = await client.get(path, params={"token": token}, headers={"X-Forwarded-For": "127.0.0.1"})
        assert denied.status == 401 and token not in await denied.text()
    for path in ("/v1/chat/completions", "/api/remote/token/rotate", "/api/remote/config"):
        assert (await client.post(path)).status == 401
    assert (await client.post(login, json={"token": "wrong"})).status == 401
    cfg.bearer_token = "legacy"
    for key in ("legacy", token):
        response = await client.get(info, headers={"Authorization": "Bearer " + key})
        assert (await response.json())["token"] == token
    response = await client.post(login, json={"token": token})
    cookie = response.cookies["astra_session"]
    assert cookie["httponly"] and cookie["samesite"] == "Strict" and cookie["path"] == "/"
    headers = {"Cookie": "astra_session=" + cookie.value}
    assert (await client.get(info, headers=headers)).status == 200
    logout = await client.post("/api/remote/logout", headers=headers)
    assert logout.cookies["astra_session"]["max-age"] == "0"
    client.session.cookie_jar.clear()
    assert (await client.get(info, headers={"Cookie": headers["Cookie"] + "x"})).status == 401
    rotated = await client.post("/api/remote/token/rotate", headers=headers)
    assert (await rotated.json())["token"] == cfg.remote_token != token
    path = cfg.astra_home / "config/daemon.json"
    assert json.loads(path.read_text())["remote_token"] == cfg.remote_token
    assert stat.S_IMODE(path.stat().st_mode) == 0o600
    assert (await client.get(info, headers=headers)).status == 401
    assert (await client.post(login, json={"token": token})).status == 401


async def test_static(astra_client):
    for path, marker in (("/", "Workspace"), ("/web/app.js", "EventSource"), ("/web/styles.css", "#090A0D")):
        response = await astra_client.get(path)
        assert response.status == 200 and marker in await response.text()
        assert response.headers["X-Content-Type-Options"] == "nosniff"
        assert response.headers["X-Frame-Options"] == "DENY"
        assert response.headers["Referrer-Policy"] == "no-referrer"
        assert "Access-Control-Allow-Origin" not in response.headers
    for path in ("/web/app.py", "/web/%2e%2e%2fconfig.py", "/web/..%5cconfig.py"):
        assert (await astra_client.get(URL(path, encoded=True))).status == 404


async def test_live_rebind(cfg, monkeypatch):
    cfg.port = 0
    app = AstraApp(cfg)
    monkeypatch.setattr(app.llama, "reattach", AsyncMock())
    stop = asyncio.Event()
    server = asyncio.create_task(app.serve(stop))
    try:
        async with asyncio.timeout(5):
            while not app.site:
                await asyncio.sleep(.01)
        base = f"http://127.0.0.1:{cfg.port}"
        assert app.runner.addresses == [("127.0.0.1", cfg.port)]
        loop = asyncio.get_running_loop()
        original = loop.create_server
        failures = [errno.EADDRINUSE]

        async def flaky(*args, **kwargs):
            if failures:
                raise OSError(failures.pop(), "simulated bind error")
            return await original(*args, **kwargs)

        monkeypatch.setattr(loop, "create_server", flaky)
        async with aiohttp.ClientSession(connector=aiohttp.TCPConnector(force_close=True)) as client:
            for enabled in (True, False, True, False):
                response = await client.post(base + "/api/remote/config", json={"enabled": enabled})
                assert response.status == 200 and (await response.json())["enabled"] is enabled
                assert app.runner.addresses == [(cfg.bind_host, cfg.port)]
                assert cfg.bind_host == ("0.0.0.0" if enabled else "127.0.0.1")
                assert (await client.get(base + "/api/health")).status == 200
            failures.append(errno.EACCES)
            response = await client.post(base + "/api/remote/config", json={"enabled": True})
            assert response.status >= 400 and not cfg.remote_access_enabled
            assert app.runner.addresses == [("127.0.0.1", cfg.port)]
            assert (await client.get(base + "/api/health")).status == 200
    finally:
        stop.set()
        await server


async def test_proxy(cfg, monkeypatch):
    upstream = web.Application()
    payload = {"model": "local", "messages": [{"role": "user", "content": "hello"}]}

    async def models(request):
        assert "Authorization" not in request.headers and "Cookie" not in request.headers
        return web.json_response({"data": [{"id": "local"}]})

    async def chat(request):
        data = await request.json()
        streaming = data.pop("stream", False)
        assert data == payload
        if not streaming:
            return web.json_response({"choices": []})
        response = web.StreamResponse(headers={"Content-Type": "text/event-stream"})
        await response.prepare(request)
        await response.write(b"data: {}\n\n")
        await response.write(b"data: [DONE]\n\n")
        return response

    upstream.router.add_get("/v1/models", models)
    upstream.router.add_post("/v1/chat/completions", chat)
    cfg.remote_access_enabled = True
    monkeypatch.setattr(remote, "is_loopback", lambda request: False)
    async with TestServer(upstream) as llama:
        cfg.llama_server_url = str(llama.make_url("/"))
        app = AstraApp(cfg)
        headers = {"Authorization": "Bearer " + cfg.remote_token}
        async with TestClient(TestServer(app.create_app()), headers=headers) as client:
            result = await client.get("/v1/models")
            assert (await result.json())["data"][0]["id"] == "local"
            path = "/v1/chat/completions"
            assert await (await client.post(path, json=payload)).json() == {"choices": []}
            response = await client.post(path, json=dict(payload, stream=True))
            assert response.content_type == "text/event-stream"
            assert response.headers["Cache-Control"] == "no-cache"
            assert response.headers["X-Accel-Buffering"] == "no"
            assert await response.text() == "data: {}\n\ndata: [DONE]\n\n"
            await llama.close()
            for failed in (await client.get("/v1/models"), await client.post(path, json=payload)):
                assert failed.status == 503
                assert await failed.json() == {"error": {"message": "llama-server is not running", "type": "server_error"}}


async def test_turn_cap(cfg):
    llama = MagicMock()
    response = llama.session.post.return_value.__aenter__.return_value
    response.status = 200
    response.content.__aiter__.return_value = [b"data: [DONE]"]
    options = turn_options({"max_tokens": 123})
    await AgentWorker(cfg, None, llama).complete([], 0, MagicMock(), options["max_tokens"])
    assert llama.session.post.call_args.kwargs["json"]["max_tokens"] == 123
