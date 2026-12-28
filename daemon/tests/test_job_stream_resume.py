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


async def _read(client, path, **kwargs):
    resp = await client.get(path, **kwargs)
    assert resp.status == 200
    return await resp.text()


@pytest.mark.asyncio
@pytest.mark.parametrize("after", [0, 1, 37])
async def test_finished_job_reports_done_past_resume_cursor(astra, after):
    app, client = astra
    job_id = app.store.create_job("download")
    app.store.update_job(job_id, 100, "exit 0", status="completed", exit_code=0)
    body = await _read(client, f"/api/jobs/{job_id}/stream", params={"after": str(after)})
    assert f"id: {after + 1}\nevent: done\n" in body
    assert '"status": "completed"' in body


@pytest.mark.asyncio
async def test_resume_skips_frames_already_seen_but_keeps_done(astra):
    app, client = astra
    job_id = app.store.create_job("install")
    app.jobs.broker.publish(job_id, 1, "progress", {"phase": "build", "percent": 10, "message": "a"})
    app.jobs.broker.publish(job_id, 2, "log", {"line": "b"})
    app.store.update_job(job_id, 100, "exit 0", status="completed", exit_code=0)
    body = await _read(client, f"/api/jobs/{job_id}/stream", headers={"Last-Event-ID": "2"})
    assert "event: progress" not in body and "event: log" not in body
    assert "id: 3\nevent: done\n" in body
