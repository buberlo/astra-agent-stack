package com.buberlo.astraagent

import com.buberlo.astraagent.data.AstraJsonParser
import com.buberlo.astraagent.data.AstraTaskEvent
import com.buberlo.astraagent.data.DeviceActionProposal
import com.buberlo.astraagent.data.SseFrame
import com.buberlo.astraagent.viewmodel.AgentUiState
import com.buberlo.astraagent.viewmodel.TimelineItem
import com.buberlo.astraagent.viewmodel.applyTaskEvent
import com.buberlo.astraagent.viewmodel.buildTimelineFromDetail
import java.time.Instant
import java.time.ZoneOffset
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DeviceActionTest {
    private fun payload(action: String, params: JSONObject) = JSONObject()
        .put("action_id", "abc").put("action", action).put("params", params).put("summary", "Untrusted")

    private fun parse(action: String, params: String) =
        DeviceActionProposal.parse(payload(action, JSONObject(params)), ZoneOffset.UTC)

    @Test fun textActionsRequireStringsAndRejectUnknownFields() {
        assertEquals("Copy to clipboard", parse("copy_clipboard", """{"text":"Hello"}""")?.summary)
        val share = parse("share_text", """{"text":"Hello","subject":"About"}""") as DeviceActionProposal.Share
        assertEquals("Share text", share.summary)
        assertEquals("About\nHello", share.details)
        assertNull(parse("shell", "{}"))
        assertNull(parse("copy_clipboard", """{"text":" "}"""))
        assertNull(parse("copy_clipboard", """{"text":123}"""))
        assertNull(parse("share_text", """{"text":"ok","subject":null}"""))
        assertNull(parse("share_text", """{"text":"ok","component":"anything"}"""))
        assertNull(DeviceActionProposal.parse(payload("copy_clipboard", JSONObject().put("text", "a".repeat(10001)))))
        assertNull(DeviceActionProposal.parse(JSONObject("""{"action":"open_url","params":{}}""")))
        assertNull(AstraJsonParser.parseTaskEventFrame(SseFrame(event = "device_action", data = "{")))
    }

    @Test fun strictAlarmBoundsAndFormatting() {
        assertEquals("Set alarm 07:30 · Wake up",
            parse("set_alarm", """{"hour":7,"minute":30,"message":"Wake up"}""")?.summary)
        assertEquals("Set alarm 23:59", parse("set_alarm", """{"hour":23,"minute":59}""")?.summary)
        for (invalid in listOf("-1", "24", "true", "\"7\"", "null", "7.0")) {
            assertNull(parse("set_alarm", """{"hour":$invalid,"minute":0}"""))
        }
        for (invalid in listOf("-1", "60", "false", "\"1\"", "null")) {
            assertNull(parse("set_alarm", """{"hour":0,"minute":$invalid}"""))
        }
        assertNull(parse("set_alarm", """{"hour":0,"minute":0,"skip_ui":true}"""))
    }

    @Test fun calendarComparesInstantsAndRejectsInvalidDates() {
        fun event(start: String, end: String? = null) = DeviceActionProposal.parse(
            payload("create_calendar_event", JSONObject().put("title", "Meeting")
                .put("start_iso", start).put("end_iso", end)), ZoneOffset.UTC,
        ) as? DeviceActionProposal.CalendarEvent

        val start = "2026-03-04T10:30:00Z"
        val valid = requireNotNull(event(start, "2026-03-04T11:30:00+01:00"))
        assertEquals("Add calendar event · Meeting", valid.summary)
        assertEquals(Instant.parse(start).toEpochMilli(), valid.start)
        assertEquals(valid.start, valid.end)
        assertEquals(valid.start, event("2026-03-04T10:30")?.start)
        assertNull(event(start, "2026-03-04T11:00:00+01:00"))
        assertNull(event(start, "bad"))
        assertNull(event(start, "2026-03-04T12:00"))
        assertNull(event("2025-02-29T10:30"))
        assertNull(event("2026-03-04"))
        assertNull(parse("create_calendar_event", """{"title":" ","start_iso":"$start"}"""))
    }

    @Test fun onlyWebUrlsWithValidHosts() {
        for (url in listOf("https://example.com", "http://localhost:3000", "https://[::1]/a", "https://x/a?q=b%20c")) {
            assertEquals("Open $url", DeviceActionProposal.parse(payload("open_url", JSONObject().put("url", url)))?.summary)
        }
        for (url in listOf(
            "javascript:alert(1)", "file:///x", "intent://x", "content://x", "data:text/plain,x",
            "tel:123", "mailto:a@b", "ftp://x", "custom://x", "https:", "http:///x", "http://:80",
            "https://bad host", "https://x\n", "https://x/\u0001", "https://x\\@evil", "http://a@evil",
            "http://x:65536", "https://-x", "https://x..y", "https://x:bad", "https://x/%zz", "https://x/\u202e",
        )) {
            assertFalse(url, DeviceActionProposal.validUrl(url))
        }
    }

    @Test fun streamAndHistoryProduceOneCardWithoutTrustingServerSummary() {
        val proposal = payload("open_url", JSONObject().put("url", "https://example.com"))
        val frame = SseFrame("5", "device_action", proposal.toString())
        val event = AstraJsonParser.parseTaskEventFrame(frame) as AstraTaskEvent.DeviceAction
        val live = applyTaskEvent(AgentUiState(), event)
        assertEquals(5, live.lastSeq)
        assertEquals(live, applyTaskEvent(live, event))
        assertEquals(1, applyTaskEvent(live, event.copy(seq = 6)).timeline.size)
        val detail = AstraJsonParser.parseTaskDetail(JSONObject(
            """{"events":[{"seq":5,"type":"device_action","payload":$proposal}]}""",
        ))
        val replay = buildTimelineFromDetail(detail).single() as TimelineItem.Confirmation
        assertEquals(live.timeline.single().itemId, replay.itemId)
        assertEquals("Open https://example.com", replay.proposal.summary)
    }
}
