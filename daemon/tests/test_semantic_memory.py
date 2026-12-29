import asyncio
import hashlib
import io
import sys
import threading
from contextlib import closing

import pytest

from astra_daemon import embeddings
from astra_daemon.app import ASTRA_KEY
from astra_daemon.embeddings import Embedder, dequantize, quantize, similarity
from astra_daemon.memory import MemoryStore, fuse
from astra_daemon.procfs import is_llama_server

TOPICS = [("coffee", "latte", "kaffee"), ("house", "wohne", "live")]


class FakeEmbedder:
    model_id = "fake"
    available = True
    enabled = True

    def __init__(self):
        self.calls = []

    def embed(self, texts):
        self.calls.extend(texts)
        out = []
        for text in texts:
            low = text.lower()
            vector = [1.0 if any(word in low for word in topic) else 0.0 for topic in TOPICS] + [0.05]
            out.append(quantize(vector))
        return out


def test_int8_round_trip():
    a = dequantize(quantize([0.3, -0.4, 0.5] * 4))
    assert similarity(a, a) == pytest.approx(1.0)
    assert len(quantize([0.1] * 384)) == 388
    with pytest.raises(ValueError):
        quantize([float("nan")])


def test_fusion_prefers_shared_hits():
    assert fuse(["a", "b"], ["c", "b"])[0] == "b"
    assert fuse([], ["x", "y"]) == ["x", "y"]


def test_hybrid_search_and_lifecycle(cfg):
    fake = FakeEmbedder()
    store = MemoryStore(cfg.memory_db_path, embedder=fake)
    assert store.search("coffee") == {"items": [], "total": 0}
    assert fake.calls == []
    latte = store.save("Morning latte")
    home = store.save("I live in Dinslaken")
    assert "semantic" not in store.search("")
    assert fake.calls == []
    assert "semantic" not in store.search("??")

    page = store.search("Wo wohne ich?")
    assert page["semantic"] and page["items"][0]["id"] == home["id"]
    assert page["total"] == 1
    assert fake.calls[0] == "query: Wo wohne ich?"
    assert store.embedding_counts() == (2, 2)

    fake.calls.clear()
    assert store.search("Kaffee")["items"][0]["id"] == latte["id"]
    assert fake.calls == ["query: Kaffee"]

    store.save("Morning latte", tags="drink")
    assert store.embedding_counts() == (1, 2)
    store.index_all()
    assert fake.calls[-1] == "passage: Morning latte (drink)"
    assert store.embedding_counts() == (2, 2)

    store.forget(latte["id"])
    with closing(store.connect()) as db:
        assert [r[0] for r in db.execute("SELECT id FROM memory_embeddings")] == [home["id"]]

    def broken(texts):
        raise RuntimeError("down")

    fake.embed = broken
    page = store.search("Dinslaken")
    assert "semantic" not in page and page["items"][0]["id"] == home["id"]


FAKE_SERVER = r'''
import json, os, sys
from http.server import BaseHTTPRequestHandler, HTTPServer
port = int(sys.argv[sys.argv.index("--port") + 1])
class H(BaseHTTPRequestHandler):
    def log_message(self, *a): pass
    def reply(self, code, body):
        data = json.dumps(body).encode()
        self.send_response(code)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)
    def do_GET(self):
        self.reply(200, {"status": "ok"})
    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        if self.headers.get("Authorization") != "Bearer " + os.environ["LLAMA_API_KEY"]:
            return self.reply(401, {})
        texts = body["input"] if isinstance(body["input"], list) else [body["input"]]
        if any(len(t) > 300 for t in texts):
            return self.reply(400, {"error": "too large"})
        self.reply(200, {"data": [{"index": i, "embedding": [1.0] + [0.01] * 383} for i in range(len(texts))]})
HTTPServer(("127.0.0.1", port), H).serve_forever()
'''


@pytest.fixture
def tiny_model(monkeypatch, tmp_path):
    blob = b"GGUF-test-model"
    monkeypatch.setattr(embeddings, "MODEL_SIZE", len(blob))
    monkeypatch.setattr(embeddings, "MODEL_SHA256", hashlib.sha256(blob).hexdigest())
    server = tmp_path / "fake-server"
    server.write_text(f"#!{sys.executable}\n{FAKE_SERVER}")
    server.chmod(0o755)
    monkeypatch.setenv("LLAMA_SERVER_BIN", str(server))
    return blob


