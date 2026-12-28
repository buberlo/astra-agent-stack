package com.buberlo.astraagent

import com.buberlo.astraagent.data.AstraJobEvent
import com.buberlo.astraagent.data.AstraJsonParser
import com.buberlo.astraagent.data.AstraPreferences
import com.buberlo.astraagent.data.AstraTaskEvent
import com.buberlo.astraagent.data.InferencePreset
import com.buberlo.astraagent.data.SseLineParser
import com.buberlo.astraagent.data.TermuxAction
import com.buberlo.astraagent.data.TermuxCommandHelper
import com.buberlo.astraagent.viewmodel.AgentUiState
import com.buberlo.astraagent.viewmodel.TimelineItem
import com.buberlo.astraagent.viewmodel.applyTaskEvent
import com.buberlo.astraagent.viewmodel.buildTimelineFromDetail
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AstraApiTest {
    @Test
    fun androidSdkStatusSupportsOldAndCurrentDaemons() {
        val absent = AstraJsonParser.parseStatus(JSONObject()).androidSdk
        assertFalse(absent.installed)
        assertFalse(absent.androidJar)
        assertFalse(absent.keystore)
        assertTrue(absent.tools.isEmpty())

        val status = AstraJsonParser.parseStatus(
            JSONObject(
                """{"android_sdk":{"installed":true,"android_jar":true,"keystore":true,
                    "tools":{"javac":true,"aapt2":true,"d8":true,"apksigner":true,"zipalign":false}}}""",
            ),
        ).androidSdk
        assertTrue(status.installed)
        assertTrue(status.androidJar)
        assertTrue(status.keystore)
        assertEquals(setOf("javac", "aapt2", "d8", "apksigner"), status.tools.filterValues { it }.keys)
        assertEquals(false, status.tools["zipalign"])
    }

    @Test
    fun workspaceApksPreserveOrderPathsSizesAndFractionalTimestamps() {
        assertTrue(AstraJsonParser.parseWorkspaceApks(JSONObject()).isEmpty())
        val apks = AstraJsonParser.parseWorkspaceApks(
            JSONObject(
                """{"apks":[
                    {"name":"demo #1.apk","path":"demo/dist/demo #1.apk","size_bytes":3000000000,"modified_at":100.5},
                    {"name":"old.apk","path":"old.apk","size_bytes":500,"modified_at":90}
                ]}""",
            ),
        )
        assertEquals(listOf("demo #1.apk", "old.apk"), apks.map { it.name })
        assertEquals("demo/dist/demo #1.apk", apks.first().path)
        assertEquals(3000000000L, apks.first().sizeBytes)
        assertEquals(100.5, apks.first().modifiedAt, 0.0)
    }


    @Test
    fun sseParser_parsesAllSevenTaskEventTypes_andIgnoresKeepalive() {
        val rawStream =
            listOf(
                ": keepalive",
                "",
                "id: 1",
                "event: step",
                """data: {"seq":1,"task_id":"t1","turn":1,"phase":"llm_request","message":"Requesting completion"}""",
                "",
                "id: 2",
                "event: token",
                """data: {"seq":2,"task_id":"t1","turn":1,"delta":"Hello ","channel":"content"}""",
                "",
                "id: 3",
                "event: tool_call",
                """data: {"seq":3,"task_id":"t1","turn":1,"call_id":"call_0","name":"read_file","arguments":{"path":"app.py"}}""",
                "",
                "id: 4",
                "event: tool_result",
                """data: {"seq":4,"task_id":"t1","turn":1,"call_id":"call_0","name":"read_file","ok":true,"duration_ms":14,"result":{"content":"print(1)"}}""",
                "",
                "id: 5",
                "event: metrics",
                """data: {"seq":5,"task_id":"t1","turn":1,"prompt_tokens":420,"completion_tokens":96,"prompt_tok_per_sec":285.5,"gen_tok_per_sec":39.4,"ttft_ms":180,"elapsed_ms":2610}""",
                "",
                "id: 6",
                "event: done",
                """data: {"seq":6,"task_id":"t1","turn":1,"status":"completed","answer":"Hello world","total_turns":1}""",
                "",
                "id: 7",
                "event: error",
                """data: {"seq":7,"task_id":"t1","turn":1,"code":"llama_unreachable","message":"Connection refused"}""",
                "",
            )

        val parser = SseLineParser()
        val events =
            rawStream
                .mapNotNull { parser.feedLine(it) }
                .mapNotNull { AstraJsonParser.parseTaskEventFrame(it) }

        assertEquals(7, events.size)

        val step = events[0] as AstraTaskEvent.Step
        assertEquals(1, step.seq)
        assertEquals("llm_request", step.phase)

        val token = events[1] as AstraTaskEvent.Token
        assertEquals("Hello ", token.delta)
        assertEquals("content", token.channel)

        val call = events[2] as AstraTaskEvent.ToolCall
        assertEquals("call_0", call.callId)
        assertEquals("read_file", call.name)
        assertTrue(call.argumentsJson.contains("app.py"))

        val result = events[3] as AstraTaskEvent.ToolResult
        assertEquals("call_0", result.callId)
        assertTrue(result.ok)
        assertEquals(14L, result.durationMs)
        assertTrue(result.resultJson.contains("print(1)"))

        val metrics = events[4] as AstraTaskEvent.Metrics
        assertEquals(420, metrics.metrics.promptTokens)
        assertEquals(96, metrics.metrics.completionTokens)
        assertEquals(39.4, metrics.metrics.genTokPerSec, 0.01)
        assertEquals(180L, metrics.metrics.ttftMs)

        val done = events[5] as AstraTaskEvent.Done
        assertEquals("completed", done.status)
        assertEquals("Hello world", done.answer)

        val error = events[6] as AstraTaskEvent.Error
        assertEquals("llama_unreachable", error.code)
        assertEquals("Connection refused", error.message)
    }

    @Test
    fun sseParser_parsesJobAndLogEvents() {
        val parser = SseLineParser()
        val lines =
            listOf(
                "id: 1",
                "event: progress",
                """data: {"phase":"download","percent":62.5,"message":"Downloading GGUF"}""",
                "",
                "id: 2",
                "event: log",
                """data: {"line":"Fetching weights..."}""",
                "",
                "id: 3",
                "event: done",
                """data: {"status":"completed","exit_code":0}""",
                "",
            )
        val jobEvents = lines.mapNotNull { parser.feedLine(it) }.mapNotNull { AstraJsonParser.parseJobEventFrame(it) }
        assertEquals(3, jobEvents.size)
        assertEquals(62.5f, (jobEvents[0] as AstraJobEvent.Progress).percent, 0.01f)
        assertEquals("Fetching weights...", (jobEvents[1] as AstraJobEvent.Log).line)
        assertEquals(0, (jobEvents[2] as AstraJobEvent.Done).exitCode)

        val logParser = SseLineParser()
        val logFrame =
            listOf(
                "id: 9",
                "event: log",
                """data: {"source":"llama","line":"slot 0 ready","ts":1735320000.5}""",
                "",
            ).mapNotNull { logParser.feedLine(it) }.single()
        val logEvent = AstraJsonParser.parseLogEventFrame(logFrame)
        assertNotNull(logEvent)
        assertEquals(9, logEvent!!.seq)
        assertEquals("llama", logEvent.source)
        assertEquals("slot 0 ready", logEvent.line)
    }

    @Test
    fun jsonParser_parsesStatusBenchmarkAndWorkspace() {
        val statusJson =
            JSONObject(
                """
                {
                  "daemon": {"host": "127.0.0.1", "port": 8765, "version": "1.0.0"},
                  "llama_server": {
                    "running": true,
                    "healthy": true,
                    "status": "ready",
                    "backend": "hexagon",
                    "model": "/data/data/com.termux/files/home/.astra-agent-stack/models/qwen3-4b.gguf",
                    "ctx_size": 8192,
                    "kv_cache": "q8_0",
                    "tok_per_sec": 44.2,
                    "prompt_tok_per_sec": 310.0
                  },
                  "system": {
                    "meminfo_kb": {"MemTotal": 12582912, "MemAvailable": 6291456},
                    "thermal": {"cpu_c": 54.5, "gpu_c": 49.0, "max_c": 56.2},
                    "battery": {"percentage": 88, "status": "CHARGING", "temperature": 33.4},
                    "wake_lock": {"active": true}
                  },
                  "models": [
                    {
                      "id": "qwen3-4b-instruct-q4",
                      "display_name": "Qwen3 4B Q4",
                      "url": "https://huggingface.co/example.gguf",
                      "quant": "Q4_K_M",
                      "installed": true,
                      "active": true,
                      "path": "/models/qwen3-4b.gguf",
                      "size_bytes": 2684354560
                    }
                  ],
                  "benchmark_running": false,
                  "last_benchmark": {
                    "id": "b1",
                    "backend": "vulkan",
                    "model": "qwen3-4b.gguf",
                    "ctx_size": 8192,
                    "kv_cache": "q8_0",
                    "prompt_eval_tok_s": 295.4,
                    "generation_tok_s": 41.8,
                    "tool_call_latency_ms": 212.0,
                    "ram_used_mb": 4120.5,
                    "thermal_delta_c": 3.2,
                    "summary": {
                      "avg_prompt_tok_s": 295.4,
                      "avg_gen_tok_s": 41.8,
                      "avg_ttft_ms": 145.0,
                      "peak_temp_c": 61.0,
                      "ram_used_mb": 4120.5
                    }
                  }
                }
                """.trimIndent(),
            )

        val status = AstraJsonParser.parseStatus(statusJson)
        assertEquals("1.0.0", status.daemonVersion)
        assertTrue(status.llamaServer.healthy)
        assertEquals("hexagon", status.llamaServer.backend)
        assertEquals(44.2, status.llamaServer.tokPerSec!!, 0.01)
        assertEquals(6144L, status.system.memUsedMb)
        assertEquals(12288L, status.system.memTotalMb)
        assertEquals(54.5, status.system.thermal.cpuC!!, 0.01)
        assertEquals(88, status.system.battery.percentage)
        assertTrue(status.system.termuxWakeLockActive)
        assertEquals(1, status.models.size)
        assertTrue(status.models[0].installed)
        assertTrue(status.models[0].active)

        val bench = status.lastBenchmark
        assertNotNull(bench)
        assertEquals(295.4, bench!!.promptTokPerSec, 0.01)
        assertEquals(41.8, bench.genTokPerSec, 0.01)
        assertEquals(212.0, bench.toolCallLatencyMs!!, 0.01)
        assertEquals(4120.5, bench.ramUsedMb, 0.01)
        assertEquals(3.2, bench.thermalDeltaC!!, 0.01)

        val wsList =
            AstraJsonParser.parseWorkspaceListing(
                JSONObject(
                    """
                    {
                      "root": "/home/astra-workspace",
                      "path": ".",
                      "truncated": false,
                      "entries": [
                        {"name": "src", "rel_path": "src", "type": "dir", "size_bytes": 4096, "mtime": 1.0},
                        {"name": "main.py", "rel_path": "src/main.py", "type": "file", "size_bytes": 128, "mtime": 2.0}
                      ]
                    }
                    """.trimIndent(),
                ),
            )
        assertEquals(2, wsList.entries.size)
        assertTrue(wsList.entries[0].isDir)
        assertFalse(wsList.entries[1].isDir)
        assertEquals("src/main.py", wsList.entries[1].relPath)

        val wsFile =
            AstraJsonParser.parseWorkspaceFile(
                JSONObject(
                    """
                    {
                      "path": "src/main.py",
                      "size_bytes": 21,
                      "mtime": 2.0,
                      "is_binary": false,
                      "truncated": false,
                      "content": "print('hello astra')\n"
                    }
                    """.trimIndent(),
                ),
            )
        assertEquals("src/main.py", wsFile.path)
        assertFalse(wsFile.isBinary)
        assertTrue(wsFile.content.contains("hello astra"))
    }

    @Test
    fun termuxHelpers_selectArm64FdroidApk_andBuildCommands() {
        val releaseJson =
            JSONObject(
                """
                {
                  "assets": [
                    {
                      "name": "termux-app_v0.118.1+github-debug_x86_64.apk",
                      "browser_download_url": "https://github.com/termux/termux-app/releases/download/v0.118.1/x86_64.apk",
                      "size": 30000000
                    },
                    {
                      "name": "termux-app_v0.118.1+github-debug_arm64-v8a.apk",
                      "browser_download_url": "https://github.com/termux/termux-app/releases/download/v0.118.1/arm64-gh.apk",
                      "size": 31000000
                    },
                    {
                      "name": "termux-app_v0.118.1+fdroid_arm64-v8a.apk",
                      "browser_download_url": "https://github.com/termux/termux-app/releases/download/v0.118.1/arm64-fdroid.apk",
                      "size": 31500000
                    }
                  ]
                }
                """.trimIndent(),
            )

        val picked = TermuxCommandHelper.selectReleaseApkAsset(releaseJson)
        assertNotNull(picked)
        assertEquals("termux-app_v0.118.1+fdroid_arm64-v8a.apk", picked!!.name)
        assertTrue(picked.downloadUrl.endsWith("arm64-fdroid.apk"))

        val fdroidFallback =
            TermuxCommandHelper.parseFdroidFallbackApk(
                "com.termux",
                JSONObject("""{"suggestedVersionCode": 1020}"""),
            )
        assertNotNull(fdroidFallback)
        assertEquals("https://f-droid.org/repo/com.termux_1020.apk", fdroidFallback!!.downloadUrl)
        assertNull(TermuxCommandHelper.parseFdroidFallbackApk("com.termux", JSONObject("{}")))

        val bootstrapCmd = TermuxCommandHelper.buildCommand(TermuxAction.BOOTSTRAP_STACK)
        assertTrue(bootstrapCmd.contains("termux/bootstrap.sh"))
        val daemonCmd = TermuxCommandHelper.buildCommand(TermuxAction.START_DAEMON)
        assertTrue(daemonCmd.contains("astra-daemon"))
        assertTrue(daemonCmd.contains("python -m astra_daemon"))
        val buildCmd = TermuxCommandHelper.buildCommand(TermuxAction.BUILD_LLAMA)
        assertTrue(buildCmd.contains("termux/install-llama.sh"))
        // The ADB provisioner installs sources into ~/.astra-agent-stack/repo, so every
        // Termux command must look there before ~/astra-agent-stack.
        assertTrue(daemonCmd.contains("\$HOME/.astra-agent-stack/repo/daemon"))
        assertTrue(daemonCmd.indexOf("\$HOME/.astra-agent-stack/repo/daemon") < daemonCmd.indexOf("\$HOME/astra-agent-stack/daemon"))
        assertTrue(daemonCmd.indexOf("daemon left unchanged") < daemonCmd.indexOf("tmux kill-session"))
        assertTrue(bootstrapCmd.contains("\$HOME/.astra-agent-stack/repo/termux/bootstrap.sh"))
        assertTrue(buildCmd.contains("\$HOME/.astra-agent-stack/repo"))
        assertTrue(TermuxCommandHelper.ENABLE_EXTERNAL_APPS_COMMAND.contains("allow-external-apps=true"))

        assertEquals("http://127.0.0.1:8765", AstraPreferences.normalizeBaseUrl(" 127.0.0.1:8765/ "))
        assertEquals("https://astra.local:8765", AstraPreferences.normalizeBaseUrl("https://astra.local:8765///"))
        assertEquals(InferencePreset.LONG_CTX, InferencePreset.detect(16384, "q4_0"))
    }

    @Test
    fun replayUsesCompleteAnswerEvenWhenOnlyLastTokensRemain() {
        val token = AstraTaskEvent.Token(2050, 2, "suffix", "content")
        val partial = applyTaskEvent(AgentUiState(), token)
        val done = AstraTaskEvent.Done(2051, 2, "completed", "full answer suffix", 2)
        val result = applyTaskEvent(partial, done)
        assertEquals(done.answer, (result.timeline.single() as TimelineItem.AssistantBubble).text)
        val next = applyTaskEvent(result, done.copy(seq = 2052, turn = 3, answer = "new"))
        assertEquals("new", (next.timeline.last() as TimelineItem.AssistantBubble).text)
        assertEquals(2, next.timeline.size)
    }

    @Test
    fun taskDetailKeepsRepeatedToolIdsAndPendingCalls() {
        val detail = AstraJsonParser.parseTaskDetail(
            JSONObject(
                """
                {"id":"t","current_turn":2,"status":"running",
                 "messages":[{"id":1,"turn":1,"role":"tool","tool_call_id":"call_0","content":"{}"}],
                 "events":[
                   {"seq":2,"type":"tool_call","payload":{"turn":1,"call_id":"call_0","name":"read_file"}},
                   {"seq":3,"type":"tool_result","payload":{"turn":1,"call_id":"call_0","ok":false}},
                   {"seq":6,"type":"tool_call","payload":{"turn":2,"call_id":"call_0","name":"list_dir"}}
                 ]}
                """.trimIndent(),
            ),
        )
        val cards = buildTimelineFromDetail(detail).filterIsInstance<TimelineItem.ToolCallCard>()
        assertEquals(listOf("read_file", "list_dir"), cards.map { it.name })
        assertEquals(false, cards.first().ok)
        assertTrue(cards.last().inProgress)
    }

    @Test
    fun jsonParser_parsesTermuxAllowExternalApps() {
        val enabled =
            AstraJsonParser.parseStatus(
                JSONObject("""{"daemon":{"version":"1.6.2"},"termux":{"allow_external_apps":true}}"""),
            )
        assertTrue(enabled.allowExternalApps)

        val disabled =
            AstraJsonParser.parseStatus(
                JSONObject("""{"daemon":{"version":"1.6.2"},"termux":{"allow_external_apps":false}}"""),
            )
        assertFalse(disabled.allowExternalApps)
    }

    @Test
    fun jsonParser_defaultsAllowExternalAppsForOlderDaemons() {
        val legacy = AstraJsonParser.parseStatus(JSONObject("""{"daemon":{"version":"1.6.1"}}"""))
        assertFalse(legacy.allowExternalApps)
    }
}
