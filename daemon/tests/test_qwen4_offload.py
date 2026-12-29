import hashlib
import json
import os
import re
import subprocess
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import AsyncMock, Mock

import pytest
from aiohttp import web
from aiohttp.test_utils import TestClient, TestServer

from astra_daemon.app import AstraApp
from astra_daemon.config import DaemonConfig
from astra_daemon.llama import LlamaController
from astra_daemon.model_storage import check_disk_space, remaining_bytes
from astra_daemon.models_catalog import CATALOG, CATALOG_INFO

MID = "qwen4-35b-a3b-ud-iq1-s"
HELP = "--load-mode --lazy-mode --moe-cache-fit --moe-cache-host-mib --ple -ot"
SCRIPT = Path(__file__).resolve().parents[2] / "termux/download-model.sh"


def test_catalog():
    expected = {"ud-iq1-s": 21894140192, "ud-iq2-xxs": 23916876064, "ud-q2-k-xl": 27681796384}
    assert {key for key in CATALOG if key.startswith("qwen4")} == {"qwen4-35b-a3b-" + q for q in expected}
    for quant, total in expected.items():
        mid = "qwen4-35b-a3b-" + quant
        entry = CATALOG_INFO[mid]
        files = entry["files"]
        assert entry["quant"].lower().replace("_", "-") == quant
        assert entry["offload_profile"] == "qwen4_ssd_moe"
        assert CATALOG[mid] == files[0]["url"]
        assert [f["role"] for f in files] == ["primary", "shard"]
        assert total == entry["size_bytes"] == sum(f["size_bytes"] for f in files)
        for i, item in enumerate(files, 1):
            assert re.fullmatch("[a-f0-9]{64}", item["sha256"])
            assert item["url"].endswith(f"{entry['quant']}-0000{i}-of-00002.gguf")


@pytest.mark.parametrize("prefix", [MID + "__", ""])
async def test_group_and_delete(cfg, astra_client, prefix, monkeypatch):
    for item in CATALOG_INFO[MID]["files"]:
        monkeypatch.setitem(item, "size_bytes", 5)

    async def model():
        result = await (await astra_client.get("/api/models")).json()
        assert result["models_dir_free_bytes"] >= 0 and "supports_qwen4" in result["llama_capabilities"]
        assert len(result["models"]) == len(CATALOG)
        return next(m for m in result["models"] if m["id"] == MID)

    a, b = [cfg.models_dir / (prefix + Path(f["url"]).name) for f in CATALOG_INFO[MID]["files"]]
    b.write_bytes(b"GGUF2")
    assert (await model())["shards_present"] == 1
    assert not (await model())["complete"]
    a.write_bytes(b"GGUF1")
    row = await model()
    assert row["complete"] and row["installed"] and row["path"] == str(a)
    assert row["size_bytes"] == 10 and row["shards_present"] == row["shard_count"] == 2
    partial = Path(str(b) + ".part")
    partial.symlink_to(a)
    assert (await astra_client.delete("/api/models/" + MID)).status == 400
    assert a.exists() and b.exists()
    partial.unlink()
    partial.touch()
    other = cfg.models_dir / "other.gguf"
    other.touch()
    assert (await astra_client.delete("/api/models/" + MID)).status == 200
    assert list(cfg.models_dir.iterdir()) == [other]


@pytest.fixture
def files():
    return [dict(url=f"https://example.org/{i}.gguf", size_bytes=5, role=role,
                 sha256=hashlib.sha256(f"GGUF{i}".encode()).hexdigest())
            for i, role in enumerate(["primary", "shard"], 1)]


def test_preflight(tmp_path, files, monkeypatch):
    (tmp_path / "m__1.gguf").write_bytes(b"GGUF1")
    (tmp_path / "m__2.gguf.part").write_bytes(b"GGUF")
    assert remaining_bytes(tmp_path, "m", files) == 1
    monkeypatch.setattr("shutil.disk_usage", lambda _: SimpleNamespace(free=11))
    monkeypatch.setenv("ASTRA_DOWNLOAD_MIN_FREE_BYTES", "10")
    check_disk_space(tmp_path, 1)
    with pytest.raises(ValueError, match="Not enough"):
        check_disk_space(tmp_path, 2)


