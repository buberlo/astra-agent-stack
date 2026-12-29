"""Offline smoke tests for the host provisioner and device build ladder."""

import json
import os
import shutil
import subprocess
from pathlib import Path

import pytest

ROOT = Path(__file__).resolve().parents[2]
pytestmark = pytest.mark.skipif(
    not shutil.which("jq") or not shutil.which("bash"), reason="Shell tests require jq and Bash"
)


def executable(path, body):
    path.write_text("#!/usr/bin/env bash\nset -eu\n" + body)
    path.chmod(0o755)


@pytest.fixture
def commands(tmp_path, monkeypatch):
    monkeypatch.setenv("PATH", str(tmp_path) + os.pathsep + os.environ["PATH"])
    monkeypatch.setenv("HOME", str(tmp_path))
    monkeypatch.setenv("TMPDIR", str(tmp_path))
    return tmp_path


@pytest.mark.parametrize("service", ["accepted", "rejected"])
def test_provision(commands, monkeypatch, service):
    monkeypatch.setenv("ADB_SERIAL", "test-device")
    monkeypatch.setenv("SERVICE", service)
    executable(commands / "sleep", "exit 0")
    executable(
        commands / "adb",
        r"""
[[ "$ANDROID_SERIAL" == test-device ]]
echo "$*" >>"$HOME/commands"
case "$*" in
  get-state) echo device ;;
  "shell getprop ro.product.cpu.abilist") echo arm64-v8a ;;
  "shell pm path "*)
    [[ "$SERVICE" == accepted || "$4" == com.buberlo.astraagent || -f "$HOME/$4" ]] || exit 1
    echo package:installed ;;
  "install -r --bypass-low-target-sdk-block "*) exit 1 ;;
  "install -r "*com.termux*.apk)
    name=$(basename "$3")
    touch "$HOME/${name%_*}" ;;
  "shell dumpsys activity settings") echo max_phantom_processes=2147483647 ;;
  "shell dumpsys window displays") echo 'mCurrentFocus=Window{u0 com.termux/com.termux.app.TermuxActivity}' ;;
  "shell ps -A -o USER,ARGS") echo 'u0_a123   /data/data/com.termux/files/usr/bin/bash' ;;
  "shell am start-foreground-service"*) [[ "$SERVICE" == accepted ]] && touch "$HOME/started" ;;
  "shell input text bash%s/sdcard/Download/astra-setup.sh") touch "$HOME/started" ;;
  "shell test -f "*-started) test -f "$HOME/started" ;;
  "shell cat "*-done) echo '{"exit_code":0}' ;;
  push*setup.sh*) bash -n "$2" ;;
  push*tar.gz*) tar -tzf "$2" | grep 'daemon/astra_daemon/events.py' ;;
esac
""",
    )
    executable(
        commands / "curl",
        r"""
case "${!#}" in
  */com.termux*.apk) touch "${!#}" ;;
  */health) echo '{"status":"ok"}' ;;
  */status) echo '{"system":{"meminfo_kb":{"MemTotal":1}}}' ;;
  */models) echo '{"models":[{"installed":true,"id":"qwen3-4b-instruct-q4","path":"test.gguf"}]}' ;;
  */start) echo '{"ok":true}' ;;
  */completions) echo '{"choices":[{"message":{"content":"OK"}}]}' ;;
  *) exit 1 ;;
esac
""",
    )
    executable(
        commands / "shasum",
        """
case "$3" in
  */com.termux_1002.apk) echo e6265a57eb5ca363808488e3b01955958bed93bc0c8a0d281849b363b11027ec ;;
  */com.termux.api_1004.apk) echo db1c0f87fa09453566ed3298a505a6dbac4817b0606351a68964ab921c03baf4 ;;
  *) exit 1 ;;
esac
""",
    )
    apk = commands / "astra.apk"
    apk.touch()
    subprocess.run([ROOT / "scripts/provision-astra-adb.sh", "--apk", apk], check=True, timeout=10)
    calls = (commands / "commands").read_text()
    assert calls.count("--bypass-low-target-sdk-block") == (2 if service == "rejected" else 0)
    assert ("input text" in calls) == (service == "rejected")
    assert "pm grant com.buberlo.astraagent com.termux.permission.RUN_COMMAND" in calls
    assert "forward tcp:8765 tcp:8765" in calls and "forward tcp:8080 tcp:8080" in calls


