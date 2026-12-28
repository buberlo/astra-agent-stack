import json
from datetime import datetime

import pytest

from astra_daemon.app import ASTRA_KEY
from astra_daemon.config import DaemonConfig
from astra_daemon.memory import MemoryStore
from astra_daemon.tools import run_tool


def test_location(cfg, monkeypatch, tmp_path):
    assert cfg.memory_db_path == cfg.astra_home / "data/memory.db"
    monkeypatch.setenv("ASTRA_HOME", str(tmp_path))
    monkeypatch.setenv("ASTRA_MEMORY_DB_PATH", str(tmp_path / "custom.db"))
    assert DaemonConfig.load().memory_db_path == tmp_path / "custom.db"


@pytest.mark.parametrize("fallback", [False, True])
def test_search_and_sync(cfg, fallback):
    db = MemoryStore(cfg.memory_db_path, force_fallback=fallback)
    assert db.fts is not fallback
    first = db.save("  My coffee  order ", "preference", ["Latte", " latte ", "MILK"])
    assert first["tags"] == "latte, milk"
    assert first["content"] == "My coffee  order"
    assert not first["deduplicated"]
    assert db.search("latte")["total"] == 1
    same = db.save("MY COFFEE order")
    assert same["deduplicated"] and same["id"] == first["id"]
    assert same["category"] == "preference" and same["tags"] == first["tags"]
    assert same["created_at"] == first["created_at"]
    assert datetime.fromisoformat(same["updated_at"]) >= datetime.fromisoformat(first["created_at"])
    db.save(first["content"], "note", "espresso")
    assert db.search("latte")["total"] == 0
    assert db.search("espresso")["items"][0]["category"] == "note"
    db.save("Another coffee")
    assert db.search("", 1)["items"][0]["content"] == "Another coffee"
    assert db.search("coffee", 1)["total"] == 2
    for query in ('-:"*()^', "AND OR NOT", "NEAR(%%)", ":", " ", "", "\x00", "x " * 9000):
        db.search(query)
    assert db.search('coffee:" * ^ OR - (NOT)')["total"] == 2
    db = MemoryStore(cfg.memory_db_path, force_fallback=fallback)
    assert db.forget(first["id"])["deleted"]
    assert not db.forget(first["id"])["deleted"]
    assert db.search("espresso")["total"] == 0


def test_index_rebuilt_after_fallback(cfg):
    db = MemoryStore(cfg.memory_db_path)
    old = db.save("old")
    plain = MemoryStore(cfg.memory_db_path, force_fallback=True)
    plain.forget(old["id"])
    plain.save("new")
    db = MemoryStore(cfg.memory_db_path)
    assert db.search("old")["total"] == 0
    assert db.search("new")["total"] == 1


@pytest.mark.parametrize("values", [
    {"content": " "}, {"content": False}, {"content": "x" * 501},
    {"category": "unknown"}, {"category": None}, {"tags": [42]}, {"tags": None},
])
def test_validation(cfg, values):
    with pytest.raises(ValueError):
        MemoryStore(cfg.memory_db_path).save(**{"content": "valid", **values})


async def test_rest_and_tools(astra_client, cfg):
    client = astra_client
    url = "/api/memory"
    assert (await client.post(url, json={"content": "x", "category": "bad"})).status == 400
    assert (await client.get(url + "?limit=-1")).status == 400
    data = {"content": "x" * 500, "category": "project", "tags": ["Test", "XYZ"]}
    response = await client.post(url, json=data)
    assert response.status == 201
    item = await response.json()
    response = await client.post(url, json=data)
    assert response.status == 200 and (await response.json())["deduplicated"]
    other = await run_tool("memory_save", {"content": "Other"}, cfg)
    assert other["category"] == "fact"
    assert (await (await client.get(url + "?limit=1")).json())["total"] == 2
    page = await (await client.get(url + "?q=xyz")).json()
    assert page["items"][0]["id"] == item["id"]
    assert page == await run_tool("memory_search", {"query": "xyz"}, cfg)
    assert (await run_tool("memory_forget", {"memory_id": other["id"]}, cfg))["deleted"]
    target = f"{url}/{item['id']}"
    assert await (await client.delete(target)).json() == {"deleted": True, "id": item["id"]}
    assert (await client.delete(target)).status == 404
    assert await (await client.get(url)).json() == {"items": [], "total": 0}


@pytest.mark.parametrize("incognito", [True, False])
async def test_task_recall_and_save(astra_client, monkeypatch, incognito):
    worker = astra_client.server.app[ASTRA_KEY].worker
    for i in range(7):
        worker.memory.save(f"Coffee roast {i}")
    systems = []

    async def complete(messages, temperature, emit, max_tokens=None):
        systems.append(messages[0]["content"])
        if messages[-1]["role"] == "user":
            return {"role": "assistant", "content": "", "tool_calls": [
                {"id": "save", "function": {"name": "memory_save", "arguments": '{"content":"secret"}'}}
            ]}
        return {"role": "assistant", "content": "done"}

    monkeypatch.setattr(worker, "complete", complete)
    body = {"prompt": "What coffee?", "system_prompt": "Custom"}
    if incognito:
        body["incognito"] = True
    key = (await (await astra_client.post("/api/tasks", json=body)).json())["task_id"]
    path = f"/api/tasks/{key}"
    for turn in (1, 2):
        if turn == 2:
            await astra_client.post(path + "/messages", json={"content": "unrelated"})
        await (await astra_client.get(path + "/stream")).read()
        task = await (await astra_client.get(path)).json()
        assert task["incognito"] is incognito
        assert task["status"] == "completed"
        result = json.loads(task["messages"][-2]["content"])
        assert ("incognito" in result.get("error", "")) == incognito
        assert worker.memory.search("secret")["total"] == int(not incognito)
    assert systems[0].startswith("You are Astra,")
    assert "\nCustom\n" in systems[0]
    assert ("<personal_memory>" in systems[0]) == (not incognito)
    assert systems[0].count("Coffee roast") == (0 if incognito else 5)
    assert "<personal_memory>" not in systems[-1]
    assert (await astra_client.post("/api/tasks", json={"prompt": "a", "incognito": 1})).status == 400
