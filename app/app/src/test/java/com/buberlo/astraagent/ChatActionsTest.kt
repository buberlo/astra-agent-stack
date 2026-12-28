package com.buberlo.astraagent

import com.buberlo.astraagent.data.WorkspaceApk
import com.buberlo.astraagent.data.AstraJsonParser
import com.buberlo.astraagent.data.AstraTaskEvent
import com.buberlo.astraagent.data.TaskMessage
import com.buberlo.astraagent.viewmodel.buildTimelineFromDetail
import org.json.JSONObject
import com.buberlo.astraagent.data.Bot
import com.buberlo.astraagent.data.defaultBotAstra
import com.buberlo.astraagent.ui.screens.botNameError
import com.buberlo.astraagent.ui.screens.groupActivity
import com.buberlo.astraagent.ui.screens.updateRequest
import com.buberlo.astraagent.viewmodel.TimelineItem
import com.buberlo.astraagent.ui.toolLabel
import com.buberlo.astraagent.viewmodel.WorkspaceApksState
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class ChatActionsTest {
    @Test
    fun defaultStartersAreEditableLabelsWithoutHiddenInstructions() {
        assertEquals(listOf("Build an Android app", "Check tablet status", "List workspace files", "Write a Python script"),
            defaultBotAstra().starterPrompts)
    }

    @Test
    fun editorValidatesTrimmedNamesAndClearsOverrides() {
        val bots = listOf(defaultBotAstra(), Bot("writer", "Writer"))
        assertNotNull(botNameError(" ", null, bots))
        assertNotNull(botNameError(" writer ", "astra", bots))
        assertNull(botNameError("Writer", "writer", bots))
        val patch = bots.last().updateRequest()
        assertTrue(patch.clearTemperature && patch.clearMaxTokens && patch.clearAllowedTools)
        assertFalse(patch.clearModelId)
    }

    @Test
    fun consecutiveActivityStaysWithItsTurn() {
        val step = TimelineItem.StepChip("step", "building", "Building")
        val tool = TimelineItem.ToolCallCard("call", "id", "build_android_apk", "{}", "x.apk", true)
        val user = TimelineItem.UserBubble("user", "Again")
        val failed = tool.copy(itemId = "second", ok = false)
        val groups = groupActivity(listOf(step, tool, user, failed))
        assertEquals(listOf(listOf(step, tool), listOf(user), listOf(failed)), groups)
        assertEquals("x.apk", tool.builtApkPath)
        assertNull(failed.builtApkPath)
    }

    @Test
    fun replayKeepsUnpairedBuildResultsInTheirOriginalTurnAndRequiresSuccess() {
        val tool = "build_android_apk"
        val output = """{"apk_path":"out/timer.apk"}"""
        val detail = AstraJsonParser.parseTaskDetail(JSONObject()).copy(
            messages = listOf(
                TaskMessage(1, 1, "user", "Build"),
                TaskMessage(2, 2, "user", "Rebuild"),
                TaskMessage(3, 2, "tool", output, toolCallId = "same", name = tool),
            ),
            events = listOf(AstraTaskEvent.ToolResult(1, 1, "same", tool, true, 10, output)),
        )
        val timeline = buildTimelineFromDetail(detail)
        assertEquals("out/timer.apk", (timeline[1] as TimelineItem.ToolCallCard).builtApkPath)
        assertEquals("Rebuild", (timeline[2] as TimelineItem.UserBubble).text)
        assertNull((timeline[3] as TimelineItem.ToolCallCard).builtApkPath)
    }

    @Test
    fun toolLabelsPreserveUnknownNamesAndOnlyClaimSuccessWhenConfirmed() {
        assertEquals("Ran command", toolLabel("shell_exec", true))
        assertEquals("Wrote file", toolLabel("write_file", true))
        assertEquals("Read file", toolLabel("read_file", true))
        assertEquals("Built Android APK", toolLabel("build_android_apk", true))
        assertEquals("Build Android APK", toolLabel("build_android_apk", false))
        assertEquals("Write file", toolLabel("write_file", null))
        assertEquals("custom_tool", toolLabel("custom_tool", true))
    }

    @Test
    fun inlineBuildResolvesOnlyItsExactPathRegardlessOfPendingOrLatestBuild() {
        val older = WorkspaceApk("timer.apk", "a/timer.apk", 123, 10.0)
        val latest = WorkspaceApk("timer.apk", "b/timer.apk", 456, 20.0)
        val state = WorkspaceApksState(apks = listOf(latest, older), pending = latest to File("timer.apk"))
        assertEquals(older, state.resolve(older.path))
        assertNull(state.resolve("timer.apk"))
        assertNull(state.copy(apks = emptyList()).resolve(latest.path))
    }
}
