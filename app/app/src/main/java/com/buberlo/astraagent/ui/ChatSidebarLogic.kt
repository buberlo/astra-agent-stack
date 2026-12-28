package com.buberlo.astraagent.ui

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

internal enum class SidebarPage {
    Chats, Bots;

    fun onBack(): SidebarPage? = if (this == Bots) Chats else null
}

enum class ChatIndicator { Running, Waiting, Failed, None }

fun chatIndicator(status: String): ChatIndicator = when (status.lowercase()) {
    "running", "queued" -> ChatIndicator.Running
    "failed", "error" -> ChatIndicator.Failed
    else -> ChatIndicator.None
}

internal fun botIndicator(status: String, running: Boolean): ChatIndicator = when {
    status == "waiting" -> ChatIndicator.Waiting
    running -> ChatIndicator.Running
    else -> chatIndicator(status)
}

internal fun ChatIndicator.description(active: Boolean): String? = when {
    this == ChatIndicator.None -> null
    active -> "Selected, $name"
    else -> name
}

fun showTopBarBotControls(sidebarVisible: Boolean): Boolean = !sidebarVisible

private val whitespace = Regex("""[\s\p{Z}]+""")
private val titlePrefix = Regex("""^(?:(?:[>#]+|-+|\*) |(?:user|prompt) *: *)""", RegexOption.IGNORE_CASE)
private val wrapper = Regex("""^(?:\*+|`+|["'“‘])""")
private const val MaxTitleLength = 80

fun chatListTitle(title: String, preview: String = ""): String {
    fun clean(text: String): String {
        var line = text.trim().replace(whitespace, " ")
        while (true) {
            val prefix = titlePrefix.find(line)
            if (prefix != null) {
                line = line.drop(prefix.value.length)
                continue
            }
            if (line == "```") return ""
            val opening = wrapper.find(line)?.value ?: return line
            val closing = when (opening) {
                "“" -> "”"
                "‘" -> "’"
                else -> opening
            }
            val end = line.indexOf(closing, opening.length)
            if (end < 0 || end + closing.length != line.length) return line
            line = line.substring(opening.length, end).trim()
        }
    }

    val line = clean(title).ifBlank { clean(preview) }.ifBlank { "New chat" }
    if (line.codePointCount(0, line.length) <= MaxTitleLength) return line
    return line.take(line.offsetByCodePoints(0, MaxTitleLength - 1)).trimEnd() + "…"
}

private val shortDate = DateTimeFormatter.ofPattern("MMM d", Locale.ENGLISH)
private val fullDate = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.ENGLISH)

fun relativeChatTime(updatedAtSeconds: Double, nowMillis: Long): String {
    if (!updatedAtSeconds.isFinite() || updatedAtSeconds <= 0.0 || updatedAtSeconds >= Long.MAX_VALUE / 1000.0) return ""
    val updated = (updatedAtSeconds * 1000).toLong()
    if (updated >= nowMillis) return "now"
    val minutes = (nowMillis - updated) / 60_000
    return when {
        minutes < 1 -> "now"
        minutes < 60 -> "${minutes}m"
        minutes < 24 * 60 -> "${minutes / 60}h"
        minutes < 7 * 24 * 60 -> "${minutes / (24 * 60)}d"
        else -> {
            val zone = ZoneId.systemDefault()
            val date = Instant.ofEpochMilli(updated).atZone(zone)
            val year = Instant.ofEpochMilli(nowMillis).atZone(zone).year
            date.format(if (date.year == year) shortDate else fullDate)
        }
    }
}

internal fun spokenChatTime(time: String): String {
    val unit = when (time.lastOrNull()) {
        'm' -> "minute"
        'h' -> "hour"
        'd' -> "day"
        else -> return time
    }
    val count = time.dropLast(1)
    return "$count $unit${if (count == "1") "" else "s"} ago"
}
