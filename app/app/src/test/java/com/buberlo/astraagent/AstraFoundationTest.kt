package com.buberlo.astraagent

import com.buberlo.astraagent.data.*
import com.buberlo.astraagent.ui.*
import com.buberlo.astraagent.ui.screens.AstraHealthLevel
import com.buberlo.astraagent.ui.screens.botDescriptionError
import com.buberlo.astraagent.ui.screens.botNameError
import com.buberlo.astraagent.ui.screens.botPromptError
import com.buberlo.astraagent.ui.screens.deriveAstraHealthState
import com.buberlo.astraagent.ui.screens.roundedTemperature
import com.buberlo.astraagent.ui.theme.AstraPalette
import com.buberlo.astraagent.ui.theme.BotAccentPalette
import com.buberlo.astraagent.viewmodel.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AstraFoundationTest {
    @Test fun botJsonAndPatchPreserveOverrides() {
        val create = BotCreateRequest(
            "Builder", avatar = BotAvatar(value = "android"), temperature = 0.2,
            toolProfile = "custom", allowedTools = listOf("build_android_apk"),
            starterPrompts = listOf("Build an app"), memoryMode = "off",
        )
        val json = create.toJson().put("id", "builder").put("max_tokens", JSONObject.NULL)
            .put("is_builtin", true).put("chat_count", 3).put("last_activity_at", 1798480000.5)
        val bot = JSONObject(json.toString()).parseBot()
        assertEquals(create.avatar, bot.avatar)
        assertEquals(create.temperature, bot.temperature)
        assertEquals(create.allowedTools, bot.allowedTools)
        assertEquals(create.memoryMode, bot.memoryMode)
        assertEquals(create.starterPrompts, bot.starterPrompts)
        assertTrue(bot.isBuiltin)
        assertEquals(3, bot.chatCount)
        assertEquals(1798480000.5, bot.lastActivityAt)
        assertNull(bot.maxTokens)
        val patch = BotUpdateRequest(description = "", clearTemperature = true).toJson()
        assertEquals(2, patch.length())
        assertEquals("", patch.getString("description"))
        assertEquals(JSONObject.NULL, patch.get("temperature"))
        assertTrue(defaultBotAstra().isBuiltin)
        assertTrue(defaultToolProfiles().single { it.id == "chat_only" }.tools.isEmpty())
    }

    @Test fun incompleteBotAndProfileFieldsUseDefaults() {
        assertEquals(Bot("writer", "writer"), JSONObject("""{"id":"writer"}""").parseBot())
        val bot = JSONObject("""{
            "id":"writer", "name":null, "description":null, "avatar":{"kind":null},
            "temperature":null, "max_tokens":"invalid", "last_activity_at":"invalid",
            "model_id":null, "tool_profile":null, "is_builtin":null, "chat_count":null,
            "allowed_tools":[null,"read_file"," "], "starter_prompts":["","Hello",null]
        }""").parseBot()
        assertEquals(Bot("writer", "writer", allowedTools = listOf("read_file"),
            starterPrompts = listOf("Hello")), bot)

        val profile = JSONObject("""{"id":"basic","label":null,"description":null,"tools":[null," ","read_file"]}""")
        assertEquals(ToolProfileInfo("basic", "basic", tools = listOf("read_file")), profile.parseToolProfileInfo())
        assertEquals(ToolProfileInfo("basic", "basic"), JSONObject("""{"id":"basic"}""").parseToolProfileInfo())
    }

    @Test fun botListsSkipInvalidEntriesAndRecoverFromMissingData() {
        for (json in listOf("{}", """{"bots":[],"profiles":[]}""", """{"bots":[null,{},{"id":" "}],"profiles":[{"id":null}]}""")) {
            assertEquals(listOf(defaultBotAstra()), JSONObject(json).parseBotList())
            assertEquals(defaultToolProfiles(), JSONObject(json).parseToolProfiles())
        }
        assertEquals(listOf(defaultBotAstra()), botsWithLegacyFallback { throw org.json.JSONException("invalid") })
        val bots = JSONObject("""{"bots":[null,{"id":null},{"id":"writer"}]}""").parseBotList()
        assertEquals("writer", bots.single().id)
        for (key in listOf("profiles", "tool_profiles")) {
            val profiles = JSONObject("""{"$key":[null,{},{"id":"basic"}]}""").parseToolProfiles()
            assertEquals("basic", profiles.single().label)
        }
    }

    @Test fun botEditorAcceptsLimitsAndRejectsLongerValues() {
        assertNull(botNameError("a".repeat(40), null, emptyList()))
        assertNotNull(botNameError("a".repeat(41), null, emptyList()))
        assertNull(botDescriptionError("a".repeat(140)))
        assertNotNull(botDescriptionError("a".repeat(141)))
        assertNull(botPromptError("a".repeat(8000)))
        assertNotNull(botPromptError("a".repeat(8001)))
    }

    @Test fun botEditorRoundsTemperatureToHundredths() {
        assertEquals(0.7, roundedTemperature(0.70000005f), 0.0)
        assertEquals(1.23, roundedTemperature(1.234f), 0.0)
        assertEquals(1.24, roundedTemperature(1.236f), 0.0)
    }

    @Test fun oldAndNewTasks() {
        val tasks = AstraJsonParser.parseTaskSummaryList(JSONArray("""[{},{"bot_id":"writer"}]"""))
        assertEquals(listOf("astra", "writer"), tasks.map { it.botId })
        assertEquals("astra", AstraJsonParser.parseTaskDetail(JSONObject()).botId)
        val payload = taskPayload("Hello", incognito = true, botId = "writer")
        assertTrue(payload.getBoolean("incognito"))
        assertEquals("writer", AstraJsonParser.parseTaskDetail(payload).botId)
        assertFalse(taskPayload("Hello").has("bot_id"))
    }

    @Test fun healthUsesActiveWorkAndIgnoresLastSpeed() {
        val initial = DashboardUiState()
        assertNull(deriveAstraHealthState(initial).level)
        val idle = initial.copy(statusChecked = true, daemonReachable = true,
            llama = LlamaServerStatus(healthy = true, tokPerSec = 20.0))
        assertEquals(AstraHealthLevel.Ready, deriveAstraHealthState(idle).level)
        assertEquals(AstraHealthLevel.NeedsAttention, deriveAstraHealthState(idle, true).level)
        listOf(idle.copy(runningTasks = 1), idle.copy(benchmarkRunning = true),
            idle.copy(llama = idle.llama.copy(isProcessing = true)),
            idle.copy(llama = LlamaServerStatus(status = "loading"))).forEach {
            assertEquals(AstraHealthLevel.Working, deriveAstraHealthState(it, true).level)
            assertEquals(AstraHealthLevel.Offline, deriveAstraHealthState(it.copy(daemonReachable = false)).level)
        }
    }

    @Test fun sidebarAndRamBoundaries() {
        assertTrue(shouldAutoCollapseBotSidebar(1499, true, false))
        assertFalse(shouldAutoCollapseBotSidebar(1500, true, false))
        assertTrue(shouldAutoCollapseBotSidebar(899, false, true))
        assertFalse(shouldAutoCollapseBotSidebar(900, false, true))
        val mb = 1024L * 1024
        fun level(used: Int, total: Int = 10000) = ramPressureLevel(used * mb, total * mb, true)
        assertEquals(RamPressureLevel.Calm, level(8800))
        assertEquals(RamPressureLevel.Amber, level(9300))
        assertEquals(RamPressureLevel.Crimson, level(9600))
        assertEquals(RamPressureLevel.Calm, level(3300, 4000))
        assertEquals(RamPressureLevel.Amber, level(3301, 4000))
        assertEquals(RamPressureLevel.Crimson, level(3601, 4000))
        assertEquals(RamPressureLevel.Calm, level(0, 0))
    }

    @Test fun turnScopedResultsMatchOnReplayEvenWithRepeatedCallIds() {
        val tool = "build_android_apk"
        val output = """{"apk_path":"out/app.apk"}"""
        assertNull(extractBuiltApkPath("write_file", true, output))
        assertNull(extractBuiltApkPath(tool, false, output))
        assertNull(extractBuiltApkPath(tool, true, """{"ok":false,"apk_path":"bad.apk"}"""))
        assertNull(extractBuiltApkPath(tool, true, "../bad.apk"))
        assertEquals("out/app.apk", extractBuiltApkPath(tool, true, "out/app.apk"))
        val events = listOf(
            AstraTaskEvent.ToolCall(1, 1, "same", tool, "{}"),
            AstraTaskEvent.ToolResult(2, 1, "same", tool, true, 1, output),
            AstraTaskEvent.ToolCall(3, 2, "same", tool, "{}"),
            AstraTaskEvent.ToolResult(4, 2, "same", tool, false, 1, output),
        )
        val live = events.fold(AgentUiState(), ::applyTaskEvent).timeline
        val replay = buildTimelineFromDetail(AstraJsonParser.parseTaskDetail(JSONObject()).copy(events = events))
        for (timeline in listOf(live, replay)) {
            assertEquals(listOf("out/app.apk", null), timeline.filterIsInstance<TimelineItem.ToolCallCard>().map { it.builtApkPath })
        }
    }

    @Test fun workspaceDeduplicatesFilesAndIgnoresDirectories() {
        val listing = WorkspaceListing("", ".", listOf(
            WorkspaceEntry("folder", "folder", true, 0, 0.0),
            WorkspaceEntry("app.apk", "app.apk", false, 100, 0.0),
        ), false)
        val apk = WorkspaceApk("app.apk", "app.apk", 100, 0.0)
        assertEquals(setOf("app.apk"), workspacePaths(listing, listOf(apk)))
    }

    @Test fun verbsAndAccents() {
        assertEquals(listOf("Copy", "Set alarm", "Add to calendar", "Open link", "Share"),
            DeviceActionType.entries.map { it.verb() })
        assertEquals(AstraPalette.Emerald, BotAccentPalette.parse("#34d399"))
        assertEquals(AstraPalette.Accent, BotAccentPalette.parse("bogus"))
    }
}
