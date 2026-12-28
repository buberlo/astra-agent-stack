import asyncio
import logging
import os
import signal
from contextlib import suppress
from pathlib import Path

from .events import Broker
from .procfs import ProcTable, is_llama_server

logger = logging.getLogger(__name__)

# Every job process inherits these, so a restarted daemon can find scripts that
# outlived the daemon that spawned them (start_new_session keeps them alive).
JOB_ENV = "ASTRA_JOB_ID"
OWNER_ENV = "ASTRA_DAEMON_PID"
_DAEMON_NAMES = ("astra_daemon", "astra-daemon")
_NEVER_REAP = ("tmux", *_DAEMON_NAMES)


class JobRunner:
    def __init__(self, cfg, store, proc_root="/proc"):
        self.cfg, self.store = cfg, store
        self.proc = ProcTable(proc_root)
        # pid:starttime, so a later process reusing our pid is not mistaken for us.
        self.identity = f"{os.getpid()}:{self.proc.stat_fields(os.getpid())[1]}"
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

    def _daemon_alive(self, owner):
        pid, _, start = owner.partition(":")
        if not pid.isdigit():
            return False
        info = self.proc.info(int(pid))
        return (
            info is not None
            and info.starttime == start
            and any(name in arg for arg in info.cmdline[:3] for name in _DAEMON_NAMES)
        )

    def _is_orphan(self, pid):
        env = self.proc.environ(pid)
        if not env or not env.get(JOB_ENV):
            return False
        owner = env.get(OWNER_ENV, "")
        if owner == self.identity or not owner.partition(":")[0].isdigit():
            return False
        if self._daemon_alive(owner):
            # A still-running daemon (e.g. a second instance racing for the port) keeps its jobs.
            return False
        info = self.proc.info(pid)
        if info is None or not info.cmdline or is_llama_server(info.cmdline):
            return False
        return not any(name in os.path.basename(arg) for arg in info.cmdline[:3] for name in _NEVER_REAP)

    def _signal(self, pid, sig):
        """Signal through a pidfd after re-validating, so pid reuse cannot hit another process."""
        try:
            fd = os.pidfd_open(pid)
        except (AttributeError, OSError):
            fd = None
        try:
            if self._is_orphan(pid):
                with suppress(ProcessLookupError, PermissionError):
                    if fd is not None:
                        signal.pidfd_send_signal(fd, sig)
                    else:
                        os.kill(pid, sig)
        finally:
            if fd is not None:
                os.close(fd)

    def orphans(self):
        """Live job processes whose spawning daemon is gone (identified by env, not by pid)."""
        me = os.getpid()
        return [pid for pid in self.proc.pids() if pid != me and self._is_orphan(pid)]

    async def reap_orphans(self, grace=5.0):
        """Stop job scripts left by a previous daemon, e.g. a killed download's curl."""
        victims = self.orphans()
        if not victims:
            return 0
        reaped = len(victims)
        logger.warning("Stopping %d orphaned job process(es) from a previous daemon", reaped)
        loop = asyncio.get_running_loop()
        term_until, kill_until = loop.time() + grace, loop.time() + grace + 2
        while victims and loop.time() < kill_until:
            sig = signal.SIGTERM if loop.time() < term_until else signal.SIGKILL
            for pid in victims:
                self._signal(pid, sig)
            await asyncio.sleep(0.1)
            victims = self.orphans()  # re-validated by env, so pid reuse is harmless
        if victims:
            logger.error("Orphaned job processes survived SIGKILL: %s", victims)
        return reaped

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
                    os.environ,
                    ASTRA_HOME=str(self.cfg.astra_home),
                    MODELS_DIR=str(self.cfg.models_dir),
                    **{JOB_ENV: job_id, OWNER_ENV: self.identity},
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
        if kind in ("bootstrap", "install-llama", "install-android-sdk", "download-model"):
            for root in (
                Path(__file__).resolve().parents[2],
                self.cfg.astra_home / "repo",
                Path.home() / "astra-agent-stack",
            ):
                script = root / "termux" / f"{kind}.sh"
                if script.is_file():
                    return script
        return None
