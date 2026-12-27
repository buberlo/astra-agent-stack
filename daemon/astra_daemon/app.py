from __future__ import annotations

import asyncio
import json
import logging
import os
from pathlib import Path
from typing import Any

from aiohttp import web

from .config import DaemonConfig
from .db import TaskStore
from .jobs import JobRunner
from .llama import LlamaController
from .models_catalog import CATALOG
from .system import battery_status, read_meminfo, read_thermal
from .tasks import AgentWorker

logger = logging.getLogger(__name__)


class AstraApp:
    def __init__(self, cfg: DaemonConfig) -> None:
        self.cfg = cfg
        self.store = TaskStore(cfg.db_path)  # type: ignore[arg-type]
        self.llama = LlamaController(cfg)
        self.jobs = JobRunner(cfg, self.store)
        self.worker = AgentWorker(cfg, self.store)
        self._bg_tasks: set[asyncio.Task[Any]] = set()
        self._log_tail_offset = 0

    def create_app(self) -> web.Application:
        app = web.Application(middlewares=[self._auth_middleware])
        app["astra"] = self
        routes = [
            web.get("/api/health", self.handle_health),
            web.get("/api/status", self.handle_status),
            web.post("/api/server/start", self.handle_server_start),
            web.post("/api/server/stop", self.handle_server_stop),
            web.post("/api/server/restart", self.handle_server_restart),
            web.get("/api/models", self.handle_models_list),
            web.post("/api/models/download", self.handle_models_download),
            web.delete("/api/models/{id}", self.handle_models_delete),
            web.post("/api/setup/run", self.handle_setup_run),
            web.get("/api/jobs/{job_id}/stream", self.handle_job_stream),
            web.get("/api/logs/stream", self.handle_logs_stream),
            web.post("/api/tasks", self.handle_tasks_create),
            web.get("/api/tasks", self.handle_tasks_list),
            web.get("/api/tasks/{task_id}", self.handle_tasks_get),
            web.get("/api/tasks/{task_id}/stream", self.handle_task_stream),
            web.post("/api/tasks/{task_id}/cancel", self.handle_tasks_cancel),
        ]
        app.add_routes(routes)
        return app

    @web.middleware
    async def _auth_middleware(self, request: web.Request, handler):  # type: ignore[no-untyped-def]
        token = self.cfg.bearer_token
        if token:
            auth = request.headers.get("Authorization", "")
            if auth != f"Bearer {token}":
                return web.json_response({"error": "unauthorized"}, status=401)
        return await handler(request)

    async def handle_health(self, request: web.Request) -> web.Response:
        return web.json_response({"status": "ok", "version": "0.1.0"})

    async def handle_status(self, request: web.Request) -> web.Response:
        await self.llama.fetch_metrics()
        llama_ok = await self.llama.health()
        self.llama.state.running = llama_ok or bool(self.llama.state.pid)
        mem = read_meminfo()
        payload = {
            "daemon": {"host": self.cfg.host, "port": self.cfg.port},
            "llama_server": {
                "healthy": llama_ok,
                "pid": self.llama.state.pid,
                "backend": self.llama.state.backend,
                "model": self.llama.state.model,
                "ctx_size": self.llama.state.ctx_size,
                "kv_cache": self.llama.state.kv_cache,
                "tok_per_sec": self.llama.state.tok_per_sec,
                "slots": self.llama.state.slots,
            },
            "system": {
                "meminfo_kb": mem,
                "thermal": read_thermal(),
                "battery": battery_status(),
                "wake_lock": os.environ.get("TERMUX_WAKE_LOCK", "unknown"),
            },
        }
        return web.json_response(payload)

    async def handle_server_start(self, request: web.Request) -> web.Response:
        body = await request.json()
        state = await self.llama.start(
            model=body["model"],
            backend=body.get("backend"),
            ctx_size=body.get("ctx_size"),
            kv_cache=body.get("kv_cache"),
        )
        return web.json_response({"ok": True, "state": state.__dict__})

    async def handle_server_stop(self, request: web.Request) -> web.Response:
        await self.llama.stop()
        return web.json_response({"ok": True})

    async def handle_server_restart(self, request: web.Request) -> web.Response:
        body = await request.json()
        await self.llama.stop()
        state = await self.llama.start(
            model=body["model"],
            backend=body.get("backend"),
            ctx_size=body.get("ctx_size"),
            kv_cache=body.get("kv_cache"),
        )
        return web.json_response({"ok": True, "state": state.__dict__})

    def _scan_models(self) -> list[dict[str, Any]]:
        out: list[dict[str, Any]] = []
        for mid, url in CATALOG.items():
            out.append({"id": mid, "catalog_url": url, "installed": False})
        if self.cfg.models_dir.is_dir():
            for f in sorted(self.cfg.models_dir.glob("*.gguf")):
                out.append(
                    {
                        "id": f.stem,
                        "path": str(f),
                        "installed": True,
                        "size_bytes": f.stat().st_size,
                    }
                )
            for f in sorted(self.cfg.models_dir.glob("*__*.gguf")):
                mid = f.name.split("__", 1)[0]
                out.append(
                    {
                        "id": mid,
                        "path": str(f),
                        "installed": True,
                        "size_bytes": f.stat().st_size,
                    }
                )
        return out

    async def handle_models_list(self, request: web.Request) -> web.Response:
        return web.json_response({"models": self._scan_models(), "catalog": CATALOG})

    async def handle_models_download(self, request: web.Request) -> web.Response:
        body = await request.json()
        model_id = body["id"]
        url = body.get("url") or CATALOG.get(model_id)
        if not url:
            return web.json_response({"error": "unknown model"}, status=400)
        job_id = self.store.create_job("model-download")
        script = Path(__file__).resolve().parents[2] / "termux" / "download-model.sh"
        if not script.is_file():
            script = self.cfg.astra_home / "download-model.sh"
        task = asyncio.create_task(self.jobs.run_script(job_id, script, ["download", model_id, url]))
        self._track(task)
        return web.json_response({"job_id": job_id})

    async def handle_models_delete(self, request: web.Request) -> web.Response:
        model_id = request.match_info["id"]
        removed = []
        for pattern in (f"{model_id}__*.gguf", f"{model_id}.gguf"):
            for f in self.cfg.models_dir.glob(pattern):
                f.unlink(missing_ok=True)
                removed.append(str(f))
        return web.json_response({"removed": removed})

    async def handle_setup_run(self, request: web.Request) -> web.Response:
        body = await request.json()
        kind = body.get("kind", "bootstrap")
        job_id = self.store.create_job(kind)
        script = self.jobs.script_for_kind(kind)
        if not script or not script.is_file():
            self.store.update_job(job_id, 0, "script not found", status="failed")
            return web.json_response({"error": "script not found", "kind": kind}, status=400)
        task = asyncio.create_task(self.jobs.run_script(job_id, script))
        self._track(task)
        return web.json_response({"job_id": job_id})

    async def handle_job_stream(self, request: web.Request) -> web.StreamResponse:
        job_id = request.match_info["job_id"]
        resp = web.StreamResponse(
            status=200,
            headers={"Content-Type": "text/event-stream", "Cache-Control": "no-cache"},
        )
        await resp.prepare(request)
        async for line in self.jobs.stream_lines(job_id):
            await resp.write(f"data: {json.dumps({'line': line})}\n\n".encode())
        await resp.write(b"data: {\"done\": true}\n\n")
        return resp

    async def handle_logs_stream(self, request: web.Request) -> web.StreamResponse:
        source = request.query.get("source", "daemon")
        path = self.cfg.astra_home / "logs" / ("llama-server.log" if source == "llama" else "daemon.log")
        resp = web.StreamResponse(
            status=200,
            headers={"Content-Type": "text/event-stream", "Cache-Control": "no-cache"},
        )
        await resp.prepare(request)
        offset = 0
        for _ in range(120):
            if path.is_file():
                text = path.read_text(encoding="utf-8", errors="replace")
                if len(text) > offset:
                    chunk = text[offset:]
                    offset = len(text)
                    for ln in chunk.splitlines():
                        await resp.write(f"data: {json.dumps({'line': ln})}\n\n".encode())
            await asyncio.sleep(0.5)
        return resp

    async def handle_tasks_create(self, request: web.Request) -> web.Response:
        body = await request.json()
        prompt = body.get("prompt", "").strip()
        if not prompt:
            return web.json_response({"error": "prompt required"}, status=400)
        task_id = self.store.create_task(prompt)
        t = asyncio.create_task(self.worker.run_task(task_id, prompt))
        self._track(t)
        return web.json_response({"task_id": task_id})

    async def handle_tasks_list(self, request: web.Request) -> web.Response:
        return web.json_response({"tasks": self.store.list_tasks()})

    async def handle_tasks_get(self, request: web.Request) -> web.Response:
        task = self.store.get_task(request.match_info["task_id"])
        if not task:
            return web.json_response({"error": "not found"}, status=404)
        return web.json_response(task)

    async def handle_task_stream(self, request: web.Request) -> web.StreamResponse:
        task_id = request.match_info["task_id"]
        after = int(request.query.get("after", "0"))
        resp = web.StreamResponse(
            status=200,
            headers={"Content-Type": "text/event-stream", "Cache-Control": "no-cache"},
        )
        await resp.prepare(request)
        last = after
        for _ in range(600):
            events = self.store.events_since(task_id, last)
            for ev in events:
                last = ev["seq"]
                await resp.write(f"data: {json.dumps(ev)}\n\n".encode())
            task = self.store.get_task(task_id)
            if task and task["status"] in ("completed", "failed", "cancelled"):
                break
            await asyncio.sleep(0.3)
        return resp

    async def handle_tasks_cancel(self, request: web.Request) -> web.Response:
        task_id = request.match_info["task_id"]
        self.worker.cancel(task_id)
        return web.json_response({"cancelled": True})

    def _track(self, task: asyncio.Task[Any]) -> None:
        self._bg_tasks.add(task)
        task.add_done_callback(self._bg_tasks.discard)


def run_server(cfg: DaemonConfig | None = None) -> None:
    cfg = cfg or DaemonConfig.load()
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s %(message)s")
    astra = AstraApp(cfg)
    web.run_app(astra.create_app(), host=cfg.host, port=cfg.port)