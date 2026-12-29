import asyncio
import json
from unittest.mock import Mock

import pytest
from aiohttp import web
from aiohttp.test_utils import TestServer
from astra_daemon.app import ASTRA_KEY
from astra_daemon.llama import LlamaController
from astra_daemon.models_catalog import CATALOG, CATALOG_INFO
from astra_daemon.tools import run_tool, tool_specs


async def test_tools(cfg):
    names = [spec["function"]["name"] for spec in tool_specs()]
    assert len(names) == len(set(names))
    assert {
        "build_android_apk", "shell_exec", "read_file", "write_file", "edit_file", "list_dir",
        "search_files", "http_get", "device_status", "memory_save", "memory_search", "memory_forget",
        "device_action",
    } <= set(names)

    async def tool(name, **kwargs):
        return await run_tool(name, kwargs, cfg)

    path = "a/test.txt"
    assert (await tool("write_file", path=path, content="alpha\nbeta\nbeta"))["lines"] == 3
    assert (await tool("read_file", path=path, start_line=2, max_lines=1))["content"] == "beta\n"
    assert "error" in await tool("edit_file", path=path, old_text="beta", new_text="test")
    assert (await tool("edit_file", path=path, old_text="beta", new_text="test", replace_all=True))[
        "replacements"
    ] == 2
    assert (await tool("list_dir", recursive=True))["entries"][1]["rel_path"] == path
    search = await tool("search_files", query="^te", regex=True, glob="*.txt", max_matches=1)
    assert search["truncated"] and search["matches"] == [{"path": path, "line": 2, "text": "test"}]
    assert (await tool("shell_exec", command="cat test.txt", cwd="a"))["stdout"] == "alpha\ntest\ntest"
    assert (await tool("shell_exec", command="sleep 5", timeout_s=0.05))["timed_out"]
    assert "battery" in await tool("device_status")

    async def hello(request):
        return web.Response(text="hello")

    app = web.Application()
    app.router.add_get("/", hello)
    async with TestServer(app) as server:
        url = str(server.make_url("/"))
        assert "error" in await tool("http_get", url=url)
        cfg.allow_private_http = True
        result = await tool("http_get", url=url, max_bytes=3)
        assert result["body"] == "hel" and result["truncated"]


@pytest.mark.parametrize("path", ["../secret", "/etc/passwd", "link/secret", "bad\0path"])
async def test_escape(cfg, astra_client, path):
    (cfg.workspace_dir / "link").symlink_to(cfg.astra_home)
    for tool, args in [
        ("write_file", {"path": path, "content": "overwrite"}),
        ("read_file", {"path": path}),
        ("shell_exec", {"command": f"cat {path}"}),
        ("search_files", {"path": path, "query": "x"}),
    ]:
        assert "error" in await run_tool(tool, args, cfg)
    assert not (cfg.astra_home / "secret").exists()
    for endpoint in ("file", "files"):
        assert (await astra_client.get("/api/workspace/" + endpoint, params={"path": path})).status == 403


async def test_workspace_api(cfg, astra_client):
    (cfg.workspace_dir / "notes").write_text("abc")
    (cfg.workspace_dir / "raw").write_bytes(b"\0abc")

    async def read(query):
        return await (await astra_client.get("/api/workspace/" + query)).json()

    assert (await read("files?max_entries=1"))["truncated"]
    assert (await read("file?path=raw"))["is_binary"]
    assert (await read("file?path=notes&max_bytes=2"))["content"] == "ab"
    assert (await astra_client.get("/api/workspace/file?path=missing")).status == 404


async def test_models(cfg, astra_client, monkeypatch):
    mid = next(iter(CATALOG))
    monkeypatch.setitem(CATALOG_INFO[mid], "size_bytes", 4)
    file = cfg.models_dir / (mid + "__" + CATALOG[mid].split("/")[-1])
    file.write_bytes(b"GGUF")
    link = cfg.models_dir / "link.gguf"
    link.symlink_to(cfg.db_path)
    models = (await (await astra_client.get("/api/models")).json())["models"]
    assert len(models) == len(CATALOG)
    assert [m["id"] for m in models if m["installed"]] == [mid]
    for key in ("link", "*", "..%2Ftest"):
        assert (await astra_client.delete("/api/models/" + key)).status >= 400
    assert link.is_symlink() and file.exists()
    assert (await astra_client.delete("/api/models/" + mid)).status == 200
    assert not file.exists()


async def create(client, prompt):
    r = await client.post("/api/tasks", json={"prompt": prompt})
    assert r.status == 201
    return "/api/tasks/" + (await r.json())["task_id"]


async def frames(resp):
    async with asyncio.timeout(3):
        while line := await resp.content.readline():
            if line.startswith(b":"):
                await resp.content.readline()
                continue
            assert line.startswith(b"id: ")
            event = (await resp.content.readline()).decode().strip().split(": ")[1]
            data = json.loads((await resp.content.readline())[6:])
            assert await resp.content.readline() == b"\n"
            assert int(line[4:]) == data.get("seq", int(line[4:]))
            yield event, data


async def replay(client, url, **kwargs):
    response = await client.get(url + "/stream", **kwargs)
    return [frame async for frame in frames(response)]


