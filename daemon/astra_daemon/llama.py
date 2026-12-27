from __future__ import annotations

import asyncio
import json
import logging
import math
import os
import signal
import subprocess
import time
import uuid
from contextlib import asynccontextmanager, suppress
from dataclasses import asdict, dataclass, field
from pathlib import Path
from statistics import mean
from typing import Any

import aiohttp

from .config import DaemonConfig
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


def _supports_reasoning_budget(binary: Path) -> bool:
    try:
        help_text = subprocess.check_output([binary, "--help"], stderr=subprocess.STDOUT, timeout=5)
    except (OSError, subprocess.SubprocessError):
        return False
    return b"--reasoning-budget" in help_text.split()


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


class LlamaController:
    def __init__(self, cfg: DaemonConfig) -> None:
        self.cfg = cfg
        self.session = None
        self._force_cpu = cfg.force_cpu_on_sm8750 and _is_sm8750()
        self.state = LlamaServerState(backend=self.backend(cfg.default_backend))
        self._proc: asyncio.subprocess.Process | None = None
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
        requested = backend or self.cfg.default_backend
        backend = self.backend(requested)
        if backend != requested:
            logger.info("Requested %s, launching %s (SM8750 CPU override=%s)", requested, backend, self._force_cpu)
        ctx_size = ctx_size or self.cfg.default_ctx_size
        kv_cache = kv_cache or self.cfg.default_kv_cache_type
        model_path = Path(model)
        if not model_path.is_file():
            raise FileNotFoundError(f"Model not found: {model}")

        script = self._run_script()
        env = os.environ.copy()
        env["ASTRA_HOME"] = str(self.cfg.astra_home)
        env["ASTRA_LLAMA_FOREGROUND"] = "1"
        env.setdefault("LLAMA_DEVICE", self.cfg.llama_device)
        for key, value in (
            ("PARALLEL", self.cfg.llama_parallel),
            ("THREADS", self.cfg.llama_threads),
            ("THREADS_BATCH", self.cfg.llama_threads_batch),
        ):
            env[key] = env.get(key) or str(value)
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
            if budget != "off" and await asyncio.to_thread(_supports_reasoning_budget, bin_path):
                cmd.extend(["--reasoning-budget", budget])

        self._log_path.parent.mkdir(parents=True, exist_ok=True)
        await self.stop()
        with self._log_path.open("a", encoding="utf-8") as logf:
            self._proc = await asyncio.create_subprocess_exec(
                *cmd,
                stdout=logf,
                stderr=asyncio.subprocess.STDOUT,
                env=env,
                start_new_session=True,
            )
        self.state = LlamaServerState(
            running=True,
            status="starting",
            pid=self._proc.pid,
            backend=backend,
            model=str(model_path),
            ctx_size=ctx_size,
            kv_cache=kv_cache,
        )
        return self.state

    async def stop(self) -> None:
        if self._proc and self._proc.returncode is None:
            with suppress(ProcessLookupError):
                os.killpg(self._proc.pid, signal.SIGTERM)
            try:
                await asyncio.wait_for(self._proc.wait(), 2)
            except TimeoutError:
                with suppress(ProcessLookupError):
                    os.killpg(self._proc.pid, signal.SIGKILL)
                await self._proc.wait()
        self.state.tok_per_sec = None
        self.state.prompt_tok_per_sec = None
        self.state.slots = []
        self.state.status = "stopped"
        self._proc = None
        self.state.running = False
        self.state.pid = None

    def backend(self, requested):
        try:
            built = json.loads((self.cfg.astra_home / "state/backend.json").read_text())["backend"]
        except (OSError, ValueError, KeyError):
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
                                self.state.slots = slots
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

    async def status(self):
        healthy = await self.health()
        if healthy:
            await self.fetch_metrics()
        if not self.state.running:
            self.state.backend = self.backend(self.cfg.default_backend)
        return dict(asdict(self.state), healthy=healthy)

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
