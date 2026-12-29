from __future__ import annotations

import asyncio
import errno
import secrets
import signal
import shutil
import tempfile
import os
import json
import logging
import socket
import threading
import re
from pathlib import Path
from typing import Any

import aiohttp
from aiohttp import web
from aiohttp.helpers import content_disposition_header

from . import __version__, artifacts, remote
from .android_sdk import android_sdk_status
from .bots import BotError
from .config import INFERENCE_KEYS, DaemonConfig, validate_inference
from .db import TaskStore
from .embeddings import MODEL_NAME, MODEL_SIZE, Embedder
from .events import stream
from .jobs import JobRunner
from .llama import LlamaController
from .lock import DaemonAlreadyRunning, acquire_singleton_lock
from .logs import stream_logs
from .model_storage import (
    catalog_files, check_disk_space, model_files, remaining_bytes, remove_file, scan_models,
)
from .models_catalog import CATALOG, CATALOG_INFO
from .tasks import AgentWorker
from .termux_props import allow_external_apps_enabled
from .tools import PROFILES, SPECS, Workspace, device_status, limit, resolve_tools
from .workspace_index import WorkspaceIndex

logger = logging.getLogger(__name__)


class AstraApp:
    def __init__(self, cfg: DaemonConfig) -> None:
        self.cfg = cfg
        cfg.ensure_remote_token()
        self.remote_lock = asyncio.Lock()
        self.runner: web.AppRunner | None = None
        self.site: web.TCPSite | None = None
        self.remote_connections: set[asyncio.Transport] = set()
        self.store = TaskStore(cfg.db_path or cfg.astra_home / "state/daemon.sqlite")
        self.llama = LlamaController(cfg)
        self.jobs = JobRunner(cfg, self.store)
        self.worker = AgentWorker(cfg, self.store, self.llama)
        self.embedder = self.worker.memory.embedder = Embedder(cfg)
        self.workspace_index = self.worker.workspace_index = WorkspaceIndex(cfg, self.embedder)
        self._embed_job: asyncio.Task[None] | None = None
        self._embed_cancel = threading.Event()
        self._embed_progress: dict[str, Any] = {}
        self._embed_error: str | None = None
        self._embed_api_lock = asyncio.Lock()
        self._custom_downloads: set[str] = set()
        self._bg_tasks: set[asyncio.Task[Any]] = set()
        self.workspace = Workspace(cfg)
        self.benchmark_lock = asyncio.Lock()
        self.server_lock = asyncio.Lock()
        # Set by POST /api/daemon/stop-all: llama-server must not be started
        # again, and lifecycle cleanup stops it instead of leaving it running.
        self.stop_all_requested = False
        self._exit_scheduled = False
        self._exit_handle: asyncio.TimerHandle | None = None

    def create_app(self) -> web.Application:
        app = web.Application(middlewares=[self._auth_middleware])
        app[ASTRA_KEY] = self
        app.cleanup_ctx.append(self.lifecycle)
        routes = [
            web.get("/", self.handle_web),
            web.get("/web/{filename}", self.handle_web),
            web.get("/favicon.ico", self.handle_web),
            web.get("/api/remote/info", self.handle_remote_info),
            web.post("/api/remote/config", self.handle_remote_config),
            web.post("/api/remote/token/rotate", self.handle_rotate),
            web.post("/api/remote/login", self.handle_login),
            web.post("/api/remote/logout", self.handle_logout),
            web.get("/v1/models", self.handle_openai),
            web.post("/v1/chat/completions", self.handle_openai),
            web.get("/api/health", self.handle_health),
            web.get("/api/status", self.handle_status),
            web.post("/api/server/start", self.handle_server_start),
            web.post("/api/server/stop", self.handle_server_stop),
            web.post("/api/daemon/stop-all", self.handle_stop_all),
            web.post("/api/server/restart", self.handle_server_start),
            web.get("/api/settings", self.handle_settings),
            web.post("/api/settings", self.handle_settings),
            web.get("/api/models", self.handle_models_list),
            web.post("/api/models/download", self.handle_models_download),
            web.delete("/api/models/{id}", self.handle_models_delete),
            web.post("/api/setup/{kind}", self.handle_setup_run),
            web.post("/api/tasks/{task_id}/messages", self.handle_messages),
            web.get("/api/workspace/apks", self.handle_apks),
            web.get("/api/workspace/download", self.handle_download),
            web.get("/api/workspace/files", self.handle_files),
            web.get("/api/workspace/file", self.handle_file),
            web.get("/api/workspace/artifact", self.handle_artifact),
            web.post("/api/benchmarks/run", self.handle_benchmark),
            web.get("/api/benchmarks", self.handle_benchmarks),
            web.get("/api/jobs", self.handle_jobs_list),
            web.get("/api/jobs/{job_id}/stream", self.handle_job_stream),
            web.post("/api/jobs/{job_id}/cancel", self.handle_job_cancel),
            web.get("/api/logs/stream", self.handle_logs_stream),
            web.get("/api/memory", self.list_memories),
            web.post("/api/memory", self.save_memory),
            web.delete("/api/memory/{id}", self.delete_memory),
            web.get("/api/workspace/index", self.workspace_status),
            web.post("/api/workspace/index", self.workspace_status),
            web.post("/api/workspace/index/reindex", self.workspace_reindex),
            web.get("/api/workspace/search", self.workspace_search),
            web.get("/api/semantic-memory", self.semantic_memory),
            web.post("/api/semantic-memory", self.semantic_memory),
            web.delete("/api/semantic-memory", self.semantic_memory),
            web.get("/api/bots", self.list_bots),
            web.post("/api/bots", self.create_bot),
            web.get("/api/bots/tool-profiles", self.tool_profiles),
            web.post("/api/bots/reorder", self.reorder_bots),
            web.get("/api/bots/{id}", self.get_bot),
            web.patch("/api/bots/{id}", self.patch_bot),
            web.delete("/api/bots/{id}", self.delete_bot),
            web.post("/api/bots/{id}/reset", self.reset_bot),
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
        cfg = self.cfg
        local = remote.is_loopback(request)
        if not local and not cfg.remote_access_enabled:
            return web.json_response({"error": "Remote access is disabled"}, status=403)
        if local and not remote.local_host(request.host) and request.host != f"{cfg.host}:{cfg.port}":
            return web.json_response({"error": "Invalid local host"}, status=403)
        origin = request.headers.get("Origin")
        if origin and origin != f"{request.scheme}://{request.host}":
            return web.json_response({"error": "Cross-origin request denied"}, status=403)
        public = (
            request.method in ("GET", "HEAD")
            and (request.path in ("/", "/favicon.ico") or request.path.startswith("/web/"))
        ) or (request.method == "POST" and request.path in ("/api/remote/login", "/api/remote/logout"))
        if not public and (not local or cfg.bearer_token):
            auth = request.headers.get("Authorization", "")
            bearer = auth[7:] if auth.startswith("Bearer ") else ""
            allowed = remote.matches(bearer, cfg.bearer_token)
            if not local:
                allowed = allowed or remote.matches(bearer, cfg.remote_token) or remote.valid_session(
                    cfg.remote_token, request.cookies.get(remote.COOKIE, "")
                )
            if not allowed:
                return web.json_response({"error": "unauthorized"}, status=401)
        transport = request.transport
        if not local and transport is not None:
            self.remote_connections.add(transport)
        try:
            return await handler(request)
        except BotError as exc:
            return web.json_response({"error": exc.code, "message": str(exc)}, status=exc.status)
        except PermissionError as exc:
            return web.json_response({"error": str(exc)}, status=403)
        except FileNotFoundError as exc:
            return web.json_response({"error": str(exc)}, status=404)
        except (KeyError, ValueError, TypeError, NotADirectoryError) as exc:
            return web.json_response({"error": str(exc)}, status=400)
        finally:
            self.remote_connections.discard(transport)

    async def handle_web(self, request):
        headers = {
            "X-Content-Type-Options": "nosniff",
            "X-Frame-Options": "DENY",
            "Referrer-Policy": "no-referrer",
            "Content-Security-Policy": "default-src 'self'; frame-ancestors 'none'; base-uri 'none'",
        }
        if request.path == "/favicon.ico":
            return web.Response(status=204, headers=headers)
        name = request.match_info.get("filename", "index.html")
        if name not in ("index.html", "styles.css", "app.js"):
            raise web.HTTPNotFound()
        return web.FileResponse(Path(__file__).parent / "web" / name, headers=headers)

    async def handle_remote_info(self, request):
        # Only authenticated or loopback requests reach this handler.
        data = await asyncio.to_thread(remote.info, self.cfg)
        return web.json_response(dict(data, token=self.cfg.remote_token), headers={"Cache-Control": "no-store"})

    async def handle_login(self, request):
        if not remote.matches((await body_json(request)).get("token"), self.cfg.remote_token):
            return web.json_response({"error": "Invalid access token"}, status=401)
        response = web.json_response({"ok": True})
        response.set_cookie(remote.COOKIE, remote.session(self.cfg.remote_token),
                            httponly=True, samesite="Strict", path="/")
        return response

    async def handle_logout(self, request):
        response = web.json_response({"ok": True})
        response.del_cookie(remote.COOKIE, path="/")
        return response

    def close_remote_streams(self, request):
        for transport in self.remote_connections:
            if transport is not request.transport:
                transport.close()

    async def handle_rotate(self, request):
        async with self.remote_lock:
            token = secrets.token_urlsafe(24)
            self.cfg.save_remote_config(self.cfg.remote_access_enabled, token)
            self.close_remote_streams(request)
            return web.json_response({"ok": True, "token": token}, headers={"Cache-Control": "no-store"})

    async def listen(self, runner, host):
        for attempt in range(5):
            site = web.TCPSite(runner, host, self.cfg.port)
            try:
                await site.start()
            except OSError as exc:
                if site in runner.sites:
                    await site.stop()
                if exc.errno != errno.EADDRINUSE or attempt == 4:
                    raise
                await asyncio.sleep(0.05)
            else:
                self.site = site
                if not self.cfg.port:
                    self.cfg.port = runner.addresses[0][1]
                return

    async def change_access(self, request, enabled):
        async with self.remote_lock:
            old_host = self.cfg.bind_host
            host = "0.0.0.0" if enabled else self.cfg.host
            runner = self.runner if self.site and host != old_host else None
            if runner:
                await self.site.stop()
                self.site = None
            try:
                if runner:
                    await self.listen(runner, host)
                self.cfg.save_remote_config(enabled, self.cfg.remote_token)
            except Exception:
                if runner:
                    if self.site:
                        await self.site.stop()
                    await self.listen(runner, old_host)
                raise
            if not enabled:
                self.close_remote_streams(request)

    async def handle_remote_config(self, request):
        enabled = (await body_json(request)).get("enabled")
        if not isinstance(enabled, bool):
            raise ValueError("enabled must be a boolean")
        # A disconnect must not interrupt the transition between sockets.
        try:
            await asyncio.shield(self.change_access(request, enabled))
        except OSError:
            logger.exception("Could not change remote access")
            return web.json_response({"error": "Could not change remote access"}, status=500)
        return await self.handle_remote_info(request)

    async def handle_openai(self, request):
        body = await body_json(request) if request.method == "POST" else None
        url = self.cfg.llama_server_url.rstrip("/") + request.path
        response = None
        try:
            async with self.llama.session.request(
                request.method, url, json=body, allow_redirects=False,
                timeout=aiohttp.ClientTimeout(total=None, sock_connect=5, sock_read=300),
            ) as upstream:
                if not (body and body.get("stream") is True and upstream.status == 200):
                    return web.Response(body=await upstream.read(), status=upstream.status,
                                        content_type="application/json")
                response = web.StreamResponse(headers={
                    "Content-Type": "text/event-stream", "Cache-Control": "no-cache",
                    "X-Accel-Buffering": "no",
                })
                await response.prepare(request)
                async for chunk in upstream.content.iter_any():
                    await response.write(chunk)
                await response.write_eof()
                return response
        except (aiohttp.ClientError, TimeoutError):
            if response and response.prepared:
                raise
            return web.json_response(
                {"error": {"message": "llama-server is not running", "type": "server_error"}}, status=503
            )

    async def serve(self, stop: asyncio.Event | None = None):
        self.runner = web.AppRunner(self.create_app(), handler_cancellation=True)
        loop = asyncio.get_running_loop()
        signals = [] if stop else [signal.SIGINT, signal.SIGTERM]
        stop = stop or asyncio.Event()
        for sig in signals:
            loop.add_signal_handler(sig, stop.set)
        try:
            await self.runner.setup()
            await self.listen(self.runner, self.cfg.bind_host)
            await stop.wait()
        finally:
            for sig in signals:
                loop.remove_signal_handler(sig)
            await self.runner.cleanup()

    async def lifecycle(self, app):
        async with aiohttp.ClientSession() as session:
            self.llama.session = session
            try:
                await self.llama.reattach()
            except Exception:  # never prevent the daemon from starting
                logger.exception("llama-server re-attach failed")
            try:
                await asyncio.to_thread(self.embedder.reap_orphans)
            except Exception:  # never prevent the daemon from starting
                logger.exception("orphan embedder cleanup failed")
            try:
                await self.jobs.reap_orphans()
            except Exception:  # never prevent the daemon from starting
                logger.exception("orphan job cleanup failed")
            self.workspace_index.start()
            yield
            self._cancel_embed_job()
            self.workspace_index.cancel.set()
            await asyncio.to_thread(self.embedder.close)
            await self._stop_embed_job()
            await asyncio.to_thread(self.workspace_index.close)
            tasks = [*self._bg_tasks, *self.worker.active.values()]
            for task in tasks:
                task.cancel()
            await asyncio.gather(*tasks, return_exceptions=True)
            if self._exit_handle is not None:
                # Already shutting down; do not signal this process again.
                self._exit_handle.cancel()
            if self.stop_all_requested:
                await self.llama.stop()
            else:
                await self.llama.shutdown()

    async def handle_health(self, request):
        # Report cached tracking state only: /api/health must stay fast because
        # the sync script and the app probe it with short timeouts.
        llama = self.llama
        return web.json_response(
            {
                "status": "ok",
                "version": __version__,
                "pid": os.getpid(),
                "llama_server": {
                    "pid": llama.state.pid,
                    "running": llama.state.running,
                    "status": llama.state.status,
                    "attachment": llama.state.attachment,
                    "attached": llama.state.attached,
                    "adopted": llama.state.adopted,
                },
            }
        )

    async def handle_status(self, request):
        system = await device_status(self.cfg, self.llama, verbose=True)
        server = system.pop("llama_server")
        latest = self.store.benchmarks(1)
        return web.json_response(
            {
                "daemon": {"host": self.cfg.bind_host, "port": self.cfg.port, "version": __version__},
                "llama_server": server,
                "system": system,
                "android_sdk": android_sdk_status(),
                "models": self._scan_models(),
                "running_tasks": sum(not task.done() for task in self.worker.active.values()),
                "benchmark_running": self.benchmark_lock.locked(),
                "last_benchmark": latest[0] if latest else None,
                "termux": {"allow_external_apps": allow_external_apps_enabled()},
            }
        )

    async def handle_settings(self, request):
        if request.method == "POST":
            updates = await body_json(request)
            async with self.remote_lock:
                validate_inference(self.cfg.inference_settings() | updates)
                self.cfg.save_inference_settings(**updates)
        return web.json_response(self.cfg.inference_settings())

    async def handle_server_start(self, request):
        body = await body_json(request)
        async with self.server_lock:
            model = body.get("model") or self.llama.state.model
            if not isinstance(model, str) or not model:
                raise ValueError("model required")
            backend = body.get("backend") or self.cfg.default_backend
            kv = body.get("kv_cache") or self.cfg.default_kv_cache_type
            if backend not in ("cpu", "hexagon", "vulkan") or kv not in ("q4_0", "q8_0", "f16"):
                raise ValueError("Invalid backend or cache type")
            if self.stop_all_requested:
                raise web.HTTPConflict(text="Daemon is stopping (stop-all)")
            overrides = validate_inference({key: body[key] for key in INFERENCE_KEYS if key in body})
            # Explicit null clears a persisted value for this launch only.
            if "moe_cache_host_mib" in overrides and overrides["moe_cache_host_mib"] is None:
                overrides["moe_cache_host_mib"] = 0
            if "ple_path" in overrides and overrides["ple_path"] is None:
                overrides["ple_path"] = ""
            state = await self.llama.start(
                model=model,
                backend=backend,
                ctx_size=limit(body.get("ctx_size", self.cfg.default_ctx_size), 131072),
                kv_cache=kv,
                **overrides,
            )
            return web.json_response({"ok": True, "state": vars(state)})

    async def handle_server_stop(self, request):
        async with self.server_lock:
            await self.llama.stop()
        return web.json_response({"ok": True})

    def request_daemon_exit(self) -> None:
        # SIGTERM makes aiohttp run its graceful shutdown (lifecycle cleanup).
        os.kill(os.getpid(), signal.SIGTERM)

    async def handle_stop_all(self, request):
        """Stop llama-server and then shut the daemon down ("Stop all")."""
        async with self.server_lock:
            if not self._exit_scheduled:
                self.stop_all_requested = True
                # Pick up a llama-server started outside the daemon since the last poll.
                try:
                    await self.llama.reattach()
                    if self.llama.state.pid is None and await self.llama.health_answers():
                        self.stop_all_requested = False
                        raise web.HTTPConflict(
                            text="llama-server answers on the configured port but its pid is unknown; not stopping"
                        )
                    await self.llama.stop()
                except Exception:
                    if not self._exit_scheduled:
                        self.stop_all_requested = False
                    raise
                # Reply first, then terminate the daemon (once, even if retried).
                self._exit_scheduled = True
                self._exit_handle = asyncio.get_running_loop().call_later(0.2, self.request_daemon_exit)
        return web.json_response({"ok": True, "llama_stopped": True, "daemon_stopping": True})

    def _scan_models(self):
        active = self.llama.state.model if self.llama.state.running else None
        return scan_models(self.cfg.models_dir, active)

    async def handle_models_list(self, request):
        capabilities = await asyncio.to_thread(self.llama.get_capabilities)
        return web.json_response({
            "models": self._scan_models(), "catalog": CATALOG, "catalog_info": CATALOG_INFO,
            "llama_capabilities": capabilities,
            "models_dir_free_bytes": shutil.disk_usage(self.cfg.models_dir).free,
        })

    async def handle_models_delete(self, request):
        mid = request.match_info["id"]
        if self.store.running_job("download-model", mid):
            raise web.HTTPConflict(text="Cancel the download first")
        paths = list(model_files(self.cfg.models_dir, deleting=mid))
        if not paths:
            raise web.HTTPNotFound()
        if self.llama.state.running and any(str(p) == self.llama.state.model for p in paths):
            raise web.HTTPConflict(text="Stop the active model first")
        for path in paths:
            remove_file(path)
        return web.json_response({"ok": True, "removed": list(map(str, paths))})

    def launch(self, kind, args=None, target=None):
        script = self.jobs.script_for_kind(kind)
        if not script:
            raise ValueError("Unknown setup script")
        # One build/bootstrap or one download per model at a time: hand back the running job
        # so a reopened app re-attaches instead of starting a competing script.
        existing = self.store.running_job(kind, target)
        if existing:
            return web.json_response({"job_id": existing, "existing": True})
        job_id = self.store.create_job(kind, target)
        self.jobs.reserve(job_id)
        task = asyncio.create_task(self.jobs.run_script(job_id, script, args))
        self._bg_tasks.add(task)
        task.add_done_callback(self._bg_tasks.discard)
        if kind == "download-model" and args:
            if args[0] == "download-multi":
                task.add_done_callback(lambda _: Path(args[2]).unlink(missing_ok=True))
            elif args[2] != CATALOG.get(target):
                self._custom_downloads.add(job_id)
                task.add_done_callback(lambda _: self._custom_downloads.discard(job_id))
        return web.json_response({"job_id": job_id})

    async def handle_models_download(self, request):
        body = await body_json(request)
        mid = body["id"]
        entry = CATALOG_INFO.get(mid, {})
        files = entry.get("files")
        url = entry["url"] if files else body.get("url") or CATALOG.get(mid)
        if (
            not re.fullmatch(r"[a-zA-Z0-9][a-zA-Z0-9_.-]*", mid)
            or "__" in mid
            or not isinstance(url, str)
            or not url.startswith("https://")
        ):
            raise ValueError("Invalid model ID or URL")
        sha256 = body.get("sha256")
        if "sha256" in body and (
            not isinstance(sha256, str) or not re.fullmatch(r"[0-9a-fA-F]{64}", sha256)
        ):
            raise ValueError("sha256 must be 64 hexadecimal characters")
        # Android sends the catalog URL back explicitly.
        if url == CATALOG.get(mid):
            pinned = CATALOG_INFO[mid]["sha256"]
            if pinned and sha256 and sha256.lower() != pinned:
                raise ValueError("sha256 does not match the catalog digest")
            sha256 = pinned or sha256
        existing = self.store.running_job("download-model", mid)
        if existing:
            return web.json_response({"job_id": existing, "existing": True})
        # No await between this snapshot and launch registering the new job.
        running = [None if job["id"] in self._custom_downloads else job["target"]
                   for job in self.store.list_jobs(status="running", limit=-1)
                   if job["kind"] == "download-model"]
        needed = 0
        for target in [*running, mid]:
            info = CATALOG_INFO.get(target)
            if not info or not info["size_bytes"] or (target == mid and url != info["url"]):
                if running:
                    raise ValueError("Downloads with unknown sizes must run separately")
                continue
            needed += remaining_bytes(self.cfg.models_dir, target, catalog_files(info))
        check_disk_space(self.cfg.models_dir, needed)
        if files:
            with tempfile.NamedTemporaryFile(mode="w", dir=self.cfg.astra_home / "state",
                                             prefix="download-", suffix=".json", delete=False) as manifest:
                json.dump(files, manifest)
            try:
                return self.launch("download-model", ["download-multi", mid, manifest.name], target=mid)
            except Exception:
                Path(manifest.name).unlink(missing_ok=True)
                raise
        args = ["download", mid, url]
        if sha256:
            args.append(sha256.lower())
        return self.launch("download-model", args, target=mid)

    async def handle_setup_run(self, request):
        kind = request.match_info["kind"]
        body = await body_json(request) if kind in ("run", "android-sdk") else {}
        if kind == "run":
            kind = body.get("kind", "bootstrap")
        if kind == "android-sdk":
            force = body.get("force") is True
            return self.launch("install-android-sdk", ["--force"] if force else [])
        if kind not in ("bootstrap", "install-llama"):
            raise ValueError("Invalid setup kind")
        return self.launch(kind)

    async def handle_jobs_list(self, request):
        status = request.query.get("status") or None
        if status is not None and status not in ("running", "completed", "failed", "cancelled"):
            raise ValueError("Invalid job status filter")
        return web.json_response({"jobs": self.store.list_jobs(status, limit(request.query.get("limit", 50), 500))})

    async def handle_job_cancel(self, request):
        job_id = request.match_info["job_id"]
        if not self.store.job(job_id):
            raise web.HTTPNotFound()
        return web.json_response({"cancelled": self.jobs.cancel(job_id)})

    async def handle_job_stream(self, request):
        return await stream(request, self.jobs.broker, request.match_info["job_id"], self.store, job=True)

    async def handle_logs_stream(self, request):
        return await stream_logs(request, self.cfg.astra_home / "logs")

    async def list_memories(self, request):
        result = await asyncio.to_thread(self.worker.memory.search, request.query.get("q", ""),
                                         int(request.query.get("limit", 50)))
        return web.json_response(result)

    async def save_memory(self, request):
        item = await asyncio.to_thread(self.worker.memory.save, **await body_json(request))
        return web.json_response(item, status=200 if item["deduplicated"] else 201)

    async def delete_memory(self, request):
        result = await asyncio.to_thread(self.worker.memory.forget, request.match_info["id"])
        return web.json_response(result, status=200 if result["deleted"] else 404)

    async def workspace_status(self, request):
        if request.method == "POST":
            enabled = (await body_json(request)).get("enabled")
            if not isinstance(enabled, bool):
                raise ValueError("enabled must be a boolean")
            await asyncio.to_thread(self.workspace_index.toggle, enabled)
        return web.json_response(self.workspace_index.status())

    async def workspace_reindex(self, request):
        if not self.workspace_index.enabled:
            raise ValueError("Workspace indexing is disabled")
        await asyncio.to_thread(self.workspace_index.start)
        return web.json_response(self.workspace_index.status(), status=202)

    async def workspace_search(self, request):
        params = request.query
        result = await asyncio.to_thread(self.workspace_index.search, params.get("q"),
                                         int(params.get("top_k", 3)), params.get("glob", "*"))
        return web.json_response(result)

    def _start_embed_job(self):
        if self._embed_job is not None and not self._embed_job.done():
            return
        self._embed_cancel = threading.Event()
        self._embed_progress = {}
        self._embed_error = None
        cancel = self._embed_cancel

        async def run():
            try:
                if not self.embedder.installed:
                    await asyncio.to_thread(self.embedder.download, cancel, self._embed_progress)
                if cancel.is_set():
                    return
                self.embedder.set_enabled(True)
                try:
                    await asyncio.to_thread(self.worker.memory.index_all)
                except Exception:  # noqa: BLE001 - embedder.last_error reports this until recovery
                    logger.info("Semantic memory indexing stopped early")
                if not cancel.is_set():
                    await asyncio.to_thread(self.workspace_index.start)
            except asyncio.CancelledError:
                raise
            except Exception as exc:  # noqa: BLE001 - surfaced through the status endpoint
                if not cancel.is_set():
                    self._embed_error = str(exc) or type(exc).__name__
                    logger.warning("Semantic memory setup failed: %s", self._embed_error)

        self._embed_job = asyncio.create_task(run())

    def _cancel_embed_job(self):
        self._embed_cancel.set()
        response = self._embed_progress.get("response")
        sock = getattr(getattr(getattr(response, "fp", None), "raw", None), "_sock", None)
        if sock is not None:
            try:
                sock.shutdown(socket.SHUT_RDWR)
            except OSError:
                pass

    async def _stop_embed_job(self):
        self._cancel_embed_job()
        job, self._embed_job = self._embed_job, None
        if job is not None:
            await asyncio.gather(job, return_exceptions=True)

    async def semantic_memory(self, request):
        embedder = self.embedder
        if request.method == "POST":
            body = await body_json(request)
            enabled = body.get("enabled")
            if not isinstance(enabled, bool):
                raise ValueError("enabled must be a boolean")
            async with self._embed_api_lock:
                if enabled:
                    if embedder.binary() is None:
                        return web.json_response({"error": "Install llama-server in Setup first"}, status=409)
                    if embedder.installed:
                        await asyncio.to_thread(embedder.set_enabled, True)
                    self._start_embed_job()
                else:
                    self._cancel_embed_job()
                    await asyncio.to_thread(embedder.set_enabled, False)
                    await self._stop_embed_job()
                    await asyncio.to_thread(embedder.set_enabled, False)
                    await asyncio.to_thread(self.workspace_index.clear_vectors)
                    self._embed_error = None
        elif request.method == "DELETE":
            async with self._embed_api_lock:
                self._cancel_embed_job()
                await asyncio.to_thread(embedder.set_enabled, False)
                await self._stop_embed_job()
                await asyncio.to_thread(embedder.set_enabled, False)
                await asyncio.to_thread(self.workspace_index.clear_vectors)
                await asyncio.to_thread(embedder.model_path.unlink, missing_ok=True)
                await asyncio.to_thread(self.worker.memory.clear_embeddings)
                self._embed_error = None
        busy = self._embed_job is not None and not self._embed_job.done()
        indexed, total = await asyncio.to_thread(self.worker.memory.embedding_counts)
        if busy and not self._embed_cancel.is_set():
            state = "indexing" if embedder.installed else "downloading"
        elif embedder.enabled:
            state = "ready"
        else:
            state = "off"
        return web.json_response({
            "state": state, "enabled": embedder.enabled, "installed": embedder.installed,
            "model": MODEL_NAME, "quantization": "q8_0", "size_bytes": MODEL_SIZE,
            "downloaded_bytes": self._embed_progress.get("downloaded", 0) if state == "downloading" else 0,
            "indexed": indexed, "total": total,
            "error": self._embed_error or embedder.last_error,
        })

    async def list_bots(self, request):
        return web.json_response({"bots": self.store.bots.list(archived=request.query.get("archived") == "1")})

    async def create_bot(self, request):
        return web.json_response(self.store.bots.save(await body_json(request)), status=201)

    async def tool_profiles(self, request):
        profiles = [{"id": name, "tools": sorted(resolve_tools(name))} for name in PROFILES]
        return web.json_response({"profiles": profiles, "tools": sorted(SPECS)})

    async def reorder_bots(self, request):
        self.store.bots.reorder((await body_json(request)).get("ids"))
        return web.json_response({"bots": self.store.bots.list()})

    async def get_bot(self, request):
        return web.json_response(self.store.bots.get(request.match_info["id"]))

    async def patch_bot(self, request):
        return web.json_response(self.store.bots.save(await body_json(request), request.match_info["id"]))

    async def delete_bot(self, request):
        self.store.bots.delete(request.match_info["id"], request.query.get("chats", "keep"))
        return web.json_response({"deleted": True, "id": request.match_info["id"]})

    async def reset_bot(self, request):
        return web.json_response(self.store.bots.save({}, request.match_info["id"], reset=True))

    async def handle_tasks_create(self, request):
        body = await body_json(request)
        prompt = required(body, "prompt")
        options = turn_options(body)
        for field in ("title", "system_prompt"):
            if body.get(field) is not None and not isinstance(body[field], str):
                raise ValueError(f"{field} must be a string")
        incognito = body.get("incognito", False)
        if not isinstance(incognito, bool):
            raise ValueError("incognito must be a boolean")
        bot_id = body.get("bot_id", "astra")
        key = self.store.create_task(prompt, body.get("title"), body.get("system_prompt"), incognito, bot_id)
        self.worker.start(key, 1, **options)
        return web.json_response({"task_id": key, "bot_id": bot_id, "turn": 1, "status": "running"}, status=201)

    def task(self, request):
        task = self.store.get_task(request.match_info["task_id"])
        if not task:
            raise web.HTTPNotFound()
        return task

    async def handle_messages(self, request):
        body = await body_json(request)
        task = self.task(request)
        if task["status"] == "running":
            raise web.HTTPConflict()
        turn = self.worker.continue_task(task["id"], required(body, "content"), **turn_options(body))
        return web.json_response({"task_id": task["id"], "bot_id": task["bot_id"], "turn": turn, "status": "running"}, status=202)

    async def handle_tasks_list(self, request):
        tasks = self.store.list_tasks(limit(request.query.get("limit", 50), 500), request.query.get("bot_id"))
        return web.json_response({"tasks": tasks})

    async def handle_tasks_get(self, request):
        task = self.task(request)
        key = task["id"]
        if task["status"] == "running" and key in self.worker.activity:
            task["activity"] = self.worker.activity[key].state
        task.update(
            messages=self.store.messages(key),
            events=self.store.events_since(key),
            metrics=json.loads(task.pop("metrics_json") or "null"),
        )
        return web.json_response(task)

    async def handle_task_stream(self, request):
        return await stream(request, self.worker.broker, request.match_info["task_id"], self.store)

    async def handle_tasks_cancel(self, request):
        cancelled = await self.worker.cancel_task(self.task(request)["id"])
        return web.json_response({"cancelled": cancelled})

    def _scan_apks(self):
        apks = []
        for parent, dirs, names in os.walk(self.workspace.root):
            if "build" in dirs:
                dirs.remove("build")
            for name in names:
                if not name.lower().endswith(".apk"):
                    continue
                path = Path(parent) / name
                if path.is_symlink() or not path.is_file():
                    continue
                try:
                    stat = path.stat()
                except FileNotFoundError:
                    continue
                apks.append({
                    "name": name,
                    "path": self.workspace.rel(path),
                    "size_bytes": stat.st_size,
                    "modified_at": stat.st_mtime,
                })
        return sorted(apks, key=lambda item: item["modified_at"], reverse=True)

    async def handle_apks(self, request):
        return web.json_response({"apks": await asyncio.to_thread(self._scan_apks)})

    async def handle_download(self, request):
        relative = request.query.get("path", "")
        if not relative:
            raise ValueError("path required")
        path = self.workspace.resolve(relative)
        if not path.is_file():
            raise ValueError("Expected a regular workspace file")
        mime = "application/octet-stream"
        if path.suffix.lower() == ".apk":
            mime = "application/vnd.android.package-archive"
        response = web.StreamResponse(headers={
            "Content-Type": mime,
            "Content-Disposition": content_disposition_header("attachment", filename=path.name),
        })
        with path.open("rb") as source:
            response.content_length = os.fstat(source.fileno()).st_size
            await response.prepare(request)
            while chunk := await asyncio.to_thread(source.read, 65536):
                await response.write(chunk)
        return response

    async def handle_files(self, request):
        q = request.query
        result = await asyncio.to_thread(
            self.workspace.list_dir,
            q.get("path") or ".",
            q.get("recursive") in ("true", "1"),
            q.get("max_entries", 200),
        )
        return web.json_response(dict(root=str(self.workspace.root), **result))

    async def handle_artifact(self, request):
        data = await asyncio.to_thread(artifacts.snapshot, self.workspace, request.query.get("path", ""))
        self.worker.artifact_history.attach(request.query.get("task_id"), data)
        return web.json_response(data, headers={"Cache-Control": "no-store"})

    async def handle_file(self, request):
        q = request.query
        return web.json_response(
            await asyncio.to_thread(self.workspace.preview, q["path"], q.get("max_bytes", 262144))
        )

    async def handle_benchmarks(self, request):
        return web.json_response(
            {"benchmarks": self.store.benchmarks(limit(request.query.get("limit", 20), 100))}
        )

    async def handle_benchmark(self, request):
        body = await body_json(request)
        if self.benchmark_lock.locked() or self.server_lock.locked():
            raise web.HTTPConflict()
        async with self.benchmark_lock, self.server_lock:
            if not await self.llama.health():
                raise web.HTTPServiceUnavailable()
            options = {
                "prompt_tokens": limit(body.get("prompt_tokens", 512), 8192),
                "gen_tokens": limit(body.get("gen_tokens", 128), 2048),
                "runs": limit(body.get("runs", 3), 10),
                "temperature": float(body.get("temperature", 0)),
            }
            try:
                result = await self.llama.benchmark(**options)
            except (aiohttp.ClientError, TimeoutError, RuntimeError, ValueError, KeyError, IndexError) as exc:
                return web.json_response({"error": str(exc)}, status=502)
            self.store.save_benchmark(result)
            return web.json_response(result)


ASTRA_KEY = web.AppKey("astra", AstraApp)


async def body_json(request):
    data = await request.json() if request.can_read_body else {}
    if not isinstance(data, dict):
        raise TypeError("Expected JSON object")
    return data


def required(body, key):
    value = body.get(key)
    if not isinstance(value, str) or not value.strip():
        raise ValueError(f"{key} required")
    return value.strip()


def turn_options(body):
    return {
        "max_tokens": limit(body["max_tokens"], 131072) if body.get("max_tokens") is not None else None,
        "max_turns": limit(body.get("max_turns", 8), 32),
        "temperature": float(body["temperature"]) if body.get("temperature") is not None else None,
    }


LOCK_WAIT_SECONDS = 10.0


def run_server(cfg: DaemonConfig | None = None) -> None:
    cfg = cfg or DaemonConfig.load()
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s %(message)s")
    db_path = cfg.db_path or cfg.astra_home / "state/daemon.sqlite"
    try:
        # Held (fd kept open) for the whole process; released by the kernel on exit.
        cfg_lock_fd = acquire_singleton_lock(db_path.parent / "daemon.lock", wait=LOCK_WAIT_SECONDS)
    except DaemonAlreadyRunning as exc:
        logger.error("%s; exiting", exc)
        raise SystemExit(1) from None
    logger.info("Holding daemon lock (fd %d)", cfg_lock_fd)
    asyncio.run(AstraApp(cfg).serve())
