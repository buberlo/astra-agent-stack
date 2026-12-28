import os
import shutil
import subprocess
import zipfile
from pathlib import Path
from unittest.mock import AsyncMock

import pytest

from astra_daemon import android_sdk
from astra_daemon.app import ASTRA_KEY
from astra_daemon.tools import run_tool


@pytest.fixture
def sdk(tmp_path, monkeypatch):
    for env, name in (("ASTRA_ANDROID_JAR", "android.jar"), ("ASTRA_ANDROID_KEYSTORE", "debug.jks")):
        path = tmp_path / name
        path.touch()
        monkeypatch.setenv(env, str(path))
    tools = set(android_sdk.REQUIRED)
    monkeypatch.setattr(shutil, "which", lambda name: name if name in tools else None)
    return tools


@pytest.mark.parametrize("missing", [None, "android_jar", "keystore", *android_sdk.REQUIRED])
async def test_sdk_status(astra_client, sdk, missing):
    jar, key = android_sdk.sdk_paths()
    if missing == "android_jar":
        jar.unlink()
    elif missing == "keystore":
        key.unlink()
    elif missing:
        sdk.remove(missing)
    status = (await (await astra_client.get("/api/status")).json())["android_sdk"]
    assert status == {
        "installed": missing is None,
        "android_jar": missing != "android_jar",
        "keystore": missing != "keystore",
        "tools": {name: name in sdk for name in (*android_sdk.REQUIRED, "zipalign")},
    }


@pytest.mark.parametrize("force", [False, True])
async def test_sdk_job(astra_client, monkeypatch, force):
    app = astra_client.server.app[ASTRA_KEY]
    runner = AsyncMock()
    monkeypatch.setattr(app.jobs, "run_script", runner)
    url = "/api/setup/android-sdk"
    job = await (await astra_client.post(url, json={"force": force})).json()
    job_id = job["job_id"]
    assert app.store.job(job_id)["kind"] == "install-android-sdk"
    assert await (await astra_client.post(url)).json() == {"job_id": job_id, "existing": True}
    runner.assert_awaited_once_with(job_id, Path(__file__).resolve().parents[2] / "termux/install-android-sdk.sh",
                                    ["--force"] if force else [])
    assert (await (await astra_client.post(f"/api/jobs/{job_id}/cancel")).json())["cancelled"]


@pytest.fixture
def project(cfg):
    project = cfg.workspace_dir / "demo"
    (project / "src").mkdir(parents=True)
    (project / "src/Main.java").touch()
    (project / "AndroidManifest.xml").write_text('<manifest package="com.example.demo"/>')
    return project


async def build(cfg, path="demo", **kwargs):
    return await run_tool("build_android_apk", {"project_dir": path, **kwargs}, cfg)


async def test_preflight(cfg, sdk, project):
    sdk.remove("d8")
    assert await build(cfg) == {
        "ok": False, "stage": "preflight",
        "error": "Android SDK toolchain not installed (missing: d8). Tap 'Install Android SDK' in Setup first.",
    }
    sdk.add("d8")
    (project / "AndroidManifest.xml").unlink()
    result = await build(cfg)
    assert not result["ok"] and result["stage"] == "preflight" and "AndroidManifest.xml" in result["error"]


async def test_sandbox(cfg, sdk, project, tmp_path):
    (cfg.workspace_dir / "link").symlink_to(tmp_path)
    for path in ["../demo", str(project), "link", ""]:
        assert (await build(cfg, path))["stage"] == "preflight"
    for name in ["../app.apk", "a/b", "a..b", "a\\b"]:
        assert (await build(cfg, output_name=name))["stage"] == "preflight"
    for target in ["src/Escape.java", "build", "dist", "AndroidManifest.xml"]:
        path = project / target
        path.unlink(missing_ok=True)
        path.symlink_to(tmp_path)
        assert (await build(cfg))["stage"] == "preflight"
        path.unlink()


async def test_stage_error(cfg, sdk, project, monkeypatch):
    def fail(cmd, **kwargs):
        return subprocess.CompletedProcess(cmd, 1, "", "link failed " + "x" * 10000)

    monkeypatch.setattr(subprocess, "run", fail)
    result = await build(cfg)
    assert result["stage"] == "aapt2_link" and not result["ok"]
    assert result["error"].startswith("link failed") and len(result["error"]) <= 2000


