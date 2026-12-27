from __future__ import annotations

import asyncio
import json
import os
import signal
import subprocess
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

import aiohttp

from .config import DaemonConfig


@dataclass
class LlamaServerState:
    running: bool = False
    pid: int | None = None
    backend: str = "unknown"
    model: str | None = None
    ctx_size: int = 8192
    kv_cache: str = "q8_0"
    tok_per_sec: float | None = None
    slots: list[dict[str, Any]] = field(default_factory=list)


class LlamaController:
    def __init__(self, cfg: DaemonConfig) -> None:
        self.cfg = cfg
        self.state = LlamaServerState(backend=cfg.default_backend)
        self._proc: subprocess.Popen[str] | None = None
        self._log_path = cfg.astra_home / "logs" / "llama-server.log"

    def _server_bin(self) -> Path:
        custom = os.environ.get("LLAMA_SERVER_BIN")
        if custom:
            return Path(custom)
        return self.cfg.astra_home / "bin" / "llama-server"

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
    ) -> LlamaServerState:
        await self.stop()
        backend = backend or self.cfg.default_backend
        ctx_size = ctx_size or self.cfg.default_ctx_size
        kv_cache = kv_cache or self.cfg.default_kv_cache_type
        model_path = Path(model)
        if not model_path.is_file():
            raise FileNotFoundError(f"Model not found: {model}")

        script = self._run_script()
        env = os.environ.copy()
        env["ASTRA_HOME"] = str(self.cfg.astra_home)
        env["ASTRA_LLAMA_FOREGROUND"] = "1"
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
            ]
        else:
            bin_path = self._server_bin()
            if not bin_path.is_file():
                raise FileNotFoundError("llama-server binary missing")
            gpu_layers = "99" if backend in ("vulkan", "hexagon") else "0"
            cmd = [
                str(bin_path),
                "--host",
                "127.0.0.1",
                "--port",
                "8080",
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
            ]

        self._log_path.parent.mkdir(parents=True, exist_ok=True)
        logf = open(self._log_path, "a", encoding="utf-8")  # noqa: SIM115
        self._proc = subprocess.Popen(
            cmd,
            stdout=logf,
            stderr=subprocess.STDOUT,
            env=env,
            text=True,
            start_new_session=True,
        )
        self.state = LlamaServerState(
            running=True,
            pid=self._proc.pid,
            backend=backend,
            model=str(model_path),
            ctx_size=ctx_size,
            kv_cache=kv_cache,
        )
        return self.state

    async def stop(self) -> None:
        if self._proc and self._proc.poll() is None:
            try:
                os.killpg(self._proc.pid, signal.SIGTERM)
            except ProcessLookupError:
                pass
            for _ in range(20):
                if self._proc.poll() is not None:
                    break
                await asyncio.sleep(0.1)
            if self._proc.poll() is None:
                try:
                    os.killpg(self._proc.pid, signal.SIGKILL)
                except ProcessLookupError:
                    pass
        self._proc = None
        self.state.running = False
        self.state.pid = None

    async def health(self) -> bool:
        try:
            async with aiohttp.ClientSession() as session:
                async with session.get(f"{self.cfg.llama_server_url}/health", timeout=aiohttp.ClientTimeout(total=2)) as resp:
                    return resp.status == 200
        except (aiohttp.ClientError, asyncio.TimeoutError):
            if self._proc and self._proc.poll() is None:
                return True
            return False

    async def fetch_metrics(self) -> None:
        try:
            async with aiohttp.ClientSession() as session:
                async with session.get(f"{self.cfg.llama_server_url}/metrics", timeout=aiohttp.ClientTimeout(total=2)) as resp:
                    if resp.status != 200:
                        return
                    text = await resp.text()
                    for line in text.splitlines():
                        if "tokens_per_second" in line and not line.startswith("#"):
                            try:
                                self.state.tok_per_sec = float(line.split()[-1])
                            except ValueError:
                                pass
                async with session.get(f"{self.cfg.llama_server_url}/slots", timeout=aiohttp.ClientTimeout(total=2)) as resp:
                    if resp.status == 200:
                        data = await resp.json()
                        if isinstance(data, list):
                            self.state.slots = data
        except (aiohttp.ClientError, asyncio.TimeoutError, json.JSONDecodeError):  # type: ignore[name-defined]
            pass