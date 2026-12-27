"""Offline smoke tests for the host provisioner and device build ladder."""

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
    printf '#!/bin/sh\necho CPU\n' >"$2/bin/llama-server"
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
    assert '"backend": "cpu"' in (commands / "state/backend.json").read_text()
    monkeypatch.setenv("FAIL_ALL", "1")
    assert subprocess.run([script], check=False, timeout=10).returncode != 0
    assert "echo CPU" in (commands / "bin/llama-server").read_text()
