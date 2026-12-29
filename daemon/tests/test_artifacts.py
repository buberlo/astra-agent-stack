import base64

import pytest

from astra_daemon.tools import Workspace

pytestmark = pytest.mark.asyncio


async def fetch(client, path):
    return await client.get("/api/workspace/artifact", params={"path": path})


async def test_artifact(astra_client, cfg):
    ws = Workspace(cfg)
    path = "src/demo & test.html"
    write = ws.write_file(path, "Hello")
    assert write["mtime"] == (ws.root / path).stat().st_mtime
    edit = ws.edit_file(path, "Hello", "Hi!")
    response = await fetch(astra_client, edit["path"])
    assert await response.json() == dict(path=path, size_bytes=3, content="Hi!", truncated=False,
                                         is_binary=False, mtime=edit["mtime"])
    image = b"\x89PNG\r\n\x1a\n\0"
    (ws.root / "demo.png").write_bytes(image)
    data = await (await fetch(astra_client, "demo.png")).json()
    assert data["is_binary"] and base64.b64decode(data["content"]) == image


async def test_confinement(astra_client, cfg):
    root = cfg.workspace_dir
    outside = root.parent / "outside"
    outside.write_text("hidden")
    (root / "link").symlink_to(outside)
    (root / "dir").symlink_to(root.parent)
    for path in ("../outside", str(outside), "link", "dir/outside", ".env", ".git/config",
                 "credentials.json", "cert.pem", "private/file", "api_key.txt"):
        assert (await fetch(astra_client, path)).status == 403
    assert (await fetch(astra_client, "missing")).status == 404


async def test_limits(astra_client, cfg):
    (cfg.workspace_dir / "folder").mkdir()
    assert (await fetch(astra_client, "folder")).status == 400
    (cfg.workspace_dir / "fake.jpg").write_text("not an image")
    assert (await fetch(astra_client, "fake.jpg")).status == 400
    file = cfg.workspace_dir / "demo.txt"
    file.write_bytes(b"a" * 524288)
    assert (await fetch(astra_client, file.name)).status == 200
    for data in (b"a" * 524289, b"text\0", b"\xff"):
        file.write_bytes(data)
        assert (await fetch(astra_client, file.name)).status == 400


async def test_raw_segments_and_open_errors(astra_client, cfg):
    root = cfg.workspace_dir
    (root / "demo.txt").write_text("ok")
    (root / "nested").mkdir()
    (root / "nested/demo.txt").write_text("ok")
    (root / "link").symlink_to("demo.txt")
    (root / "dir").symlink_to(root)
    (root / ".hidden").mkdir()
    (root / ".hidden/link").symlink_to("../demo.txt")
    assert (await astra_client.get("/api/workspace/artifact")).status == 400
    assert (await fetch(astra_client, "")).status == 400
    for path in ("link", "dir/demo.txt", ".hidden/link", "./demo.txt", "demo.txt/",
                 "nested//demo.txt", "nested/./demo.txt", "nested/../demo.txt", "archive.zip/file", str(root / "demo.txt")):
        assert (await fetch(astra_client, path)).status == 403
    assert (await fetch(astra_client, "demo.txt/child")).status == 404


async def test_diff_without_intermediate_fetches(astra_client, cfg):
    from astra_daemon.app import ASTRA_KEY
    from astra_daemon.tools import run_tool

    history = astra_client.server.app[ASTRA_KEY].worker.artifact_history

    async def change(name, **args):
        result = await run_tool(name, dict(path="file", **args), cfg, artifact_history=history, task_id="a")
        assert "error" not in result and "previous_content" not in result

    async def read(task):
        response = await astra_client.get("/api/workspace/artifact", params={"path": "file", "task_id": task})
        return await response.json()

    await change("write_file", content="one")
    await change("edit_file", old_text="one", new_text="two")
    await change("edit_file", old_text="two", new_text="three")
    await change("write_file", content="three")
    assert (await read("a"))["previous_content"] == "two"
    assert "previous_content" not in await read("b")
    assert "previous_content" not in await (await fetch(astra_client, "file")).json()
    (cfg.workspace_dir / "file").write_text("external")
    assert "previous_content" not in await read("a")
    for i in range(4):
        history.record("a", str(i), "other")
    assert ("a", "file") not in history.files