def test_build_fallback(commands, monkeypatch):
    for name in ("ASTRA_HOME", "BUILD_DIR", "INSTALL_PREFIX", "PREFIX", "HEXAGON_SDK_ROOT"):
        monkeypatch.setenv(name, str(commands))
    monkeypatch.delenv("JOBS", raising=False)
    for path in (".git", "include/vulkan", "lib", "ggml"):
        (commands / path).mkdir(parents=True)
    (commands / "ggml/CMakeLists.txt").write_text("option(GGML_HEXAGON)")
    for file in ("lib/libvulkan.so", "libcdsprpc.so", "dspqueue.h"):
        (commands / file).touch()
    executable(commands / "glslc", "exit 0")
    executable(commands / "nproc", "echo 12")
    executable(commands / "git", "echo test")
    executable(
        commands / "cmake",
        r"""
echo "$*" >>"$HOME/builds"
if [[ "$1" == --build ]]; then
  [[ "$*" == *-j4* ]]
  mkdir -p "$2/bin"
  if [[ "$2" == */build-cpu.* && -z "${FAIL_ALL:-}" ]]; then
    printf '#!/bin/sh\necho CPU\nif [ "$1" = --help ]; then echo "-ot --load-mode --lazy-mode --moe-cache-fit"; exit "${HELP_EXIT:-0}"; fi\n' >"$2/bin/llama-server"
  else
    printf '#!/bin/sh\nexit 1\n' >"$2/bin/llama-server"
  fi
  chmod +x "$2/bin/llama-server"
fi
""",
    )
    script = ROOT / "termux/install-llama.sh"
    subprocess.run([script], check=True, timeout=10)
    builds = (commands / "builds").read_text()
    assert builds.index("build-hexagon.") < builds.index("build-vulkan.") < builds.index("build-cpu.")
    manifest = commands / "state/backend.json"
    data = json.loads(manifest.read_text())
    binary = commands / "bin/llama-server"
    assert data["backend"] == "cpu" and data["binary"] == str(binary)
    assert data["binary_size"] == binary.stat().st_size
    assert int(data["binary_mtime_ns"]) == binary.stat().st_mtime_ns
    assert data["capabilities"]["supports_override_tensor"] and data["capabilities"]["supports_qwen4"]
    monkeypatch.setenv("HELP_EXIT", "1")
    assert subprocess.run([script], check=False, timeout=10).returncode != 0
    assert json.loads(manifest.read_text()) == data
    assert int(data["binary_mtime_ns"]) == binary.stat().st_mtime_ns
    monkeypatch.setenv("FAIL_ALL", "1")
    assert subprocess.run([script], check=False, timeout=10).returncode != 0
    assert "echo CPU" in (commands / "bin/llama-server").read_text()


