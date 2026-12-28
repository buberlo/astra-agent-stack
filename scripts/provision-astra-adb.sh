#!/usr/bin/env bash
# Provision an unlocked ARM64 Android device over an authorized ADB connection.
set -euo pipefail
root=$(cd "$(dirname "$0")/.." && pwd)
apk=${ASTRA_APK:-}
model=qwen3-4b-instruct-q4
build=1
while (($#)); do
  case "$1" in
    --apk|--apk-url) apk=${2:?Expected APK path or GitHub release URL}; shift 2 ;;
    --model) model=${2:?Expected catalog ID}; shift 2 ;;
    --skip-build) build=0; shift ;;
    -h|--help)
      echo "Usage: ADB_SERIAL=serial $0 [--apk PATH|GITHUB_RELEASE_URL] [--model CATALOG_ID] [--skip-build]"
      echo "Requires adb, curl, jq, tar, shasum and an unlocked ARM64 device. --skip-build requires an installed server."
      exit 0 ;;
    *) echo "Unknown option: $1" >&2; exit 1 ;;
  esac
done

fail() { echo "$*" >&2; exit 1; }
for cmd in adb curl jq tar shasum; do command -v "$cmd" >/dev/null || fail "Missing $cmd"; done
[[ "$model" =~ ^[a-zA-Z0-9][a-zA-Z0-9._-]*$ ]] || fail "Invalid model ID"
if [[ -n "${ADB_SERIAL:-}" ]]; then export ANDROID_SERIAL="$ADB_SERIAL"; fi
[[ "$(adb get-state)" == device ]] || fail "Select one authorized device with ADB_SERIAL"
[[ "$(adb shell getprop ro.product.cpu.abilist)" == *arm64-v8a* ]] || fail "ARM64 device required"
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT

download() { curl --proto '=https' -fsSL --retry 3 "$1" -o "$2"; }
installed() { adb shell pm path "$1" | grep '^package:' >/dev/null; }
install_termux() {
  local package=$1 file="$1_$2.apk" hash=$3
  if installed "$package"; then
    echo "Keeping installed $package"
    return
  fi
  download "https://f-droid.org/repo/$file" "$tmp/$file"
  [[ "$(shasum -a 256 "$tmp/$file" | awk '{print $1}')" == "$hash" ]] || fail "Checksum mismatch for $file"
  adb install -r --bypass-low-target-sdk-block "$tmp/$file" || adb install -r "$tmp/$file" ||
    fail "Could not install $package. Check that both Termux packages use the same signing channel."
  installed "$package" || fail "$package missing after installation"
}

# F-Droid's universal ARM64-capable Termux and ABI-independent Termux:API.
install_termux com.termux 1002 e6265a57eb5ca363808488e3b01955958bed93bc0c8a0d281849b363b11027ec
install_termux com.termux.api 1004 db1c0f87fa09453566ed3298a505a6dbac4817b0606351a68964ab921c03baf4
if [[ -z "$apk" ]]; then
  apk="$root/app/app/build/outputs/apk/debug/app-debug.apk"
  if [[ ! -f "$apk" ]]; then
    apk=https://github.com/buberlo/astra-agent-stack/releases/latest/download/app-debug.apk
  fi
