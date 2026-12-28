package com.buberlo.astraagent

import com.buberlo.astraagent.data.WorkspaceApk
import com.buberlo.astraagent.ui.starterPrompts
import com.buberlo.astraagent.ui.toolLabel
import com.buberlo.astraagent.viewmodel.WorkspaceApksState
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class ChatActionsTest {
    @Test
    fun starterLabelsSendTheMatchingTask() {
        val expected = mapOf(
            "Build an Android app" to listOf("countdown timer", "compile", "APK"),
            "Check tablet status" to listOf("tablet status", "memory", "workspace setup"),
            "List workspace files" to listOf("List all files", "workspace", "summarize"),
            "Write a Python script" to listOf("Python", "workspace", "local files"),
        )
        assertEquals(expected.keys.toList(), starterPrompts.map { it.label })
        starterPrompts.forEach { starter ->
            expected.getValue(starter.label).forEach { assertTrue(starter.prompt.contains(it)) }
        }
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
    fun bannerPrefersPendingInstallThenNewestBuildAndHidesWhenEmpty() {
        val older = WorkspaceApk("timer.apk", "timer.apk", 123, 10.0)
        val latest = WorkspaceApk("clock.apk", "clock.apk", 456, 20.0)
        val state = WorkspaceApksState(apks = listOf(older, latest))
        assertEquals(latest, state.featured)
        val pending = state.copy(pending = older to File("timer.apk"))
        assertEquals(older, pending.featured)
        assertEquals(older, pending.copy(apks = emptyList()).featured)
        assertNull(WorkspaceApksState(listError = "Offline").featured)
    }
}
