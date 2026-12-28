package com.buberlo.astraagent.ui

/** OEM Recents protection has no readable system flag, so it stays outside the count. */
class BackgroundSurvivalChecklist(
    batteryUnrestricted: Boolean,
    notificationsEnabled: Boolean,
    fullScreenAllowed: Boolean,
    allowExternalApps: Boolean,
    daemonReachable: Boolean = true,
    fullScreenApplicable: Boolean = true,
) {
    enum class Setting(val label: String) {
        BATTERY("Battery optimization unrestricted"),
        NOTIFICATIONS("Notifications enabled"),
        FULL_SCREEN("Full-screen intent allowed"),
        TERMUX("Termux allow-external-apps"),
    }

    enum class Check(val label: String) {
        Ready("Ready"), Unmet("Action Needed"), Unknown("Unknown"), NotApplicable("Not applicable")
    }

    data class Item(val setting: Setting, val check: Check) {
        val ready get() = check == Check.Ready
        val status get() = check.label
    }

    private fun verified(pass: Boolean) = if (pass) Check.Ready else Check.Unmet

    val items = listOf(
        Item(Setting.BATTERY, verified(batteryUnrestricted)),
        Item(Setting.NOTIFICATIONS, verified(notificationsEnabled)),
        Item(Setting.FULL_SCREEN, if (fullScreenApplicable) verified(fullScreenAllowed) else Check.NotApplicable),
        Item(Setting.TERMUX, if (daemonReachable) verified(allowExternalApps) else Check.Unknown),
    )
    val unmet = items.filter { it.check == Check.Unmet }
    val readyCount = items.count { it.ready }
    val allReady = unmet.isEmpty() && items.none { it.check == Check.Unknown }
    val summary = "$readyCount of ${items.count { it.check != Check.NotApplicable }} ready"
}
