import asyncio
import os
import signal
from contextlib import suppress
from pathlib import Path

from .events import Broker


class JobRunner:
    def __init__(self, cfg, store):
        self.cfg, self.store = cfg, store
        self.broker = Broker()
        self.procs = {}
        self.pending = set()
        self.cancelled = set()

    def reserve(self, job_id):
        """Mark a job as launched before its subprocess exists so an early cancel is honoured."""
        self.pending.add(job_id)

    def cancel(self, job_id):
        """Stop a running job's whole process group; partial downloads stay resumable."""
        proc = self.procs.get(job_id)
        if proc is None:
            if job_id in self.pending:
                # Not spawned yet: run_script kills it right after spawn.
                self.cancelled.add(job_id)
                return True
            return False
        if proc.returncode is not None:
            return False
        try:
            os.killpg(proc.pid, signal.SIGTERM)
        except ProcessLookupError:
            return False
        self.cancelled.add(job_id)

        # The group can outlive bash (e.g. a child ignoring SIGTERM holding stdout open).
        asyncio.get_running_loop().call_later(5, lambda: self._kill_group(proc.pid))
        return True

    @staticmethod
    def _kill_group(pid):
        with suppress(ProcessLookupError, PermissionError):
            os.killpg(pid, signal.SIGKILL)

    async def run_script(self, job_id, script, args=None):
        proc = None
        code = -1
        seq = 0

        def emit(kind, **data):
            nonlocal seq
            seq += 1
            self.broker.publish(job_id, seq, kind, data)

        try:
            proc = await asyncio.create_subprocess_exec(
                "bash",
                str(script),
                *(args or []),
                stdout=asyncio.subprocess.PIPE,
                stderr=asyncio.subprocess.STDOUT,
                cwd=script.parent,
                start_new_session=True,
                env=dict(
                    os.environ, ASTRA_HOME=str(self.cfg.astra_home), MODELS_DIR=str(self.cfg.models_dir)
                ),
            )
            self.procs[job_id] = proc
            self.pending.discard(job_id)
            if job_id in self.cancelled:
                with suppress(ProcessLookupError):
                    os.killpg(proc.pid, signal.SIGTERM)
                asyncio.get_running_loop().call_later(5, lambda: self._kill_group(proc.pid))
            async for raw in proc.stdout:
                line = raw.decode(errors="replace").rstrip()
                if line.startswith("ASTRA_PROGRESS|"):
                    try:
                        _, phase, pct, message = line.split("|", 3)
                        percent = float(pct)
                    except ValueError:
                        pass
                    else:
                        self.store.update_job(job_id, percent, message, phase=phase)
                        emit("progress", phase=phase, percent=percent, message=message)
                        continue
                emit("log", line=line)
            code = await proc.wait()
        except (OSError, ValueError) as exc:
            emit("log", line=str(exc))
        finally:
            if proc and proc.returncode is None:
                with suppress(ProcessLookupError):
                    os.killpg(proc.pid, signal.SIGKILL)
                await proc.communicate()
            self.procs.pop(job_id, None)
            self.pending.discard(job_id)
            if job_id in self.cancelled:
                self.cancelled.discard(job_id)
                status = "cancelled"
            else:
                status = "completed" if code == 0 else "failed"
            self.store.update_job(
                job_id, 100 if code == 0 else 0, f"{status} (exit {code})", status=status, exit_code=code
            )
            emit("done", status=status, exit_code=code)

    def script_for_kind(self, kind):
        if kind in ("bootstrap", "install-llama", "download-model"):
            for root in (
                Path(__file__).resolve().parents[2],
                self.cfg.astra_home / "repo",
                Path.home() / "astra-agent-stack",
            ):
                script = root / "termux" / f"{kind}.sh"
                if script.is_file():
                    return script
        return None
