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
