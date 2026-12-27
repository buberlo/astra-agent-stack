from __future__ import annotations

import pytest


@pytest.mark.asyncio
async def test_tool_calling_loop(astra_client):
    resp = await astra_client.post("/api/tasks", json={"prompt": "please use_tool now"})
    task_id = (await resp.json())["task_id"]

    for _ in range(80):
        tr = await astra_client.get(f"/api/tasks/{task_id}")
        task = await tr.json()
        if task["status"] in ("completed", "failed"):
            break
        await __import__("asyncio").sleep(0.05)

    detail = await astra_client.get(f"/api/tasks/{task_id}")
    task = await detail.json()
    assert task["status"] == "completed"
    assert "Tool result acknowledged" in (task.get("result") or "")
