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
            status = "completed" if code == 0 else "failed"
            self.store.update_job(
                job_id, 100 if code == 0 else 0, f"exit {code}", status=status, exit_code=code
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