async def test_turns(astra_client):
    c = astra_client
    path = await create(c, "first")
    events = await replay(c, path)
    assert events[-1][1]["answer"] == "Echo: first"
    seq = events[-1][1]["seq"]
    r = await c.post(path + "/messages", json={"content": "follow up"})
    assert r.status == 202 and (await r.json())["turn"] == 2
    second = await replay(c, path, headers={"Last-Event-ID": str(seq)})
    assert all(data["turn"] == 2 and data["seq"] > seq for _, data in second)
    assert second[-1][1]["answer"] == "Echo: follow up"
    task = await (await c.get(path)).json()
    assert len(task["messages"]) == 4 and task["metrics"]["turn"] == 2
    assert all(e["type"] != "token" for e in task["events"])
    assert (await (await c.get("/api/tasks")).json())["tasks"][0]["current_turn"] == 2


async def test_live_fanout_cancel(astra_client):
    c = astra_client
    path = await create(c, "pause")
    streams = [frames(await c.get(path + "/stream")) for _ in range(2)]
    for stream in streams:
        async for event, data in stream:
            if event == "token":
                assert data["channel"] == "reasoning"
                break
    snapshot = (await (await c.get(path)).json())["activity"]
    assert snapshot == data["activity"]
    assert snapshot["phase"] == "thinking" and snapshot["completion_tokens"] > 0
    assert (await c.post(path + "/messages", json={"content": "busy"})).status == 409
    assert (await (await c.post(path + "/cancel")).json())["cancelled"]
    for stream in streams:
        assert [(k, d["status"]) async for k, d in stream] == [("done", "cancelled")]
    task = await (await c.get(path)).json()
    assert task["status"] == "cancelled" and "activity" not in task


async def test_tools_and_error_events(astra_client):
    c = astra_client
    events = await replay(c, await create(c, "use_tool"))
    assert {"step", "tool_call", "tool_result", "metrics", "token", "done"} == {k for k, _ in events}
    assert dict(events)["tool_result"]["ok"]
    error = await replay(c, await create(c, "fail"))
    assert error[-1][0] == "error" and error[-1][1]["code"] == "context_exceeded"


async def test_benchmark(astra_client):
    c = astra_client
    status = await (await c.get("/api/status")).json()
    assert status["llama_server"]["tok_per_sec"] == 42.5
    assert status["llama_server"]["prompt_tok_per_sec"] == 175
    r = await c.post("/api/benchmarks/run", json={"runs": 2})
    result = await r.json()
    assert result["generation_tok_s"] == 36 and result["prompt_eval_tok_s"] == 180
    assert len(result["runs"]) == 2 and result["tool_call_latency_ms"] > 0
    assert {"ram_used_mb", "thermal_delta_c", "backend", "model"} <= result.keys()
    assert (await (await c.get("/api/benchmarks")).json())["benchmarks"] == [result]
    async with c.server.app[ASTRA_KEY].benchmark_lock:
        assert (await c.post("/api/benchmarks/run")).status == 409


async def test_loading(cfg):
    async def loading(request):
        return web.Response(status=503)

    app = web.Application()
    app.router.add_get("/health", loading)
    llama = LlamaController(cfg)
    llama._proc = Mock()
    llama._proc.returncode = None
    async with TestServer(app) as server:
        cfg.llama_server_url = str(server.make_url(""))
        assert not await llama.health() and llama.state.status == "loading"
    assert not await llama.health() and llama.state.status == "starting"


async def test_jobs(cfg, astra_client, monkeypatch):
    script = cfg.astra_home / "test.sh"
    script.write_text("echo hello\necho 'ASTRA_PROGRESS|test|50|step'\n")
    monkeypatch.setattr(astra_client.server.app[ASTRA_KEY].jobs, "script_for_kind", lambda kind: script)
    key = (await (await astra_client.post("/api/setup/bootstrap")).json())["job_id"]
    for _ in range(2):
        result = await replay(astra_client, "/api/jobs/" + key)
        assert [k for k, _ in result] == ["log", "progress", "done"]
        assert result[-1][1]["exit_code"] == 0


async def test_incremental_logs(cfg, astra_client):
    path = cfg.astra_home / "logs/daemon.log"
    path.write_text("old\nnew\n")
    other = path.with_name("llama-server.log")
    other.write_text("llama\n")
    async with astra_client.get("/api/logs/stream?source=all&tail=1") as resp:
        lines = frames(resp)
        assert (await anext(lines))[1]["line"] == "new"
        assert (await anext(lines))[1]["source"] == "llama"
        with path.open("a") as out:
            out.write("appended\n")
        assert (await anext(lines))[1]["line"] == "appended"
        path.rename(path.with_suffix(".old"))
        path.write_text("rotated\n")
        assert (await anext(lines))[1]["line"] == "rotated"
        await lines.aclose()
    assert (await astra_client.get("/api/logs/stream?source=invalid")).status == 400


async def test_benchmark_offline(astra_client, monkeypatch):
    async def offline():
        return False

    monkeypatch.setattr(astra_client.server.app[ASTRA_KEY].llama, "health", offline)
    assert (await astra_client.post("/api/benchmarks/run")).status == 503


async def test_server_process_lifecycle(cfg, monkeypatch):
    binary = cfg.astra_home / "fake-server"
    binary.write_text("#!/bin/sh\nexec sleep 30\n")
    binary.chmod(0o755)
    monkeypatch.setenv("LLAMA_SERVER_BIN", str(binary))
    (cfg.astra_home / "state/backend.json").write_text('{"backend":"cpu"}')
    model = cfg.models_dir / "tiny model.gguf"
    model.touch()
    llama = LlamaController(cfg)
    try:
        state = await llama.start(str(model))
        assert state.running and state.backend == "cpu"
        first = llama._proc
        state = await llama.start(str(model))
        assert first.returncode is not None
        assert state.pid != first.pid
    finally:
        await llama.stop()
    assert not llama.state.running and llama.state.pid is None
