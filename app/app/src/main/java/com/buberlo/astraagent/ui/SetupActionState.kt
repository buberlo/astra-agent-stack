package com.buberlo.astraagent.ui

import com.buberlo.astraagent.data.DaemonSyncLogic
import com.buberlo.astraagent.data.LlamaServerStatus

enum class SetupActionEmphasis { PRIMARY, SECONDARY }

data class SetupActionState(
    val label: String,
    val installed: Boolean,
    val busy: Boolean,
    val confirmation: String,
    val statusLabel: String = if (installed) "Installed" else "Missing",
    private val enabledOverride: Boolean? = null,
    private val emphasisOverride: SetupActionEmphasis? = null,
) {
    val emphasis = emphasisOverride ?: if (installed) SetupActionEmphasis.SECONDARY else SetupActionEmphasis.PRIMARY
    val requiresConfirmation = installed
    val enabled = enabledOverride ?: !busy
}

fun termuxAppActionState(installed: Boolean, busy: Boolean, displayName: String) =
    SetupActionState(
        label = when {
            busy -> "Installing…"
            installed -> "Reinstall $displayName"
            else -> "Install $displayName"
        },
        installed = installed,
        busy = busy,
        confirmation = "Download the latest $displayName APK and open the Android installer to replace the installed app.",
    )

fun bootstrapActionState(daemonReachable: Boolean, busy: Boolean) =
    SetupActionState(
        label = when {
            busy -> "Installing…"
            daemonReachable -> "Reinstall Background Engine"
            else -> "Install Background Engine"
        },
        installed = daemonReachable,
        busy = busy,
        statusLabel = if (daemonReachable) "Installed" else "Unknown",
        confirmation = "Run bootstrap again to update Termux packages, reinstall daemon dependencies and start the daemon if needed.",
    )

internal val LlamaServerStatus.hasLiveServer: Boolean
    get() = running || healthy || (pid ?: 0) > 0

fun llamaBuildActionState(
    binaryInstalled: Boolean?,
    llamaRunning: Boolean,
    daemonReachable: Boolean,
    busy: Boolean,
): SetupActionState {
    val installed = llamaRunning || (daemonReachable && binaryInstalled == true)
    return SetupActionState(
        label = when {
            busy -> "Building…"
            installed -> "Rebuild Local AI Engine"
            else -> "Build Local AI Engine"
        },
        installed = installed,
        busy = busy,
        statusLabel = when {
            installed -> "Installed"
            !daemonReachable || binaryInstalled == null -> "Unknown"
            else -> "Missing"
        },
        confirmation = "Compile llama-server again and replace the stack’s binary. This can take several minutes and use significant battery power.",
    )
}

/**
 * "Daemon sources" card action. When the daemon sources already match the app, the manual
 * sync is only a reinstall, so it is shown as a muted secondary action with confirmation.
 * A newer daemon is never downgraded by the sync manager, so the action is disabled then.
 */
fun daemonSyncActionState(
    decision: DaemonSyncLogic.Decision,
    daemonReachable: Boolean,
    busy: Boolean,
): SetupActionState {
    val upToDate = decision == DaemonSyncLogic.Decision.UP_TO_DATE
    val newer = decision == DaemonSyncLogic.Decision.DAEMON_NEWER
    return SetupActionState(
        label = when {
            busy -> "Updating…"
            upToDate -> "Reinstall daemon"
            daemonReachable && !newer -> "Update daemon"
            newer -> "Update daemon"
            else -> "Install / update daemon"
        },
        installed = upToDate || newer,
        busy = busy,
        statusLabel = when {
            upToDate -> "Up to date"
            newer -> "Newer"
            daemonReachable -> "Update available"
            else -> "Unknown"
        },
        confirmation = "Reinstall the daemon sources bundled with this app and restart the daemon. " +
            "llama-server keeps running and is re-attached afterwards.",
        enabledOverride = !busy && !newer,
        emphasisOverride = if (upToDate || newer) SetupActionEmphasis.SECONDARY else SetupActionEmphasis.PRIMARY,
    )
}

data class SetupBannerState(
    val enabled: Boolean,
    val title: String,
    val subtitle: String,
    val buttonLabel: String,
    val buttonEnabled: Boolean,
    val warning: Boolean,
    val statusPill: String?,
)

/**
 * "Enable allow-external-apps" banner in Setup step 1.
 *
 * The daemon reports whether `allow-external-apps=true` is the effective entry in
 * ~/.termux/termux.properties. Once it is enabled the banner turns into a muted
 * confirmation with a disabled "Enabled" button instead of the amber "Enable" prompt.
 * While not enabled, a tap copies the one-liner and the button briefly reads "Copied"
 * so the tap visibly responds even before Termux has been updated.
 */
