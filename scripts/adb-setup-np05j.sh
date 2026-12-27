#!/usr/bin/env bash
# ADB one-shot helper: Phantom Process Killer off, Doze whitelist, background ops for Termux + Astra app.
set -euo pipefail

TERMUX_PKG="com.termux"
TERMUX_API_PKG="com.termux.api"
ASTRA_PKG="com.buberlo.astraagent"

require_adb() {
  command -v adb >/dev/null || { echo "adb not found in PATH"; exit 1; }
  adb get-state >/dev/null 2>&1 || { echo "No device connected"; exit 1; }
}

progress() {
  printf 'ASTRA_ADB|%s\n' "$1"
}

require_adb
progress "Connected: $(adb shell getprop ro.product.model 2>/dev/null | tr -d '\r')"

progress "Disabling Phantom Process Killer (Android 12+)"
adb shell device_config set_sync_disabled_for_tests persistent || true
adb shell device_config put activity_manager max_phantom_processes 2147483647 || true
adb shell settings put global settings_enable_monitor_phantom_procs false || true

whitelist_app() {
  local pkg="$1"
  progress "Doze whitelist: $pkg"
  adb shell dumpsys deviceidle whitelist "+$pkg" || true
  adb shell cmd appops set "$pkg" RUN_IN_BACKGROUND allow || true
  adb shell cmd appops set "$pkg" RUN_ANY_IN_BACKGROUND allow || true
}

whitelist_app "$TERMUX_PKG"
whitelist_app "$TERMUX_API_PKG"
whitelist_app "$ASTRA_PKG"

progress "Granting Termux RUN_COMMAND (for in-app bootstrap intents)"
adb shell pm grant "$TERMUX_PKG" com.termux.permission.RUN_COMMAND 2>/dev/null || true

cat <<'MANUAL'

RedMagicOS 11 manual steps (on device):
  1. Settings → Battery → disable aggressive optimization for Termux, Termux:API, and Astra Agent Stack.
  2. RedMagic Game Space / Performance → allow background activity for Termux and Astra Agent Stack.
  3. Lock recent apps (pin) Termux tmux session notification and Astra foreground service notification.
  4. Disable "Clear background apps" on lock screen if present on your ROM build.

Hexagon NPU (optional): export HEXAGON_SDK_ROOT on-device before running termux/install-llama.sh.
Vulkan (default): ensure Vulkan driver is active; llama-server uses GGML_VULKAN on Adreno 830.

MANUAL

progress "ADB setup complete"