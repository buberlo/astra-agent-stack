import asyncio
import threading
import time
from unittest.mock import Mock

import pytest

from astra_daemon.app import ASTRA_KEY
from astra_daemon.embeddings import MAX_INPUT_CHARS, quantize
from astra_daemon.tools import resolve_tools, run_tool, tool_specs
from astra_daemon.workspace_index import MAX_SIZE, WorkspaceIndex, chunks


class Fake:
    enabled = available = True

    def __init__(self):
        self.calls = []

    def embed(self, texts):
        self.calls.extend(texts)
        return [quantize([1, 0] if "latte" in t or t.startswith("query: coffee") else [0, 1]) for t in texts]


def wait(index):
    deadline = time.monotonic() + 5
    while index.state == "indexing" and time.monotonic() < deadline:
        time.sleep(.005)
    assert index.state == "idle", index.error


def test_chunks():
    text = "a\n" * 350 + "b" * 1000 + "\nend"
    parts = list(chunks(text))
    assert parts[0][:2] == (1, 350)
    assert parts[1][:2] == (291, 351)
    assert parts[-1][:2] == (351, 352)
    assert all(len(body) <= MAX_INPUT_CHARS for _, _, body in parts)
    assert parts[0][2] + "".join(body[120:] for _, _, body in parts[1:]) == text


def test_incremental(cfg):
    root = cfg.workspace_dir
    for name in ["src/a.py", "b", "c", ".env", "id_rsa", "signing.key", "credentials.json",
                 ".git/x", ".venv/x", "dist/x", "build/x", "node_modules/x", "target/x"]:
        path = root / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text("original")
    (root / "link").symlink_to(cfg.astra_home, target_is_directory=True)
    (cfg.astra_home / "outside").write_text("outside")
    (root / "alias").symlink_to(cfg.astra_home / "outside")
    fake = Fake()
    index = WorkspaceIndex(cfg, fake)
    index.toggle(True)
    wait(index)
    assert index.status()["files"] == 3
    assert len(fake.calls) == 3
    index.start()
    wait(index)
    assert len(fake.calls) == 3
    (root / "b").unlink()
    (root / "c").write_bytes(b"binary\0")
    (root / "src/a.py").write_text("replacement")
    index.start()
    wait(index)
    assert fake.calls[3:] == ["passage: replacement"]
    assert index.status()["files"] == index.status()["embedded_chunks"] == 1
    fake.available = False
    assert index.search("original")["items"] == []
    index.close()
    index = WorkspaceIndex(cfg, fake)
    assert index.enabled and index.status()["last_indexed"]
    (root / "src/a.py").write_bytes(b"a" * (MAX_SIZE + 1))
    index.start()
    wait(index)
    assert index.status()["chunks"] == 0
    index.close()


async def test_hybrid_and_privacy(cfg):
    root = cfg.workspace_dir
    root.mkdir()
    (root / "a.txt").write_text("coffee coffee coffee")
    (root / "b.md").write_text("morning coffee latte")
    (root / "c.md").write_text("latte")
    fake = Fake()
    fake.available = False
    index = WorkspaceIndex(cfg, fake)
    index.toggle(True)
    wait(index)
    assert index.search("coffee")["items"][0]["path"] == "a.txt"
    fake.available = True
    assert index.status()["embedded_chunks"] == 0
    assert not fake.calls
    assert index.search("coffee")["items"]
    wait(index)
    assert index.status()["embedded_chunks"] == 3
    result = await run_tool("workspace_search", {"query": "coffee", "top_k": 1}, cfg, workspace_index=index)
    assert result["items"] == [dict(path="b.md", start_line=1, end_line=1, snippet="morning coffee latte")]
    assert fake.calls[-1] == "query: coffee"
    defaults = await run_tool("workspace_search", {"query": "coffee", "top_k": None, "glob": None},
                              cfg, workspace_index=index)
    assert defaults == index.search("coffee")
    assert {r["path"] for r in index.search("coffee", glob="*.md")["items"]} == {"b.md", "c.md"}
    assert "error" in await run_tool("workspace_search", {"query": "coffee"}, cfg, workspace_index=index,
                                     incognito=True)
    index.toggle(False)
    assert index.status()["chunks"] == 0 and fake.enabled
    assert (root / "b.md").exists()
    assert index.db.execute("SELECT count(*) FROM ft").fetchone()[0] == 0
    with pytest.raises(ValueError):
        index.search("coffee")
    index.close()


