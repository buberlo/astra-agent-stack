package com.buberlo.astraagent

import com.buberlo.astraagent.data.*
import com.buberlo.astraagent.ui.*
import com.buberlo.astraagent.ui.screens.CanvasHistory
import com.buberlo.astraagent.viewmodel.*
import org.junit.Assert.*
import org.junit.Test

class CanvasLogicTest {
    @Test fun breakpointRequiresWideLandscape() {
        assertTrue(splitCanvas(840f, 600f))
        assertFalse(splitCanvas(839f, 600f))
        assertFalse(splitCanvas(900f, 1200f))
    }

    @Test fun canvasSessionFollowsDraftCreationAndResetsOnNavigation() {
        val draft = AgentUiState()
        val created = draft.copy(activeTaskId = "a")
        assertEquals(draft.chatSession, created.chatSession)
        assertEquals(created.chatSession, created.switchChat("a").chatSession)
        assertNotEquals(created.chatSession, created.switchChat("b").chatSession)
        assertNotEquals(created.chatSession, created.switchChat(null).chatSession)
        assertNotEquals(draft.chatSession, draft.switchChat("existing").chatSession)
    }

    @Test fun liveAndRestoredToolCardsAgree() {
        val events = listOf(
            AstraTaskEvent.ToolCall(1, 1, "id", "write_file", "{}"),
            AstraTaskEvent.ToolResult(2, 1, "id", "write_file", true, 5, """{"path":"src/demo.HTML","mtime":42}"""),
        )
        val live = events.fold(AgentUiState(), ::applyTaskEvent)
        val detail = TaskDetail("task", "", "completed", "", 1, null, null, emptyList(), events, null)
        val expected = Artifact("src/demo.HTML", "tool_id_1", 42.0)
        assertEquals(ArtifactKind.HTML, expected.kind)
        for (timeline in listOf(live.timeline, buildTimelineFromDetail(detail))) {
            assertEquals(expected, timeline.filterIsInstance<TimelineItem.ToolCallCard>().single().artifact)
        }
    }

    @Test fun onlySuccessfulFileChangesAreSelected() {
        val json = """{"path":"plot.webp"}"""
        assertEquals(ArtifactKind.Image, artifactFromResult("edit_file", true, json, "2")?.kind)
        assertNull(artifactFromResult("read_file", true, json, "2"))
        assertNull(artifactFromResult("write_file", false, json, "2"))
        assertNull(artifactFromResult("edit_file", true, "broken", "2"))
        assertNull(artifactFromResult("edit_file", true, """{"path":"../escape"}""", "2"))
    }

    @Test fun daemonHistoryFillsSkippedRevisionsAndSurvivesReload() {
        val latest = AstraJsonParser.parseWorkspaceFile(org.json.JSONObject(
            """{"path":"file","content":"three","previous_content":"two"}"""
        ))
        val history = CanvasHistory()
        history.observe(latest.copy(content = "one", previousContent = null))
        assertEquals("two", history.observe(latest).previous)
        assertEquals("two", history.observe(latest.copy(previousContent = null)).previous)
        assertEquals("two", CanvasHistory().observe(latest).previous)
        assertEquals("", CanvasHistory().observe(latest.copy(previousContent = "")).previous)
    }

    @Test fun reloadRetainsPreviousDistinctVersion() {
        val history = CanvasHistory()
        val file = WorkspaceFileContent("a", 1, 1.0, false, false, "a")
        assertNull(history.observe(file).previous)
        repeat(2) { assertEquals("a", history.observe(file.copy(content = "b")).previous) }
        assertNull(history.observe(file.copy(path = "b")).previous)
    }

    @Test fun diffIncludesContextAndHandlesEmptyFilesAndFinalNewlines() {
        assertEquals("", unifiedDiff("f", "same", "same"))
        assertEquals("--- a/f\n+++ b/f\n@@ -1,3 +1,3 @@\n-a\n+A\n b\n-c\n+C\n",
            unifiedDiff("f", "a\nb\nc\n", "A\nb\nC\n"))
        assertTrue(unifiedDiff("f", "", "a\n").contains("@@ -0,0 +1,1 @@\n+a\n"))
        assertTrue(unifiedDiff("f", "a\n", "").contains("@@ -1,1 +0,0 @@\n-a\n"))
        assertTrue(unifiedDiff("f", "a", "a\n").endsWith("-a\n\\ No newline at end of file\n+a\n"))
    }

    @Test fun markdownEscapesMarkupIncludingCode() {
        val html = markdownHtml("# A & B\n```\n<script>'\"</script>\n```")
        assertEquals("<h1>A &amp; B</h1><pre><code>&lt;script&gt;&#39;&quot;&lt;/script&gt;\n</code></pre>", html)
    }
}
