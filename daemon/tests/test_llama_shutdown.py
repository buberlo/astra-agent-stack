"""Daemon shutdown leaves llama-server running unless explicitly told otherwise."""

import asyncio
import json
import os
import signal
import subprocess
import sys
import time
from pathlib import Path

import pytest
from aiohttp.test_utils import TestClient, TestServer

from astra_daemon.app import AstraApp
from astra_daemon.config import DaemonConfig
from astra_daemon.llama import LlamaController

from test_llama_reattach import FAKE_SERVER, configure, free_port, port_open, spawn, write_state

FAKES: list = []


@pytest.fixture(autouse=True)
def _cleanup_fakes():
    # spawn() registers fakes in test_llama_reattach.FAKES, whose autouse
    # cleanup fixture only runs for that module.
    import test_llama_reattach

    start = len(test_llama_reattach.FAKES)
    yield
    while len(test_llama_reattach.FAKES) > start:
        test_llama_reattach.FAKES.pop().close()
    while FAKES:
        FAKES.pop()

pytestmark = pytest.mark.skipif(not Path("/proc/self/cmdline").exists(), reason="requires /proc")

ROOT = Path(__file__).resolve().parents[2]
STATE = Path("state") / "llama-server.json"


async def serve(cfg):
    app = AstraApp(cfg)
    server = TestServer(app.create_app())
    await server.start_server()
    client = TestClient(server)
    await client.start_server()
    return app, server, client


async def close(server, client):
    await client.close()
    await server.close()


async def test_graceful_shutdown_leaves_attached_server_and_next_daemon_attaches(cfg, tmp_path):
    port = free_port()
    configure(cfg, port)
    fake = spawn(tmp_path, port)
    write_state(cfg, fake.pid, port, model=fake.model)
    app, server, client = await serve(cfg)
    assert app.llama.state.attachment == "attached"
    await close(server, client)
    time.sleep(0.3)
    assert fake.alive() and port_open(port)
    saved = json.loads((cfg.astra_home / STATE).read_text())
    assert saved["pid"] == fake.pid

    app2, server2, client2 = await serve(cfg)
    try:
        status = await (await client2.get("/api/status")).json()
        assert status["llama_server"]["pid"] == fake.pid
        assert status["llama_server"]["attachment"] == "attached"
    finally:
        await close(server2, client2)
    assert fake.alive()


async def test_graceful_shutdown_leaves_adopted_server(cfg, tmp_path):
    port = free_port()
    configure(cfg, port)
    fake = spawn(tmp_path, port)
    app, server, client = await serve(cfg)
    assert app.llama.state.adopted
    await close(server, client)
    time.sleep(0.3)
    assert fake.alive() and port_open(port)
    assert json.loads((cfg.astra_home / STATE).read_text())["pid"] == fake.pid


async def test_graceful_shutdown_leaves_owned_server(cfg, tmp_path, monkeypatch):
    port = free_port()
    configure(cfg, port)
    binary = tmp_path / "bin" / "llama-server"
    binary.parent.mkdir()
    import shutil

    shutil.copy(sys.executable, binary)
    script = tmp_path / "fake_llama.py"
    script.write_text(FAKE_SERVER)
    model = tmp_path / "model.gguf"
    model.write_bytes(b"GGUF")
    monkeypatch.setenv("LLAMA_SERVER_BIN", str(binary))
    llama = LlamaController(cfg)
    monkeypatch.setattr(llama, "_run_script", lambda: tmp_path / "missing.sh")
    # Launch the fake server the way the daemon launches llama-server.
    real_exec = asyncio.create_subprocess_exec

    async def fake_exec(*cmd, **kwargs):
        return await real_exec(str(binary), str(script), "--port", str(port), "-m", str(model), **kwargs)

    monkeypatch.setattr(asyncio, "create_subprocess_exec", fake_exec)
    state = await llama.start(str(model))
    pid = state.pid
    assert state.attachment == "owned"
    deadline = time.time() + 10
    while not port_open(port):
        assert time.time() < deadline
        await asyncio.sleep(0.05)
    try:
        assert await llama.shutdown() == pid
        await asyncio.sleep(0.3)
        os.kill(pid, 0)  # still alive
        assert port_open(port)
        assert json.loads((cfg.astra_home / STATE).read_text())["pid"] == pid
        fresh = LlamaController(cfg)
        assert await fresh.reattach() == "attached"
        assert fresh.state.pid == pid
    finally:
        try:
            os.killpg(pid, signal.SIGKILL)
        except ProcessLookupError:
            pass
        if llama._proc is not None:
            await llama._proc.wait()


async def test_config_opt_in_stops_server_on_shutdown(cfg, tmp_path):
    port = free_port()
    configure(cfg, port)
    cfg.stop_llama_on_exit = True
    fake = spawn(tmp_path, port)
    app, server, client = await serve(cfg)
    assert app.llama.state.pid == fake.pid
    await close(server, client)
    fake.proc.wait(timeout=5)
    assert not fake.alive() and not port_open(port)
    assert not (cfg.astra_home / STATE).exists()