async def test_manifest_api(astra_client, cfg, monkeypatch):
    launch = Mock(return_value=web.json_response({}))
    monkeypatch.setattr(AstraApp, "launch", launch)
    body = {"id": MID, "url": "https://example.org/override.gguf"}
    disk = SimpleNamespace(free=1)
    monkeypatch.setattr("shutil.disk_usage", lambda _: disk)
    response = await astra_client.post("/api/models/download", json=body)
    assert response.status == 400 and "Not enough" in (await response.json())["error"]
    launch.assert_not_called()
    disk.free = 2**40
    assert (await astra_client.post("/api/models/download", json=body)).status == 200
    command, mid, path = launch.call_args.args[1]
    assert (command, mid) == ("download-multi", MID)
    assert Path(path).parent == cfg.astra_home / "state"
    assert json.loads(Path(path).read_text()) == CATALOG_INFO[MID]["files"]


@pytest.fixture
def multi(tmp_path, files):
    curl = tmp_path / "curl"
    curl.write_text("""#!/usr/bin/env bash
set -eu
[[ "$4" == --continue-at && "$5" == - ]]
echo "$6" >> "$MODELS_DIR/calls"
if [[ "$6" == */1.gguf ]]; then printf 1; else printf GGUF2; fi >> "${!#}"
""")
    curl.chmod(0o755)
    manifest = tmp_path / "manifest.json"

    def run(margin=0):
        manifest.write_text(json.dumps(files))
        env = dict(os.environ, MODELS_DIR=str(tmp_path), PATH=f"{tmp_path}:{os.environ['PATH']}",
                   ASTRA_DOWNLOAD_MIN_FREE_BYTES=str(margin))
        return subprocess.run(["bash", SCRIPT, "download-multi", "m", manifest],
                              env=env, text=True, capture_output=True, timeout=5)

    return run


def test_multi_resume_and_verify(tmp_path, multi, files):
    (tmp_path / "m__1.gguf.part").write_bytes(b"GGUF")
    result = multi(2**60)
    assert result.returncode and "Not enough" in result.stderr
    assert not (tmp_path / "calls").exists()
    original = files[1]["sha256"]
    files[1]["sha256"] = "0" * 64
    result = multi()
    assert result.returncode and "SHA-256 mismatch" in result.stderr
    assert "ASTRA_MODEL_PATH" not in result.stdout and "|100|" not in result.stdout
    assert (tmp_path / "m__1.gguf").read_bytes() == b"GGUF1"
    assert not (tmp_path / "m__2.gguf.part").exists()
    files[1]["sha256"] = original
    result = multi()
    assert result.returncode == 0, result.stderr
    assert "Shard 1/2 · 100%" in result.stdout
    assert "ASTRA_PROGRESS|model-download|100|m: Shard 2/2 · 100%" in result.stdout
    assert result.stdout.strip().endswith(f"ASTRA_MODEL_PATH|m|{tmp_path}/m__1.gguf")
    assert (tmp_path / "calls").read_text().splitlines() == [files[i]["url"] for i in (0, 1, 1)]


@pytest.mark.parametrize("url", ["http://a/x.gguf", "https://a/.gguf", "https://a/x.bin", "https://a/x gguf"])
def test_validate_all_before_download(tmp_path, multi, files, url):
    files[1]["url"] = url
    assert multi().returncode
    assert not (tmp_path / "calls").exists()


@pytest.fixture
def binary(cfg, monkeypatch):
    path = cfg.astra_home / "llama-server"
    path.write_text(f"""#!/bin/sh
if [ "$1" = --help ]; then echo '{HELP}'; exit 0; fi
printf '%s\\n' "$@" > "$ASTRA_HOME/args"
""")
    path.chmod(0o755)
    monkeypatch.setenv("LLAMA_SERVER_BIN", str(path))
    return path


def test_capabilities(cfg, binary, monkeypatch):
    llama = LlamaController(cfg)
    caps = llama.get_capabilities()
    assert caps["probed"] and caps["supports_qwen4"]
    binary.write_text("#!/bin/sh\necho --help\n")
    assert not llama.get_capabilities()["supports_qwen4"]
    state = cfg.astra_home / "state/backend.json"
    data = {"binary": str(binary), "binary_size": binary.stat().st_size, "capabilities": caps, "binary_mtime_ns": binary.stat().st_mtime_ns}
    state.write_text(json.dumps(data))
    new = LlamaController(cfg)
    with monkeypatch.context() as patch:
        patch.setattr(subprocess, "check_output", Mock(side_effect=AssertionError))
        assert new.get_capabilities()["source"] == "backend.json"
        assert new.get_capabilities()["supports_qwen4"]
        assert not llama._help_flags(llama._binary_key()).difference({"--help"})
    state.write_text(json.dumps(dict(data, binary_mtime_ns=1)))
    assert not new.get_capabilities()["supports_qwen4"]


