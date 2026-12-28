"""Re-attaching to a llama-server that survived a daemon restart."""

import asyncio
import json
import os
import shutil
import signal
import socket
import subprocess
import sys
import time
from pathlib import Path

import pytest
from aiohttp import web
from aiohttp.test_utils import TestClient, TestServer

from astra_daemon.app import AstraApp
from astra_daemon.llama import LlamaController
from astra_daemon.procfs import ProcTable, cmdline_fingerprint, is_llama_server

pytestmark = pytest.mark.skipif(not Path("/proc/self/cmdline").exists(), reason="requires /proc")

FAKE_SERVER = r'''
import http.server, os, signal, sys, time
ignore_term = os.environ.get("FAKE_IGNORE_TERM") == "1"
if ignore_term:
    signal.signal(signal.SIGTERM, signal.SIG_IGN)
class H(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        self.send_response(200)
        self.end_headers()
        self.wfile.write(b'{"status":"ok"}')
    def log_message(self, *a):
        pass
http.server.HTTPServer(("127.0.0.1", int(sys.argv[sys.argv.index("--port") + 1])), H).serve_forever()
'''


def free_port():
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


def port_open(port):
    with socket.socket() as s:
        s.settimeout(0.5)
        return s.connect_ex(("127.0.0.1", port)) == 0


class FakeLlama:
    """A real process whose argv[0] is 'llama-server' and which serves /health."""

    def __init__(self, tmp_path: Path, port: int, ignore_term: bool = False, name: str = "llama-server"):
        self.port = port
        bindir = tmp_path / "bin"
        bindir.mkdir(exist_ok=True)
        binary = bindir / name
        if not binary.exists():
            shutil.copy(sys.executable, binary)
        script = tmp_path / "fake_llama.py"
        script.write_text(FAKE_SERVER)
        env = dict(os.environ, FAKE_IGNORE_TERM="1" if ignore_term else "0")
        model = tmp_path / "model.gguf"
        model.write_bytes(b"GGUF")
        self.model = str(model)
        self.proc = subprocess.Popen(
            [str(binary), str(script), "--port", str(port), "-m", self.model],
            env=env,
            start_new_session=True,
        )
        deadline = time.time() + 10
        while not port_open(port):
            assert time.time() < deadline, "fake llama-server did not start"
            time.sleep(0.05)

    @property
    def pid(self):
        return self.proc.pid

    def alive(self):
        return self.proc.poll() is None

    def close(self):
        if self.proc.poll() is None:
            try:
                os.killpg(self.pid, signal.SIGKILL)
            except ProcessLookupError:
                pass
        self.proc.wait()


class Reaper:
    """Reap orphaned children adopted by this process (as init would on the tablet)."""

    def __enter__(self):
        self.procs = []
        return self

    def __exit__(self, *exc):
        for p in self.procs:
            p.close()


FAKES: list[FakeLlama] = []


@pytest.fixture(autouse=True)
def _cleanup_fakes():
    yield
    while FAKES:
        FAKES.pop().close()


def spawn(tmp_path, port, **kw):
    fake = FakeLlama(tmp_path, port, **kw)
    FAKES.append(fake)
    return fake


def configure(cfg, port):
    cfg.llama_server_url = f"http://127.0.0.1:{port}"
    return cfg


def write_state(cfg, pid, port, **extra):
    info = ProcTable().info(pid)
    data = {
        "pid": pid,
        "port": port,
        "model": extra.pop("model", None),
        "cmdline": info.cmdline if info else [],
        "cmdline_fingerprint": cmdline_fingerprint(info.cmdline) if info else None,
        "proc_starttime": info.starttime if info else None,
        "start_time": time.time(),
    }
    data.update(extra)
    path = cfg.astra_home / "state" / "llama-server.json"
    path.write_text(json.dumps(data))
    return path


def test_cmdline_detection():
    assert is_llama_server(["/data/data/com.termux/files/home/.astra-agent-stack/bin/llama-server", "--port", "8080"])
    assert not is_llama_server(["bash", "/x/termux/run-llama-server.sh", "--model", "m"])
    assert not is_llama_server(["python3", "-m", "astra_daemon"])
    assert not is_llama_server([])


def test_proc_table_finds_listener_on_real_proc(cfg, tmp_path):
    port = free_port()
    fake = spawn(tmp_path, port)
    table = ProcTable()
    assert fake.pid in table.listeners(port)
    info = table.find_llama_on_port(port)
    assert info is not None and info.pid == fake.pid and info.starttime


