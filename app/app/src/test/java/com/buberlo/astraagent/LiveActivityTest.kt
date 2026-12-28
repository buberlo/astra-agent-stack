package com.buberlo.astraagent

import com.buberlo.astraagent.data.AstraJsonParser
import com.buberlo.astraagent.data.AstraTaskEvent
import com.buberlo.astraagent.data.LiveActivity
import com.buberlo.astraagent.data.TaskMetrics
import com.buberlo.astraagent.data.TaskSummary
import com.buberlo.astraagent.viewmodel.TimelineItem
import com.buberlo.astraagent.viewmodel.afterCancellation
import com.buberlo.astraagent.viewmodel.AgentUiState
import com.buberlo.astraagent.viewmodel.applyTaskEvent
import com.buberlo.astraagent.viewmodel.runningActivity
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LiveActivityTest {
    @Test fun elapsedAndTelemetry() {
        val live = LiveActivity(startedMs = 1000, step = 3, tools = 4, tokens = 184, speed = 19.42, estimated = true)
        assertEquals("0:00", live.elapsed(0))
        assertEquals("0:14", live.elapsed(15000))
        assertEquals("1:02", live.elapsed(63000))
        assertEquals("Step 3 · 4 tools · ~184 tok · 19.4 tok/s", live.telemetry)
        assertEquals("Sending prompt…", live.label)
        assertEquals("Stopping…", live.copy(stopping = true).label)
    }

    @Test fun phasesWithLegacyEventsAndTerminalCleanup() {
        var state = AgentUiState(isStreaming = true, activity = LiveActivity())
        fun accept(event: AstraTaskEvent) {
            state = applyTaskEvent(state, event)
        }
        accept(AstraTaskEvent.Step(1, 1, "llm_request", ""))
        assertEquals("Reading prompt…", state.activity?.label)
        accept(AstraTaskEvent.Token(2, 1, "a", "reasoning"))
        assertEquals("Thinking…", state.activity?.label)
        accept(AstraTaskEvent.Token(3, 1, "b", "content"))
        assertEquals("Generating response…", state.activity?.label)
        accept(AstraTaskEvent.ToolCall(4, 1, "id", "read_file", """{"path":"src/Main.java"}"""))
        assertEquals("Running read_file", state.activity?.label)
        assertEquals("Main.java", state.activity?.target)
        accept(AstraTaskEvent.ToolResult(5, 1, "id", "read_file", true, 10, "{}"))
        accept(AstraTaskEvent.Step(6, 1, "llm_request", ""))
        assertEquals("Thinking…", state.activity?.label)
        assertEquals("Step 2 · 1 tool · ~2 tok", state.activity?.telemetry)
        assertNull(applyTaskEvent(state, AstraTaskEvent.Error(7, 1, "error", "failed")).activity)
        accept(AstraTaskEvent.Done(7, 1, "cancelled", "", 1))
        assertFalse(state.isStreaming)
        assertNull(state.activity)
    }

    @Test fun runningSnapshotSurvivesEarlierTranscriptReplay() {
        val detail = AstraJsonParser.parseTaskDetail(JSONObject("""{"status":"running","activity":{
            "seq":42,"phase":"generating","started_at":10.5,"step":1,"completion_tokens":37}}"""))
        val live = detail.runningActivity()
        assertEquals("0:14", live.elapsed(24500))
        assertEquals(live, live.advance(AstraTaskEvent.Token(41, 1, "a", "reasoning")))
        val event = AstraJsonParser.parseTaskEvent("token", JSONObject("""{"seq":43,"activity":{
            "seq":43,"phase":"generating","started_at":10.5,"step":1,"completion_tokens":38,
            "estimated":true,"tok_per_sec":15.5}}"""))!!
        assertEquals("Step 1 · 0 tools · ~38 tok · 15.5 tok/s", live.advance(event).telemetry)
    }

    @Test fun nullSnapshotFieldsAndInvalidStartTimes() {
        for (start in listOf(null, JSONObject.NULL, "NaN", "Infinity", "invalid", 0, -1)) {
            val snapshot = JSONObject("""{"phase":null,"active_tool":null,"active_tool_target":null}""")
            if (start != null) snapshot.put("started_at", start)
            val before = System.currentTimeMillis()
            val live = AstraJsonParser.parseTaskDetail(JSONObject().put("activity", snapshot)).activity!!
            assertTrue(live.startedMs in before..System.currentTimeMillis())
            assertEquals("", live.phase)
            assertEquals("", live.tool)
            assertEquals("", live.target)
        }
    }

    @Test fun legacyPreviewSkipsNullAndTrimsDirectorySeparators() {
        fun target(args: String) = LiveActivity().advance(AstraTaskEvent.ToolCall(1, 1, "id", "tool", args)).target
        assertEquals("astra", target("""{"path":null,"project_dir":"projects/astra/"}"""))
        assertEquals("javac Main.java", target("""{"path":null,"project_dir":null,"command":"javac Main.java"}"""))
        assertEquals("", target("""{"command":null}"""))
    }

    @Test fun legacyMetricsReplaceOnlyCurrentStepEstimates() {
        val first = LiveActivity().advance(AstraTaskEvent.Step(1, 1, "llm_request", ""))
            .advance(AstraTaskEvent.Token(2, 1, "hello", "content"))
            .advance(AstraTaskEvent.Metrics(3, 1, TaskMetrics(completionTokens = 7, genTokPerSec = 12.5)))
        assertEquals("Step 1 · 0 tools · 7 tok · 12.5 tok/s", first.telemetry)
        val second = first.advance(AstraTaskEvent.Step(4, 1, "llm_request", ""))
        assertEquals("Step 2 · 0 tools · 7 tok", second.telemetry)
        val exact = second.advance(AstraTaskEvent.Metrics(5, 1, TaskMetrics(completionTokens = 10)))
        assertEquals(17, exact.tokens)
        assertFalse(exact.estimated)
    }

    @Test fun legacyMissingUsageRemainsEstimatedAcrossSteps() {
        val live = LiveActivity().advance(AstraTaskEvent.Token(1, 1, "a", "content"))
            .advance(AstraTaskEvent.Metrics(2, 1, TaskMetrics()))
            .advance(AstraTaskEvent.Step(3, 1, "llm_request", ""))
            .advance(AstraTaskEvent.Metrics(4, 1, TaskMetrics(completionTokens = 3)))
        assertEquals(4, live.tokens)
        assertTrue(live.estimated)
    }

    private fun stopping() = AgentUiState(
        activeTaskId = "a", activeTaskStatus = "running", isStreaming = true,
        tasks = listOf("a", "b").map { TaskSummary(it, it, "running", 1, 0.0, 0.0, "") },
        activity = LiveActivity(stopping = true),
        timeline = listOf(TimelineItem.AssistantBubble("answer", "partial", streaming = true),
            TimelineItem.ToolCallCard("call", "one", "read_file", "{}")),
    )

    @Test fun confirmedCancellationPreservesChatIfDetailFetchFails() {
        val state = stopping().afterCancellation("a", null)
        assertEquals("a", state.activeTaskId)
        assertEquals("cancelled", state.activeTaskStatus)
        assertEquals(listOf("cancelled", "running"), state.tasks.map { it.status })
        assertNull(state.activity)
        assertFalse(state.isStreaming)
        assertEquals(TimelineItem.AssistantBubble("answer", "partial"), state.timeline.first())
        assertFalse((state.timeline.last() as TimelineItem.ToolCallCard).inProgress)
    }

    @Test fun cancellationReconcilesCursorAndIgnoresLateResults() {
        val detail = AstraJsonParser.parseTaskDetail(JSONObject("""{"id":"a","status":"cancelled",
            "events":[{"type":"done","seq":25,"payload":{"status":"cancelled"}}]}"""))
        val state = stopping()
        val finished = state.afterCancellation("a", detail)
        assertEquals(25, finished.lastSeq)
        assertEquals(2, finished.timeline.size)
        assertSame(finished, finished.afterCancellation("a", detail))
        assertSame(state, state.afterCancellation("b", detail))
    }
}