@pytest.mark.parametrize("direct", [True, False])
@pytest.mark.parametrize("mode", ["auto", "on", "off"])
async def test_launch(cfg, binary, monkeypatch, direct, mode):
    llama = LlamaController(cfg)
    if direct:
        monkeypatch.setattr(llama, "_run_script", lambda: cfg.astra_home / "missing")
    model = cfg.models_dir / ("other.gguf" if mode == "on" else "qWeN4-35B-A3B.gguf")
    model.write_bytes(b"GGUF")
    ple = cfg.models_dir / "with space"
    ple.touch()
    state = await llama.start(str(model), ssd_offload_mode=mode, moe_cache_host_mib=512, ple_path=str(ple))
    assert await llama._proc.wait() == 0
    args = (cfg.astra_home / "args").read_text().splitlines()
    saved = json.loads((cfg.astra_home / "state/llama-server.json").read_text())
    assert saved["ssd_offload_active"] == state.ssd_offload_active == (mode != "off")
    assert "--mlock" not in args and "--no-mmap" not in args
    if mode == "off":
        assert "--load-mode" not in args and "--moe-cache-fit" not in args
    else:
        assert "--moe-cache-fit" in args
        assert ("-ot" in args) == (mode == "auto")
        for flag, value in [("--load-mode", "mmap"), ("--lazy-mode", "on"),
                            ("--moe-cache-host-mib", "512"), ("--ple", str(ple))]:
            assert args[args.index(flag) + 1] == value
    await llama.stop()


async def test_reject_before_stop(cfg, binary, monkeypatch):
    binary.write_text("#!/bin/sh\necho --old\n")
    model = cfg.models_dir / "Qwen4-35B-A3B.gguf"
    model.write_bytes(b"GGUF")
    llama = LlamaController(cfg)
    llama.state.running = True
    monkeypatch.setattr(llama, "_stop_locked", AsyncMock())
    with pytest.raises(ValueError, match="b13758"):
        await llama.start(str(model))
    llama._stop_locked.assert_not_awaited()


async def test_settings(astra_client, cfg, monkeypatch):
    monkeypatch.setenv("ASTRA_HOME", str(cfg.astra_home))
    path = cfg.astra_home / "config/daemon.json"
    before = json.loads(path.read_text())
    path.write_text(json.dumps(dict(before, extra=42)))
    assert (await (await astra_client.get("/api/settings")).json())["ssd_offload_mode"] == "auto"
    values = dict(ssd_offload_mode="on", lazy_mode=False, moe_cache_fit=True, moe_cache_host_mib=128, ple_path="/ple")
    assert await (await astra_client.post("/api/settings", json=values)).json() == values
    assert DaemonConfig.load().inference_settings() == values
    assert json.loads(path.read_text()) == dict(before, extra=42, **values)
    for bad in [dict(moe_cache_fit=False), dict(ssd_offload_mode="invalid"), dict(lazy_mode=1), dict(moe_cache_host_mib=-1),
                dict(moe_cache_fit="false"), dict(ple_path=5), dict(remote_token="bad")]:
        assert (await astra_client.post("/api/settings", json=bad)).status == 400
    assert cfg.inference_settings() == values


@pytest.mark.parametrize("endpoint", ["start", "restart"])
async def test_launch_api(cfg, endpoint):
    app = AstraApp(cfg)
    app.llama.start = AsyncMock(return_value=app.llama.state)
    async with TestClient(TestServer(app.create_app())) as client:
        url = "/api/server/" + endpoint
        assert (await client.post(url, json=dict(model="a", lazy_mode=1))).status == 400
        assert (await client.post(url, json=dict(model="a", lazy_mode=False, ssd_offload_mode="off"))).status == 200
        assert app.llama.start.await_args.kwargs["lazy_mode"] is False
        assert app.llama.start.await_args.kwargs["ssd_offload_mode"] == "off"


def test_symlink_rejected_before_first_shard(tmp_path, multi):
    victim = tmp_path / "victim"
    victim.write_bytes(b"GGUF")
    (tmp_path / "m__2.gguf.part").symlink_to(victim)
    result = multi()
    assert result.returncode and "Unsafe" in result.stderr
    assert victim.read_bytes() == b"GGUF"
    assert not (tmp_path / "calls").exists()


