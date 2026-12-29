from __future__ import annotations

import json
import os
import secrets
import tempfile
from dataclasses import dataclass, field
from pathlib import Path


def _expand(path: str) -> Path:
    return Path(os.path.expanduser(path)).resolve()


def _flag(value: object, default: bool) -> bool:
    if value is None or str(value).strip() == "":
        return default
    if isinstance(value, bool):
        return value
    return str(value).strip().lower() in ("1", "true", "yes", "on")


def _cap(value: object) -> int | None:
    if value is None:
        return None
    text = str(value).strip().lower()
    if text in ("", "null", "none", "off"):
        return None
    number = int(text)
    return number if number > 0 else None


INFERENCE_KEYS = ("ssd_offload_mode", "moe_cache_fit", "lazy_mode", "moe_cache_host_mib", "ple_path")


def validate_inference(values: dict) -> dict:
    if set(values).difference(INFERENCE_KEYS):
        raise ValueError("Unknown inference setting")
    if values.get("ssd_offload_mode", "auto") not in ("auto", "on", "off"):
        raise ValueError("ssd_offload_mode must be auto, on or off")
    for key in ("moe_cache_fit", "lazy_mode"):
        if not isinstance(values.get(key, True), bool):
            raise ValueError(f"{key} must be a boolean")
    mib = values.get("moe_cache_host_mib")
    if mib is not None and (type(mib) is not int or not 0 <= mib <= 2147483647):
        raise ValueError("moe_cache_host_mib must be a nonnegative integer or null")
    if mib and not values.get("moe_cache_fit", True):
        raise ValueError("moe_cache_host_mib requires moe_cache_fit")
    path = values.get("ple_path")
    if path is not None and (not isinstance(path, str) or "," in path
                             or any(not c.isprintable() for c in path)
                             or ".." in path.replace("\\", "/").split("/")):
        raise ValueError("ple_path must be a path or null")
    return values


