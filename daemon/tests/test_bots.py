import json
import sqlite3
from unittest.mock import AsyncMock

import pytest
from aiohttp import web
from aiohttp.test_utils import TestServer

from astra_daemon import remote, tasks
from astra_daemon.app import ASTRA_KEY
from astra_daemon.db import TaskStore
from astra_daemon.tools import SPECS

BOTS = "/api/bots"
TASKS = "/api/tasks"
IDS = ["astra", "android-builder", "translator", "writer"]


async def request(client, method, path, body=None, status=200):
    response = await client.request(method, path, json=body)
    data = await response.json()
    assert response.status == status, data
    return data


async def create(client, name, **settings):
    return await request(client, "POST", BOTS, {"name": name, **settings}, 201)


async def finish(client, task_id):
    path = f"{TASKS}/{task_id}"
    stream = await (await client.get(path + "/stream")).text()
    task = await request(client, "GET", path)
    assert task["status"] == "completed", task
    frames = [json.loads(line[6:]) for line in stream.splitlines() if line.startswith("data: ")]
    assert frames and all(frame["bot_id"] == task["bot_id"] for frame in frames)
    assert task["events"] and all(e["payload"]["bot_id"] == task["bot_id"] for e in task["events"])
    return task


def test_migration_and_restarts(cfg):
    with sqlite3.connect(cfg.db_path) as db:
        db.executescript("""
            CREATE TABLE tasks(id TEXT PRIMARY KEY,status TEXT,prompt TEXT,created_at REAL,
                               updated_at REAL,result TEXT,error TEXT,incognito INTEGER DEFAULT 0);
            INSERT INTO tasks VALUES ('old','completed','hi',1,2,'done',NULL,1);
        """)
    store = TaskStore(cfg.db_path)
    assert store.get_task("old")["bot_id"] == "astra"
    assert store.get_task("old")["incognito"]
    assert store.list_tasks(bot_id="astra")[0]["id"] == "old"
    bots = store.bots.list()
    assert [b["id"] for b in bots] == IDS
    assert [b["sort_order"] for b in bots] == list(range(4))
    assert [b["tool_profile"] for b in bots] == ["all", "coding", "chat_only", "memory"]
    assert [b["temperature"] for b in bots] == [None, .2, .2, .7]
    assert [len(b["starter_prompts"]) for b in bots] == [4, 3, 2, 3]
    assert all(b["is_builtin"] is True for b in bots)
    assert bots[0]["chat_count"] == 1 and bots[0]["last_activity_at"] == 2
    assert TaskStore(cfg.db_path).bots.list() == bots
    store.bots.save({"name": "Edited"}, "writer")
    store.bots.delete("translator", "keep")
    restarted = TaskStore(cfg.db_path)
    assert [b["name"] for b in restarted.bots.list()] == ["Astra", "Android Builder", "Edited"]
    with restarted._connect() as db:
        assert {r[0] for r in db.execute("SELECT name FROM sqlite_master WHERE type='index'")} >= {
            "tasks_bot", "bots_name"
        }


async def test_crud(astra_client):
    client = astra_client
    data = dict(description="Review", avatar={"kind": "emoji", "value": "📚"}, accent_color="#fb7185",
                system_prompt="Read", model_id="local", temperature=0, max_tokens=64, memory_mode="on",
                tool_profile="custom", allowed_tools=["read_file"], starter_prompts=["  Explain  "])
    bot = await create(client, "  Reader  ", **data)
    assert bot["name"] == "Reader" and bot["is_builtin"] is False
    assert bot["chat_count"] == bot["running_count"] == 0 and bot["last_activity_at"] is None
    assert bot["created_at"] == bot["updated_at"]
    assert dict(data, accent_color="#FB7185", starter_prompts=["Explain"]).items() <= bot.items()
    path = BOTS + "/" + bot["id"]
    assert await request(client, "GET", path) == bot
    assert (await request(client, "GET", BOTS))["bots"][-1] == bot
    for method, url, name in [("POST", BOTS, "reader"), ("PATCH", path, "ASTRA ")]:
        assert (await request(client, method, url, {"name": name}, 409))["error"] == "duplicate_bot_name"
    updated = await request(client, "PATCH", path, {"tool_profile": "coding", "temperature": None})
    assert updated["allowed_tools"] is updated["temperature"] is None
    assert updated["avatar"] == data["avatar"] and updated["updated_at"] >= bot["updated_at"]
    await request(client, "POST", path + "/reset", status=400)
    await request(client, "DELETE", path + "?chats=bad", status=400)
    await request(client, "DELETE", path)
    await request(client, "GET", path, status=404)
    await request(client, "PATCH", path, {"description": ""}, 404)
    await create(client, "READER")