async def test_failure_cached_and_status_never_probes(cfg, binary, monkeypatch):
    llama = LlamaController(cfg)
    monkeypatch.setattr(llama, "health", AsyncMock(return_value=False))
    probe = Mock(side_effect=subprocess.TimeoutExpired("llama-server", 1.5))
    monkeypatch.setattr(subprocess, "check_output", probe)
    assert not (await llama.status())["capabilities"]["probed"]
    probe.assert_not_called()
    for _ in range(2):
        assert not llama.get_capabilities()["probed"]
    probe.assert_called_once()
    assert probe.call_args.kwargs["timeout"] <= 2
    binary.chmod(0o644)
    assert not llama.get_capabilities()["supports_qwen4"]
    binary.unlink()
    assert not llama.get_capabilities()["probed"]


@pytest.mark.parametrize("direct", [True, False])
async def test_disabled_options(cfg, binary, monkeypatch, direct):
    cfg.save_inference_settings(ssd_offload_mode="on", lazy_mode=False, moe_cache_fit=False)
    llama = LlamaController(cfg)
    if direct:
        monkeypatch.setattr(llama, "_run_script", lambda: cfg.astra_home / "missing")
    model = cfg.models_dir / "model.gguf"
    model.write_bytes(b"GGUF")
    await llama.start(str(model))
    assert await llama._proc.wait() == 0
    args = (cfg.astra_home / "args").read_text().splitlines()
    assert "--load-mode" in args
    assert args[args.index("--lazy-mode") + 1] == "off"
    assert not set(args).intersection({"--moe-cache-fit", "--moe-cache-host-mib", "--ple"})
    await llama.stop()


async def test_fresh_and_partial_catalog(cfg, astra_client):
    async def rows():
        return {m["id"]: m for m in (await (await astra_client.get("/api/models")).json())["models"]}

    for row in (await rows()).values():
        assert row["installed"] is row["complete"] is row["partial"] is False
        assert row["shards_present"] == row["partial_bytes"] == 0
    a, b = [cfg.models_dir / Path(f["url"]).name for f in CATALOG_INFO[MID]["files"]]
    part = Path(f"{b}.part")
    part.touch()
    assert (await rows())[MID]["partial"]
    part.write_bytes(b"GGUF")
    a.write_bytes(b"GGUF1")
    row = (await rows())[MID]
    assert row["partial"] and row["partial_bytes"] == 9
    assert row["shards_present"] == 1 and not row["installed"]


@pytest.mark.parametrize("bad", [None, b"GGUF", b"FAKE1", "link"])
async def test_invalid_catalog_shard_before_stop(cfg, binary, monkeypatch, bad):
    files = CATALOG_INFO[MID]["files"]
    for item in files:
        monkeypatch.setitem(item, "size_bytes", 5)
    a, b = [cfg.models_dir / (MID + "__" + Path(f["url"]).name) for f in files]
    a.write_bytes(b"GGUF1")
    if bad == "link":
        b.symlink_to(a)
    elif bad:
        b.write_bytes(bad)
    llama = LlamaController(cfg)
    llama._stop_locked = AsyncMock()
    with pytest.raises(ValueError):
        await llama.start(str(a))
    b.unlink(missing_ok=True)
    b.write_bytes(b"GGUF2")
    with pytest.raises(ValueError, match="primary"):
        await llama.start(str(b))
    llama._stop_locked.assert_not_awaited()


async def test_manifest_names_and_safe_delete(cfg, astra_client, files, monkeypatch):
    monkeypatch.setitem(CATALOG_INFO[MID], "files", files)
    a = cfg.models_dir / "1.gguf"
    a.write_bytes(b"GGUF1")
    other = cfg.models_dir / (MID + "__unrelated.gguf")
    other.write_bytes(b"GGUF2")
    assert remaining_bytes(cfg.models_dir, MID, files) == 5
    response = await (await astra_client.get("/api/models")).json()
    row = next(m for m in response["models"] if m["id"] == MID)
    assert row["shard_count"] == 2 and row["partial"] and not row["installed"]
    assert (await astra_client.delete("/api/models/" + MID)).status == 200
    assert other.exists() and not a.exists()