async def test_reattach_from_state_file(cfg, tmp_path):
    port = free_port()
    configure(cfg, port)
    fake = spawn(tmp_path, port)
    write_state(cfg, fake.pid, port, model=fake.model, backend="cpu")
    llama = LlamaController(cfg)
    assert await llama.reattach() == "attached"
    status = await llama.status()
    assert status["pid"] == fake.pid
    assert status["running"] and status["healthy"]
    assert status["attachment"] == "attached" and status["attached"] and not status["adopted"]
    assert status["model"] == fake.model


async def test_adopt_via_health_and_proc_scan_without_state(cfg, tmp_path):
    port = free_port()
    configure(cfg, port)
    fake = spawn(tmp_path, port)
    llama = LlamaController(cfg)
    assert await llama.reattach() == "adopted"
    status = await llama.status()
    assert status["pid"] == fake.pid and status["adopted"] and not status["attached"]
    saved = json.loads((cfg.astra_home / "state" / "llama-server.json").read_text())
    assert saved["pid"] == fake.pid and saved["port"] == port
    assert saved["cmdline_fingerprint"] and saved["proc_starttime"] and saved["start_time"]


async def test_pid_reuse_is_rejected_and_stale_state_removed(cfg, tmp_path):
    port = free_port()
    configure(cfg, port)
    # Saved pid now belongs to a process that is not llama-server.
    other = subprocess.Popen(["sleep", "30"], start_new_session=True)
    try:
        path = write_state(cfg, other.pid, port)
        llama = LlamaController(cfg)
        assert await llama.reattach() is None
        assert not path.exists()
        assert llama.state.pid is None and llama.state.attachment is None
    finally:
        other.kill()
        other.wait()


async def test_pid_reuse_by_another_llama_detected_via_starttime(cfg, tmp_path):
    port = free_port()
    configure(cfg, port)
    fake = spawn(tmp_path, port)
    # Same pid, llama-server cmdline, but a different kernel start time: reused pid.
    write_state(cfg, fake.pid, port, proc_starttime="1")
    llama = LlamaController(cfg)
    # The stale record is dropped, but the live server is still adopted by the port scan.
    assert await llama.reattach() == "adopted"
    assert llama.state.pid == fake.pid


async def test_dead_pid_state_is_cleaned(cfg, tmp_path):
    port = free_port()
    configure(cfg, port)
    dead = subprocess.Popen(["true"])
    dead.wait()
    path = cfg.astra_home / "state" / "llama-server.json"
    path.write_text(json.dumps({"pid": dead.pid, "port": port}))
    llama = LlamaController(cfg)
    assert await llama.reattach() is None
    assert not path.exists()


async def test_corrupt_state_is_cleaned(cfg):
    path = cfg.astra_home / "state" / "llama-server.json"
    path.write_text("{not json")
    llama = LlamaController(cfg)
    assert await llama.reattach() is None
    assert not path.exists()


async def test_no_adoption_when_health_does_not_answer(cfg, tmp_path):
    port = free_port()
    configure(cfg, port)
    llama = LlamaController(cfg)
    assert await llama.reattach() is None
    status = await llama.status()
    assert not status["running"] and status["pid"] is None


async def test_stop_terminates_adopted_process(cfg, tmp_path):
    port = free_port()
    configure(cfg, port)
    fake = spawn(tmp_path, port)
    llama = LlamaController(cfg)
    assert await llama.reattach() == "adopted"
    await llama.stop()
    fake.proc.wait(timeout=5)
    assert not fake.alive()
    assert not port_open(port)
    assert llama.state.pid is None and llama.state.attachment is None
    assert not (cfg.astra_home / "state" / "llama-server.json").exists()


async def test_stop_escalates_to_sigkill(cfg, tmp_path):
    port = free_port()
    configure(cfg, port)
    fake = spawn(tmp_path, port, ignore_term=True)
    llama = LlamaController(cfg)
    llama.stop_timeout = 0.5
    assert await llama.reattach() == "adopted"
    start = time.monotonic()
    await llama.stop()
    fake.proc.wait(timeout=5)
    assert time.monotonic() - start >= 0.5
    assert not fake.alive() and not port_open(port)


async def test_attached_process_exit_is_noticed(cfg, tmp_path):
    port = free_port()
    configure(cfg, port)
    fake = spawn(tmp_path, port)
    write_state(cfg, fake.pid, port)
    llama = LlamaController(cfg)
    assert await llama.reattach() == "attached"
    fake.close()
    status = await llama.status()
    assert status["pid"] is None and not status["running"]
    assert not (cfg.astra_home / "state" / "llama-server.json").exists()