fi
if [[ "$apk" == https://github.com/*/*/releases/* ]]; then
  download "$apk" "$tmp/astra.apk"
  apk="$tmp/astra.apk"
fi
[[ -f "$apk" ]] || fail "Supply --apk PATH or a GitHub release URL"
adb install -r "$apk"
installed com.buberlo.astraagent || fail "Astra APK not installed"
bash "$root/scripts/adb-setup-np05j.sh"

shared=/sdcard/Download
marker="$shared/.astra-provision"
# Package only runtime sources, including uncommitted changes and excluding local environments.
(
  cd "$root"
  COPYFILE_DISABLE=1 tar -czf "$tmp/repo.tar.gz" daemon/astra_daemon/*.py daemon/astra_daemon/web/* daemon/pyproject.toml daemon/README.md termux/*.sh
)
{
  printf 'model=%s\nbuild=%s\n' "$model" "$build"
  cat <<'SETUP'
set -euo pipefail
marker=/sdcard/Download/.astra-provision
touch "$marker-started"
exec >"$marker.log" 2>&1
finish() {
  local code=$?
  printf '{"exit_code":%d}\n' "$code" >"$marker-tmp"
  mv -f "$marker-tmp" "$marker-done"
}
trap finish EXIT
mkdir -p "$HOME/.termux"
props="$HOME/.termux/termux.properties"
touch "$props"
sed -i '/^[[:space:]]*allow-external-apps[[:space:]]*=/d' "$props"
printf '\nallow-external-apps=true\n' >>"$props"
termux-reload-settings || true
export ASTRA_HOME="$HOME/.astra-agent-stack"
export ASTRA_REPO="$ASTRA_HOME/repo"
mkdir -p "$ASTRA_REPO"
if ! command -v tar >/dev/null; then pkg update -y; pkg install -y tar; fi
tar -xzf /sdcard/Download/astra-repo.tar.gz -C "$ASTRA_REPO"
cd "$ASTRA_REPO"
bash termux/bootstrap.sh
if [[ "$build" == 1 ]]; then bash termux/install-llama.sh; fi
test -x "$ASTRA_HOME/bin/llama-server"
bash termux/download-model.sh download "$model"
SETUP
} >"$tmp/setup.sh"
adb shell mkdir -p "$shared"
adb shell rm -f "$marker-started" "$marker-done" "$marker.log"
adb push "$tmp/repo.tar.gz" "$shared/astra-repo.tar.gz"
adb push "$tmp/setup.sh" "$shared/astra-setup.sh"

manual() {
  echo "Unlock the device and run in Termux: bash /sdcard/Download/astra-setup.sh" >&2
  exit 2
}
focused() {
  adb shell dumpsys window displays | grep -E 'mCurrentFocus.*com.termux/(com.termux)?.?app.TermuxActivity' >/dev/null
}
launch() { adb shell am start -W -n com.termux/.app.TermuxActivity; }
adb shell input keyevent KEYCODE_WAKEUP
echo "Keep the device unlocked and Termux in the foreground during bootstrap."
for ((i=0;i<60;i++)); do
  if ! adb shell dumpsys window | grep -E '(mDreamingLockscreen|isStatusBarKeyguard)=true' >/dev/null; then break; fi
  sleep 1
done
((i<60)) || manual
launch
for ((i=0;i<60;i++)); do
  if focused && adb shell ps -A -o USER,ARGS | grep -E 'u[0-9]+_a[0-9]+ +(.*/)?-?(login|bash)( |$|[[:cntrl:]])' >/dev/null; then
    break
  fi
  sleep 1
done
((i<60)) || manual
sleep 2
started() {
  local i
  for ((i=0;i<$1;i++)); do
    if adb shell test -f "$marker-started"; then return 0; fi
    sleep 1
  done
  return 1
}
# ADB shell may lack RUN_COMMAND even when Astra has it. Check the actual start marker.
adb shell am start-foreground-service -n com.termux/.app.RunCommandService -a com.termux.RUN_COMMAND \
  --es com.termux.RUN_COMMAND_PATH /data/data/com.termux/files/usr/bin/bash \
  --esa com.termux.RUN_COMMAND_ARGUMENTS "$shared/astra-setup.sh" \
  --ez com.termux.RUN_COMMAND_BACKGROUND true || true
if ! started 6; then
  launch
  sleep 2
  focused || manual
  adb shell input keycombination 113 31 || manual
  adb shell input keyevent KEYCODE_ENTER
  focused || manual
  adb shell input text 'bash%s/sdcard/Download/astra-setup.sh'
  focused || manual
  adb shell input keyevent KEYCODE_ENTER
  started 10 || manual
fi

deadline=$((SECONDS+7200))
while ! adb shell test -f "$marker-done"; do
  ((SECONDS<deadline)) || fail "Timed out. See $marker.log"
  adb shell tail -n 1 "$marker.log" || true
  sleep 5
done
adb shell cat "$marker-done" | jq -e '.exit_code == 0' >/dev/null || {
  adb shell tail -n 30 "$marker.log"
  fail "Termux setup failed"
}

adb forward tcp:8765 tcp:8765
adb forward tcp:8080 tcp:8080
api=http://127.0.0.1:8765/api
llama=http://127.0.0.1:8080
request() { curl --noproxy '*' -fsS --max-time 120 -H "Authorization: Bearer ${ASTRA_BEARER_TOKEN:-}" "$@"; }
wait_ready() {
  local i
  for ((i=0;i<$2;i++)); do
    if request --max-time 2 "$1" 2>/dev/null | jq -e '.status=="ok"' >/dev/null; then return; fi
    sleep 1
  done
  fail "Health check failed: $1"
}
wait_ready "$api/health" 60
request "$api/status" | jq -e '.system.meminfo_kb.MemTotal > 0' >/dev/null
payload=$(request "$api/models" | jq -ce --arg id "$model" '.models[] | select(.id==$id and .installed) | {model:.path}')
request -H 'Content-Type: application/json' -d "$payload" "$api/server/start" | jq -e '.ok' >/dev/null
wait_ready "$llama/health" 180
curl --noproxy '*' -fsS --max-time 120 -H 'Content-Type: application/json' \
  -d '{"model":"local","messages":[{"role":"user","content":"Reply with OK."}],"max_tokens":64}' \
  "$llama/v1/chat/completions" | jq -e '.choices[0].message.content | strings | select(length>0)'
adb shell rm -f "$marker-done" "$marker-started"
echo "Astra health, status and inference checks passed."
