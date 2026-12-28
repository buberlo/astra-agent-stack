from __future__ import annotations

import os
import subprocess
import time

import pytest

from astra_daemon.db import TaskStore
from astra_daemon.jobs import JOB_ENV, OWNER_ENV, JobRunner
from astra_daemon.procfs import ProcTable


def _alive(pid):
    state, _ = ProcTable().stat_fields(pid)
    return state not in (None, "Z")


def _spawn(cmd, owner="0", job="job-1"):
    env = dict(os.environ, **{JOB_ENV: job, OWNER_ENV: owner})
    return subprocess.Popen(["bash", "-c", cmd], env=env, start_new_session=True, stdout=subprocess.PIPE, text=True)


def _wait_dead(pid):
    for _ in range(60):
        if not _alive(pid):
            return True
        time.sleep(0.05)
    return False


@pytest.fixture
def procs():
    spawned = []
    yield spawned
    for p in spawned:
        p.kill()
        p.wait(5)


@pytest.mark.asyncio
async def test_reaps_jobs_of_a_dead_daemon_including_leaderless_children(cfg, procs):
    leader = _spawn("sleep 60 & echo $!; wait")
    procs.append(leader)
    child = int(leader.stdout.readline())
    detached = _spawn("sleep 60 >/dev/null & echo $!")
    procs.append(detached)
    orphan = int(detached.stdout.readline())
    detached.wait(5)  # leader gone, child keeps the job env
    runner = JobRunner(cfg, TaskStore(cfg.db_path))
    assert {leader.pid, child, orphan} <= set(runner.orphans())
    assert await runner.reap_orphans(grace=2) >= 3
    leader.wait(5)
    assert _wait_dead(child) and _wait_dead(orphan)
    assert runner.orphans() == []


@pytest.mark.asyncio
async def test_keeps_jobs_of_live_daemons_and_protected_processes(cfg, procs):
    live_daemon = subprocess.Popen(["bash", "-c", "exec -a astra_daemon sleep 60"])
    procs.append(live_daemon)
    time.sleep(0.2)
    keep = [
        _spawn("sleep 60", owner=f"{live_daemon.pid}:{ProcTable().stat_fields(live_daemon.pid)[1]}"),
        _spawn("sleep 60", owner=JobRunner(cfg, TaskStore(cfg.db_path)).identity),
        _spawn("sleep 60", owner=""),
        _spawn("exec -a tmux sleep 60"),
        _spawn("exec -a llama-server sleep 60"),
    ]
    procs.extend(keep)
    time.sleep(0.2)
    runner = JobRunner(cfg, TaskStore(cfg.db_path))
    assert not {p.pid for p in keep} & set(runner.orphans())
    await runner.reap_orphans(grace=0.2)
    assert all(_alive(p.pid) for p in keep)


def test_reused_owner_pid_does_not_protect_orphans(cfg, procs):
    live_daemon = subprocess.Popen(["bash", "-c", "exec -a astra-daemon sleep 60"])
    procs.append(live_daemon)
    time.sleep(0.2)
    stale = _spawn("sleep 60", owner=f"{live_daemon.pid}:1")  # same pid, different start time
    fresh = _spawn("sleep 60", owner=f"{live_daemon.pid}:{ProcTable().stat_fields(live_daemon.pid)[1]}")
    procs.extend([stale, fresh])
    time.sleep(0.2)
    found = JobRunner(cfg, TaskStore(cfg.db_path)).orphans()
    assert stale.pid in found and fresh.pid not in found


@pytest.mark.asyncio
async def test_job_scripts_carry_identity_env(cfg, tmp_path):
    store = TaskStore(cfg.db_path)
    out = tmp_path / "env.txt"
    script = tmp_path / "env.sh"
    script.write_text(f'echo "${{{JOB_ENV}}}|${{{OWNER_ENV}}}" > {out}\n')
    job_id = store.create_job("bootstrap")
    await JobRunner(cfg, store).run_script(job_id, script)
    assert out.read_text().strip() == f"{job_id}|{JobRunner(cfg, store).identity}"


def test_restart_marks_interrupted_jobs(cfg):
    store = TaskStore(cfg.db_path)
    job_id = store.create_job("download-model", "m")
    row = TaskStore(cfg.db_path).job(job_id)
    assert row["status"] == "failed" and row["message"] == "Interrupted: daemon restarted"