@pytest.mark.parametrize("fields", [
    {"name": "  "}, {"name": None}, {"name": "a"*41}, {"description": "d"*141},
    {"avatar": []}, {"avatar": {"kind": "icon", "value": "bad"}},
    {"avatar": {"kind": "emoji", "value": ""}}, {"avatar": {"kind": "emoji", "value": "a"*17}},
    {"avatar": {"kind": "url", "value": "abc"}}, {"accent_color": "#FFFFFF"},
    {"system_prompt": "x"*8001}, {"temperature": -1}, {"temperature": True}, {"temperature": 2.1},
    {"temperature": "1"}, {"max_tokens": 63}, {"max_tokens": 32769}, {"max_tokens": 100.0},
    {"model_id": 1}, {"model_id": "x"*129}, {"tool_profile": "invalid"},
    {"tool_profile": "custom", "allowed_tools": ["unknown"]}, {"allowed_tools": [1]},
    {"allowed_tools": "shell_exec"}, {"memory_mode": "yes"}, {"starter_prompts": [False]},
    {"starter_prompts": ["a"]*5}, {"starter_prompts": ["x"*201]}, {"is_builtin": True},
])
async def test_validation(astra_client, fields):
    error = await request(astra_client, "POST", BOTS, {"name": "test", **fields}, 400)
    assert error["error"].startswith("invalid_") and error["message"]


async def test_delete_reset_and_history(astra_client):
    client = astra_client
    error = await request(client, "DELETE", BOTS + "/astra", status=400)
    assert error["error"] == "cannot_delete_default_bot"
    path = BOTS + "/writer"
    original = await request(client, "GET", path)
    await request(client, "PATCH", path, {"name": "Editor", "system_prompt": "New"})
    default = await request(client, "POST", TASKS, {"prompt": "Hi"}, 201)
    assert default["bot_id"] == "astra"
    await finish(client, default["task_id"])
    task = await request(client, "POST", TASKS, {"prompt": "pause", "bot_id": "writer"}, 201)
    assert task["bot_id"] == "writer"
    summary = await request(client, "GET", path)
    assert summary["chat_count"] == summary["running_count"] == 1
    await request(client, "POST", TASKS + "/" + task["task_id"] + "/cancel")
    history = (await request(client, "GET", TASKS + "?bot_id=writer"))["tasks"]
    assert len(history) == 1 and history[0]["bot_id"] == "writer"
    assert (await request(client, "GET", path))["last_activity_at"] == history[0]["updated_at"]
    await request(client, "DELETE", path)
    assert (await request(client, "GET", TASKS + "?bot_id=writer"))["tasks"] == history
    assert (await request(client, "GET", BOTS + "?archived=1"))["bots"][0]["id"] == "writer"
    for bot_id in ["missing", "writer", None]:
        result = await request(client, "POST", TASKS, {"prompt": "x", "bot_id": bot_id}, 400)
        assert result["error"] == "unknown_bot"
    collision = await create(client, "WRITER")
    await request(client, "POST", path + "/reset", status=409)
    await request(client, "DELETE", BOTS + "/" + collision["id"])
    restored = await request(client, "POST", path + "/reset")
    for key in ("name", "system_prompt", "sort_order", "created_at"):
        assert restored[key] == original[key]
    await request(client, "DELETE", path + "?chats=move_to_astra")
    assert not (await request(client, "GET", TASKS + "?bot_id=writer"))["tasks"]
    assert len((await request(client, "GET", TASKS + "?bot_id=astra"))["tasks"]) == 2


