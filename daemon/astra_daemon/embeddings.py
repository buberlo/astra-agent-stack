"""On-demand multilingual E5 embeddings for hybrid personal-memory search.

The 8-bit (Q8_0) multilingual-e5-small GGUF is served by a short-lived second
instance of the installed llama-server binary. Stored vectors are quantized to
signed 8-bit integers.
"""

from __future__ import annotations

import hashlib
import http.client
import json
import logging
import math
import operator
import os
import secrets
import shutil
import signal
import socket
import subprocess
import threading
import time
from array import array
from pathlib import Path
from urllib import request as http_client

from .procfs import ProcTable, cmdline_model

logger = logging.getLogger(__name__)

MODEL_NAME = "multilingual-e5-small"
MODEL_REVISION = "b6cac9615d4ecce28d7f22539b7322d695fc2886"
MODEL_FILE = "multilingual-e5-small-q8_0.gguf"
MODEL_URL = f"https://huggingface.co/TwinSunsLLC/multilingual-e5-small-gguf/resolve/{MODEL_REVISION}/{MODEL_FILE}"
MODEL_SHA256 = "e011debc1208e31bf7b6aebee2d9fc8bd2ca11694a77ed66ac9d0c9d0a877c93"
MODEL_SIZE = 132_439_008
MODEL_ID = MODEL_SHA256[:16]
DIMENSIONS = 384
# A distinct argv[0] keeps llama-server re-attach and sync probes from seeing it.
PROCESS_NAME = "astra-embedder"
MAX_INPUT_CHARS = 800


def open_url(url):
    req = http_client.Request(url, headers={"User-Agent": "astra-daemon"})
    return http_client.urlopen(req, timeout=30)


def query_text(text: str) -> str:
    return "query: " + " ".join(text[:MAX_INPUT_CHARS].split())


def passage_text(content: str, tags: str = "") -> str:
    body = f"{content} ({tags})" if tags else content
    return "passage: " + " ".join(body[:MAX_INPUT_CHARS].split())


def quantize(vector) -> bytes:
    """Encode a unit-normalized vector as little-endian scale + int8 values."""
    values = [float(v) for v in vector]
    if not values or not all(math.isfinite(v) for v in values):
        raise ValueError("invalid embedding")
    peak = max(abs(v) for v in values) or 1.0
    scale = array("f", [peak / 127.0])
    quantized = array("b", (round(v / peak * 127.0) for v in values))
    return scale.tobytes() + quantized.tobytes()


def dequantize(blob: bytes) -> array:
    return array("b", blob[4:])


def similarity(a: array, b: array) -> float:
    if len(a) != len(b):
        return 0.0
    dot = sum(map(operator.mul, a, b))
    norm = math.sqrt(sum(map(operator.mul, a, a)) * sum(map(operator.mul, b, b)))
    return dot / norm if norm else 0.0


class _TooLong(Exception):
    pass


