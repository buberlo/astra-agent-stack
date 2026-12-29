from __future__ import annotations

import asyncio
import json
import logging
import math
import os
import re
import signal
import stat
import subprocess
import threading
import time
import uuid
from contextlib import asynccontextmanager, suppress
from dataclasses import asdict, dataclass, field
from pathlib import Path
from statistics import mean
from typing import Any

import aiohttp

from .config import INFERENCE_KEYS, DaemonConfig, validate_inference
from .model_storage import is_qwen4_offload_model, validate_model
from .procfs import (
    ProcInfo,
    ProcTable,
    cmdline_fingerprint,
    cmdline_model,
    cmdline_port,
    is_llama_server,
    port_of_url,
)
from .system import read_meminfo, read_thermal
from .tools import tool_specs

logger = logging.getLogger(__name__)


def _is_sm8750() -> bool:
    try:
        model = subprocess.check_output(
            ["getprop", "ro.soc.model"], stderr=subprocess.DEVNULL, timeout=1
        )
    except (OSError, subprocess.SubprocessError):
        return False
    return model.strip().upper().startswith(b"SM8750")


OFFLOAD_FLAGS = ("moe_cache_fit", "moe_cache_host_mib", "lazy_mode", "load_mode", "ple")
UNSUPPORTED = ("Installed llama-server does not support Qwen4 SSD/MoE offload "
               "(requires llama.cpp b13758+). Rebuild llama-server in Setup.")


def capabilities_from_help(flags: set[str]) -> dict:
    caps = {f"supports_{key}": "--" + key.replace("_", "-") in flags for key in OFFLOAD_FLAGS}
    caps["supports_override_tensor"] = bool(flags & {"-ot", "--override-tensor"})
    caps["supports_qwen4"] = all(caps[f"supports_{key}"] for key in ("load_mode", "lazy_mode", "moe_cache_fit", "override_tensor"))
    return caps


@dataclass
class LlamaServerState:
    running: bool = False
    pid: int | None = None
    backend: str = "unknown"
    model: str | None = None
    ctx_size: int = 8192
    kv_cache: str = "q8_0"
    tok_per_sec: float | None = None
    prompt_tok_per_sec: float | None = None
    status: str = "stopped"
    slots: list[dict[str, Any]] = field(default_factory=list)
    # How this daemon knows the process: "owned" (started by this daemon),
    # "attached" (re-attached from the persisted state file after a daemon
    # restart), "adopted" (found via /health + /proc scan), or None.
    attachment: str | None = None
    attached: bool = False
    adopted: bool = False
    capabilities: dict = field(default_factory=dict)
    ssd_offload_active: bool = False
    ssd_offload_mode: str = "auto"
    moe_cache_fit: bool = True
    lazy_mode: bool = True
    moe_cache_host_mib: int | None = None
    ple_path: str | None = None