async def test_host_requires_fit_before_stop(cfg, binary):
    cfg.moe_cache_host_mib = 256
    llama = LlamaController(cfg)
    llama._stop_locked = AsyncMock()
    with pytest.raises(ValueError, match="requires moe_cache_fit"):
        await llama.start(str(binary), moe_cache_fit=False)
    llama._stop_locked.assert_not_awaited()


@pytest.mark.parametrize("path", ["a,b", "a\0b", "a\tb", "a\x7fb", "a/../b", "../b", "a\\..\\b"])
def test_invalid_ple_settings(cfg, path):
    with pytest.raises(ValueError, match="ple_path"):
        cfg.save_inference_settings(ple_path=path)


async def test_ple_file_before_stop(cfg, binary, tmp_path):
    outside = tmp_path / "outside"
    outside.touch()
    link = cfg.models_dir / "link"
    link.symlink_to(binary)
    llama = LlamaController(cfg)
    llama._stop_locked = AsyncMock()
    for path in [outside, link, cfg.models_dir, cfg.models_dir / "missing"]:
        with pytest.raises(ValueError, match="ple_path"):
            await llama.start(str(binary), ple_path=str(path))
    llama._stop_locked.assert_not_awaited()


async def test_manifest_cannot_authorize_launch(cfg, binary):
    llama = LlamaController(cfg)
    caps = llama.get_capabilities()
    assert caps["supports_override_tensor"]
    binary.write_text("#!/bin/sh\necho --old\n")
    state = cfg.astra_home / "state/backend.json"
    data = dict(binary=str(binary), binary_mtime_ns=binary.stat().st_mtime_ns,
                binary_size=binary.stat().st_size, capabilities=caps)
    for change in [dict(binary="wrong"), dict(binary_size=1), dict(binary_mtime_ns=None),
                   dict(capabilities={k: v for k, v in caps.items() if k != "supports_override_tensor"})]:
        state.write_text(json.dumps(data | change))
        assert not llama.get_capabilities()["supports_qwen4"]
    state.write_text(json.dumps(data))
    assert llama.get_capabilities()["supports_qwen4"]
    llama._stop_locked = AsyncMock()
    with pytest.raises(ValueError, match="b13758"):
        await llama.start(str(binary), ssd_offload_mode="on")
    llama._stop_locked.assert_not_awaited()
    binary.chmod(0o644)
    assert not llama.get_capabilities()["probed"]
    binary.unlink()
    assert not llama.get_capabilities()["probed"]


@pytest.mark.parametrize("failure", [b"  ", subprocess.CalledProcessError(1, "help", output=HELP.encode())])
def test_probe_failure_expires(cfg, binary, monkeypatch, failure):
    llama = LlamaController(cfg)
    clock = Mock(return_value=100)
    monkeypatch.setattr("astra_daemon.llama.time.monotonic", clock)
    probe = Mock(side_effect=[failure, b"old version"])
    monkeypatch.setattr(subprocess, "check_output", probe)
    assert not llama.get_capabilities()["probed"]
    assert not llama.get_capabilities()["probed"]
    assert probe.call_count == 1
    clock.return_value += 16
    assert llama.get_capabilities()["probed"]
    clock.return_value += 100
    assert not llama.get_capabilities()["supports_qwen4"]
    assert probe.call_count == 2


async def test_concurrent_space_reservation(cfg, monkeypatch):
    app = AstraApp(cfg)
    app.launch = Mock(return_value=web.json_response({}))
    second = "qwen4-35b-a3b-ud-iq2-xxs"
    disk = SimpleNamespace(free=CATALOG_INFO[MID]["size_bytes"] + CATALOG_INFO[second]["size_bytes"] + 2**31 - 1)
    monkeypatch.delenv("ASTRA_DOWNLOAD_MIN_FREE_BYTES", raising=False)
    monkeypatch.setattr("shutil.disk_usage", lambda _: disk)
    async with TestClient(TestServer(app.create_app())) as client:
        app.store.create_job("download-model", MID)
        url = "/api/models/download"
        assert (await client.post(url, json={"id": second})).status == 400
        app.launch.assert_not_called()
        part = Path(CATALOG_INFO[MID]["files"][0]["url"]).name + ".part"
        (cfg.models_dir / part).write_bytes(b"GGUF")
        assert (await client.post(url, json={"id": second})).status == 200


