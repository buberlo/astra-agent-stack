package com.buberlo.astraagent.data

import java.net.URI
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.Locale
import org.json.JSONObject

enum class DeviceActionType { COPY_CLIPBOARD, SET_ALARM, CREATE_CALENDAR_EVENT, OPEN_URL, SHARE_TEXT }

sealed class DeviceActionProposal(val id: String, val type: DeviceActionType) {
    abstract val summary: String
    open val details: String = ""

    class Copy(id: String, val text: String) : DeviceActionProposal(id, DeviceActionType.COPY_CLIPBOARD) {
        override val summary = "Copy to clipboard"
        override val details = text
    }

    class Alarm(id: String, val hour: Int, val minute: Int, val message: String) :
        DeviceActionProposal(id, DeviceActionType.SET_ALARM) {
        override val summary = "Set alarm %02d:%02d".format(Locale.ROOT, hour, minute) +
            if (message.isBlank()) "" else " · $message"
    }

    class CalendarEvent(
        id: String, val title: String, val description: String, val start: Long, val end: Long?,
        override val details: String,
    ) : DeviceActionProposal(id, DeviceActionType.CREATE_CALENDAR_EVENT) {
        override val summary = "Add calendar event · $title"
    }

    class Open(id: String, val url: String) : DeviceActionProposal(id, DeviceActionType.OPEN_URL) {
        override val summary = "Open $url"
    }

    class Share(id: String, val text: String, val subject: String) :
        DeviceActionProposal(id, DeviceActionType.SHARE_TEXT) {
        override val summary = "Share text"
        override val details = listOf(subject, text).filter { it.isNotBlank() }.joinToString("\n")
    }

    companion object {
        fun validUrl(url: String): Boolean = runCatching {
            val uri = URI(url).parseServerAuthority()
            val host = uri.host ?: return false
            val scheme = uri.scheme ?: return false
            (scheme.equals("http", true) || scheme.equals("https", true)) &&
                uri.rawUserInfo == null && !uri.rawAuthority.endsWith(":") &&
                (uri.port == -1 || uri.port in 1..65535) &&
                host.length in 1..253 && '%' !in host &&
                (host.startsWith("[") || host.split('.').all { it.length in 1..63 }) &&
                (!host.all { it.isDigit() || it == '.' } || host.split('.').let { parts ->
                    parts.size == 4 && parts.all { it.toIntOrNull() in 0..255 && it.toInt().toString() == it }
                }) &&
                url.none { it.isWhitespace() || it.isISOControl() || it.category == CharCategory.FORMAT }
        }.getOrDefault(false)

        private val iso = Regex("""\d{4}-\d\d-\d\dT\d\d:\d\d(:\d\d(\.\d{1,9})?)?(Z|[+-]\d\d:\d\d)?""")

        private fun time(value: String, zone: ZoneId): Pair<Instant, Boolean> {
            val match = requireNotNull(iso.matchEntire(value))
            require(!value.startsWith("0000"))
            return if (match.groups[3] == null) {
                val local = LocalDateTime.parse(value)
                val zoned = local.atZone(zone)
                require(zoned.toLocalDateTime() == local)
                zoned.toInstant() to false
            } else {
                OffsetDateTime.parse(value).toInstant() to true
            }
        }

        // Do not coerce JSON numbers, booleans or nulls to strings or trust a remote summary.
        fun parse(payload: JSONObject, zone: ZoneId = ZoneId.systemDefault()): DeviceActionProposal? = runCatching {
            val id = payload.get("action_id") as String
            require(id.isNotBlank() && id.length <= 128)
            val params = payload.getJSONObject("params")
            val unused = params.keys().asSequence().toMutableSet()
            fun text(key: String, max: Int, optional: Boolean = false): String {
                if (!unused.remove(key) && optional) return ""
                val value = params.get(key) as String
                require((optional || value.isNotBlank()) && value.codePointCount(0, value.length) <= max)
                return value
            }
            fun number(key: String, max: Int): Int {
                unused.remove(key)
                return (params.get(key) as Int).also { require(it in 0..max) }
            }
            val proposal = when (payload.get("action")) {
                "copy_clipboard" -> Copy(id, text("text", 10000))
                "set_alarm" -> Alarm(id, number("hour", 23), number("minute", 59), text("message", 200, true))
                "open_url" -> Open(id, text("url", 10000).also { require(validUrl(it)) })
                "share_text" -> Share(id, text("text", 10000), text("subject", 200, true))
                "create_calendar_event" -> {
                    val startText = text("start_iso", 64)
                    val endText = if (params.has("end_iso")) text("end_iso", 64) else null
                    val start = time(startText, zone)
                    val end = endText?.let { time(it, zone) }
                    require(end == null || (start.second == end.second && end.first >= start.first))
                    val description = text("description", 2000, true)
                    CalendarEvent(
                        id, text("title", 200), description, start.first.toEpochMilli(), end?.first?.toEpochMilli(),
                        listOfNotNull(startText, endText, description).joinToString("\n").trimEnd(),
                    )
                }
                else -> error("Unknown device action")
            }
            require(unused.isEmpty())
            proposal
        }.getOrNull()
    }
}

fun DeviceActionType.verb(): String = when (this) {
    DeviceActionType.COPY_CLIPBOARD -> "Copy"
    DeviceActionType.SET_ALARM -> "Set alarm"
    DeviceActionType.CREATE_CALENDAR_EVENT -> "Add to calendar"
    DeviceActionType.OPEN_URL -> "Open link"
    DeviceActionType.SHARE_TEXT -> "Share"
}