class LlamaController:
    def __init__(self, cfg: DaemonConfig) -> None:
        self.cfg = cfg
        self.session = None
        self._help_cache = {}
        self._probe_lock = threading.Lock()
        self._force_cpu = cfg.force_cpu_on_sm8750 and _is_sm8750()
        self.state = LlamaServerState(backend=self.backend(cfg.default_backend))
        self._proc: asyncio.subprocess.Process | None = None
        self._log_path = cfg.astra_home / "logs" / "llama-server.log"
        self._state_path = cfg.astra_home / "state" / "llama-server.json"
        self.proc_root = Path(os.environ.get("ASTRA_PROC_ROOT", "/proc"))
        self.procs = ProcTable(self.proc_root)
        self._external_pid: int | None = None
        self._external_starttime: str | None = None
        # Serializes start/stop/re-attach so a concurrent health poll cannot
        # re-adopt a server that stop() is terminating.
        self._op_lock = asyncio.Lock()
        self.stop_timeout = float(os.environ.get("ASTRA_LLAMA_STOP_TIMEOUT", "10"))

    def _server_bin(self) -> Path:
        custom = os.environ.get("LLAMA_SERVER_BIN")
        if custom:
            return Path(custom)
        return self.cfg.astra_home / "bin" / "llama-server"

    def _help_flags(self, key, *, refresh=False) -> set[str] | None:
        with self._probe_lock:
            if not refresh and key in self._help_cache:
                flags, expires = self._help_cache[key]
                if time.monotonic() < expires:
                    return flags
            flags = None
            try:
                output = subprocess.check_output([key[0], "--help"], stderr=subprocess.STDOUT, timeout=1.5)
                if output.strip() and key == self._binary_key():
                    flags = set(re.findall(r"(?<![^\s,])(?:--[a-z0-9-]+|-ot)(?=[\s,=]|$)",
                                           output.decode(errors="replace")))
            except (OSError, subprocess.SubprocessError):
                pass
            expires = time.monotonic() + 15 if flags is None else math.inf
            self._help_cache = {key: (flags, expires)}
            return flags

    def _binary_key(self):
        path = self._server_bin()
        info = path.stat()
        if not stat.S_ISREG(info.st_mode) or not os.access(path, os.X_OK):
            raise PermissionError("llama-server is not executable")
        return (str(path), info.st_mtime_ns, info.st_size)

    def get_capabilities(self, *, probe=True) -> dict:
        unknown = dict(capabilities_from_help(set()), probed=False, source="unknown")
        try:
            key = self._binary_key()
        except OSError:
            return unknown
        try:
            data = json.loads((self.cfg.astra_home / "state/backend.json").read_text())
            caps = data["capabilities"]
            if (isinstance(caps, dict)
                    and all(isinstance(caps.get(k), bool) for k in unknown if k.startswith("supports_"))
                    and data["binary"] == key[0]
                    and str(data["binary_mtime_ns"]) == str(key[1])
                    and data["binary_size"] == key[2]):
                return dict(caps, probed=True, source="backend.json")
        except (OSError, ValueError, KeyError, TypeError):
            pass
        flags = self._help_flags(key) if probe else self._help_cache.get(key, (None,))[0]
        if flags is None:
            return unknown
        return dict(capabilities_from_help(flags), probed=True, source="help")

    def _run_script(self) -> Path:
        repo_root = Path(__file__).resolve().parents[2]
        script = repo_root / "termux" / "run-llama-server.sh"
        if script.is_file():
            return script
        return self.cfg.astra_home / "run-llama-server.sh"

    async def start(
        self,
        model: str,
        backend: str | None = None,
        ctx_size: int | None = None,
        kv_cache: str | None = None,
        *,
        ssd_offload_mode: str | None = None,
        moe_cache_fit: bool | None = None,
        lazy_mode: bool | None = None,
        moe_cache_host_mib: int | None = None,
        ple_path: str | None = None,
    ) -> LlamaServerState:
        overrides = dict(ssd_offload_mode=ssd_offload_mode, moe_cache_fit=moe_cache_fit,
                         lazy_mode=lazy_mode, moe_cache_host_mib=moe_cache_host_mib, ple_path=ple_path)
        async with self._op_lock:
            settings = self.cfg.inference_settings()
            settings.update({key: value for key, value in overrides.items() if value is not None})
            return await self._start_locked(model, backend, ctx_size, kv_cache, settings=settings)

    async def _start_locked(
        self,
        model: str,
        backend: str | None = None,
        ctx_size: int | None = None,
        kv_cache: str | None = None,
        *, settings: dict,
    ) -> LlamaServerState:
        validate_inference(settings)
        requested = backend or self.cfg.default_backend
        backend = self.backend(requested)
        if backend != requested:
            logger.info("Requested %s, launching %s (SM8750 CPU override=%s)", requested, backend, self._force_cpu)
        ctx_size = ctx_size or self.cfg.default_ctx_size
        kv_cache = kv_cache or self.cfg.default_kv_cache_type
        model_path = Path(model)
        validate_model(model_path)

        mode = settings["ssd_offload_mode"]
        qwen4 = is_qwen4_offload_model(model_path)
        active = mode == "on" or (mode == "auto" and qwen4)
        fit, lazy = settings["moe_cache_fit"], settings["lazy_mode"]
        mib = settings["moe_cache_host_mib"] = settings["moe_cache_host_mib"] or None
        ple = self.cfg.resolve_ple(settings["ple_path"]) if settings["ple_path"] else None
        settings["ple_path"] = ple
        try:
            key = self._binary_key()
        except OSError as exc:
            raise ValueError("llama-server binary missing or not executable") from exc
        flags = None
        if active:
            # Always check the executable itself before replacing a live server.
            flags = await asyncio.to_thread(self._help_flags, key, refresh=True)
            caps = dict(capabilities_from_help(flags or set()), probed=flags is not None, source="help")
            required = {
                "supports_override_tensor": qwen4, "supports_load_mode": True,
                "supports_moe_cache_fit": fit, "supports_lazy_mode": True,
                "supports_moe_cache_host_mib": bool(mib), "supports_ple": bool(ple),
            }
            if any(enabled and not caps.get(key) for key, enabled in required.items()):
                raise ValueError(UNSUPPORTED)
        else:
            caps = self.get_capabilities(probe=False)

        script = self._run_script()
        env = os.environ.copy()
        env["ASTRA_HOME"] = str(self.cfg.astra_home)
        env["MODELS_DIR"] = str(self.cfg.models_dir)
        env["LLAMA_SERVER_BIN"] = key[0]
        env["ASTRA_LLAMA_FOREGROUND"] = "1"
        env.setdefault("LLAMA_DEVICE", self.cfg.llama_device)
        for env_key, value in (
            ("PARALLEL", self.cfg.llama_parallel),
            ("THREADS", self.cfg.llama_threads),
            ("THREADS_BATCH", self.cfg.llama_threads_batch),
        ):
            env[env_key] = env.get(env_key) or str(value)
        if self.cfg.enable_thinking and not env.get("LLAMA_REASONING_BUDGET"):
            env["LLAMA_REASONING_BUDGET"] = "off"
        cmd: list[str]
        if script.is_file():
            cmd = [
                "bash",
                str(script),
                "--model",
                str(model_path),
                "--backend",
                backend,
                "--ctx-size",
                str(ctx_size),
                "--kv-cache",
                kv_cache,
                "--port",
                str(port_of_url(self.cfg.llama_server_url)),
                "--ssd-offload-mode", mode,
                "--moe-cache-fit", "on" if fit else "off",
                "--lazy-mode", "on" if lazy else "off",
                "--moe-cache-host-mib", str(mib or 0),
            ]
            if ple:
                cmd.extend(["--ple", ple])
        else:
            gpu_layers = "99" if backend in ("vulkan", "hexagon") else "0"
            cmd = [
                key[0],
                "--host",
                "127.0.0.1",
                "--port",
                str(port_of_url(self.cfg.llama_server_url)),
                "-m",
                str(model_path),
                "--ctx-size",
                str(ctx_size),
                "--jinja",
                "--cache-reuse",
                "256",
                "--cache-type-k",
                kv_cache,
                "--cache-type-v",
                kv_cache,
                "--metrics",
                "--slots",
                "--n-gpu-layers",
                gpu_layers,
                "--parallel",
                env["PARALLEL"],
                "--threads",
                env["THREADS"],
                "--threads-batch",
                env["THREADS_BATCH"],
            ]
            if backend == "cpu" and env["LLAMA_DEVICE"] not in ("", "auto"):
                cmd.extend(["--device", env["LLAMA_DEVICE"]])
            budget = env.get("LLAMA_REASONING_BUDGET") or "0"
            if active:
                cmd.extend(["--load-mode", "mmap"])
                cmd.extend(["--lazy-mode", "on" if lazy else "off"])
                if qwen4:
                    cmd.extend(["-ot" if "-ot" in flags else "--override-tensor", "per_layer_token_embd=CPU"])
                if fit:
                    cmd.append("--moe-cache-fit")
                if mib:
                    cmd.extend(["--moe-cache-host-mib", str(mib)])
                if ple:
                    cmd.extend(["--ple", ple])
            if budget != "off" and flags is None:
                flags = await asyncio.to_thread(self._help_flags, key)
            if budget != "off" and "--reasoning-budget" in (flags or set()):
                cmd.extend(["--reasoning-budget", budget])

        self._log_path.parent.mkdir(parents=True, exist_ok=True)
        if key != self._binary_key():
            raise ValueError("llama-server changed during launch")
        validate_model(model_path)
        if ple:
            self.cfg.resolve_ple(ple)
        await self._stop_locked()
        with self._log_path.open("a", encoding="utf-8") as logf:
            self._proc = await asyncio.create_subprocess_exec(
                *cmd,
                stdout=logf,
                stderr=asyncio.subprocess.STDOUT,
                env=env,
                start_new_session=True,
            )
        self._external_pid = None
        self._external_starttime = None
        self.state = LlamaServerState(
            running=True,
            status="starting",
            pid=self._proc.pid,
            backend=backend,
            model=str(model_path),
            ctx_size=ctx_size,
            kv_cache=kv_cache,
            ssd_offload_active=active,
            capabilities=caps,
            **settings,
        )
        self._set_attachment("owned")
        await asyncio.to_thread(self._persist_state, self._proc.pid, port_of_url(self.cfg.llama_server_url))
        return self.state

    async def stop(self) -> None:
        async with self._op_lock:
            await self._stop_locked()

    async def _stop_locked(self) -> None:
        if self._proc and self._proc.returncode is None:
            with suppress(ProcessLookupError):
                os.killpg(self._proc.pid, signal.SIGTERM)
            try:
                await asyncio.wait_for(self._proc.wait(), self.stop_timeout)
            except TimeoutError:
                with suppress(ProcessLookupError):
                    os.killpg(self._proc.pid, signal.SIGKILL)
                await self._proc.wait()
        elif self._external_pid is not None:
            if not await self._stop_external(self._external_pid):
                raise RuntimeError(f"llama-server pid {self._external_pid} did not exit")
        self._external_pid = None
        self._external_starttime = None
        self._clear_state_file()
        self._set_attachment(None)
        self.state.tok_per_sec = None
        self.state.prompt_tok_per_sec = None
        self.state.slots = []
        self.state.status = "stopped"
        self.state.ssd_offload_active = False
        self._proc = None
        self.state.running = False
        self.state.pid = None


    async def detach(self) -> int | None:
        """Daemon shutdown: release llama-server without stopping it.

        The process keeps running and stays re-attachable through the state
        file (refreshed here so the next daemon can verify pid, start time and
        cmdline). Returns the pid left running, if any.
        """
        async with self._op_lock:
            pid: int | None = None
            if (
                self._proc is not None
                and self._proc.returncode is None
                and await asyncio.to_thread(self.procs.info, self._proc.pid) is not None
            ):
                pid = self._proc.pid
            elif self._external_pid is not None and await asyncio.to_thread(self._external_alive):
                pid = self._external_pid
            if pid is None:
                return None
            if self._proc is not None and self._proc.pid == pid:
                self._disown_transport(self._proc)
            # Keep the port the process actually listens on (it may differ from
            # the configured URL if llama_server_url changed between runs).
            info = await asyncio.to_thread(self.procs.info, pid)
            actual_port = cmdline_port(info.cmdline) if info is not None else None
            await asyncio.to_thread(
                self._persist_state, pid, actual_port or port_of_url(self.cfg.llama_server_url)
            )
            logger.info("Leaving llama-server pid %s running after daemon shutdown", pid)
            return pid

    @staticmethod
    def _disown_transport(proc: asyncio.subprocess.Process) -> None:
        """Keep an owned llama-server alive when the daemon interpreter exits.

        asyncio's subprocess transport kills a still-running child from
        close()/__del__ when it is garbage-collected at interpreter shutdown.
        Marking the transport closed skips that kill; the child is in its own
        session (start_new_session=True) and is reparented to init.
        """
        transport = getattr(proc, "_transport", None)
        if transport is not None:
            transport._closed = True

    async def shutdown(self) -> int | None:
        """Daemon lifecycle cleanup.

        By default llama-server is left running (see detach()). It is stopped
        only when stop_llama_on_exit is enabled (config "stop_llama_on_exit" or
        ASTRA_STOP_LLAMA_ON_EXIT). Explicit stops (/api/server/stop, stop-all)
        call stop() directly.
        """
        if self.cfg.stop_llama_on_exit:
            logger.info("stop_llama_on_exit enabled: stopping llama-server on daemon shutdown")
            await self.stop()
            return None
        return await self.detach()

    # ---- persistence and re-attach -------------------------------------

    def _set_attachment(self, kind: str | None) -> None:
        self.state.attachment = kind
        self.state.attached = kind == "attached"
        self.state.adopted = kind == "adopted"

    def _clear_state_file(self) -> None:
        with suppress(OSError):
            self._state_path.unlink()

    def _forget_external(self) -> None:
        self._external_pid = None
        self._external_starttime = None
        self._clear_state_file()
        self._set_attachment(None)
        self.state.pid = None
        self.state.running = False

    def _persist_state(self, pid: int, port: int) -> None:
        info = self.procs.info(pid)
        cmdline = info.cmdline if info else []
        data = {
            "pid": pid,
            "port": port,
            "model": self.state.model or cmdline_model(cmdline),
            "backend": self.state.backend,
            "ctx_size": self.state.ctx_size,
            "kv_cache": self.state.kv_cache,
            "capabilities": self.state.capabilities,
            "ssd_offload_active": self.state.ssd_offload_active,
            **{key: getattr(self.state, key) for key in INFERENCE_KEYS},
            "cmdline": cmdline,
            "cmdline_fingerprint": cmdline_fingerprint(cmdline) if cmdline else None,
            "proc_starttime": info.starttime if info else None,
            "start_time": time.time(),
            "attachment": self.state.attachment,
        }
        try:
            self._state_path.parent.mkdir(parents=True, exist_ok=True)
            tmp = self._state_path.with_suffix(".json.tmp")
            tmp.write_text(json.dumps(data, indent=2))
            os.replace(tmp, self._state_path)
        except OSError as exc:
            logger.warning("Cannot persist llama-server state: %s", exc)

    def _refresh_owned_state(self) -> None:
        proc = self._proc
        if proc is None:
            return
        info = self.procs.alive_llama(proc.pid)
        if info is None:
            return
        saved = self._load_state_file()
        fingerprint = cmdline_fingerprint(info.cmdline)
        if saved is None or saved.get("pid") != proc.pid or saved.get("cmdline_fingerprint") != fingerprint:
            self._persist_state(proc.pid, port_of_url(self.cfg.llama_server_url))

    def _load_state_file(self) -> dict[str, Any] | None:
        try:
            data = json.loads(self._state_path.read_text())
        except FileNotFoundError:
            return None
        except (OSError, ValueError):
            logger.warning("Removing unreadable llama-server state file %s", self._state_path)
            self._clear_state_file()
            return None
        if not isinstance(data, dict) or not isinstance(data.get("pid"), int):
            self._clear_state_file()
            return None
        return data

    def _verify_saved(self, saved: dict[str, Any]) -> ProcInfo | None:
        """Return process info if the saved pid is still the same llama-server."""
        info = self.procs.alive_llama(saved["pid"])
        if info is None:
            return None
        saved_start = saved.get("proc_starttime")
        if saved_start and info.starttime and str(saved_start) != str(info.starttime):
            return None  # pid reused by another llama-server
        port = saved.get("port")
        cmd_port = cmdline_port(info.cmdline)
        if isinstance(port, int) and cmd_port is not None and cmd_port != port:
            return None
        fingerprint = saved.get("cmdline_fingerprint")
        if fingerprint and fingerprint != cmdline_fingerprint(info.cmdline):
            # The launcher (bash run-llama-server.sh) execs llama-server, so the
            # cmdline may legitimately change once. Accept that only when the
            # kernel start time proves it is the same process.
            starttime_verified = bool(saved_start and info.starttime and str(saved_start) == str(info.starttime))
            if not starttime_verified:
                logger.info("llama-server pid %s cmdline fingerprint changed; not attaching", info.pid)
                return None
        return info

    def _external_alive(self) -> bool:
        pid = self._external_pid
        if pid is None:
            return False
        info = self.procs.info(pid)
        if info is None:
            return False
        # A process that is exiting clears its cmdline before it is gone; keep
        # treating it as alive (start time checked below) so stop() waits for
        # the actual exit and the port to be released.
        if info.cmdline and not is_llama_server(info.cmdline):
            return False
        if self._external_starttime and info.starttime and info.starttime != self._external_starttime:
            return False
        return True

    def _adopt(self, info: ProcInfo, kind: str, saved: dict[str, Any] | None = None) -> None:
        saved = saved or {}
        port = port_of_url(self.cfg.llama_server_url)
        self._external_pid = info.pid
        self._external_starttime = info.starttime
        model = cmdline_model(info.cmdline) or saved.get("model")
        self.state.pid = info.pid
        self.state.running = True
        if model:
            self.state.model = str(model)
        for key in ("backend", "kv_cache"):
            if isinstance(saved.get(key), str):
                setattr(self.state, key, saved[key])
        if isinstance(saved.get("ctx_size"), int):
            self.state.ctx_size = saved["ctx_size"]
        defaults = LlamaServerState()
        for key in (*INFERENCE_KEYS, "ssd_offload_active", "capabilities"):
            setattr(self.state, key, saved.get(key, getattr(defaults, key)))
        self._set_attachment(kind)
        self._persist_state(info.pid, cmdline_port(info.cmdline) or port)
        logger.info("llama-server pid %s %s after daemon start", info.pid, kind)

    async def health_answers(self) -> bool:
        return await self._probe_health()

    async def _probe_health(self) -> bool:
        """True if something speaking llama-server's /health answers on the configured URL."""
        try:
            async with (
                self.client() as client,
                client.get(
                    self.cfg.llama_server_url + "/health",
                    timeout=aiohttp.ClientTimeout(total=2),
                    allow_redirects=False,
                ) as resp,
            ):
                if resp.status not in (200, 503):
                    return False
                body = (await resp.text()).strip()
                if resp.status == 503:
                    return True  # llama-server reports "Loading model" with 503
                return body == "ok" or (body.startswith("{") and json.loads(body).get("status") == "ok")
        except ValueError:
            return False
        except (aiohttp.ClientError, TimeoutError):
            return False

    async def reattach(self) -> str | None:
        """Re-attach to a llama-server that survived a daemon restart.

        1. Persisted state file: pid alive, cmdline is llama-server, start time matches.
        2. Otherwise: llama-server /health answers on the configured port and a
           /proc scan finds the llama-server listening there.
        Stale state files are removed.
        """
        if self._op_lock.locked():
            # A start/stop/re-attach is in progress; do not interfere with it.
            return self.state.attachment
        async with self._op_lock:
            return await self._reattach_locked()

    async def _reattach_locked(self) -> str | None:
        if self._proc is not None and self._proc.returncode is None:
            return self.state.attachment
        if self._external_pid is not None and await asyncio.to_thread(self._external_alive):
            return self.state.attachment
        if True:
            if self._external_pid is not None and await asyncio.to_thread(self._external_alive):
                return self.state.attachment
            saved = await asyncio.to_thread(self._load_state_file)
            if saved is not None:
                info = await asyncio.to_thread(self._verify_saved, saved)
                if info is not None:
                    await asyncio.to_thread(self._adopt, info, "attached", saved)
                    return "attached"
                logger.info("Removing stale llama-server state (pid %s)", saved.get("pid"))
                await asyncio.to_thread(self._clear_state_file)
            if await self._probe_health():
                port = port_of_url(self.cfg.llama_server_url)
                info = await asyncio.to_thread(self.procs.find_llama_on_port, port)
                if info is not None:
                    await asyncio.to_thread(self._adopt, info, "adopted", None)
                    return "adopted"
                logger.warning("Port %s answers llama-server /health but no llama-server pid was found", port)
            return None

    def _signal_external(self, pid: int, sig: int) -> None:
        # Signal the whole process group when the adopted server leads its own
        # group (it was started with start_new_session=True), else just the pid.
        try:
            if os.getpgid(pid) == pid:
                os.killpg(pid, sig)
                return
        except ProcessLookupError:
            return
        except PermissionError:
            pass
        with suppress(ProcessLookupError):
            os.kill(pid, sig)

    async def _stop_external(self, pid: int) -> bool:
        if not await asyncio.to_thread(self._external_alive):
            return True
        logger.info("Stopping attached llama-server pid %s", pid)
        self._signal_external(pid, signal.SIGTERM)
        deadline = time.monotonic() + self.stop_timeout
        while time.monotonic() < deadline:
            if not await asyncio.to_thread(self._external_alive):
                return True
            await asyncio.sleep(0.1)
        logger.warning("llama-server pid %s did not exit after SIGTERM; sending SIGKILL", pid)
        if not await asyncio.to_thread(self._external_alive):
            return True
        self._signal_external(pid, signal.SIGKILL)
        deadline = time.monotonic() + 5
        while time.monotonic() < deadline:
            if not await asyncio.to_thread(self._external_alive):
                return True
            await asyncio.sleep(0.1)
        logger.error("llama-server pid %s still alive after SIGKILL", pid)
        return False

    def backend(self, requested):
        try:
            built = json.loads((self.cfg.astra_home / "state/backend.json").read_text())["backend"]
        except (OSError, ValueError, KeyError, TypeError):
            built = None
        tiers = ["cpu", "vulkan", "hexagon"]
        backend = min(requested, built, key=tiers.index) if built in tiers else requested
        if backend == "vulkan" and self._force_cpu:
            return "cpu"
        return backend

    @asynccontextmanager
    async def client(self):
        if self.session:
            yield self.session
        else:
            async with aiohttp.ClientSession() as session:
                yield session

    async def health(self):
        alive = self._proc is not None and self._proc.returncode is None
        if self._proc and not alive:
            self.state.pid = None
            self._clear_state_file()
            self._set_attachment(None)
        if not alive and self._external_pid is not None:
            alive = await asyncio.to_thread(self._external_alive)
            if not alive:
                logger.info("Attached llama-server pid %s is gone", self._external_pid)
                self._forget_external()
        if self._proc is not None and not alive:
            self._proc = None
        if not alive and self._proc is None:
            await self.reattach()
            alive = self._external_pid is not None
        elif alive and self._proc is not None and self.state.attachment == "owned":
            await asyncio.to_thread(self._refresh_owned_state)
        status = "starting" if alive else "stopped"
        try:
            async with (
                self.client() as client,
                client.get(
                    self.cfg.llama_server_url + "/health",
                    timeout=aiohttp.ClientTimeout(total=2),
                    allow_redirects=False,
                ) as resp,
            ):
                if resp.status == 200:
                    body = (await resp.text()).strip()
                    status = (
                        "ready"
                        if body == "ok" or (body.startswith("{") and json.loads(body).get("status") == "ok")
                        else "unhealthy"
                    )
                else:
                    status = "loading" if resp.status == 503 else "unhealthy"
        except (aiohttp.ClientError, TimeoutError, ValueError):
            pass
        self.state.status = status
        self.state.running = alive or status != "stopped"
        return status == "ready"

    async def fetch_metrics(self):
        current_slots = []
        async with self.client() as client:
            for endpoint in ("metrics", "slots"):
                try:
                    async with client.get(
                        f"{self.cfg.llama_server_url}/{endpoint}", timeout=aiohttp.ClientTimeout(total=2)
                    ) as resp:
                        if resp.status != 200:
                            continue
                        if endpoint == "slots":
                            slots = await resp.json()
                            if isinstance(slots, list):
                                current_slots = slots
                            continue
                        values = {}
                        for line in (await resp.text()).splitlines():
                            parts = line.split()
                            if len(parts) < 2 or line.startswith("#"):
                                continue
                            try:
                                value = float(parts[1])
                            except ValueError:
                                continue
                            if math.isfinite(value):
                                values[parts[0].split("{")[0].split(":")[-1]] = value
                        state = self.state
                        state.tok_per_sec = values.get(
                            "predicted_tokens_seconds", values.get("tokens_per_second", state.tok_per_sec)
                        )
                        state.prompt_tok_per_sec = values.get(
                            "prompt_tokens_seconds", state.prompt_tok_per_sec
                        )
                except (aiohttp.ClientError, TimeoutError, ValueError):
                    continue

        return current_slots

    async def status(self):
        healthy = await self.health()
        # A failed slot probe must not keep the phone awake on stale activity.
        self.state.slots = await self.fetch_metrics() if healthy else []
        if not self.state.running:
            self.state.ssd_offload_active = False
            self.state.backend = self.backend(self.cfg.default_backend)
            for key, value in self.cfg.inference_settings().items():
                setattr(self.state, key, value)
        try:
            # Report the binary the build script installs (install-llama.sh writes
            # $ASTRA_HOME/bin/llama-server) as well as a configured override, so a
            # missing LLAMA_SERVER_BIN override never hides an existing stack binary
            # that a rebuild would replace.
            binary_installed = (
                (self.cfg.astra_home / "bin" / "llama-server").is_file() or self._server_bin().is_file()
            )
        except OSError:
            # An inaccessible override must not make the entire daemon appear offline.
            binary_installed = None
        self.state.capabilities = self.get_capabilities(probe=False)
        return dict(asdict(self.state), healthy=healthy, binary_installed=binary_installed)

    async def benchmark(self, prompt_tokens=512, gen_tokens=128, runs=3, temperature=0.0):
        url = self.cfg.llama_server_url + "/v1/chat/completions"
        state = self.state
        samples = []
        temps = []

        async def sample_temp():
            value = (await asyncio.to_thread(read_thermal))["max_c"]
            if value is not None:
                temps.append(value)
            return value

        before = await sample_temp()
        async with self.client() as client:

            async def request(prompt, **options):
                payload = dict(
                    model="local",
                    messages=[{"role": "user", "content": prompt}],
                    temperature=temperature,
                    cache_prompt=False,
                    chat_template_kwargs={"enable_thinking": self.cfg.enable_thinking},
                    **options,
                )
                start = time.monotonic()
                async with client.post(url, json=payload) as resp:
                    resp.raise_for_status()
                    if resp.content_type == "text/event-stream":
                        data = {"timings": {}}
                        async for line in resp.content:
                            if not line.startswith(b"data:"):
                                continue
                            raw = line[5:].strip()
                            if raw == b"[DONE]":
                                break
                            chunk = json.loads(raw)
                            data["timings"].update(chunk.get("timings") or {})
                            for choice in chunk.get("choices") or []:
                                delta = choice.get("delta") or {}
                                if delta.get("content") or delta.get("reasoning_content"):
                                    data.setdefault("ttft_ms", (time.monotonic() - start) * 1000)
                    else:
                        data = await resp.json()
                return data, (time.monotonic() - start) * 1000

            await request("Say hello", max_tokens=4)
            for _ in range(runs):
                data, elapsed = await request(
                    "Repeat this text:" + " test" * prompt_tokens,
                    max_tokens=gen_tokens,
                    ignore_eos=True,
                    stream=True,
                    stream_options={"include_usage": True},
                )
                timing = data.get("timings") or {}
                if not timing.get("predicted_per_second") or not timing.get("prompt_per_second"):
                    raise RuntimeError("Missing completion timings")
                samples.append(
                    {
                        "prompt_tok_s": timing["prompt_per_second"],
                        "gen_tok_s": timing["predicted_per_second"],
                        "ttft_ms": data.get(
                            "ttft_ms", timing.get("prompt_ms", 0) + timing.get("predicted_per_token_ms", 0)
                        ),
                        "prompt_tokens": timing.get("prompt_n"),
                        "gen_tokens": timing.get("predicted_n"),
                        "elapsed_ms": elapsed,
                    }
                )
                await sample_temp()
            tool = next(t for t in tool_specs() if t["function"]["name"] == "device_status")
            data, latency = await request(
                "Call device_status now.", tools=[tool], tool_choice="required", max_tokens=128
            )
            calls = data["choices"][0]["message"].get("tool_calls")
            if not calls or calls[0]["function"]["name"] != "device_status":
                raise RuntimeError("Model did not return the requested tool call")
        after = await sample_temp()
        mem = read_meminfo()
        ram = (mem.get("MemTotal", 0) - mem.get("MemAvailable", 0)) / 1024
        summary = {
            "avg_prompt_tok_s": mean(s["prompt_tok_s"] for s in samples),
            "avg_gen_tok_s": mean(s["gen_tok_s"] for s in samples),
            "avg_ttft_ms": mean(s["ttft_ms"] for s in samples),
            "peak_temp_c": max(temps, default=None),
            "ram_used_mb": ram,
        }
        return {
            "id": str(uuid.uuid4()),
            "created_at": time.time(),
            "backend": state.backend,
            "model": state.model or data.get("model", "local"),
            "ctx_size": state.ctx_size,
            "kv_cache": state.kv_cache,
            "prompt_tokens": prompt_tokens,
            "gen_tokens": gen_tokens,
            "runs": samples,
            "summary": summary,
            "prompt_eval_tok_s": summary["avg_prompt_tok_s"],
            "generation_tok_s": summary["avg_gen_tok_s"],
            "tool_call_latency_ms": latency,
            "ram_used_mb": ram,
            "thermal_delta_c": after - before if None not in (before, after) else None,
        }
