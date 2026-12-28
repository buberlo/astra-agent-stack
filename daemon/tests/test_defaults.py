import json
from unittest.mock import AsyncMock, MagicMock

import pytest
from astra_daemon import tools
from astra_daemon.config import DaemonConfig
from astra_daemon.llama import LlamaController
from astra_daemon.tasks import AgentWorker


async def test_device_status(cfg, monkeypatch):
    thermal = {
        "zones": [
            {"type": "cpu0", "temp_c": 40},
            {"type": "CPU1", "temp_c": 50},
            {"type": "gpu", "temp_c": 60},
        ],
        "max_c": 60,
    }
    mem = {"MemTotal": 8192, "MemAvailable": 2048}
    battery = {"percentage": 70, "temperature": 31, "status": "CHARGING"}
    monkeypatch.setattr(tools, "read_thermal", lambda: thermal)
    monkeypatch.setattr(tools, "read_meminfo", lambda: mem)
    monkeypatch.setattr(tools, "battery_status", AsyncMock(return_value=battery))
    monkeypatch.setattr(tools.os, "getloadavg", lambda: (1, 2, 3))
    llama = AsyncMock()
    llama.status.return_value = {"status": "ready", "slots": [{}]}
    summary = await tools.run_tool("device_status", {}, cfg, llama)
    assert {k: summary[k] for k in ("cpu_max_c", "cpu_avg_c", "max_c")} == {
        "cpu_max_c": 50, "cpu_avg_c": 45, "max_c": 60}
    assert summary["cpu_max_zone"] == "CPU1"
    assert summary["battery"] == {"percent": 70, "temp_c": 31, "status": "CHARGING"}
    assert (summary["ram_used_mb"], summary["ram_total_mb"]) == (6, 8)
    assert summary["load_avg"] == [1, 2, 3] and summary["llama_status"] == "ready"
    full = await tools.run_tool("device_status", {"verbose": True}, cfg, llama)
    assert full["meminfo"] == full["meminfo_kb"] == mem
    assert full["thermal"] == thermal and full["battery"] == battery
    assert full["llama_server"]["slots"] == [{}] and "wake_lock" in full
    thermal["zones"] = thermal["zones"][2:]
    summary = await tools.run_tool("device_status", {}, cfg, llama)
    assert summary["cpu_avg_c"] is None and summary["max_c"] == 60


@pytest.mark.parametrize("cap", [2048, 0, None])
async def test_completion_payload(cfg, cap):
    if cap != 2048:
        cfg.enable_thinking = True
        cfg.default_max_tokens = cap
    llama = MagicMock()
    response = llama.session.post.return_value.__aenter__.return_value
    response.status = 200
    response.content.__aiter__.return_value = [b"data: [DONE]"]
    await AgentWorker(cfg, None, llama).complete([], 0, MagicMock())
    payload = llama.session.post.call_args.kwargs["json"]
    assert payload["chat_template_kwargs"] == {"enable_thinking": cap != 2048}
    if cap:
        assert payload["max_tokens"] == cap
    else:
        assert "max_tokens" not in payload


def test_config_and_backend(cfg, monkeypatch):
    monkeypatch.setenv("ASTRA_HOME", str(cfg.astra_home))
    path = cfg.astra_home / "config/daemon.json"
    path.parent.mkdir()
    path.write_text(json.dumps({"default_backend": "vulkan", "default_max_tokens": None}))
    monkeypatch.setattr("astra_daemon.llama._is_sm8750", lambda: True)
    loaded = DaemonConfig.load()
    assert loaded.default_max_tokens is None
    controller = LlamaController(loaded)
    assert controller.state.backend == "cpu"
    assert controller.backend("hexagon") == "hexagon"
    monkeypatch.setenv("ASTRA_FORCE_CPU", "0")
    monkeypatch.setenv("ASTRA_ENABLE_THINKING", "1")
    monkeypatch.setenv("ASTRA_DEFAULT_MAX_TOKENS", "256")
    loaded = DaemonConfig.load()
    assert loaded.enable_thinking and loaded.default_max_tokens == 256
    assert LlamaController(loaded).backend("vulkan") == "vulkan"


def test_default_max_tokens(tmp_path, monkeypatch):
    monkeypatch.setenv("ASTRA_HOME", str(tmp_path))
    monkeypatch.delenv("ASTRA_DEFAULT_MAX_TOKENS", raising=False)
    assert DaemonConfig().default_max_tokens == 2048
    assert DaemonConfig.load().default_max_tokens == 2048
    path = tmp_path / "config/daemon.json"
    path.parent.mkdir(exist_ok=True)
    path.write_text(json.dumps({"default_max_tokens": 1024}))
    assert DaemonConfig.load().default_max_tokens == 1024
    monkeypatch.setenv("ASTRA_DEFAULT_MAX_TOKENS", "4096")
    assert DaemonConfig.load().default_max_tokens == 4096
