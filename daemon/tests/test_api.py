from __future__ import annotations

import asyncio
import re
from unittest.mock import Mock

import pytest
from aiohttp import web
from aiohttp.test_utils import TestServer
from astra_daemon.app import AstraApp
from astra_daemon.tasks import AgentWorker
from astra_daemon.models_catalog import CATALOG, CATALOG_INFO


@pytest.mark.asyncio
async def test_health(astra_client):
    resp = await astra_client.get("/api/health")
    assert resp.status == 200
    data = await resp.json()
    assert data["status"] == "ok"


@pytest.mark.asyncio
async def test_status(astra_client):
    resp = await astra_client.get("/api/status")
    assert resp.status == 200
    data = await resp.json()
    assert data["running_tasks"] == 0
    assert data["llama_server"]["slots"] == []
    system = data["system"]
    assert system["meminfo_kb"]["MemTotal"] > 0
    assert "zones" in system["thermal"]
    assert "battery" in system and "wake_lock" in system


@pytest.mark.asyncio
async def test_status_counts_live_tasks(astra_client, monkeypatch):
    async def wait_for_cancel(*args):
        await asyncio.Event().wait()

    monkeypatch.setattr(AgentWorker, "run_task", wait_for_cancel)
    ids = []
    for expected in (1, 2):
        response = await astra_client.post("/api/tasks", json={"prompt": "wait"})
        ids.append((await response.json())["task_id"])
        status = await (await astra_client.get("/api/status")).json()
        assert status["running_tasks"] == expected
    await astra_client.post(f"/api/tasks/{ids[0]}/cancel")
    status = await (await astra_client.get("/api/status")).json()
    assert status["running_tasks"] == 1


@pytest.mark.asyncio
async def test_status_drops_stale_processing_slots(astra_client, cfg):
    slots = [{"is_processing": False}, {"is_processing": True}]

    async def health(request):
        return web.Response(text="ok")

    async def get_slots(request):
        if not slots:
            raise web.HTTPServiceUnavailable()
        return web.json_response(slots)

    app = web.Application()
    app.router.add_get("/health", health)
    app.router.add_get("/slots", get_slots)
    async with TestServer(app) as server:
        cfg.llama_server_url = str(server.make_url(""))
        status = await (await astra_client.get("/api/status")).json()
        assert status["llama_server"]["slots"] == slots
        slots.clear()
        status = await (await astra_client.get("/api/status")).json()
        assert status["llama_server"]["slots"] == []


@pytest.mark.asyncio
async def test_server_control(astra_client, cfg):
    model = cfg.models_dir / "tiny.gguf"
    model.write_text("fake", encoding="utf-8")
    resp = await astra_client.post("/api/server/start", json={"model": str(model), "backend": "cpu"})
    assert resp.status == 200
    body = await resp.json()
    assert body["ok"] is True
    assert body["state"]["pid"] == 4242


@pytest.mark.asyncio
async def test_task_echo(astra_client):
    resp = await astra_client.post("/api/tasks", json={"prompt": "hello agent"})
    assert resp.status == 201
    task_id = (await resp.json())["task_id"]

    for _ in range(50):
        tr = await astra_client.get(f"/api/tasks/{task_id}")
        task = await tr.json()
        if task["status"] == "completed":
            assert "Echo" in (task.get("result") or "")
            return
        await __import__("asyncio").sleep(0.05)
    pytest.fail("task did not complete")


@pytest.mark.asyncio
async def test_status_reports_configured_binary_independently_of_health(astra_client, cfg, monkeypatch):
    async def installed():
        response = await astra_client.get("/api/status")
        return (await response.json())["llama_server"]["binary_installed"]

    monkeypatch.delenv("LLAMA_SERVER_BIN", raising=False)
    assert await installed() is False
    default = cfg.astra_home / "bin" / "llama-server"
    default.parent.mkdir(exist_ok=True)
    default.touch()
    assert await installed() is True
    cfg.llama_server_url = "http://127.0.0.1:0"
    response = await astra_client.get("/api/status")
    stopped = (await response.json())["llama_server"]
    assert stopped["healthy"] is False
    assert stopped["binary_installed"] is True

    override = cfg.astra_home / "custom-server"
    monkeypatch.setenv("LLAMA_SERVER_BIN", str(override))
    # A missing override does not hide the installed stack binary a rebuild replaces.
    assert await installed() is True
    default.unlink()
    assert await installed() is False
    override.touch()
    assert await installed() is True


def test_catalog_metadata():
    for mid, entry in CATALOG_INFO.items():
        assert entry["label"] and entry["ram_hint"]
        if mid == "gemma3-4b-it-q4":
            assert entry["sha256"] is None and entry["size_bytes"] is None
        else:
            assert re.fullmatch(r"[a-f0-9]{64}", entry["sha256"])
            assert entry["size_bytes"] > 0


@pytest.mark.asyncio
async def test_models_catalog(astra_client):
    response = await astra_client.get("/api/models")
    data = await response.json()
    assert data["catalog_info"] == CATALOG_INFO
    assert data["catalog"] == {mid: entry["url"] for mid, entry in CATALOG_INFO.items()}


@pytest.mark.asyncio
@pytest.mark.parametrize("echo_url, echo_digest", [(False, False), (True, False), (True, True)])
async def test_catalog_download(astra_client, monkeypatch, echo_url, echo_digest):
    launch = Mock(return_value=web.json_response({}))
    monkeypatch.setattr(AstraApp, "launch", launch)
    mid = "qwen3-4b-instruct-q4"
    body = {"id": mid}
    if echo_url:
        body["url"] = CATALOG[mid]
    if echo_digest:
        body["sha256"] = CATALOG_INFO[mid]["sha256"].upper()
    response = await astra_client.post("/api/models/download", json=body)
    assert response.status == 200
    launch.assert_called_once_with(
        "download-model", ["download", mid, CATALOG[mid], CATALOG_INFO[mid]["sha256"]], target=mid
    )


@pytest.mark.asyncio
async def test_conflicting_catalog_hash(astra_client, monkeypatch):
    launch = Mock()
    monkeypatch.setattr(AstraApp, "launch", launch)
    body = {"id": "qwen3-4b-instruct-q4", "sha256": "0" * 64}
    response = await astra_client.post("/api/models/download", json=body)
    assert response.status == 400
    assert "sha256" in (await response.json())["error"]
    launch.assert_not_called()


@pytest.mark.asyncio
@pytest.mark.parametrize("digest", [None, "AB" * 32])
async def test_custom_download(astra_client, monkeypatch, digest):
    launch = Mock(return_value=web.json_response({}))
    monkeypatch.setattr(AstraApp, "launch", launch)
    mid = "qwen3-4b-instruct-q4"
    url = "https://example.com/custom.gguf"
    body = {"id": mid, "url": url}
    args = ["download", mid, url]
    if digest:
        body["sha256"] = digest
        args.append(digest.lower())
    response = await astra_client.post("/api/models/download", json=body)
    assert response.status == 200
    launch.assert_called_once_with("download-model", args, target=mid)


@pytest.mark.asyncio
@pytest.mark.parametrize("digest", ["a" * 63, "g" * 64, 123, None])
async def test_invalid_download_hash(astra_client, digest):
    body = {"id": "test", "url": "https://example.com/m.gguf", "sha256": digest}
    response = await astra_client.post("/api/models/download", json=body)
    assert response.status == 400
    assert "sha256" in (await response.json())["error"]
