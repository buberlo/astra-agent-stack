package com.buberlo.astraagent.data

import java.util.Locale
import org.json.JSONObject

data class LiveActivity(
    val startedMs: Long = System.currentTimeMillis(),
    val phase: String = "sending",
    val step: Int = 0,
    val tools: Int = 0,
    val tool: String = "",
    val target: String = "",
    val tokens: Int = 0,
    val estimated: Boolean = false,
    val speed: Double = 0.0,
    val seq: Int = 0,
    val stopping: Boolean = false,
    // Legacy metrics count a single completion, replacing only this step's deltas.
    private val priorTokens: Int = 0,
    private val priorEstimated: Boolean = false,
) {
    val label: String get() = when {
        stopping -> "Stopping…"
        phase == "loading" -> "Loading activity…"
        phase == "sending" -> "Sending prompt…"
        phase == "prefill" -> "Reading prompt…"
        phase == "generating" -> "Generating response…"
        phase == "finalizing" -> "Saving response…"
        phase == "tool_running" -> "Running $tool"
        else -> "Thinking…"
    }

    fun elapsed(nowMs: Long): String {
        val seconds = (nowMs - startedMs).coerceAtLeast(0) / 1000
        return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
    }

    val telemetry: String get() = buildList {
        if (step > 0) add("Step $step")
        add(if (tools == 1) "1 tool" else "$tools tools")
        if (tokens > 0) add((if (estimated) "~" else "") + "$tokens tok")
        if (speed.isFinite() && speed > 0) add(String.format(Locale.ROOT, "%.1f tok/s", speed))
    }.joinToString(" · ")

    fun advance(event: AstraTaskEvent): LiveActivity {
        // A detail snapshot may already include tokens being replayed for the transcript.
        if (event.seq > 0 && event.seq <= seq) return this
        event.activity?.let { return it.copy(stopping = stopping) }
        // Older daemons only send raw events and per-completion metrics.
        return when (event) {
            is AstraTaskEvent.Step -> if (event.phase == "llm_request") {
                copy(step = step + 1, phase = if (tools == 0) "prefill" else "thinking",
                    speed = 0.0, priorTokens = tokens, priorEstimated = estimated)
            } else copy(phase = event.phase)
            is AstraTaskEvent.Token -> copy(phase = if (event.channel == "reasoning") "thinking" else "generating",
                tokens = tokens + 1, estimated = true)
            is AstraTaskEvent.ToolCall -> {
                val args = runCatching { JSONObject(event.argumentsJson) }.getOrNull()
                val preview = args?.let {
                    it.textOrEmpty("path").ifBlank { it.textOrEmpty("project_dir") }
                        .trimEnd('/').substringAfterLast('/').ifBlank { it.textOrEmpty("command") }.take(48)
                }
                copy(phase = "tool_running", tools = tools + 1, tool = event.name, target = preview.orEmpty())
            }
            is AstraTaskEvent.ToolResult -> copy(phase = "thinking", target = "", tool = "")
            is AstraTaskEvent.Metrics -> {
                val count = event.metrics.completionTokens
                copy(speed = event.metrics.genTokPerSec,
                    tokens = if (count > 0) priorTokens + count else tokens,
                    estimated = if (count > 0) priorEstimated else estimated)
            }
            else -> this
        }.copy(seq = event.seq)
    }
}

private fun JSONObject.textOrEmpty(key: String) = (opt(key) as? String).orEmpty()

internal fun JSONObject.liveActivity(): LiveActivity? = optJSONObject("activity")?.let {
    val start = it.optDouble("started_at", Double.NaN) * 1000
    LiveActivity(
        startedMs = if (start.isFinite() && start >= 1) start.toLong() else System.currentTimeMillis(),
        phase = it.textOrEmpty("phase"), step = it.optInt("step"), tools = it.optInt("tools"),
        tool = it.textOrEmpty("active_tool"), target = it.textOrEmpty("active_tool_target"),
        tokens = it.optInt("completion_tokens"), estimated = it.optBoolean("estimated"),
        speed = it.optDouble("tok_per_sec", 0.0), seq = it.optInt("seq"),
    )
}
