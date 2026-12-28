package com.buberlo.astraagent.ui

/** OEM Recents protection has no readable system flag, so it stays outside the count. */
class BackgroundSurvivalChecklist(
    batteryUnrestricted: Boolean,
    notificationsEnabled: Boolean,
    fullScreenAllowed: Boolean,
    allowExternalApps: Boolean,
) {
    enum class Setting(val label: String) {
        BATTERY("Battery optimization unrestricted"),
        NOTIFICATIONS("Notifications enabled"),
        FULL_SCREEN("Full-screen intent allowed"),
        TERMUX("Termux allow-external-apps"),
    }

    data class Item(val setting: Setting, val ready: Boolean) {
        val status get() = if (ready) "Ready" else "Action Needed"
    }

    val items = listOf(
        Item(Setting.BATTERY, batteryUnrestricted),
        Item(Setting.NOTIFICATIONS, notificationsEnabled),
        Item(Setting.FULL_SCREEN, fullScreenAllowed),
        Item(Setting.TERMUX, allowExternalApps),
    )
    val readyCount = items.count { it.ready }
    val summary = "$readyCount of ${items.size} ready"
}