fun externalAppsBannerState(
    allowExternalAppsEnabled: Boolean,
    copied: Boolean = false,
): SetupBannerState =
    if (allowExternalAppsEnabled) {
        SetupBannerState(
            enabled = true,
            title = "Allow Termux commands",
            subtitle = "RUN_COMMAND is enabled in ~/.termux/termux.properties.",
            buttonLabel = "Enabled",
            buttonEnabled = false,
            warning = false,
            statusPill = "Enabled",
        )
    } else {
        SetupBannerState(
            enabled = false,
            title = "Allow Termux commands",
            subtitle =
                if (copied) {
                    "Copied. Paste the one-liner in Termux and press Enter."
                } else {
                    "Paste the copied command in Termux and press Enter."
                },
            buttonLabel = if (copied) "Copied" else "Enable",
            buttonEnabled = true,
            warning = true,
            statusPill = null,
        )
    }

fun fullScreenIntentBannerState(granted: Boolean) =
    SetupBannerState(
        enabled = granted,
        title = "Lock screen access",
        subtitle = if (granted) {
            "Astra can open the dim awake screen over the lock screen."
        } else {
            "Without this permission, Astra can't automatically open the dim awake screen over the lock screen. " +
                "Screen-off power limits can slow inference."
        },
        buttonLabel = if (granted) "Enabled" else "Allow",
        buttonEnabled = !granted,
        warning = !granted,
        statusPill = if (granted) "Enabled" else null,
    )

fun showFullScreenIntentWarning(keepScreenAwake: Boolean, granted: Boolean) =
    keepScreenAwake && !granted

fun androidSdkActionState(installed: Boolean, busy: Boolean) =
    SetupActionState(
        label = when {
            busy -> "Installing…"
            installed -> "Reinstall Android SDK"
            else -> "Install Android SDK"
        },
        installed = installed,
        busy = busy,
        confirmation = "Check the build tools and download Android 35 again. Your debug signing key will be kept.",
    )

enum class SetupStep(val title: String, val action: String, val description: String) {
    TERMUX("Termux", "Install Termux", "Install Termux to run local tools on this device."),
    API("Termux:API", "Install Termux:API", "Add device and battery information to Termux."),
    COMMANDS("Allow Termux commands", "Copy command & open Termux",
        "Paste the copied command into Termux, press Enter, then return to Astra."),
    BACKGROUND("Background Engine", "Set up Background Engine",
        "Install and start the background engine in Termux. Allow command access if prompted."),
    LOCAL("Local AI Engine", "Build Local AI Engine",
        "Compile the local AI engine on this device. This can take several minutes."),
    FULL_SCREEN("Lock screen access", "Allow full-screen alerts",
        "Let Astra open the dim awake screen during tasks. You can turn off Keep screen awake in Settings under Power & 24/7."),
}

data class SetupReadinessSummary(
    val required: Map<SetupStep, Boolean>,
    val builderInstalled: Boolean,
    val modelInstalled: Boolean,
    val nextStep: SetupStep?,
) {
    val readyCount = required.values.count { it }
    val totalRequired = required.size
    val allRequiredReady = readyCount == totalRequired
}

fun computeSetupReadiness(
    termuxInstalled: Boolean,
    apiInstalled: Boolean,
    allowExternalApps: Boolean,
    daemonReachable: Boolean,
    localEngineInstalled: Boolean,
    keepScreenAwake: Boolean,
    fullScreenGranted: Boolean,
    builderInstalled: Boolean = false,
    modelInstalled: Boolean = false,
    commandCopied: Boolean = false,
): SetupReadinessSummary {
    val required = linkedMapOf(
        SetupStep.TERMUX to termuxInstalled,
        SetupStep.API to apiInstalled,
        SetupStep.COMMANDS to allowExternalApps,
        SetupStep.BACKGROUND to daemonReachable,
        SetupStep.LOCAL to localEngineInstalled,
    )
    if (keepScreenAwake) required[SetupStep.FULL_SCREEN] = fullScreenGranted
    // Only the daemon can verify the property. Allow bootstrap after copying without
    // counting an unverified command as complete.
    val next = required.entries.firstOrNull { (step, ready) ->
        !ready && !(step == SetupStep.COMMANDS && !daemonReachable && commandCopied)
    }?.key
    return SetupReadinessSummary(required, builderInstalled, modelInstalled, next)
}

fun isSetupConfigured(allRequiredReady: Boolean, modelInstalled: Boolean): Boolean =
    allRequiredReady && modelInstalled