@pytest.mark.parametrize("optional", [True, False])
async def test_build(cfg, sdk, project, monkeypatch, optional):
    calls = []
    if optional:
        sdk.add("zipalign")
        (project / "res").mkdir()
        (project / "res/item.xml").touch()

    def run(cmd, cwd, timeout, **kwargs):
        assert cwd == project and timeout == 120
        calls.append(cmd[0])

        def arg(flag):
            return Path(cmd[cmd.index(flag) + 1])

        if cmd[:2] == ["aapt2", "compile"]:
            arg("-o").touch()
        elif cmd[0] == "aapt2":
            assert cmd[1] == "link" and cmd[-1].endswith("res.zip") == optional
            (arg("--java") / "R.java").touch()
            with zipfile.ZipFile(arg("-o"), "w") as archive:
                archive.writestr("AndroidManifest.xml", b"manifest")
        elif cmd[0] == "javac":
            assert {Path(f).name for f in cmd if f.endswith(".java")} == {"Main.java", "R.java"}
            (arg("-d") / "Main.class").touch()
        elif cmd[0] == "d8":
            assert cmd[-1].endswith("Main.class")
            for name in ("classes.dex", "classes2.dex"):
                (arg("--output") / name).write_bytes(b"dex")
        elif cmd[0] == "zipalign":
            shutil.copyfile(cmd[-2], cmd[-1])
        elif cmd[0] == "apksigner":
            assert arg("--ks") == android_sdk.sdk_paths()[1]
            assert str(arg("--ks-key-alias")) == "astradebug"
            shutil.copyfile(cmd[-1], arg("--out"))
        return subprocess.CompletedProcess(cmd, 0)

    monkeypatch.setattr(subprocess, "run", run)
    result = await build(cfg, output_name="custom" if optional else None)
    apk = project / "dist" / ("custom.apk" if optional else "demo-debug.apk")
    assert result == {"ok": True, "apk_path": f"demo/dist/{apk.name}",
                      "size_bytes": apk.stat().st_size, "package_name": "com.example.demo"}
    assert calls == (["aapt2"] * (1 + optional) + ["javac", "d8"] +
                     (["zipalign"] if optional else []) + ["apksigner"])
    with zipfile.ZipFile(apk) as archive:
        assert archive.namelist() == ["AndroidManifest.xml", "classes.dex", "classes2.dex"]


async def test_workspace_apks(astra_client, cfg, tmp_path):
    root = cfg.workspace_dir
    for i, name in enumerate(("old.apk", "demo/dist/new.apk", "demo/build/tmp/aligned.apk", "other.txt")):
        path = root / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(b"apk")
        os.utime(path, (100 + i, 100 + i))
    (root / "escape.apk").symlink_to(root / "old.apk")
    data = await (await astra_client.get("/api/workspace/apks")).json()
    assert data["apks"] == [
        {"name": "new.apk", "path": "demo/dist/new.apk", "size_bytes": 3, "modified_at": 101.0},
        {"name": "old.apk", "path": "old.apk", "size_bytes": 3, "modified_at": 100.0},
    ]


async def test_download(astra_client, cfg, tmp_path):
    root = cfg.workspace_dir
    url = "/api/workspace/download"
    (root / "sample #1.apk").write_bytes(b"data" * 40000)
    response = await astra_client.get(url, params={"path": "sample #1.apk"})
    assert response.content_type == "application/vnd.android.package-archive"
    assert response.headers["Content-Disposition"].startswith("attachment;")
    assert await response.read() == b"data" * 40000
    (root / "plain.txt").touch()
    response = await astra_client.get(url, params={"path": "plain.txt"})
    assert response.content_type == "application/octet-stream"
    (tmp_path / "secret").touch()
    (root / "outside").symlink_to(tmp_path)
    for name in ("", ".", "../secret", str(root / "plain.txt"), "outside/secret"):
        assert (await astra_client.get(url, params={"path": name})).status in (400, 403)


def test_installer_reuses_key_replaces_jar_atomically_and_cleans_up(tmp_path):
    script = Path(__file__).resolve().parents[2] / "termux/install-android-sdk.sh"
    bin_dir = tmp_path / "bin"
    bin_dir.mkdir()
    commands = {
        "pkg": 'echo "$*" >> "$HOME/packages"',
        "keytool": 'echo generated >> "$HOME/astra-debug.jks"',
        "curl": 'while [[ $1 != -o ]]; do shift; done; cp "$HOME/platform.zip" "$2"',
    }
    for name, command in commands.items():
        path = bin_dir / name
        path.write_text("#!/usr/bin/env bash\nset -eu\n" + command + "\n")
        path.chmod(0o755)
    env = {"HOME": str(tmp_path), "PATH": f"{bin_dir}:{os.environ['PATH']}"}
    jar = tmp_path / "android-sdk/android.jar"
    jar.parent.mkdir()
    jar.write_text("invalid")
    platform = tmp_path / "platform.zip"
    with zipfile.ZipFile(tmp_path / "library", "w") as archive:
        archive.writestr("android/app/Activity.class", b"sample")
    with zipfile.ZipFile(platform, "w") as archive:
        archive.write(tmp_path / "library", "android-35/android.jar")
    subprocess.run([script], env=env, check=True)
    assert jar.read_bytes() == (tmp_path / "library").read_bytes()
    assert "install -y openjdk-17 aapt2 d8 apksigner unzip curl" in (tmp_path / "packages").read_text()
    with zipfile.ZipFile(platform, "w") as archive:
        archive.writestr("android-35/android.jar", b"invalid")
    subprocess.run([script], env=env, check=True)
    for args, extra in [(["--force"], {}), ([], {"ASTRA_FORCE_REINSTALL": "1"})]:
        assert subprocess.run([script, *args], env=env | extra).returncode != 0
        assert jar.read_bytes() == (tmp_path / "library").read_bytes()
        assert list(jar.parent.iterdir()) == [jar]
    assert (tmp_path / "astra-debug.jks").read_text() == "generated\n"
