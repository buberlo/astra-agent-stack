package com.buberlo.astraagent.ui

import org.json.JSONObject

enum class SettingsCategory {
    AI_ENGINE, SPEECH, MEMORY_PRIVACY, REMOTE_ACCESS, POWER_24_7, UPDATES_ABOUT, LIVE_LOGS, ADVANCED
}

sealed class CompanionPane {
    data object None : CompanionPane()
    data object Workspace : CompanionPane()
    data class BotEditor(val botId: String? = null) : CompanionPane()
}

fun shouldAutoCollapseBotSidebar(totalWidthDp: Int, companionOpen: Boolean, imeVisible: Boolean): Boolean =
    (companionOpen && totalWidthDp < 1500) || (imeVisible && totalWidthDp < 900)

enum class RamPressureLevel { Calm, Amber, Crimson }

fun ramPressureLevel(usedBytes: Long, totalBytes: Long, modelLoaded: Boolean): RamPressureLevel {
    if (totalBytes <= 0 || usedBytes < 0) return RamPressureLevel.Calm
    val fraction = usedBytes.toDouble() / totalBytes
    val free = totalBytes - usedBytes
    return when {
        fraction >= 0.96 || free < 400L * 1024 * 1024 -> RamPressureLevel.Crimson
        fraction >= (if (modelLoaded) 0.93 else 0.85) || free < 700L * 1024 * 1024 -> RamPressureLevel.Amber
        else -> RamPressureLevel.Calm
    }
}

fun extractBuiltApkPath(toolName: String, ok: Boolean, resultJsonOrText: String): String? {
    if (!ok || toolName != "build_android_apk") return null
    val raw = resultJsonOrText.trim()
    val path = if (raw.startsWith("{")) {
        val result = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        if (result.has("error") || !result.optBoolean("ok", true)) return null
        result.opt("apk_path") as? String ?: return null
    } else raw.removePrefix("apk_path:").trim()
    return path.takeIf {
        it.endsWith(".apk", ignoreCase = true) && !it.startsWith("/") &&
            it.none(Char::isISOControl) && ".." !in it.split('/') && ':' !in it
    }
}
