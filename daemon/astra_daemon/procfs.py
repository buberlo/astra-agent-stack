from __future__ import annotations

"""Process inspection helpers used to re-attach to a surviving llama-server.

Everything reads from a configurable proc root (default ``/proc``) so tests can
point it at a fake /proc tree. Android/Termux and Linux expose the same layout.
"""

import hashlib
import os
from dataclasses import dataclass
from pathlib import Path
from urllib.parse import urlparse

TCP_LISTEN = "0A"


@dataclass
class ProcInfo:
    pid: int
    cmdline: list[str]
    starttime: str | None
    state: str | None


def cmdline_fingerprint(cmdline: list[str]) -> str:
    joined = b"\0".join(a.encode("utf-8", "surrogateescape") for a in cmdline)
    return hashlib.sha256(joined).hexdigest()


def is_llama_server(cmdline: list[str]) -> bool:
    """True if argv[0] is llama-server (or a thin wrapper exec'ing it)."""
    if not cmdline:
        return False
    names = [os.path.basename(cmdline[0])]
    if names[0] in ("bash", "sh", "env") and len(cmdline) > 1:
        names.append(os.path.basename(cmdline[1]))
    return "llama-server" in names and "--embedding" not in cmdline


def _arg_value(cmdline: list[str], names: tuple[str, ...]) -> str | None:
    for i, arg in enumerate(cmdline):
        if arg in names and i + 1 < len(cmdline):
            return cmdline[i + 1]
        for name in names:
            if arg.startswith(name + "="):
                return arg.split("=", 1)[1]
    return None


def cmdline_port(cmdline: list[str]) -> int | None:
    value = _arg_value(cmdline, ("--port",))
    try:
        return int(value) if value is not None else None
    except ValueError:
        return None


def cmdline_model(cmdline: list[str]) -> str | None:
    return _arg_value(cmdline, ("-m", "--model"))


class ProcTable:
    def __init__(self, proc_root: str | os.PathLike[str] = "/proc") -> None:
        self.root = Path(proc_root)

    def pids(self) -> list[int]:
        try:
            return sorted(int(p.name) for p in self.root.iterdir() if p.name.isdigit())
        except OSError:
            return []

    def cmdline(self, pid: int) -> list[str] | None:
        try:
            raw = (self.root / str(pid) / "cmdline").read_bytes()
        except OSError:
            return None
        if not raw:
            return []
        return [a.decode("utf-8", "surrogateescape") for a in raw.rstrip(b"\0").split(b"\0")]

    def stat_fields(self, pid: int) -> tuple[str | None, str | None]:
        """Return (state, starttime) from /proc/<pid>/stat."""
        try:
            raw = (self.root / str(pid) / "stat").read_text(errors="replace")
        except OSError:
            return None, None
        end = raw.rfind(")")
        if end < 0:
            return None, None
        fields = raw[end + 2 :].split()
        # fields[0] is field 3 (state); starttime is field 22 -> index 19.
        state = fields[0] if fields else None
        starttime = fields[19] if len(fields) > 19 else None
        return state, starttime

    def environ(self, pid: int) -> dict[str, str] | None:
        """Environment of *pid*; None when unreadable (other uid, gone, zombie)."""
        try:
            raw = (self.root / str(pid) / "environ").read_bytes()
        except OSError:
            return None
        env = {}
        for item in raw.split(b"\0"):
            key, sep, value = item.partition(b"=")
            if sep:
                env[key.decode("utf-8", "surrogateescape")] = value.decode("utf-8", "surrogateescape")
        return env

    def info(self, pid: int) -> ProcInfo | None:
        cmdline = self.cmdline(pid)
        if cmdline is None:
            return None
        state, starttime = self.stat_fields(pid)
        if state == "Z":
            return None
        return ProcInfo(pid=pid, cmdline=cmdline, starttime=starttime, state=state)

    def alive_llama(self, pid: int) -> ProcInfo | None:
        info = self.info(pid)
        if info is None or not is_llama_server(info.cmdline):
            return None
        return info

    def _listen_inodes(self, port: int) -> set[str]:
        inodes: set[str] = set()
        for name in ("net/tcp", "net/tcp6"):
            try:
                lines = (self.root / name).read_text().splitlines()[1:]
            except OSError:
                continue
            for line in lines:
                parts = line.split()
                if len(parts) < 10 or parts[3] != TCP_LISTEN:
                    continue
                try:
                    local_port = int(parts[1].rsplit(":", 1)[1], 16)
                except ValueError:
                    continue
                if local_port == port:
                    inodes.add(parts[9])
        return inodes

    def listeners(self, port: int) -> list[int]:
        """PIDs holding a listening TCP socket on *port* (visible to this user)."""
        inodes = self._listen_inodes(port)
        if not inodes:
            return []
        targets = {f"socket:[{ino}]" for ino in inodes}
        found: list[int] = []
        for pid in self.pids():
            try:
                fds = list((self.root / str(pid) / "fd").iterdir())
            except OSError:
                continue
            for fd in fds:
                try:
                    if os.readlink(fd) in targets:
                        found.append(pid)
                        break
                except OSError:
                    continue
        return found

    def find_llama_on_port(self, port: int) -> ProcInfo | None:
        """Find a llama-server serving *port*: listening socket owner first, then cmdline scan."""
        owners = self.listeners(port)
        for pid in owners:
            info = self.alive_llama(pid)
            if info is not None:
                return info
        if owners:
            # The listening socket is visible and belongs to something that is
            # not llama-server; do not guess another process from its cmdline.
            return None
        for pid in self.pids():
            info = self.alive_llama(pid)
            if info is None:
                continue
            cmd_port = cmdline_port(info.cmdline)
            if cmd_port == port or (cmd_port is None and port == 8080):
                return info
        return None


def port_of_url(url: str) -> int:
    parsed = urlparse(url)
    if parsed.port:
        return parsed.port
    return 443 if parsed.scheme == "https" else 80