@dataclass
class DaemonConfig:
    host: str = "127.0.0.1"
    port: int = 8765
    bearer_token: str = ""
    remote_access_enabled: bool = False
    remote_token: str = field(default="", repr=False)
    llama_server_url: str = "http://127.0.0.1:8080"
    models_dir: Path = field(default_factory=lambda: _expand("~/.astra-agent-stack/models"))
    astra_home: Path = field(default_factory=lambda: _expand("~/.astra-agent-stack"))
    default_backend: str = "cpu"
    force_cpu_on_sm8750: bool = True
    llama_device: str = "none"
    llama_parallel: int = 1
    llama_threads: int = 6
    llama_threads_batch: int = 6
    enable_thinking: bool = False
    default_max_tokens: int | None = 2048
    default_ctx_size: int = 8192
    default_kv_cache_type: str = "q8_0"
    db_path: Path | None = None
    memory_db_path: Path | None = None
    workspace_dir: Path = field(
        default_factory=lambda: _expand(os.getenv("ASTRA_WORKSPACE", "~/astra-workspace"))
    )
    allow_private_http: bool = False
    # Stop llama-server when the daemon shuts down gracefully. Default off:
    # llama-server keeps running and the next daemon re-attaches to it.
    stop_llama_on_exit: bool = False
    ssd_offload_mode: str = "auto"
    moe_cache_fit: bool = True
    lazy_mode: bool = True
    moe_cache_host_mib: int | None = None
    ple_path: str | None = None

    @property
    def data_dir(self) -> Path:
        return self.astra_home / "data"

    def resolve_ple(self, value: str) -> str:
        validate_inference({"ple_path": value})
        path = Path(value)
        if not path.is_absolute():
            path = self.models_dir / path
        if (path.is_symlink() or not path.is_file() or not os.access(path, os.R_OK)
                or not path.stat().st_mode & 0o444):
            raise ValueError("ple_path must be a readable regular file")
        resolved = path.resolve()
        if not any(resolved.is_relative_to(root.resolve()) for root in (self.models_dir, self.astra_home)):
            raise ValueError("ple_path must be inside models_dir or astra_home")
        validate_inference({"ple_path": str(resolved)})
        return str(resolved)

    def __post_init__(self) -> None:
        if self.memory_db_path is None:
            self.memory_db_path = _expand(os.getenv("ASTRA_MEMORY_DB_PATH") or str(self.data_dir / "memory.db"))

    @classmethod
    def load(cls) -> DaemonConfig:
        home = _expand(os.environ.get("ASTRA_HOME", "~/.astra-agent-stack"))
        cfg_path = home / "config" / "daemon.json"
        data: dict = {}
        if cfg_path.is_file():
            data = json.loads(cfg_path.read_text(encoding="utf-8"))
        cap = os.getenv("ASTRA_DEFAULT_MAX_TOKENS", data.get("default_max_tokens", 2048))
        memory_path = os.getenv("ASTRA_MEMORY_DB_PATH") or data.get("memory_db_path")
        cfg = cls(
            **validate_inference({key: data[key] for key in INFERENCE_KEYS if key in data}),
            host=data.get("host", "127.0.0.1"),
            port=int(data.get("port", 8765)),
            bearer_token=data.get("bearer_token", ""),
            remote_access_enabled=_flag(os.getenv("ASTRA_REMOTE_ACCESS"), _flag(data.get("remote_access_enabled"), False)),
            remote_token=os.getenv("ASTRA_REMOTE_TOKEN", data.get("remote_token") or ""),
            llama_server_url=data.get("llama_server_url", "http://127.0.0.1:8080"),
            models_dir=Path(data.get("models_dir", home / "models")).expanduser().absolute(),
            astra_home=home,
            memory_db_path=_expand(memory_path) if memory_path else None,
            workspace_dir=_expand(
                os.getenv("ASTRA_WORKSPACE", data.get("workspace_dir", "~/astra-workspace"))
            ),
            allow_private_http=data.get("allow_private_http") is True,
            default_backend=data.get("default_backend", cls.default_backend),
            force_cpu_on_sm8750=_flag(
                os.environ.get("ASTRA_FORCE_CPU"),
                _flag(data.get("force_cpu_on_sm8750"), True),
            ),
            llama_device=cls.llama_device if data.get("llama_device") is None else str(data["llama_device"]),
            llama_parallel=int(data.get("llama_parallel", cls.llama_parallel)),
            llama_threads=int(data.get("llama_threads", cls.llama_threads)),
            llama_threads_batch=int(data.get("llama_threads_batch", cls.llama_threads_batch)),
            enable_thinking=_flag(
                os.environ.get("ASTRA_ENABLE_THINKING"),
                _flag(data.get("enable_thinking"), False),
            ),
            default_max_tokens=_cap(cap),
            default_ctx_size=int(data.get("default_ctx_size", 8192)),
            default_kv_cache_type=data.get("default_kv_cache_type", "q8_0"),
            stop_llama_on_exit=_flag(
                os.environ.get("ASTRA_STOP_LLAMA_ON_EXIT"),
                _flag(data.get("stop_llama_on_exit"), False),
            ),
        )
        cfg.db_path = home / "state" / "daemon.sqlite"
        cfg.models_dir.mkdir(parents=True, exist_ok=True)
        (home / "state").mkdir(parents=True, exist_ok=True)
        (home / "logs").mkdir(parents=True, exist_ok=True)
        cfg.ensure_remote_token()
        return cfg

    @property
    def bind_host(self) -> str:
        return "0.0.0.0" if self.remote_access_enabled else self.host

    def ensure_remote_token(self) -> None:
        if not self.remote_token:
            self.save_remote_config(self.remote_access_enabled, secrets.token_urlsafe(24))

    def inference_settings(self) -> dict:
        return {key: getattr(self, key) for key in INFERENCE_KEYS}

    def save_inference_settings(self, **updates) -> None:
        settings = validate_inference(self.inference_settings() | updates)
        settings["moe_cache_host_mib"] = settings["moe_cache_host_mib"] or None
        settings["ple_path"] = settings["ple_path"] or None
        self._save_config(settings)

    def save_remote_config(self, enabled: bool, token: str) -> None:
        self._save_config(dict(remote_access_enabled=enabled, remote_token=token))

    def _save_config(self, updates: dict) -> None:
        folder = self.astra_home / "config"
        folder.mkdir(mode=0o700, parents=True, exist_ok=True)
        path = folder / "daemon.json"
        data = json.loads(path.read_text(encoding="utf-8")) if path.exists() else {}
        data.update(updates)
        tmp = tempfile.NamedTemporaryFile(dir=folder, mode="w", encoding="utf-8", delete=False)
        pending = Path(tmp.name)
        try:
            with tmp:
                os.fchmod(tmp.fileno(), 0o600)
                json.dump(data, tmp, indent=2)
                tmp.write("\n")
            pending.replace(path)
        finally:
            pending.unlink(missing_ok=True)
        for key, value in updates.items():
            setattr(self, key, value)
