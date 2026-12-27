# ADB helper for Windows — RedMagic Astra NP05J lockscreen survival
$ErrorActionPreference = "Stop"

function Require-Adb {
    if (-not (Get-Command adb -ErrorAction SilentlyContinue)) {
        throw "adb not found in PATH"
    }
    if ($env:ADB_SERIAL) { $env:ANDROID_SERIAL = $env:ADB_SERIAL }
    if ((adb get-state) -ne "device") { throw "Authorized device required" }
}

function Progress([string]$Msg) {
    Write-Output "ASTRA_ADB|$Msg"
}

$revertFreezer = $args.Count -eq 1 -and $args[0] -eq "--revert-freezer"
if ($args.Count -and -not $revertFreezer) {
    throw "Usage: adb-setup-np05j.ps1 [--revert-freezer]"
}

Require-Adb
$model = (adb shell getprop ro.product.model).Trim()
Progress "Connected: $model"

if ($revertFreezer) {
    adb shell settings put global cached_apps_freezer enabled
    if ($LASTEXITCODE -ne 0) { throw "Could not enable cached_apps_freezer" }
    adb shell device_config delete activity_manager_native_boot use_freezer
} else {
    adb shell settings put global cached_apps_freezer disabled
    if ($LASTEXITCODE -ne 0) { throw "Could not disable cached_apps_freezer" }
    adb shell device_config put activity_manager_native_boot use_freezer false
}
if ($LASTEXITCODE -ne 0) { throw "Could not update use_freezer" }
Progress "cached_apps_freezer=$(adb shell settings get global cached_apps_freezer)"
Progress "activity_manager_native_boot.use_freezer=$(adb shell device_config get activity_manager_native_boot use_freezer)"
if ($revertFreezer) { return }

Progress "Disabling Phantom Process Killer"
adb shell device_config set_sync_disabled_for_tests persistent
adb shell device_config put activity_manager max_phantom_processes 2147483647
adb shell settings put global settings_enable_monitor_phantom_procs false

if (-not (adb shell dumpsys activity settings | Select-String 'max_phantom_processes.*2147483647')) {
    Write-Warning "OEM did not confirm the phantom process limit"
}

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
    adb shell cmd appops set $pkg WAKE_LOCK allow
    adb shell cmd appops set $pkg START_FOREGROUND allow
    adb shell am set-standby-bucket $pkg active
    adb shell pm grant $pkg android.permission.POST_NOTIFICATIONS
}

Progress "Granting Termux RUN_COMMAND"
adb shell cmd appops set com.termux SYSTEM_ALERT_WINDOW allow
adb shell cmd appops set com.termux MANAGE_EXTERNAL_STORAGE allow
adb shell pm grant com.termux android.permission.READ_EXTERNAL_STORAGE
adb shell pm grant com.termux android.permission.WRITE_EXTERNAL_STORAGE
adb shell pm grant com.buberlo.astraagent com.termux.permission.RUN_COMMAND
if ($LASTEXITCODE -ne 0) { throw "Could not grant Astra RUN_COMMAND" }

Write-Output @"

RedMagicOS 11 manual steps (on device):
  1. Settings -> Battery -> disable aggressive optimization for Termux, Termux:API, and Astra Agent Stack.
  2. RedMagic Game Space -> allow background activity for Termux and Astra Agent Stack.
  3. Pin Termux tmux and Astra foreground service notifications in recents.
  4. Disable clear-background-apps on lock if your build exposes it.

"@

Progress "ADB setup complete"
