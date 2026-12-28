"""Tests for termux/sync-daemon-sources.sh (daemon sources installed by the APK)."""

import os
import shutil
import subprocess
import tarfile
from pathlib import Path

import pytest

ROOT = Path(__file__).resolve().parents[2]
SCRIPT = ROOT / "termux" / "sync-daemon-sources.sh"
pytestmark = pytest.mark.skipif(
    not shutil.which("bash") or not shutil.which("tmux") or not shutil.which("curl"),
    reason="requires bash, tmux and curl",
)


def make_sources(tmp_path, version):
    src = tmp_path / f"src-{version}"
    (src / "daemon" / "astra_daemon").mkdir(parents=True)
    (src / "termux").mkdir()
    (src / "daemon" / "astra_daemon" / "__init__.py").write_text(f'__version__ = "{version}"\n')
    (src / "daemon" / "astra_daemon" / "__main__.py").write_text(
        "import json, os\n"
        "from http.server import BaseHTTPRequestHandler, HTTPServer\n"
        "from astra_daemon import __version__\n"
        "class H(BaseHTTPRequestHandler):\n"
        "    def do_GET(self):\n"
        "        body = json.dumps({'status': 'ok', 'version': __version__}).encode()\n"
        "        self.send_response(200)\n"
        "        self.send_header('Content-Type', 'application/json')\n"
        "        self.end_headers()\n"
        "        self.wfile.write(body)\n"
        "    def log_message(self, *a):\n"
        "        pass\n"
        "HTTPServer(('127.0.0.1', int(os.environ.get('ASTRA_TEST_PORT', '8765'))), H).serve_forever()\n"
    )
    (src / "daemon" / "pyproject.toml").write_text(f'version = "{version}"\n')
    (src / "daemon" / "README.md").write_text("readme\n")
    (src / "termux" / "bootstrap.sh").write_text("#!/usr/bin/env bash\n")
    (src / "marker.txt").write_text(version)
    tar = tmp_path / f"repo-{version}.tar.gz"
    with tarfile.open(tar, "w:gz") as tf:
        for rel in ["daemon/astra_daemon/__init__.py", "daemon/astra_daemon/__main__.py",
                    "daemon/pyproject.toml", "daemon/README.md", "termux/bootstrap.sh", "marker.txt"]:
            tf.add(src / rel, arcname=rel)
    return tar


def free_port():
    import socket

    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


def run_sync(home, tar, expected=None, port=8765):
    env = {k: v for k, v in os.environ.items() if k != "TMUX"}
    env.update(TMUX_TMPDIR=str(home.parent), HOME=str(home), ASTRA_HOME=str(home / ".astra-agent-stack"),
               ASTRA_HEALTH_URL=f"http://127.0.0.1:{port}/api/health", ASTRA_TEST_PORT=str(port))
    args = ["bash", str(SCRIPT), str(tar)] + ([expected] if expected else [])
    return subprocess.run(args, env=env, capture_output=True, text=True, timeout=120)


def install_old(home, version):
    repo = home / ".astra-agent-stack" / "repo"
    (repo / "daemon" / "astra_daemon").mkdir(parents=True)
    (repo / "daemon" / "astra_daemon" / "__init__.py").write_text(f'__version__ = "{version}"\n')
    (repo / "stale.txt").write_text("stale")
    return repo


def tmux_cleanup(home):
    # The sync script runs tmux on an isolated server (TMUX_TMPDIR=tmp_path).
    # Kill that whole server; without TMUX_TMPDIR this would target the default
    # server and leave the isolated one (and its daemon) running.
    env = {k: v for k, v in os.environ.items() if k != "TMUX"}
    env["TMUX_TMPDIR"] = str(home.parent)
    subprocess.run(["tmux", "kill-server"], env=env, capture_output=True)


@pytest.fixture(autouse=True)
def isolated_tmux_cleanup(tmp_path):
    """Tear down any tmux server a test started under its own TMUX_TMPDIR."""
    yield
    tmux_cleanup(tmp_path / "home")


def test_sync_installs_backs_up_and_restarts(tmp_path):
    port = free_port()
    home = tmp_path / "home"
    home.mkdir()
    repo = install_old(home, "1.3.0")
    tar = make_sources(tmp_path, "1.4.0")
    try:
        res = run_sync(home, tar, "1.4.0", port)
        assert res.returncode == 0, res.stdout + res.stderr
        assert "ASTRA_SYNC_OK|1.4.0" in res.stdout
        assert (repo / "marker.txt").read_text() == "1.4.0"
        assert not (repo / "stale.txt").exists()
        backups = list((home / ".astra-agent-stack" / "repo-backups").iterdir())
        assert len(backups) == 1
        assert (backups[0] / "stale.txt").exists()
        health = subprocess.run(
            ["curl", "-fsS", f"http://127.0.0.1:{port}/api/health"], capture_output=True, text=True
        )
        assert '"1.4.0"' in health.stdout

        # Two more installs keep only the last two backups.
        for _ in range(2):
            res = run_sync(home, tar, "1.4.0", port)
            assert res.returncode == 0, res.stdout + res.stderr
        backups = list((home / ".astra-agent-stack" / "repo-backups").iterdir())
        assert len(backups) == 2
    finally:
        tmux_cleanup(home)


def test_sync_rejects_version_mismatch_without_touching_repo(tmp_path):
    home = tmp_path / "home"
    home.mkdir()
    repo = install_old(home, "1.3.0")
    tar = make_sources(tmp_path, "1.4.0")
    res = run_sync(home, tar, "1.5.0", free_port())
    assert res.returncode != 0
    assert "ASTRA_SYNC_FAIL" in res.stdout
    assert (repo / "stale.txt").exists()
    assert not (home / ".astra-agent-stack" / "repo-backups").exists()


def test_sync_rejects_missing_tarball(tmp_path):
    res = run_sync(tmp_path, tmp_path / "nope.tar.gz")
    assert res.returncode != 0
    assert "ASTRA_SYNC_FAIL|tarball not found" in res.stdout