async def test_fake_proc_root_is_injectable(cfg, tmp_path):
    """Use a fake /proc tree to drive the pid-reuse guard without real processes."""
    proc = tmp_path / "proc"
    (proc / "net").mkdir(parents=True)
    (proc / "net" / "tcp").write_text("  sl  local_address rem_address   st ... inode\n")
    pid_dir = proc / "4242"
    (pid_dir / "fd").mkdir(parents=True)
    (pid_dir / "cmdline").write_bytes(b"/usr/bin/llama-server\0--port\0" + b"8080\0-m\0/m.gguf\0")
    stat = "4242 (llama-server) S 1 4242 4242 0 -1 0 0 0 0 0 0 0 0 0 20 0 1 0 777888 0 0\n"
    (pid_dir / "stat").write_text(stat)
    cfg.llama_server_url = "http://127.0.0.1:9"  # nothing answers /health here
    path = cfg.astra_home / "state" / "llama-server.json"
    path.write_text(json.dumps({"pid": 4242, "port": 8080, "proc_starttime": "777888"}))
    llama = LlamaController(cfg)
    llama.procs = ProcTable(proc)
    assert await llama.reattach() == "attached"
    assert llama.state.pid == 4242 and llama.state.model == "/m.gguf"

    # Simulate pid reuse: same pid, different start time, and no health -> stale.
    llama2 = LlamaController(cfg)
    llama2.procs = ProcTable(proc)
    (pid_dir / "stat").write_text(stat.replace("777888", "999999"))
    path.write_text(json.dumps({"pid": 4242, "port": 8080, "proc_starttime": "777888"}))
    assert await llama2.reattach() is None
    assert not path.exists()


async def test_daemon_start_reattaches_and_api_reports_and_stops(cfg, tmp_path):
    port = free_port()
    configure(cfg, port)
    fake = spawn(tmp_path, port)
    app = AstraApp(cfg)
    server = TestServer(app.create_app())
    await server.start_server()
    client = TestClient(server)
    await client.start_server()
    try:
        health = await (await client.get("/api/health")).json()
        assert health["llama_server"]["pid"] == fake.pid
        assert health["llama_server"]["adopted"] is True
        status = await (await client.get("/api/status")).json()
        assert status["llama_server"]["pid"] == fake.pid
        assert status["llama_server"]["attachment"] == "adopted"
    finally:
        await client.close()
        await server.close()
    # Graceful daemon shutdown leaves llama-server running (re-attachable).
    time.sleep(0.3)
    assert fake.alive()
    assert port_open(port)
    assert (cfg.astra_home / "state" / "llama-server.json").exists()


async def test_api_stop_and_restart_control_adopted_server(cfg, tmp_path):
    port = free_port()
    configure(cfg, port)
    fake = spawn(tmp_path, port)
    app = AstraApp(cfg)
    server = TestServer(app.create_app())
    await server.start_server()
    client = TestClient(server)
    await client.start_server()
    try:
        assert app.llama.state.pid == fake.pid and app.llama.state.adopted
        resp = await client.post("/api/server/stop")
        assert resp.status == 200
        fake.proc.wait(timeout=5)
        assert not fake.alive() and not port_open(port)
        status = await (await client.get("/api/status")).json()
        assert status["llama_server"]["pid"] is None
        assert status["llama_server"]["attachment"] is None
    finally:
        await client.close()
        await server.close()


async def test_restart_endpoint_replaces_adopted_server(cfg, tmp_path, monkeypatch):
    port = free_port()
    configure(cfg, port)
    fake = spawn(tmp_path, port)
    llama = LlamaController(cfg)
    assert await llama.reattach() == "adopted"
    # start() stops the current server first; make sure the adopted one is stopped
    # before the model check fails (no model file needed for this assertion).
    model = tmp_path / "model.gguf"
    launched = {}

    async def fake_exec(*cmd, **kwargs):
        launched["cmd"] = cmd
        launched["old_alive"] = fake.alive()
        raise RuntimeError("stop before launch")

    monkeypatch.setattr(asyncio, "create_subprocess_exec", fake_exec)
    monkeypatch.setattr(llama, "_run_script", lambda: tmp_path / "no-script.sh")
    monkeypatch.setenv("LLAMA_SERVER_BIN", str(tmp_path / "bin" / "llama-server"))
    with pytest.raises(RuntimeError):
        await llama.start(str(model))
    assert launched["old_alive"] is False, "adopted server must be stopped before relaunch"
    fake.proc.wait(timeout=5)
    assert not fake.alive() and not port_open(port)