@pytest.mark.parametrize("direct", [True, False])
@pytest.mark.parametrize("device", [None, "auto", "", "custom"])
async def test_launch(commands, monkeypatch, cfg, direct, device):
    from astra_daemon.llama import LlamaController

    executable(commands / "getprop", '[[ "$1" == ro.soc.model ]] && echo SM8750')
    executable(commands / "termux-wake-lock", "exit 0")
    binary = commands / "llama-server"
    executable(binary, r"""
if [[ "$1" == --help ]]; then echo --reasoning-budget; exit 0; fi
printf '%s\n' "$@" > "$HOME/args"
""")
    monkeypatch.setenv("LLAMA_SERVER_BIN", str(binary))
    for key in ("PARALLEL", "THREADS", "THREADS_BATCH", "LLAMA_DEVICE", "LLAMA_REASONING_BUDGET"):
        monkeypatch.delenv(key, raising=False)
    if device is not None:
        monkeypatch.setenv("LLAMA_DEVICE", device)
        monkeypatch.setenv("THREADS", "4")
        monkeypatch.setenv("PARALLEL", "2")
        cfg.llama_threads_batch = 5
        monkeypatch.setenv("LLAMA_REASONING_BUDGET", "off" if device == "auto" else "128")
    controller = LlamaController(cfg)
    if direct:
        monkeypatch.setattr(controller, "_run_script", lambda: commands / "missing")
    model = cfg.models_dir / "model.gguf"
    model.touch()
    state = await controller.start(str(model), backend="vulkan")
    assert await controller._proc.wait() == 0
    assert state.backend == "cpu"
    args = (commands / "args").read_text().splitlines()
    assert args[args.index("--n-gpu-layers") + 1] == "0"
    if device in ("", "auto"):
        assert "--device" not in args
    else:
        assert args[args.index("--device") + 1] == (device or "none")
    flags = ["--parallel", "--threads", "--threads-batch"]
    expected = ["1", "6", "6"] if device is None else ["2", "4", "5"]
    assert [args[args.index(flag) + 1] for flag in flags] == expected
    if device == "auto":
        assert "--reasoning-budget" not in args
    else:
        assert args[args.index("--reasoning-budget") + 1] == ("0" if device is None else "128")


def test_revert_freezer(commands):
    executable(commands / "adb", """
echo "$*" >>"$HOME/commands"
if [[ "$1" == get-state ]]; then echo device; fi
""")
    subprocess.run([ROOT / "scripts/adb-setup-np05j.sh", "--revert-freezer"], check=True)
    calls = (commands / "commands").read_text().splitlines()
    assert calls[2:] == [
        "shell settings put global cached_apps_freezer enabled",
        "shell device_config delete activity_manager_native_boot use_freezer",
        "shell settings get global cached_apps_freezer",
        "shell device_config get activity_manager_native_boot use_freezer",
    ]


def test_standalone_launcher(commands, monkeypatch):
    executable(commands / "termux-wake-lock", "exit 0")
    binary = commands / "llama-server"
    executable(binary, r"""
if [[ "$1" == --help ]]; then echo --other-option; exit 0; fi
printf '%s\n' "$@"
""")
    model = commands / "model.gguf"
    model.touch()
    monkeypatch.setenv("ASTRA_HOME", str(commands))
    monkeypatch.setenv("ASTRA_LLAMA_FOREGROUND", "1")
    monkeypatch.setenv("LLAMA_SERVER_BIN", str(binary))
    for key in ("BACKEND", "LLAMA_DEVICE", "THREADS", "THREADS_BATCH", "PARALLEL"):
        monkeypatch.delenv(key, raising=False)
    cmd = ["bash", ROOT / "termux/run-llama-server.sh", "--model", model]
    args = subprocess.check_output(cmd, text=True).splitlines()
    assert "--reasoning-budget" not in args
    flags = ["--device", "--n-gpu-layers", "--parallel", "--threads", "--threads-batch"]
    assert [args[args.index(flag) + 1] for flag in flags] == ["none", "0", "1", "6", "6"]
    monkeypatch.setenv("BACKEND", "vulkan")
    monkeypatch.setenv("N_GPU_LAYERS", "17")
    cmd.extend(["--parallel", "2", "--threads", "3", "--threads-batch", "4"])
    args = subprocess.check_output(cmd, text=True).splitlines()
    assert "--device" not in args
    assert [args[args.index(flag) + 1] for flag in flags[1:]] == ["17", "2", "3", "4"]