def test_embedder_process_idle_and_cooldown(cfg, tiny_model):
    embedder = Embedder(cfg, idle_s=0.2)
    assert not embedder.available
    embedder.dir.mkdir()
    embedder.model_path.write_bytes(tiny_model)
    blobs = embedder.embed(["short", "x" * 700])
    assert len(blobs) == 2 and len(dequantize(blobs[0])) == 384
    proc = embedder._proc
    cmd = embeddings.ProcTable().cmdline(proc.pid)
    assert "--embedding" in cmd and not is_llama_server(cmd)
    assert not is_llama_server(["/bin/llama-server", "--embedding"])
    proc.wait(timeout=5)
    assert embedder._proc is None
    embedder.embed(["again"])
    proc = embedder._proc
    embedder.set_enabled(False)
    assert proc.poll() is not None and not embedder.available
    embedder.set_enabled(True)
    embedder._embed_batch = lambda texts: (_ for _ in ()).throw(RuntimeError("boom"))
    with pytest.raises(RuntimeError):
        embedder.embed(["x"])
    assert not embedder.available and embedder.last_error == "boom" and embedder._proc is None
    embedder.close()


def test_clear_invalidates_inflight_vectors(cfg):
    fake = FakeEmbedder()
    store = MemoryStore(cfg.memory_db_path, embedder=fake)
    store.save("latte")
    original = fake.embed

    def racing(texts):
        store.clear_embeddings()
        return original(texts)

    fake.embed = racing
    assert "semantic" not in store.search("coffee")
    assert store.embedding_counts() == (0, 1)


def test_reap_orphan_embedder(cfg, tmp_path, monkeypatch):
    import subprocess
    embedder = Embedder(cfg)
    embedder.dir.mkdir()
    proc = subprocess.Popen([embeddings.PROCESS_NAME, "-c", "import time; time.sleep(30)",
                             "--embedding", "-m", str(embedder.model_path)], executable=sys.executable)
    try:
        assert embedder.reap_orphans() == 0  # Still owned by this process.
        monkeypatch.setattr(Embedder, "_orphaned", staticmethod(lambda table, pid: True))
        assert embedder.reap_orphans() == 1
        assert proc.wait(timeout=5) != 0
    finally:
        proc.kill()


def test_download_verifies_hash(cfg, tiny_model, monkeypatch):
    embedder = Embedder(cfg)
    progress, cancel = {}, threading.Event()
    monkeypatch.setattr(embeddings, "open_url", lambda url: io.BytesIO(b"X" * len(tiny_model)))
    with pytest.raises(RuntimeError, match="SHA-256"):
        embedder.download(cancel, progress)
    assert not embedder.installed and list(embedder.dir.iterdir()) == []
    monkeypatch.setattr(embeddings, "open_url", lambda url: io.BytesIO(tiny_model))
    embedder.download(cancel, progress)
    assert embedder.enabled and progress["downloaded"] == len(tiny_model)


async def test_semantic_api(astra_client, tiny_model, monkeypatch):
    client = astra_client
    app = client.server.app[ASTRA_KEY]
    url = "/api/semantic-memory"
    await client.post("/api/memory", json={"content": "Tea"})
    state = await (await client.get(url)).json()
    assert state["state"] == "off" and state["total"] == 1
    assert (await client.post(url, json={"enabled": "yes"})).status == 400
    monkeypatch.setattr(embeddings, "open_url", lambda url: io.BytesIO(tiny_model))
    assert (await client.post(url, json={"enabled": True})).status == 200
    await asyncio.wait_for(app._embed_job, 10)
    state = await (await client.get(url)).json()
    assert state["state"] == "ready" and state["indexed"] == 1, state
    assert (await (await client.get("/api/memory?q=drink")).json())["semantic"]
    state = await (await client.post(url, json={"enabled": False})).json()
    assert state["state"] == "off" and state["installed"] and app.embedder._proc is None
    await client.post(url, json={"enabled": True})
    state = await (await client.delete(url)).json()
    assert state["state"] == "off" and not state["installed"] and state["indexed"] == 0
