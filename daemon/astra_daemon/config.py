from __future__ import annotations

import json
import os
from dataclasses import dataclass, field
from pathlib import Path


def _expand(path: str) -> Path:
    return Path(os.path.expanduser(path)).resolve()


@dataclass
class DaemonConfig:
    host: str = "127.0.0.1"
    port: int = 8765
    bearer_token: str = ""
    llama_server_url: str = "http://127.0.0.1:8080"
    models_dir: Path = field(default_factory=lambda: _expand("~/.astra-agent-stack/models"))
    astra_home: Path = field(default_factory=lambda: _expand("~/.astra-agent-stack"))
    default_backend: str = "vulkan"
    default_ctx_size: int = 8192
    default_kv_cache_type: str = "q8_0"
    db_path: Path | None = None
    workspace_dir: Path = field(
        default_factory=lambda: _expand(os.getenv("ASTRA_WORKSPACE", "~/astra-workspace"))
    )
    allow_private_http: bool = False

    @classmethod
    def load(cls) -> DaemonConfig:
        home = _expand(os.environ.get("ASTRA_HOME", "~/.astra-agent-stack"))
        cfg_path = home / "config" / "daemon.json"
        data: dict = {}
        if cfg_path.is_file():
            data = json.loads(cfg_path.read_text(encoding="utf-8"))
        cfg = cls(
            host=data.get("host", "127.0.0.1"),
            port=int(data.get("port", 8765)),
            bearer_token=data.get("bearer_token", ""),
            llama_server_url=data.get("llama_server_url", "http://127.0.0.1:8080"),
            models_dir=_expand(data.get("models_dir", str(home / "models"))),
            astra_home=home,
            workspace_dir=_expand(
                os.getenv("ASTRA_WORKSPACE", data.get("workspace_dir", "~/astra-workspace"))
            ),
            allow_private_http=data.get("allow_private_http") is True,
            default_backend=data.get("default_backend", "vulkan"),
            default_ctx_size=int(data.get("default_ctx_size", 8192)),
            default_kv_cache_type=data.get("default_kv_cache_type", "q8_0"),
        )
        cfg.db_path = home / "state" / "daemon.sqlite"
        cfg.models_dir.mkdir(parents=True, exist_ok=True)
        (home / "state").mkdir(parents=True, exist_ok=True)
        (home / "logs").mkdir(parents=True, exist_ok=True)
        return cfg
