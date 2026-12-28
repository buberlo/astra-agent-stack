from __future__ import annotations

import asyncio
import os
import subprocess
import time
from pathlib import Path

import pytest

from astra_daemon.db import TaskStore
from astra_daemon.jobs import JobRunner

REPO = Path(__file__).resolve().parents[2]


@pytest.mark.asyncio
async def test_cancel_kills_process_group_and_marks_cancelled(cfg, tmp_path):
    store = TaskStore(cfg.db_path)
    runner = JobRunner(cfg, store)
    script = tmp_path / "slow.sh"
    script.write_text("echo started\nsleep 60 &\nwait\n")
    job_id = store.create_job("download-model", "m")
    run = asyncio.create_task(runner.run_script(job_id, script))
    for _ in range(100):
        if job_id in runner.procs:
            break
        await asyncio.sleep(0.05)
    assert runner.cancel(job_id) is True
    t0 = time.monotonic()
    await asyncio.wait_for(run, 10)
    assert time.monotonic() - t0 < 6
    row = store.job(job_id)
    assert row["status"] == "cancelled"
    assert runner.cancel(job_id) is False
    assert job_id not in runner.procs and job_id not in runner.cancelled


@pytest.mark.asyncio
async def test_cancel_before_spawn_is_honoured(cfg, tmp_path):
    store = TaskStore(cfg.db_path)
    runner = JobRunner(cfg, store)
    script = tmp_path / "slow.sh"
    script.write_text("sleep 60\n")
    job_id = store.create_job("download-model", "m")
    runner.reserve(job_id)
    assert runner.cancel(job_id) is True
    await asyncio.wait_for(runner.run_script(job_id, script), 10)
    assert store.job(job_id)["status"] == "cancelled"
    assert runner.cancel("nope") is False


@pytest.mark.asyncio
async def test_force_kill_reaches_children_ignoring_sigterm(cfg, tmp_path, monkeypatch):
    store = TaskStore(cfg.db_path)
    runner = JobRunner(cfg, store)
    script = tmp_path / "stubborn.sh"
    script.write_text("bash -c \"trap '' TERM; sleep 60\" &\ntrap 'exit 143' TERM\nwait\n")
    loop = asyncio.get_running_loop()
    real = loop.call_later
    monkeypatch.setattr(loop, "call_later", lambda d, cb, *a: real(0.5, cb, *a))
    job_id = store.create_job("bootstrap", None)
    run = asyncio.create_task(runner.run_script(job_id, script))
    for _ in range(100):
        if job_id in runner.procs:
            break
        await asyncio.sleep(0.05)
    await asyncio.sleep(0.3)
    assert runner.cancel(job_id) is True
    await asyncio.wait_for(run, 10)
    assert store.job(job_id)["status"] == "cancelled"


def test_download_refuses_when_storage_is_short(tmp_path):
    bin_dir = tmp_path / "bin"
    bin_dir.mkdir()
    (bin_dir / "curl").write_text(
        '#!/usr/bin/env bash\nfor a in "$@"; do [[ "$a" == -fsI ]] && { echo "content-length: 4294967296"; exit 0; }; done\nexit 99\n'
    )
    (bin_dir / "df").write_text(
        '#!/usr/bin/env bash\necho "Filesystem 1024-blocks Used Available Capacity Mounted"\necho "/dev/x 100 0 1048576 1% /"\n'
    )
    for f in bin_dir.iterdir():
        f.chmod(0o755)
    env = dict(os.environ, PATH=f"{bin_dir}:{os.environ['PATH']}", MODELS_DIR=str(tmp_path / "models"))
    res = subprocess.run(
        ["bash", str(REPO / "termux" / "download-model.sh"), "download", "m1", "https://example.com/m.gguf"],
        capture_output=True, text=True, env=env, timeout=30,
    )
    assert res.returncode == 3, res.stdout + res.stderr
    assert "Not enough free storage: need 4608 MiB" in res.stdout
    assert "1024 MiB free" in res.stdout