def test_download_symlink_guards(tmp_path, files):
    folder = tmp_path / "models"
    folder.symlink_to(tmp_path, target_is_directory=True)
    real = tmp_path / "manifest"
    real.write_text(json.dumps(files))
    link = tmp_path / "link"
    link.symlink_to(real)
    for root, args in [(folder, ["download", "m", files[0]["url"]]),
                       (folder, ["download-multi", "m", real]),
                       (tmp_path, ["download-multi", "m", link])]:
        result = subprocess.run(["bash", SCRIPT, *args], env=dict(os.environ, MODELS_DIR=str(root)),
                                capture_output=True, timeout=5)
        assert result.returncode and b"Unsafe" in result.stderr


@pytest.mark.parametrize("direct", [True, False])
async def test_minimal_qwen_capabilities(cfg, binary, monkeypatch, direct):
    model = cfg.models_dir / "Qwen4-35B-A3B.gguf"
    model.write_bytes(b"GGUF")
    binary.write_text(binary.read_text().replace(HELP, "--load-mode --lazy-mode --override-tensor"))
    llama = LlamaController(cfg)
    if direct:
        monkeypatch.setattr(llama, "_run_script", lambda: cfg.astra_home / "missing")
    await llama.start(str(model), lazy_mode=False, moe_cache_fit=False)
    assert await llama._proc.wait() == 0
    args = (cfg.astra_home / "args").read_text().splitlines()
    assert "--override-tensor" in args
    assert args[args.index("--lazy-mode") + 1] == "off"
    await llama.stop()


@pytest.mark.parametrize("missing", ["--lazy-mode", "-ot", "--load-mode", "--moe-cache-fit",
                                     "--moe-cache-host-mib", "--ple"])
async def test_required_flags_in_both_launchers(cfg, binary, missing):
    model = cfg.models_dir / "Qwen4-35B-A3B.gguf"
    model.write_bytes(b"GGUF")
    binary.write_text(binary.read_text().replace(HELP, HELP.replace(missing, "")))
    llama = LlamaController(cfg)
    llama._stop_locked = AsyncMock()
    with pytest.raises(ValueError, match="b13758"):
        await llama.start(str(model), lazy_mode=False, moe_cache_host_mib=1, ple_path=str(model))
    llama._stop_locked.assert_not_awaited()
    result = subprocess.run(["bash", llama._run_script(), "--model", model, "--moe-cache-host-mib", "1",
                             "--lazy-mode", "off", "--ple", model], capture_output=True, text=True,
                            env=dict(os.environ, ASTRA_HOME=str(cfg.astra_home), ASTRA_LLAMA_FOREGROUND="1"))
    assert result.returncode and f"Missing {missing}" in result.stderr


def test_standalone_invalid_settings(cfg, binary):
    model = cfg.models_dir / "Qwen4-35B-A3B.gguf"
    model.write_bytes(b"GGUF")
    for args in [["--moe-cache-fit", "off", "--moe-cache-host-mib", "1"],
                 ["--ple", "../llama-server"], ["--ple", "a,b"], ["--ple", "a\tb"]]:
        result = subprocess.run(["bash", SCRIPT.with_name("run-llama-server.sh"), "--model", model, *args],
                                env=dict(os.environ, ASTRA_HOME=str(cfg.astra_home), ASTRA_LLAMA_FOREGROUND="1"))
        assert result.returncode and not (cfg.astra_home / "args").exists()


@pytest.mark.parametrize("change", ["space", "link"])
def test_recheck_before_each_shard(tmp_path, files, monkeypatch, change):
    from astra_daemon import download_multi

    manifest = tmp_path / "manifest"
    manifest.write_text(json.dumps(files))
    monkeypatch.setenv("ASTRA_DOWNLOAD_MIN_FREE_BYTES", "0")
    disk = SimpleNamespace(free=20)
    monkeypatch.setattr("shutil.disk_usage", lambda _: disk)
    calls = []

    def transfer(part, url, have, progress):
        calls.append(url)
        part.write_bytes(b"GGUF1")
        if change == "space":
            disk.free = 1
        else:
            (tmp_path / "m__2.gguf.part").symlink_to(manifest)

    monkeypatch.setattr(download_multi, "transfer", transfer)
    with pytest.raises(ValueError, match="Not enough|Unsafe"):
        download_multi.download(tmp_path, "m", manifest)
    assert calls == [files[0]["url"]]


def test_installed_backend_version():
    import tomllib
    from astra_daemon import __version__

    project = Path(__file__).parents[1] / "pyproject.toml"
    assert tomllib.loads(project.read_text())["project"]["version"] == __version__ == "2.2.0"