class Embedder:
    def __init__(self, cfg, *, idle_s: float = 60.0, start_timeout: float = 15.0, cooldown_s: float = 60.0):
        self.cfg = cfg
        self.dir = Path(cfg.astra_home) / "embeddings"
        self.model_path = self.dir / MODEL_FILE
        self.disabled_path = self.dir / "disabled"
        self.log_path = Path(cfg.astra_home) / "logs" / "embedder.log"
        self.model_id = MODEL_ID
        self.idle_s, self.start_timeout, self.cooldown_s = idle_s, start_timeout, cooldown_s
        self._lock = threading.Lock()
        self._proc: subprocess.Popen | None = None
        self._port = 0
        self._key = ""
        self._timer: threading.Timer | None = None
        self._retry_at = 0.0
        self._closed = False
        self._halt = threading.Event()
        self.last_error: str | None = None

    @property
    def installed(self) -> bool:
        try:
            return self.model_path.stat().st_size == MODEL_SIZE
        except OSError:
            return False

    @property
    def enabled(self) -> bool:
        return self.installed and not self.disabled_path.exists()

    @property
    def available(self) -> bool:
        return not self._closed and time.monotonic() >= self._retry_at and self.enabled

    def binary(self) -> Path | None:
        custom = os.environ.get("LLAMA_SERVER_BIN")
        path = Path(custom) if custom else Path(self.cfg.astra_home) / "bin" / "llama-server"
        if path.is_file() and os.access(path, os.X_OK):
            return path
        found = shutil.which("llama-server")
        return Path(found) if found else None

    def reap_orphans(self, proc_root="/proc") -> int:
        """Stop embedders left behind when a previous daemon was killed."""
        table, count = ProcTable(proc_root), 0
        if not self.dir.is_dir():
            return 0
        for pid in table.pids():
            cmd = table.cmdline(pid) or []
            if (cmd and cmd[0] == PROCESS_NAME and "--embedding" in cmd
                    and cmdline_model(cmd) == str(self.model_path) and self._orphaned(table, pid)):
                try:
                    os.kill(pid, signal.SIGKILL)
                    count += 1
                except OSError:
                    pass
        return count

    @staticmethod
    def _orphaned(table, pid) -> bool:
        try:
            raw = (table.root / str(pid) / "stat").read_text(errors="replace")
            parent = int(raw[raw.rfind(")") + 2:].split()[1])
        except (OSError, ValueError, IndexError):
            return False
        owner = " ".join(table.cmdline(parent) or [])
        return parent != os.getpid() and "astra_daemon" not in owner and "astra-daemon" not in owner

    def _halted(self) -> bool:
        return self._closed or self._halt.is_set()

    def embed(self, texts: list[str]) -> list[bytes]:
        with self._lock:
            if self._halted() or not self.enabled:
                raise RuntimeError("Semantic memory is disabled")
            if time.monotonic() < self._retry_at:
                raise RuntimeError("Embedder is cooling down after a failure")
            self._cancel_timer()
            try:
                self._ensure_started()
                result = []
                for start in range(0, len(texts), 8):
                    if self._halted():
                        raise RuntimeError("Embedder was stopped")
                    result.extend(quantize(vector) for vector in self._embed_batch(texts[start:start + 8]))
            except Exception as exc:
                self._stop()
                if self._halted():
                    raise
                self._retry_at = time.monotonic() + self.cooldown_s
                self.last_error = str(exc) or type(exc).__name__
                logger.warning("Embedding failed, using keyword memory search: %s", self.last_error)
                raise
            self.last_error = None
            self._timer = threading.Timer(self.idle_s, self._idle_stop)
            self._timer.daemon = True
            self._timer.start()
            return result

    def _embed_batch(self, texts: list[str]) -> list[list[float]]:
        if len(texts) == 1:
            return [self._embed_one(texts[0])]
        try:
            data = self._request("POST", "/v1/embeddings", {"input": texts, "model": MODEL_NAME})
        except (_TooLong, RuntimeError):
            if self._proc is None or self._proc.poll() is not None:
                raise
            vectors = []
            for text in texts:
                if self._halted():
                    raise RuntimeError("Embedder was stopped")
                vectors.append(self._embed_one(text))
            return vectors
        rows = sorted(data["data"], key=lambda row: row["index"])
        vectors = [row["embedding"] for row in rows]
        if len(vectors) != len(texts) or any(len(v) != DIMENSIONS for v in vectors):
            raise ValueError("unexpected embedding response")
        return vectors

    def _embed_one(self, text: str) -> list[float]:
        while True:
            try:
                data = self._request("POST", "/v1/embeddings", {"input": text, "model": MODEL_NAME})
                break
            except _TooLong:
                if len(text) < 64:
                    raise
                text = text[: len(text) * 2 // 3]
        vector = data["data"][0]["embedding"]
        if len(vector) != DIMENSIONS:
            raise ValueError(f"unexpected embedding size {len(vector)}")
        return vector

    def _request(self, method, path, body=None, timeout=10.0):
        conn = http.client.HTTPConnection("127.0.0.1", self._port, timeout=timeout)
        try:
            headers = {"Authorization": f"Bearer {self._key}", "Content-Type": "application/json"}
            payload_out = json.dumps(body).encode() if body is not None else None
            conn.request(method, path, body=payload_out, headers=headers)
            response = conn.getresponse()
            payload = response.read()
        finally:
            conn.close()
        if response.status == 400:
            raise _TooLong(payload[:200].decode(errors="replace"))
        if response.status != 200:
            raise RuntimeError(f"embedder HTTP {response.status}")
        return json.loads(payload)

    def _ensure_started(self):
        if self._proc is not None and self._proc.poll() is None:
            return
        self._stop()
        binary = self.binary()
        if binary is None:
            raise RuntimeError("llama-server is not installed")
        with socket.socket() as probe:
            probe.bind(("127.0.0.1", 0))
            self._port = probe.getsockname()[1]
        self._key = secrets.token_hex(16)
        args = [
            PROCESS_NAME, "--host", "127.0.0.1", "--port", str(self._port),
            "-m", str(self.model_path), "--embedding", "--pooling", "mean",
            "--ctx-size", "512", "--batch-size", "512", "--ubatch-size", "512",
            "--parallel", "1", "--threads", "2", "--threads-batch", "2",
            "--device", "none", "--n-gpu-layers", "0",
        ]
        env = dict(os.environ, LLAMA_API_KEY=self._key)
        self.log_path.parent.mkdir(parents=True, exist_ok=True)
        with self.log_path.open("wb") as log:
            self._proc = subprocess.Popen(
                args, executable=str(binary), env=env, stdin=subprocess.DEVNULL,
                stdout=log, stderr=subprocess.STDOUT, start_new_session=True,
            )
        deadline = time.monotonic() + self.start_timeout
        while time.monotonic() < deadline:
            if self._halted():
                raise RuntimeError("Embedder is shutting down")
            if self._proc.poll() is not None:
                raise RuntimeError(f"embedder exited with {self._proc.returncode}; see logs/embedder.log")
            try:
                self._request("GET", "/health", timeout=1.0)
                return
            except (OSError, http.client.HTTPException, RuntimeError, ValueError):
                time.sleep(0.1)
        raise RuntimeError("embedder did not start in time")

    def _cancel_timer(self):
        if self._timer is not None:
            self._timer.cancel()
            self._timer = None

    def _idle_stop(self):
        with self._lock:
            if self._timer is threading.current_thread():
                self._stop()

    def _stop(self):
        self._cancel_timer()
        proc, self._proc = self._proc, None
        if proc is None:
            return
        if proc.poll() is None:
            proc.terminate()
            try:
                proc.wait(timeout=2)
            except subprocess.TimeoutExpired:
                proc.kill()
                proc.wait(timeout=2)

    def stop(self):
        # Signal the process before taking the lock so an in-flight request ends now.
        self._halt.set()
        proc = self._proc
        if proc is not None and proc.poll() is None:
            proc.kill()
        with self._lock:
            self._stop()
            self._retry_at = 0.0
            self.last_error = None

    def close(self):
        self._closed = True
        self.stop()

    def set_enabled(self, enabled: bool):
        self.dir.mkdir(parents=True, exist_ok=True)
        if enabled:
            self.disabled_path.unlink(missing_ok=True)
            self._retry_at = 0.0
            self.last_error = None
            self._halt.clear()
        else:
            self.disabled_path.touch()
            self.stop()

    def download(self, cancelled: threading.Event, progress: dict, url: str = MODEL_URL):
        self.dir.mkdir(parents=True, exist_ok=True)
        part = self.model_path.with_suffix(".part")
        part.unlink(missing_ok=True)
        if shutil.disk_usage(self.dir).free < MODEL_SIZE + 64 * 1024 * 1024:
            raise RuntimeError("Not enough free storage for the embedding model")
        digest, done = hashlib.sha256(), 0
        try:
            with open_url(url) as response, part.open("wb") as out:
                progress["response"] = response
                read = getattr(response, "read1", response.read)
                while chunk := read(256 * 1024):
                    if cancelled.is_set():
                        raise RuntimeError("Download cancelled")
                    done += len(chunk)
                    if done > MODEL_SIZE:
                        raise RuntimeError("Embedding model is larger than expected")
                    digest.update(chunk)
                    out.write(chunk)
                    progress["downloaded"] = done
            if done != MODEL_SIZE or digest.hexdigest() != MODEL_SHA256:
                raise RuntimeError("Embedding model failed the SHA-256 check")
            if cancelled.is_set():
                raise RuntimeError("Download cancelled")
            part.replace(self.model_path)
        finally:
            progress.pop("response", None)
            part.unlink(missing_ok=True)
