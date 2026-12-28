from __future__ import annotations

import pytest
from aiohttp.test_utils import TestClient, TestServer

from astra_daemon.app import AstraApp


@pytest.fixture
async def astra(cfg):
    app = AstraApp(cfg)
    server = TestServer(app.create_app())
    await server.start_server()
    client = TestClient(server)
    await client.start_server()
    yield app, client
    await client.close()
    await server.close()


@pytest.mark.asyncio
async def test_lists_running_jobs_with_target(astra):
    app, client = astra
    running = app.store.create_job("download-model", "qwen3-4b")
    done = app.store.create_job("bootstrap")
    app.store.update_job(done, 100, "exit 0", status="completed", exit_code=0)
    resp = await client.get("/api/jobs", params={"status": "running"})
    assert resp.status == 200
    jobs = (await resp.json())["jobs"]
    assert [(j["id"], j["kind"], j["target"]) for j in jobs] == [(running, "download-model", "qwen3-4b")]
    resp = await client.get("/api/jobs")
    assert {j["id"] for j in (await resp.json())["jobs"]} == {running, done}
    assert (await client.get("/api/jobs", params={"status": "bogus"})).status == 400


@pytest.mark.asyncio
async def test_launch_returns_running_job_instead_of_duplicate(astra, monkeypatch):
    app, client = astra
    job_id = app.store.create_job("download-model", "qwen3-4b")
    started = []
    monkeypatch.setattr(app.jobs, "run_script", lambda *a, **k: started.append(a))
    resp = app.launch("download-model", ["download", "qwen3-4b", "https://x"], target="qwen3-4b")
    import json
    body = json.loads(resp.body)
    assert body == {"job_id": job_id, "existing": True}
    assert started == []
