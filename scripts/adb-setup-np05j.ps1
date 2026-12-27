# ADB helper for Windows — RedMagic Astra NP05J lockscreen survival
$ErrorActionPreference = "Stop"

function Require-Adb {
    if (-not (Get-Command adb -ErrorAction SilentlyContinue)) {
        throw "adb not found in PATH"
    }
    adb get-state | Out-Null
}

function Progress([string]$Msg) {
    Write-Output "ASTRA_ADB|$Msg"
}

Require-Adb
$model = (adb shell getprop ro.product.model).Trim()
Progress "Connected: $model"

Progress "Disabling Phantom Process Killer"
adb shell device_config set_sync_disabled_for_tests persistent
adb shell device_config put activity_manager max_phantom_processes 2147483647
adb shell settings put global settings_enable_monitor_phantom_procs false

$packages = @(
    "com.termux",
    "com.termux.api",
    "com.buberlo.astraagent"
)

foreach ($pkg in $packages) {
    Progress "Doze whitelist: $pkg"
    adb shell dumpsys deviceidle whitelist "+$pkg"
    adb shell cmd appops set $pkg RUN_IN_BACKGROUND allow
    adb shell cmd appops set $pkg RUN_ANY_IN_BACKGROUND allow
}

Progress "Granting Termux RUN_COMMAND"
adb shell pm grant com.termux com.termux.permission.RUN_COMMAND 2>$null

Write-Output @"

RedMagicOS 11 manual steps (on device):
  1. Settings -> Battery -> disable aggressive optimization for Termux, Termux:API, and Astra Agent Stack.
  2. RedMagic Game Space -> allow background activity for Termux and Astra Agent Stack.
  3. Pin Termux tmux and Astra foreground service notifications in recents.
  4. Disable clear-background-apps on lock if your build exposes it.

"@

Progress "ADB setup complete"