from __future__ import annotations

import os

import pytest

from astra_daemon import app as app_module
from astra_daemon.lock import DaemonAlreadyRunning, acquire_singleton_lock


def test_second_instance_is_refused_until_the_first_releases(tmp_path):
    path = tmp_path / "state" / "daemon.lock"
    first = acquire_singleton_lock(path, wait=0)
    assert path.read_text().strip() == str(os.getpid())
    with pytest.raises(DaemonAlreadyRunning) as err:
        acquire_singleton_lock(path, wait=0.3)
    assert err.value.holder == str(os.getpid())
    os.close(first)
    second = acquire_singleton_lock(path, wait=0)
    os.close(second)


def test_run_server_exits_before_touching_state_when_locked(cfg, monkeypatch):
    held = acquire_singleton_lock(cfg.db_path.parent / "daemon.lock", wait=0)
    monkeypatch.setattr(app_module, "LOCK_WAIT_SECONDS", 0.2)

    def boom(*_a, **_k):
        raise AssertionError("must not construct the app")

    monkeypatch.setattr(app_module, "AstraApp", boom)
    try:
        with pytest.raises(SystemExit) as exc:
            app_module.run_server(cfg)
        assert exc.value.code == 1
    finally:
        os.close(held)