def test_schema():
    name = "workspace_search"
    schema = tool_specs({name})[0]["function"]["parameters"]
    assert schema["required"] == ["query"]
    assert schema["properties"]["top_k"]["type"] == "integer"
    assert schema["properties"]["glob"]["type"] == "string"
    for profile in ("all", "coding", "custom"):
        assert name in resolve_tools(profile, [name])
        assert name not in resolve_tools(profile, [name], memory_enabled=False)


@pytest.mark.parametrize("disable_workspace", [True, False])
def test_cancel_in_flight(cfg, disable_workspace):
    cfg.workspace_dir.mkdir(exist_ok=True)
    (cfg.workspace_dir / "text").write_text("hello")
    entered, release = threading.Event(), threading.Event()

    def blocked(texts):
        entered.set()
        assert release.wait(5)
        return [quantize([1])]

    fake = Fake()
    fake.embed = blocked
    index = WorkspaceIndex(cfg, fake)
    index.toggle(True)
    assert entered.wait(5)
    if disable_workspace:
        index.toggle(False)
    else:
        index.clear_vectors()
    release.set()
    index.thread.join(5)
    assert not index.thread.is_alive()
    assert index.status()["chunks"] == (0 if disable_workspace else 1)
    assert index.status()["embedded_chunks"] == 0
    index.close()


@pytest.mark.parametrize("reindex", [False, True])
def test_search_during_backfill(cfg, reindex):
    cfg.workspace_dir.mkdir()
    path = cfg.workspace_dir / "text"
    path.write_text("original")
    fake = Fake()
    index = WorkspaceIndex(cfg, fake)
    index._index = Mock(wraps=index._index)
    entered, release = threading.Event(), threading.Event()

    def blocked(texts):
        entered.set()
        release.wait(5)
        return Fake.embed(fake, texts)

    fake.embed = blocked
    index.toggle(True)
    assert entered.wait(5)
    path.write_text("replacement")
    for _ in range(3):
        assert index.search("original")["items"]
        if reindex:
            index.start()
    release.set()
    wait(index)
    assert index._index.call_count == (2 if reindex else 1)
    assert fake.calls == (["passage: original", "passage: replacement"] if reindex else ["passage: original"])
    index.close()


def test_close_during_backfill(cfg):
    cfg.workspace_dir.mkdir()
    (cfg.workspace_dir / "text").write_text("hello")
    entered = threading.Event()
    fake = Fake()
    index = WorkspaceIndex(cfg, fake)

    def blocked(texts):
        entered.set()
        index.cancel.wait(5)
        return [quantize([1])]

    fake.embed = blocked
    index.toggle(True)
    assert entered.wait(5)
    index.close()
    assert index.db is None and not index.thread.is_alive()
    index.clear_vectors()
    with pytest.raises(ValueError, match="closed"):
        index.toggle(True)


def test_chunk_budget(cfg, monkeypatch):
    monkeypatch.setattr("astra_daemon.workspace_index.MAX_CHUNKS", 2)
    cfg.workspace_dir.mkdir()
    for name, body in [("a", "first"), ("b", "x" * 800), ("c", "last")]:
        (cfg.workspace_dir / name).write_text(body)
    index = WorkspaceIndex(cfg, Fake())
    index.toggle(True)
    wait(index)
    assert index.status()["files"] == 2
    assert index.search("last")["items"][0]["path"] == "c"
    index.close()


async def test_api(cfg, astra_client):
    cfg.workspace_dir.mkdir(exist_ok=True)
    (cfg.workspace_dir / "abc.txt").write_text("test word")
    app = astra_client.server.app[ASTRA_KEY]
    index = app.workspace_index
    assert index.embedder is app.worker.memory.embedder is app.embedder
    path = "/api/workspace/index"
    assert not (await (await astra_client.get(path)).json())["enabled"]
    assert (await astra_client.post(path, json={"enabled": True})).status == 200
    await asyncio.to_thread(wait, index)
    assert (await astra_client.post(path + "/reindex")).status == 202
    await asyncio.to_thread(wait, index)
    assert (await (await astra_client.get(path)).json())["files"] == 1
    url = "/api/workspace/search?q=word&glob=*.txt&top_k=1"
    assert (await (await astra_client.get(url)).json())["items"][0]["path"] == "abc.txt"
    for method in ("POST", "DELETE"):
        with index.db:
            index.db.execute("UPDATE chunks SET vector=?", (quantize([1]),))
        response = await astra_client.request(method, "/api/semantic-memory", json={"enabled": False})
        assert response.status == 200
        assert index.db.execute("SELECT count(vector) FROM chunks").fetchone()[0] == 0
        assert index.search("word")["items"]
    assert (await astra_client.post(path, json={"enabled": False})).status == 200
    assert (await astra_client.get(url)).status == 400
