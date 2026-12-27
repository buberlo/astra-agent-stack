#!/usr/bin/env bash
# ADB one-shot helper: Phantom Process Killer off, Doze whitelist, background ops for Termux + Astra app.
set -euo pipefail

if [[ -n "${ADB_SERIAL:-}" ]]; then export ANDROID_SERIAL="$ADB_SERIAL"; fi
TERMUX_PKG="com.termux"
TERMUX_API_PKG="com.termux.api"
ASTRA_PKG="com.buberlo.astraagent"

require_adb() {
  command -v adb >/dev/null || { echo "adb not found in PATH"; exit 1; }
  [[ "$(adb get-state)" == device ]] || { echo "No device connected"; exit 1; }
}

progress() {
  printf 'ASTRA_ADB|%s\n' "$1"
}

if [[ $# -gt 1 || ( $# -eq 1 && "$1" != --revert-freezer ) ]]; then
  echo "Usage: $0 [--revert-freezer]" >&2
  exit 2
fi

require_adb
progress "Connected: $(adb shell getprop ro.product.model 2>/dev/null | tr -d '\r')"

if [[ "${1:-}" == --revert-freezer ]]; then
  adb shell settings put global cached_apps_freezer enabled
  adb shell device_config delete activity_manager_native_boot use_freezer
else
  adb shell settings put global cached_apps_freezer disabled
  adb shell device_config put activity_manager_native_boot use_freezer false
fi
cached=$(adb shell settings get global cached_apps_freezer | tr -d '\r')
freezer=$(adb shell device_config get activity_manager_native_boot use_freezer | tr -d '\r')
progress "cached_apps_freezer=$cached"
progress "activity_manager_native_boot.use_freezer=$freezer"
if [[ "${1:-}" == --revert-freezer ]]; then exit 0; fi

progress "Disabling Phantom Process Killer (Android 12+)"
adb shell device_config set_sync_disabled_for_tests persistent || true
adb shell device_config put activity_manager max_phantom_processes 2147483647 || true
adb shell settings put global settings_enable_monitor_phantom_procs false || true

if ! adb shell dumpsys activity settings | grep -E 'max_phantom_processes.*2147483647' >/dev/null; then
  progress "Warning: OEM did not confirm the phantom process limit"
fi

whitelist_app() {
  local pkg="$1"
  progress "Doze whitelist: $pkg"
  adb shell dumpsys deviceidle whitelist "+$pkg" || true
  adb shell cmd appops set "$pkg" RUN_IN_BACKGROUND allow || true
  adb shell cmd appops set "$pkg" RUN_ANY_IN_BACKGROUND allow || true
  adb shell cmd appops set "$pkg" WAKE_LOCK allow || true
  adb shell cmd appops set "$pkg" START_FOREGROUND allow || true
  adb shell am set-standby-bucket "$pkg" active || true
  adb shell pm grant "$pkg" android.permission.POST_NOTIFICATIONS || true
}

whitelist_app "$TERMUX_PKG"
whitelist_app "$TERMUX_API_PKG"
whitelist_app "$ASTRA_PKG"

progress "Granting Termux RUN_COMMAND (for in-app bootstrap intents)"
adb shell cmd appops set com.termux SYSTEM_ALERT_WINDOW allow || true
adb shell cmd appops set com.termux MANAGE_EXTERNAL_STORAGE allow || true
adb shell pm grant com.termux android.permission.READ_EXTERNAL_STORAGE || true
adb shell pm grant com.termux android.permission.WRITE_EXTERNAL_STORAGE || true
adb shell pm grant com.buberlo.astraagent com.termux.permission.RUN_COMMAND

cat <<'MANUAL'

RedMagicOS 11 manual steps (on device):
  1. Settings → Battery → disable aggressive optimization for Termux, Termux:API, and Astra Agent Stack.
  2. RedMagic Game Space / Performance → allow background activity for Termux and Astra Agent Stack.
  3. Lock recent apps (pin) Termux tmux session notification and Astra foreground service notification.
  4. Disable "Clear background apps" on lock screen if present on your ROM build.

Hexagon NPU (optional): export HEXAGON_SDK_ROOT on-device before running termux/install-llama.sh.
CPU (default): --device none avoids the stock Adreno 830 Vulkan driver crash.

MANUAL

progress "ADB setup complete"
