from __future__ import annotations

import asyncio
import re
import subprocess
from pathlib import Path
from typing import AsyncIterator

from .config import DaemonConfig
from .db import TaskStore

_PROGRESS_RE = re.compile(r"ASTRA_PROGRESS\|([^|]+)\|([^|]+)\|(.*)")


class JobRunner:
    def __init__(self, cfg: DaemonConfig, store: TaskStore) -> None:
        self.cfg = cfg
        self.store = store
        self._streams: dict[str, asyncio.Queue[str]] = {}

    def queue(self, job_id: str) -> asyncio.Queue[str]:
        if job_id not in self._streams:
            self._streams[job_id] = asyncio.Queue()
        return self._streams[job_id]

    async def stream_lines(self, job_id: str) -> AsyncIterator[str]:
        q = self.queue(job_id)
        while True:
            line = await q.get()
            if line == "__EOF__":
                break
            yield line

    async def run_script(self, job_id: str, script: Path, args: list[str] | None = None) -> None:
        q = self.queue(job_id)
        args = args or []
        proc = await asyncio.create_subprocess_exec(
            "bash",
            str(script),
            *args,
            stdout=asyncio.subprocess.PIPE,
            stderr=asyncio.subprocess.STDOUT,
            cwd=str(script.parent),
            env=None,
        )
        assert proc.stdout is not None
        while True:
            line_b = await proc.stdout.readline()
            if not line_b:
                break
            line = line_b.decode("utf-8", errors="replace").rstrip()
            await q.put(line)
            m = _PROGRESS_RE.match(line)
            if m:
                phase, pct_s, msg = m.group(1), m.group(2), m.group(3)
                try:
                    pct = float(pct_s)
                except ValueError:
                    pct = 0.0
                self.store.update_job(job_id, pct, f"{phase}: {msg}")
        code = await proc.wait()
        status = "completed" if code == 0 else "failed"
        self.store.update_job(job_id, 100 if code == 0 else 0, f"exit {code}", status=status)
        await q.put("__EOF__")

    def script_for_kind(self, kind: str) -> Path | None:
        repo_termux = Path(__file__).resolve().parents[2] / "termux"
        mapping = {
            "bootstrap": repo_termux / "bootstrap.sh",
            "install-llama": repo_termux / "install-llama.sh",
        }
        p = mapping.get(kind)
        if p and p.is_file():
            return p
        home_scripts = self.cfg.astra_home / "repo" / "termux"
        p2 = home_scripts / f"{kind.replace('install-llama', 'install-llama')}.sh"
        if kind == "bootstrap":
            p2 = home_scripts / "bootstrap.sh"
        if p2.is_file():
            return p2
        return mapping.get(kind)