async def test_reorder_and_profiles(astra_client):
    for ids in [[], ["astra"]*4, IDS + ["bad"], [None]]:
        await request(astra_client, "POST", BOTS + "/reorder", {"ids": ids}, 400)
    await request(astra_client, "POST", BOTS + "/reorder", {"ids": IDS[::-1]})
    bots = (await request(astra_client, "GET", BOTS))["bots"]
    assert [b["id"] for b in bots] == IDS[::-1]
    assert [b["sort_order"] for b in bots] == list(range(4))
    info = await request(astra_client, "GET", BOTS + "/tool-profiles")
    profiles = {p["id"]: set(p["tools"]) for p in info["profiles"]}
    assert set(info["tools"]) == profiles["all"] == set(SPECS)
    assert profiles["chat_only"] == profiles["custom"] == set()
    assert profiles["memory"] == {"memory_save", "memory_search", "memory_forget", "device_status"}
    assert profiles["coding"] == set(SPECS) - {"memory_save", "memory_search", "memory_forget", "device_action"}


@pytest.fixture
async def payloads(cfg, astra_client):
    captured = []

    async def chat(request):
        body = await request.json()
        captured.append(body)
        last = body["messages"][-1]
        delta = {"content": "done"}
        if last["role"] == "user" and last["content"].startswith("call "):
            name = last["content"].split()[1]
            delta = {"tool_calls": [{"function": {"name": name, "arguments": "{}"}}]}
        chunk = json.dumps({"choices": [{"delta": delta}]})
        return web.Response(text=f"data: {chunk}\n\ndata: [DONE]\n\n", content_type="text/event-stream")

    app = web.Application()
    app.router.add_post("/v1/chat/completions", chat)
    async with TestServer(app) as server:
        cfg.llama_server_url = str(server.make_url(""))
        yield captured


def names(payload):
    return {t["function"]["name"] for t in payload.get("tools", [])}


@pytest.mark.parametrize("bot_id,tool", [
    ("translator", "shell_exec"), ("writer", "write_file"), ("android-builder", "device_action"),
    ("writer", "unknown_tool"),
])
async def test_blocked_execution(astra_client, payloads, monkeypatch, bot_id, tool):
    run = AsyncMock()
    monkeypatch.setattr(tasks, "run_tool", run)
    task = await request(astra_client, "POST", TASKS, {"prompt": "call " + tool, "bot_id": bot_id}, 201)
    detail = await finish(astra_client, task["task_id"])
    assert detail["bot_id"] == bot_id
    run.assert_not_called()
    assert len(payloads) == 2 and all(tool not in names(p) for p in payloads)
    if bot_id == "translator":
        assert "tools" not in payloads[0]
    assert ("build_android_apk" in payloads[0]["messages"][0]["content"]) == (bot_id == "android-builder")
    result = payloads[1]["messages"][-1]
    assert result["role"] == "tool" and "not allowed" in json.loads(result["content"])["error"]


