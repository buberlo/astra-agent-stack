from __future__ import annotations

import pytest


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
    assert "llama_server" in data
    system = data["system"]
    assert system["meminfo_kb"]["MemTotal"] > 0
    assert "zones" in system["thermal"]
    assert "battery" in system and "wake_lock" in system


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
