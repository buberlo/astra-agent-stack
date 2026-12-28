package com.buberlo.astraagent

import com.buberlo.astraagent.data.*
import com.buberlo.astraagent.ui.*
import com.buberlo.astraagent.ui.BackgroundSurvivalChecklist.Check
import com.buberlo.astraagent.ui.BackgroundSurvivalChecklist.Setting
import com.buberlo.astraagent.ui.screens.*
import com.buberlo.astraagent.viewmodel.DashboardUiState
import com.buberlo.astraagent.viewmodel.TimelineItem
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PhaseThreeTest {
    @Test fun legacyBotsFallbackOnlyForUnsupportedEndpoints() {
        for (code in listOf(404, 501)) {
            val bot = botsWithLegacyFallback { throw HttpError(code, "unsupported") }.single()
            assertEquals(defaultBotAstra(), bot)
            assertEquals("astra", bot.id)
        }
        assertThrows(HttpError::class.java) { botsWithLegacyFallback { throw HttpError(401, "unauthorized") } }
        assertTrue(botsWithLegacyFallback { emptyList() }.isEmpty())
    }

    @Test fun botOverridesRoundTripAndPatchClearsOnlyRequestedFields() {
        val json = BotCreateRequest("Lab", maxTokens = 800, modelId = "local", allowedTools = emptyList()).toJson()
        val bot = json.put("id", "lab").parseBot()
        assertEquals(800, bot.maxTokens)
        assertEquals("local", bot.modelId)
        assertEquals(emptyList<String>(), bot.allowedTools)
        val patch = BotUpdateRequest(clearMaxTokens = true, clearModelId = true, clearAllowedTools = true).toJson()
        assertEquals(setOf("allowed_tools", "model_id", "max_tokens"), patch.keys().asSequence().toSet())
        patch.keys().forEach { assertTrue(patch.isNull(it)) }
    }

    @Test fun sidebarUsesAvailableLandscapeSpace() {
        assertFalse(shouldAutoCollapseBotSidebar(1152, false, false))
        assertTrue(shouldAutoCollapseBotSidebar(1152, true, false))
        assertTrue(shouldAutoCollapseBotSidebar(860, false, true))
        assertFalse(shouldAutoCollapseBotSidebar(1920, true, true))
    }

    @Test fun activityGroupsRespectConversationBoundariesAndSummarizeTools() {
        val write = TimelineItem.ToolCallCard("1", "a", "write_file", "{}", ok = true, inProgress = false)
        val failure = write.copy(itemId = "2", name = "read_file", ok = false)
        val step = TimelineItem.StepChip("3", "build", "Compiling")
        val apk = TimelineItem.ToolCallCard("4", "b", "build_android_apk", "{}")
        val reply = TimelineItem.AssistantBubble("5", "Try again")
        val groups = groupActivity(listOf(write, failure, reply, step, apk))
        assertEquals(listOf(listOf(write, failure), listOf(reply), listOf(step, apk)), groups)
        assertEquals("2 steps completed · 1 failed · 1 file created", activitySummary(groups.first(), false))
        assertEquals("Building Android app · Step 1", activitySummary(groups.last(), true))
        assertEquals("Compiling · Step 1", activitySummary(listOf(step), true))
        assertTrue(groupActivity(emptyList()).isEmpty())
    }

    @Test fun apkAndDeviceActionsRequireExplicitSuccessAndSpecificVerbs() {
        val path = """{"apk_path":"out/debug.apk"}"""
        assertEquals("out/debug.apk", extractBuiltApkPath("build_android_apk", true, path))
        assertNull(extractBuiltApkPath("shell_exec", true, path))
        assertNull(extractBuiltApkPath("build_android_apk", false, path))
        assertEquals(setOf("Copy", "Set alarm", "Add to calendar", "Open link", "Share"),
            DeviceActionType.entries.map { it.verb() }.toSet())
        assertFalse(DeviceActionType.entries.any { it.verb() == "Run" })
    }

    @Test fun loadedModelAtTypicalUsageIsCalm() {
        val mb = 1024L * 1024
        fun level(used: Long, loaded: Boolean) = ramPressureLevel(used * mb, 10900 * mb, loaded)
        assertEquals(RamPressureLevel.Calm, level(9600, true))
        assertEquals(RamPressureLevel.Amber, level(9600, false))
        assertEquals(RamPressureLevel.Crimson, level(10700, true))
    }

    @Test fun onlyVerifiedFailuresNeedAction() {
        for (allow in listOf(true, false)) {
            val offline = BackgroundSurvivalChecklist(false, true, false, allow, daemonReachable = false,
                fullScreenApplicable = false)
            assertEquals(listOf(Setting.BATTERY), offline.unmet.map { it.setting })
            assertEquals(Check.Unknown, offline.items.single { it.setting == Setting.TERMUX }.check)
            assertEquals(Check.NotApplicable, offline.items.single { it.setting == Setting.FULL_SCREEN }.check)
        }
        assertFalse(BackgroundSurvivalChecklist(true, true, true, false, false).allReady)
        assertTrue(BackgroundSurvivalChecklist(true, true, false, true, fullScreenApplicable = false).allReady)
        assertEquals(Setting.TERMUX, BackgroundSurvivalChecklist(true, true, true, false).unmet.single().setting)
    }

    @Test fun engineHealthPrecedence() {
        val stopped = DashboardUiState(statusChecked = true, daemonReachable = true)
        val ready = stopped.copy(llama = LlamaServerStatus(healthy = true))
        assertEquals(AstraHealthLevel.Offline, deriveAstraHealthState(stopped, true).level)
        assertEquals(AstraHealthLevel.NeedsAttention, deriveAstraHealthState(stopped.copy(noModelInstalled = true)).level)
        assertEquals(AstraHealthLevel.Working, deriveAstraHealthState(ready, true, streaming = true).level)
        assertEquals(AstraHealthLevel.Ready, deriveAstraHealthState(ready).level)
    }

    @Test fun hubRequiresBothCompleteSetupAndAGguf() {
        assertFalse(isSetupConfigured(false, false))
        assertFalse(isSetupConfigured(true, false))
        assertFalse(isSetupConfigured(false, true))
        assertTrue(isSetupConfigured(true, true))
    }

    @Test fun onlyMatchingCatalogUrlsGetChecksumAndSize() {
        val rows = JSONArray("""[{"id":"local","url":"https://model","size_bytes":0}]""")
        val entry = JSONObject().put("sha256", "a".repeat(64)).put("size_bytes", 1234).put("label", "Friendly")
        val catalog = JSONObject().put("local", entry)
        fun model() = AstraJsonParser.parseModelsArray(rows, catalog).single()
        assertFalse(model().checksumPinned)
        entry.put("url", "https://model")
        assertTrue(model().checksumPinned)
        assertEquals(1234L, model().sizeBytes)
        assertEquals("Friendly", model().displayName)
        entry.put("sha256", JSONObject.NULL)
        assertFalse(model().checksumPinned)
    }

    @Test fun statusUsesOnlyLanOriginAndFriendlyModelName() {
        val remote = RemoteAccessInfo(true, "0.0.0.0", 8765,
            listOf("invalid", "http://user:secret@192.168.1.2:8765/secret?token=secret"),
            emptyList(), emptyList(), "secret")
        assertEquals("http://192.168.1.2:8765", remote.preferredLanUrl())
        assertNull(remote.copy(enabled = false).preferredLanUrl())
        assertNull(remote.copy(urls = emptyList()).preferredLanUrl())
        assertEquals("Qwen3 4B Instruct", friendlyModelName("/models/id__Qwen3-4B-Instruct-Q4_K_M.gguf"))
    }
}