@pytest.mark.parametrize(
    ("env", "config_value", "expected"),
    [
        (None, None, False),
        (None, True, True),
        ("1", None, True),
        ("true", False, True),
        ("0", True, False),
        (None, False, False),
    ],
)
def test_stop_llama_on_exit_config(tmp_path, monkeypatch, env, config_value, expected):
    home = tmp_path / "home"
    (home / "config").mkdir(parents=True)
    data = {} if config_value is None else {"stop_llama_on_exit": config_value}
    (home / "config" / "daemon.json").write_text(json.dumps(data))
    monkeypatch.setenv("ASTRA_HOME", str(home))
    monkeypatch.delenv("ASTRA_STOP_LLAMA_ON_EXIT", raising=False)
    if env is not None:
        monkeypatch.setenv("ASTRA_STOP_LLAMA_ON_EXIT", env)
    assert DaemonConfig.load().stop_llama_on_exit is expected


async def test_api_stop_still_stops_server(cfg, tmp_path):
    port = free_port()
    configure(cfg, port)
    fake = spawn(tmp_path, port)
    app, server, client = await serve(cfg)
    try:
        assert (await client.post("/api/server/stop")).status == 200
        fake.proc.wait(timeout=5)
        assert not fake.alive()
    finally:
        await close(server, client)


async def test_stop_all_stops_llama_and_requests_daemon_exit(cfg, tmp_path):
    port = free_port()
    configure(cfg, port)
    fake = spawn(tmp_path, port)
    app, server, client = await serve(cfg)
    exits = []
    app.request_daemon_exit = lambda: exits.append(True)
    try:
        resp = await client.post("/api/daemon/stop-all")
        assert resp.status == 200
        body = await resp.json()
        assert body["ok"] and body["llama_stopped"] and body["daemon_stopping"]
        fake.proc.wait(timeout=5)
        assert not fake.alive() and not port_open(port)
        await asyncio.sleep(0.4)
        assert exits == [True]
    finally:
        await close(server, client)


def _wait_health(url, proc, timeout=20):
    import urllib.request

    deadline = time.time() + timeout
    while time.time() < deadline:
        if proc.poll() is not None:
            return None
        try:
            with urllib.request.urlopen(url, timeout=1) as resp:
                return json.loads(resp.read())
        except OSError:
            time.sleep(0.1)
    return None


def _post(url):
    import urllib.request

    req = urllib.request.Request(url, data=b"{}", method="POST")
    with urllib.request.urlopen(req, timeout=5) as resp:
        return json.loads(resp.read())


@pytest.mark.parametrize("mode", ["sigterm", "stop-all"])
def test_real_daemon_process_sigterm_and_stop_all(cfg, tmp_path, mode):
    """Run the daemon as a real process: SIGTERM keeps llama-server, stop-all ends both."""
    port = free_port()
    daemon_port = free_port()
    fake = spawn(tmp_path, port)
    write_state(cfg, fake.pid, port, model=fake.model)
    (cfg.astra_home / "config").mkdir(parents=True, exist_ok=True)
    (cfg.astra_home / "config" / "daemon.json").write_text(
        json.dumps({"port": daemon_port, "llama_server_url": f"http://127.0.0.1:{port}"})
    )
    env = dict(os.environ, ASTRA_HOME=str(cfg.astra_home), PYTHONPATH=str(ROOT / "daemon"))
    env.pop("ASTRA_STOP_LLAMA_ON_EXIT", None)
    health = f"http://127.0.0.1:{daemon_port}/api/health"

    def start():
        return subprocess.Popen(
            [sys.executable, "-m", "astra_daemon"], env=env, cwd=tmp_path, start_new_session=True
        )

    proc = start()
    try:
        h = _wait_health(health, proc)
        assert h is not None and h["llama_server"]["pid"] == fake.pid
        assert h["llama_server"]["attachment"] == "attached"
        if mode == "sigterm":
            proc.send_signal(signal.SIGTERM)
            assert proc.wait(timeout=15) == 0
            time.sleep(0.3)
            assert fake.alive() and port_open(port)
            proc = start()
            h = _wait_health(health, proc)
            assert h is not None and h["llama_server"]["pid"] == fake.pid
            assert h["llama_server"]["attachment"] == "attached"
            proc.send_signal(signal.SIGINT)
            assert proc.wait(timeout=15) == 0
            time.sleep(0.3)
            assert fake.alive() and port_open(port)
        else:
            body = _post(f"http://127.0.0.1:{daemon_port}/api/daemon/stop-all")
            assert body["ok"]
            proc.wait(timeout=15)
            fake.proc.wait(timeout=5)
            assert not fake.alive() and not port_open(port)
            assert not (cfg.astra_home / STATE).exists()
    finally:
        if proc.poll() is None:
            proc.kill()
        proc.wait()


