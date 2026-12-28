from __future__ import annotations

"""Single-instance guard: one daemon per state directory.

A second daemon (a duplicate tmux start, a RUN_COMMAND from the app while one is
already up) must not run startup recovery, which marks the live daemon's jobs
failed and would reap nothing but still race it for the SQLite state.
"""

import fcntl
import os
import time
from pathlib import Path


class DaemonAlreadyRunning(RuntimeError):
    def __init__(self, path: Path, holder: str) -> None:
        super().__init__(f"Another astra daemon is already running (pid {holder or 'unknown'}, lock {path})")
        self.holder = holder


def acquire_singleton_lock(path: Path, wait: float = 10.0) -> int:
    """Take an exclusive flock on *path* and return the open fd (keep it for the process lifetime).

    Waits up to *wait* seconds so a restart overlapping the old process' exit still succeeds;
    the kernel drops the lock as soon as the holder dies, even on SIGKILL.
    """
    path.parent.mkdir(parents=True, exist_ok=True)
    fd = os.open(path, os.O_RDWR | os.O_CREAT | os.O_CLOEXEC, 0o600)
    deadline = time.monotonic() + wait
    while True:
        try:
            fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
            break
        except BlockingIOError:
            if time.monotonic() >= deadline:
                try:
                    holder = os.pread(fd, 32, 0).decode(errors="replace").strip()
                finally:
                    os.close(fd)
                raise DaemonAlreadyRunning(path, holder) from None
            time.sleep(0.2)
    os.ftruncate(fd, 0)
    os.pwrite(fd, f"{os.getpid()}\n".encode(), 0)
    return fd