async def test_live_turn_policy(astra_client, payloads, cfg):
    client = astra_client
    await request(client, "POST", "/api/memory", {"content": "Coffee preference"}, 201)
    bot = await create(client, "Tutor", system_prompt="Teach", tool_profile="custom",
                       allowed_tools=["memory_search", "list_dir", "workspace_search"], temperature=.8, max_tokens=512)
    body = {"prompt": "coffee", "system_prompt": "Be brief", "bot_id": bot["id"]}
    task = await request(client, "POST", TASKS, body, 201)
    key = task["task_id"]
    await finish(client, key)
    first = payloads[0]
    assert first["messages"][0]["content"].startswith("Teach\nBe brief")
    assert "Coffee preference" in first["messages"][0]["content"]
    assert names(first) == {"memory_search", "list_dir"}
    assert first["temperature"] == .8 and first["max_tokens"] == 512
    await request(client, "POST", "/api/workspace/index", {"enabled": True})
    path = BOTS + "/" + bot["id"]
    await request(client, "PATCH", path, {"system_prompt": "New", "temperature": 0, "max_tokens": 256,
                                          "memory_mode": "off"})
    url = TASKS + "/" + key + "/messages"
    await request(client, "POST", url, {"content": "call memory_search coffee"}, 202)
    await finish(client, key)
    second = payloads[1]
    assert second["messages"][0]["content"] == "New\nBe brief"
    assert names(second) == {"list_dir"}
    assert "not allowed" in payloads[2]["messages"][-1]["content"]
    assert second["temperature"] == 0 and second["max_tokens"] == 256
    await request(client, "PATCH", path, {"memory_mode": "on", "tool_profile": "all"})
    await request(client, "POST", url, {"content": "coffee", "temperature": .5, "max_tokens": 99}, 202)
    await finish(client, key)
    third = payloads[-1]
    assert third["temperature"] == .5 and third["max_tokens"] == 99
    assert "Coffee preference" in third["messages"][0]["content"] and names(third) == set(SPECS)
    private = await request(client, "POST", TASKS, dict(body, incognito=True), 201)
    await finish(client, private["task_id"])
    assert "Coffee preference" not in payloads[-1]["messages"][0]["content"]
    assert "workspace_search" not in names(payloads[-1])
    assert not any(n.startswith("memory_") for n in names(payloads[-1]))
    default = await request(client, "POST", TASKS, {"prompt": "Hi"}, 201)
    await finish(client, default["task_id"])
    assert payloads[-1]["temperature"] == .3 and payloads[-1]["max_tokens"] == cfg.default_max_tokens


async def test_remote_and_assets(astra_client, cfg, monkeypatch):
    cfg.remote_access_enabled = True
    monkeypatch.setattr(remote, "is_loopback", lambda request: False)
    for method, suffix in [("GET", ""), ("POST", ""), ("GET", "/tool-profiles"), ("POST", "/reorder"),
                           ("GET", "/astra"), ("PATCH", "/astra"), ("DELETE", "/writer"), ("POST", "/writer/reset")]:
        await request(astra_client, method, BOTS + suffix, status=401)
        if method == "GET":
            headers = {"Authorization": "Bearer " + cfg.remote_token}
            assert (await astra_client.get(BOTS + suffix, headers=headers)).status == 200
    for path, markers in [("/", ["bot-sidebar", "bot-editor", "bot-select", "New Bot"]),
                          ("/web/app.js", ["bots/tool-profiles", "tasks?bot_id=", "bot_id: botId", "textContent"]),
                          ("/web/styles.css", [".running-dot", "#bot-bar", "@media"])]:
        response = await astra_client.get(path)
        source = await response.text()
        assert response.status == 200 and all(marker in source for marker in markers)
        assert "innerHTML" not in source and "https://" not in source


async def test_custom_permissions_are_per_turn(astra_client, payloads, monkeypatch):
    client = astra_client
    run = AsyncMock(return_value={"entries": []})
    monkeypatch.setattr(tasks, "run_tool", run)
    bot = await create(client, "Browser", tool_profile="custom", allowed_tools=["list_dir"])
    for tool in ("list_dir", "shell_exec"):
        task = await request(client, "POST", TASKS, {"prompt": "call " + tool, "bot_id": bot["id"]}, 201)
        detail = await finish(client, task["task_id"])
        result = next(e["payload"] for e in detail["events"] if e["type"] == "tool_result")
        assert result["ok"] == (tool == "list_dir")
    run.assert_awaited_once()
    assert run.await_args.args[0] == "list_dir"
    assert all(names(p) == {"list_dir"} for p in payloads)