def alive(pid):
    try:
        os.kill(pid, 0)
    except ProcessLookupError:
        return False
    stat = Path(f"/proc/{pid}/stat")
    try:
        return stat.read_text().rsplit(")", 1)[1].split()[0] != "Z"
    except OSError:
        return False


def kill_pid(pid):
    try:
        os.killpg(pid, signal.SIGKILL)
    except (ProcessLookupError, PermissionError):
        try:
            os.kill(pid, signal.SIGKILL)
        except ProcessLookupError:
            pass


def install_fake_llama_binary(home: Path, tmp_path: Path) -> None:
    """Install a fake llama-server (python http server) as $ASTRA_HOME/bin/llama-server."""
    bindir = home / "bin"
    bindir.mkdir(parents=True, exist_ok=True)
    script = tmp_path / "fake_llama.py"
    script.write_text(FAKE_SERVER)
    wrapper = bindir / "llama-server"
    wrapper.write_text(f'#!/usr/bin/env bash\nexec -a llama-server "{sys.executable}" "{script}" "$@"\n')
    wrapper.chmod(0o755)


def test_real_daemon_sigterm_leaves_owned_server(cfg, tmp_path):
    """A llama-server started by the daemon itself survives a graceful SIGTERM."""
    import urllib.request

    port = free_port()
    daemon_port = free_port()
    install_fake_llama_binary(cfg.astra_home, tmp_path)
    model = tmp_path / "model.gguf"
    model.write_bytes(b"GGUF")
    (cfg.astra_home / "config").mkdir(parents=True, exist_ok=True)
    (cfg.astra_home / "config" / "daemon.json").write_text(
        json.dumps({"port": daemon_port, "llama_server_url": f"http://127.0.0.1:{port}"})
    )
    env = dict(os.environ, ASTRA_HOME=str(cfg.astra_home), PYTHONPATH=str(ROOT / "daemon"))
    env.pop("ASTRA_STOP_LLAMA_ON_EXIT", None)
    env.pop("LLAMA_SERVER_BIN", None)
    proc = subprocess.Popen(
        [sys.executable, "-m", "astra_daemon"], env=env, cwd=tmp_path, start_new_session=True
    )
    llama_pid = None
    try:
        assert _wait_health(f"http://127.0.0.1:{daemon_port}/api/health", proc) is not None
        req = urllib.request.Request(
            f"http://127.0.0.1:{daemon_port}/api/server/start",
            data=json.dumps({"model": str(model), "backend": "cpu"}).encode(),
            headers={"Content-Type": "application/json"},
            method="POST",
        )
        with urllib.request.urlopen(req, timeout=20) as resp:
            state = json.loads(resp.read())["state"]
        llama_pid = state["pid"]
        assert state["attachment"] == "owned"
        deadline = time.time() + 10
        while not port_open(port):
            assert time.time() < deadline, "fake llama-server did not listen"
            time.sleep(0.05)
        proc.send_signal(signal.SIGTERM)
        assert proc.wait(timeout=15) == 0
        time.sleep(0.5)
        assert alive(llama_pid), "owned llama-server was killed by daemon exit"
        assert port_open(port)
        assert json.loads((cfg.astra_home / STATE).read_text())["pid"] == llama_pid

        proc = subprocess.Popen(
            [sys.executable, "-m", "astra_daemon"], env=env, cwd=tmp_path, start_new_session=True
        )
        h = _wait_health(f"http://127.0.0.1:{daemon_port}/api/health", proc)
        assert h is not None and h["llama_server"]["pid"] == llama_pid
        assert h["llama_server"]["attachment"] == "attached"
        # stop-all ends the re-attached server and the daemon.
        assert _post(f"http://127.0.0.1:{daemon_port}/api/daemon/stop-all")["ok"]
        proc.wait(timeout=15)
        deadline = time.time() + 5
        while alive(llama_pid) and time.time() < deadline:
            time.sleep(0.05)
        assert not alive(llama_pid) and not port_open(port)
    finally:
        if proc.poll() is None:
            proc.kill()
        proc.wait()
        if llama_pid is not None:
            kill_pid(llama_pid)


async def test_stop_all_discovers_untracked_server_and_blocks_restart(cfg, tmp_path):
    port = free_port()
    configure(cfg, port)
    app, server, client = await serve(cfg)
    exits = []
    app.request_daemon_exit = lambda: exits.append(True)
    try:
        # Started outside the daemon after startup; no status poll yet.
        fake = spawn(tmp_path, port)
        assert app.llama.state.pid is None
        assert (await client.post("/api/daemon/stop-all")).status == 200
        fake.proc.wait(timeout=5)
        assert not fake.alive()
        assert app.stop_all_requested
        # A start racing with the shutdown is rejected.
        resp = await client.post("/api/server/start", json={"model": fake.model})
        assert resp.status == 409
        assert (await client.post("/api/daemon/stop-all")).status == 200
        await asyncio.sleep(0.4)
        assert exits == [True]
    finally:
        await close(server, client)
