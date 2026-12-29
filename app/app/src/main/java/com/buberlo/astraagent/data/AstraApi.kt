package com.buberlo.astraagent.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

// --- Typed API Models ---

data class RemoteAccessInfo(
    val enabled: Boolean,
    val host: String,
    val port: Int,
    val urls: List<String>,
    val tailscaleUrls: List<String>,
    val openaiBaseUrls: List<String>,
    val token: String,
) {
    fun displayedToken(visible: Boolean): String =
        if (visible || token.isEmpty()) token else "••••••••••••"

    override fun toString() = "RemoteAccessInfo(enabled=$enabled, host=$host, port=$port)"
}

data class HealthResponse(
    val ok: Boolean,
    val version: String,
    val latencyMs: Long,
    /** Daemon process id (reported since daemon 1.4.0); 0 if unknown. */
    val pid: Long = 0,
)

data class LlamaCapabilities(
    val supportsMoeCacheFit: Boolean = false,
    val supportsMoeCacheHostMib: Boolean = false,
    val supportsLazyMode: Boolean = false,
    val supportsLoadMode: Boolean = false,
    val supportsPle: Boolean = false,
    val supportsQwen4: Boolean = false,
    val probed: Boolean = false,
    val source: String = "",
)

data class InferenceOffloadSettings(
    val ssdOffloadMode: String = "auto",
    val moeCacheFit: Boolean = true,
    val lazyMode: Boolean = true,
    val moeCacheHostMib: Int? = null,
    val plePath: String? = null,
) {
    val hostCacheValid: Boolean get() = moeCacheFit || (moeCacheHostMib ?: 0) <= 0

    fun toJson(): JSONObject = JSONObject()
        .put("ssd_offload_mode", ssdOffloadMode)
        .put("moe_cache_fit", moeCacheFit)
        .put("lazy_mode", lazyMode)
        .put("moe_cache_host_mib", moeCacheHostMib ?: JSONObject.NULL)
        .put("ple_path", plePath ?: JSONObject.NULL)
}

data class LlamaServerStatus(
    val running: Boolean = false,
    val healthy: Boolean = false,
    val status: String = "stopped",
    val backend: String = "unknown",
    val model: String? = null,
    val ctxSize: Int = 8192,
    val kvCache: String = "q8_0",
    val tokPerSec: Double? = null,
    val promptTokPerSec: Double? = null,
    val pid: Int? = null,
    /** "owned", "attached" (from the state file after a daemon restart) or "adopted" (found via /health). */
    val attachment: String? = null,
    val attached: Boolean = false,
    val adopted: Boolean = false,
    val binaryInstalled: Boolean? = null,
    val isProcessing: Boolean = false,
    val capabilities: LlamaCapabilities = LlamaCapabilities(),
    val ssdOffloadActive: Boolean = false,
    val ssdOffloadMode: String = "auto",
    val moeCacheFit: Boolean = true,
    val lazyMode: Boolean = true,
    val moeCacheHostMib: Int? = null,
    val plePath: String? = null,
)

/**
 * English status line for the llama-server process, e.g. "llama-server PID 1234 · attached".
 * Returns null when no llama-server pid is known.
 */
fun llamaAttachmentLabel(llama: LlamaServerStatus): String? {
    val pid = llama.pid?.takeIf { it > 0 } ?: return null
    val kind =
        when (llama.attachment?.lowercase()) {
            "owned", "attached", "adopted" -> llama.attachment.lowercase()
            else ->
                when {
                    llama.attached -> "attached"
                    llama.adopted -> "adopted"
                    else -> null
                }
        }
    return if (kind != null) "llama-server PID $pid · $kind" else "llama-server PID $pid"
}

data class ThermalStatus(
    val cpuC: Double? = null,
    val gpuC: Double? = null,
    val skinC: Double? = null,
    val batteryC: Double? = null,
    val maxC: Double? = null,
)

data class BatteryStatus(
    val percentage: Int? = null,
    val status: String = "UNKNOWN",
    val temperatureC: Double? = null,
)

data class SystemStatus(
    val memTotalKb: Long = 0,
    val memAvailableKb: Long = 0,
    val thermal: ThermalStatus = ThermalStatus(),
    val battery: BatteryStatus = BatteryStatus(),
    val termuxWakeLockActive: Boolean = false,
    val throttledCpuRatio: Double? = null,
) {
    val memTotalMb: Long get() = memTotalKb / 1024L
    val memAvailableMb: Long get() = memAvailableKb / 1024L
    val memUsedMb: Long get() = ((memTotalKb - memAvailableKb).coerceAtLeast(0L)) / 1024L
}

data class ModelFileSpec(
    val url: String,
    val sha256: String? = null,
    val sizeBytes: Long? = null,
    val role: String = "",
)

data class ModelsResponse(
    val models: List<ModelInfo>,
    val llamaCapabilities: LlamaCapabilities? = null,
    val modelsDirFreeBytes: Long? = null,
)

internal fun matchesQwen4Offload(value: String?): Boolean =
    value?.substringBefore('?')?.substringAfterLast('/')?.contains("qwen4-35b-a3b", ignoreCase = true) == true

data class ModelInfo(
    val id: String,
    val displayName: String,
    val url: String?,
    val quant: String,
    val installed: Boolean,
    val active: Boolean,
    val path: String?,
    val sizeBytes: Long,
    val checksumPinned: Boolean = false,
    val offloadProfile: String? = null,
    val tags: List<String> = emptyList(),
    val shardCount: Int = 1,
    val shardsPresent: Int = if (installed) shardCount else 0,
    val complete: Boolean = true,
    val files: List<ModelFileSpec> = emptyList(),
    val ramHint: String? = null,
    val partial: Boolean = false,
    val partialBytes: Long = 0L,
    internal val reportedShardFields: Set<String> = emptySet(),
) {
    val isIncompleteDownload: Boolean get() = !installed && (partial || shardsPresent > 0 || partialBytes > 0L)
    val isQwen4Offload: Boolean get() = offloadProfile == "qwen4_ssd_moe" ||
        matchesQwen4Offload(id) || matchesQwen4Offload(path) || matchesQwen4Offload(url)
    val checksumVerified get() = checksumPinned
    val isQwen4 get() = listOfNotNull(id, displayName, path, offloadProfile).plus(tags)
        .any { it.contains("qwen4", ignoreCase = true) }
}

data class BenchmarkResult(
    val id: String,
    val backend: String,
    val model: String,
    val ctxSize: Int,
    val kvCache: String,
    val promptTokPerSec: Double,
    val genTokPerSec: Double,
    val ttftMs: Double,
    val toolCallLatencyMs: Double?,
    val ramUsedMb: Double,
    val peakTempC: Double?,
    val thermalDeltaC: Double?,
    val createdAt: Double,
)

data class AndroidSdkStatus(
    val installed: Boolean = false,
    val androidJar: Boolean = false,
    val keystore: Boolean = false,
    val tools: Map<String, Boolean> = emptyMap(),
)

data class WorkspaceApk(val name: String, val path: String, val sizeBytes: Long, val modifiedAt: Double)

data class DaemonStatus(
    val daemonVersion: String = "",
    val llamaServer: LlamaServerStatus = LlamaServerStatus(),
    val system: SystemStatus = SystemStatus(),
    val models: List<ModelInfo> = emptyList(),
    val benchmarkRunning: Boolean = false,
    val runningTasks: Int = 0,
    val lastBenchmark: BenchmarkResult? = null,
    /** True when ~/.termux/termux.properties enables allow-external-apps (daemon >= 1.6.2). */
    val allowExternalApps: Boolean = false,
    val androidSdk: AndroidSdkStatus = AndroidSdkStatus(),
)

data class TaskSummary(
    val id: String,
    val title: String,
    val status: String,
    val currentTurn: Int,
    val createdAt: Double,
    val updatedAt: Double,
    val preview: String,
    val botId: String = "astra",
)

data class JobSummary(
    val id: String,
    val kind: String,
    val target: String?,
    val status: String,
    val progress: Float,
    val message: String,
    val phase: String,
)

data class TaskMessage(
    val id: Long,
    val turn: Int,
    val role: String,
    val content: String,
    val reasoning: String? = null,
    val toolCallId: String? = null,
    val name: String? = null,
    val toolCallsJson: String? = null,
)

data class TaskMetrics(
    val promptTokens: Int = 0,
    val completionTokens: Int = 0,
    val promptTokPerSec: Double = 0.0,
    val genTokPerSec: Double = 0.0,
    val ttftMs: Long = 0L,
    val elapsedMs: Long = 0L,
)

data class Memory(
    val id: String, val category: String, val content: String, val tags: String,
    val createdAt: String, val updatedAt: String,
)

data class MemoryPage(val items: List<Memory>, val total: Int, val semantic: Boolean = false)

data class WorkspaceIndexStatus(
    val enabled: Boolean, val state: String, val files: Int, val chunks: Int,
    val embedded: Int, val lastIndexed: Long?, val error: String?,
)

data class SemanticMemory(
    val state: String, val enabled: Boolean, val installed: Boolean, val model: String,
    val sizeBytes: Long, val downloadedBytes: Long, val indexed: Int, val total: Int, val error: String?,
) {
    val busy: Boolean get() = state == "downloading" || state == "indexing"
    val label: String get() = when {
        state == "downloading" -> "Downloading embedding model · ${downloadedBytes * 100 / sizeBytes.coerceAtLeast(1)} %"
        state == "indexing" -> "Indexing memories · $indexed of $total"
        enabled && error != null -> "Keyword search only for now: $error"
        enabled -> "On · multilingual search by meaning ($model)"
        error != null -> error
        installed -> "Off · $model is downloaded"
        else -> "Off · downloads $model (${sizeBytes / 1_000_000} MB)"
    }
}

internal fun taskPayload(prompt: String, title: String? = null, incognito: Boolean = false, botId: String? = null) =
    JSONObject().apply {
        put("prompt", prompt)
        put("incognito", incognito)
        botId?.let { put("bot_id", it) }
        if (!title.isNullOrBlank()) put("title", title)
    }

data class TaskDetail(
    val id: String,
    val title: String,
    val status: String,
    val prompt: String,
    val currentTurn: Int,
    val result: String?,
    val error: String?,
    val messages: List<TaskMessage>,
    val events: List<AstraTaskEvent>,
    val metrics: TaskMetrics?,
    val incognito: Boolean = false,
    val botId: String = "astra",
    val activity: LiveActivity? = null,
)

data class CreatedTask(
    val taskId: String,
    val turn: Int,
    val status: String,
)

data class WorkspaceEntry(
    val name: String,
    val relPath: String,
    val isDir: Boolean,
    val sizeBytes: Long,
    val mtime: Double,
)

data class WorkspaceListing(
    val root: String,
    val path: String,
    val entries: List<WorkspaceEntry>,
    val truncated: Boolean,
)

data class WorkspaceFileContent(
    val path: String,
    val sizeBytes: Long,
    val mtime: Double,
    val isBinary: Boolean,
    val truncated: Boolean,
    val content: String,
    val previousContent: String? = null,
)

// --- SSE Wire & Typed Event Models ---

data class SseFrame(
    val id: String? = null,
    val event: String = "message",
    val data: String = "",
)

sealed interface AstraTaskEvent {
    val activity: LiveActivity? get() = null
    val seq: Int
    val turn: Int

    data class DeviceAction(
        override val seq: Int,
        override val turn: Int,
        val proposal: DeviceActionProposal,
    ) : AstraTaskEvent

    data class Step(
        override val seq: Int,
        override val turn: Int,
        val phase: String,
        val message: String,
        override val activity: LiveActivity? = null,
    ) : AstraTaskEvent

    data class Token(
        override val seq: Int,
        override val turn: Int,
        val delta: String,
        val channel: String,
        override val activity: LiveActivity? = null,
    ) : AstraTaskEvent

    data class ToolCall(
        override val seq: Int,
        override val turn: Int,
        val callId: String,
        val name: String,
        val argumentsJson: String,
        override val activity: LiveActivity? = null,
    ) : AstraTaskEvent

    data class ToolResult(
        override val seq: Int,
        override val turn: Int,
        val callId: String,
        val name: String,
        val ok: Boolean,
        val durationMs: Long,
        val resultJson: String,
        override val activity: LiveActivity? = null,
    ) : AstraTaskEvent

    data class Metrics(
        override val seq: Int,
        override val turn: Int,
        val metrics: TaskMetrics,
        override val activity: LiveActivity? = null,
    ) : AstraTaskEvent

    data class Done(
        override val seq: Int,
        override val turn: Int,
        val status: String,
        val answer: String,
        val totalTurns: Int,
    ) : AstraTaskEvent

    data class Error(
        override val seq: Int,
        override val turn: Int,
        val code: String,
        val message: String,
    ) : AstraTaskEvent
}

sealed interface AstraJobEvent {
    /** SSE frame id; 0 when the daemon did not send one. */
    val seq: Int

    data class Progress(
        val phase: String,
        val percent: Float,
        val message: String,
        override val seq: Int = 0,
    ) : AstraJobEvent

    data class Log(val line: String, override val seq: Int = 0) : AstraJobEvent

    data class Done(
        val status: String,
        val exitCode: Int,
        override val seq: Int = 0,
    ) : AstraJobEvent
}

data class AstraLogEvent(
    val seq: Int,
    val source: String,
    val line: String,
    val ts: Double,
)

// --- Pure-Kotlin SSE & JSON Parsers (unit-testable on JVM) ---

class SseLineParser {
    private var id: String? = null
    private var event: String? = null
    private val dataLines = mutableListOf<String>()

    fun feedLine(rawLine: String): SseFrame? {
        val line = rawLine.trimEnd('\r')
        if (line.isEmpty()) {
            return dispatch()
        }
        if (line.startsWith(":")) {
            // Comment / keepalive frame
            return null
        }
        val colon = line.indexOf(':')
        val field: String
        val value: String
        if (colon == -1) {
            field = line
            value = ""
        } else {
            field = line.substring(0, colon)
            val after = line.substring(colon + 1)
            value = if (after.startsWith(" ")) after.substring(1) else after
        }
        when (field) {
            "id" -> id = value
            "event" -> event = value
            "data" -> dataLines.add(value)
        }
        return null
    }

    fun flush(): SseFrame? = dispatch()

    private fun dispatch(): SseFrame? {
        if (dataLines.isEmpty() && event == null) {
            id = null
            return null
        }
        val frame =
            SseFrame(
                id = id,
                event = event ?: "message",
                data = dataLines.joinToString("\n"),
            )
        id = null
        event = null
        dataLines.clear()
        return frame
    }
}

object AstraJsonParser {
    fun parseMemory(obj: JSONObject) = Memory(
        obj.getString("id"), obj.getString("category"), obj.getString("content"), obj.getString("tags"),
        obj.getString("created_at"), obj.getString("updated_at"),
    )

    fun parseMemories(obj: JSONObject): MemoryPage {
        val items = obj.getJSONArray("items")
        return MemoryPage(List(items.length()) { parseMemory(items.getJSONObject(it)) }, obj.getInt("total"), obj.optBoolean("semantic", false))
    }

    fun parseWorkspaceIndex(obj: JSONObject) = WorkspaceIndexStatus(
        obj.getBoolean("enabled"), obj.getString("state"), obj.getInt("files"), obj.getInt("chunks"),
        obj.getInt("embedded_chunks"), if (obj.isNull("last_indexed")) null else obj.getLong("last_indexed"),
        if (obj.isNull("error")) null else obj.getString("error"),
    )

    fun parseSemanticMemory(obj: JSONObject) = SemanticMemory(
        obj.getString("state"), obj.getBoolean("enabled"), obj.getBoolean("installed"), obj.getString("model"),
        obj.getLong("size_bytes"), obj.optLong("downloaded_bytes", 0L), obj.optInt("indexed", 0),
        obj.optInt("total", 0), if (obj.isNull("error")) null else obj.optString("error").ifBlank { null },
    )

    fun parseRemoteInfo(json: JSONObject): RemoteAccessInfo {
        fun urls(key: String): List<String> {
            val array = json.optJSONArray(key) ?: return emptyList()
            return (0 until array.length()).mapNotNull { array.opt(it) as? String }
                .filter { it.isNotBlank() }.distinct()
        }
        return RemoteAccessInfo(
            enabled = json.optBoolean("enabled"),
            host = json.optString("host", "127.0.0.1"),
            port = json.optInt("port", 8765),
            urls = urls("urls"),
            tailscaleUrls = urls("tailscale_urls"),
            openaiBaseUrls = urls("openai_base_urls"),
            token = json.opt("token") as? String ?: "",
        )
    }

    fun parseStatus(json: JSONObject): DaemonStatus {
        val daemonObj = json.optJSONObject("daemon")
        val llamaObj = json.optJSONObject("llama_server") ?: JSONObject()
        val offload = parseSettings(llamaObj)
        val sysObj = json.optJSONObject("system") ?: JSONObject()
        val memObj = sysObj.optJSONObject("meminfo_kb") ?: sysObj.optJSONObject("meminfo") ?: JSONObject()

        val thermal = parseThermal(sysObj.opt("thermal"))
        val battery = parseBattery(sysObj.optJSONObject("battery"))
        val wakeLockRaw = sysObj.opt("wake_lock")
        val termuxWakeLock =
            when (wakeLockRaw) {
                is JSONObject -> wakeLockRaw.optBoolean("active", false)
                is Boolean -> wakeLockRaw
                else -> false
            }

        val modelsArr = json.optJSONArray("models")
        val models = if (modelsArr != null) parseModelsArray(modelsArr) else emptyList()
        val lastBenchObj = json.optJSONObject("last_benchmark")

        val sdk = json.optJSONObject("android_sdk") ?: JSONObject()
        val tools = sdk.optJSONObject("tools") ?: JSONObject()
        return DaemonStatus(
            androidSdk = AndroidSdkStatus(
                installed = sdk.optBoolean("installed"),
                androidJar = sdk.optBoolean("android_jar"),
                keystore = sdk.optBoolean("keystore"),
                tools = tools.keys().asSequence().associateWith { tools.optBoolean(it) },
            ),
            daemonVersion = daemonObj?.optString("version", "") ?: "",
            llamaServer =
                LlamaServerStatus(
                    capabilities = llamaObj.optJSONObject("capabilities")?.let(::parseCapabilities) ?: LlamaCapabilities(),
                    ssdOffloadActive = llamaObj.optBoolean("ssd_offload_active"),
                    ssdOffloadMode = offload.ssdOffloadMode,
                    moeCacheFit = offload.moeCacheFit,
                    lazyMode = offload.lazyMode,
                    moeCacheHostMib = offload.moeCacheHostMib,
                    plePath = offload.plePath,
                    running = llamaObj.optBoolean("running", false),
                    healthy = llamaObj.optBoolean("healthy", false),
                    status = llamaObj.optString("status", if (llamaObj.optBoolean("healthy", false)) "ready" else "stopped"),
                    backend = llamaObj.optString("backend", "unknown"),
                    model = llamaObj.optNullableString("model"),
                    ctxSize = llamaObj.optInt("ctx_size", 8192),
                    kvCache = llamaObj.optString("kv_cache", "q8_0"),
                    tokPerSec = llamaObj.optNullableDouble("tok_per_sec"),
                    promptTokPerSec = llamaObj.optNullableDouble("prompt_tok_per_sec"),
                    pid = llamaObj.optNullableInt("pid"),
                    attachment = llamaObj.optNullableString("attachment"),
                    attached = llamaObj.optBoolean("attached", false),
                    adopted = llamaObj.optBoolean("adopted", false),
                    isProcessing = llamaObj.optBoolean("is_processing") ||
                        llamaObj.optJSONArray("slots")?.let { slots ->
                            (0 until slots.length()).any { slots.optJSONObject(it)?.opt("is_processing") == true }
                        } == true,
                    binaryInstalled = llamaObj.opt("binary_installed") as? Boolean,
                ),
            system =
                SystemStatus(
                    memTotalKb = memObj.optLong("MemTotal", 0L),
                    memAvailableKb = memObj.optLong("MemAvailable", -1L),
                    thermal = thermal,
                    battery = battery,
                    termuxWakeLockActive = termuxWakeLock,
                    throttledCpuRatio =
                        sysObj.optJSONObject("cpu")
                            ?.takeIf { it.optBoolean("throttled", false) }
                            ?.optNullableDouble("cap_ratio"),
                ),
            models = models,
            runningTasks = json.optInt("running_tasks", 0),
            benchmarkRunning = json.optBoolean("benchmark_running", false),
            lastBenchmark = lastBenchObj?.let { parseBenchmark(it) },
            allowExternalApps = json.optJSONObject("termux")?.optBoolean("allow_external_apps", false) ?: false,
        )
    }

    private fun parseThermal(raw: Any?): ThermalStatus =
        when (raw) {
            is JSONObject ->
                ThermalStatus(
                    cpuC = raw.optNullableDouble("cpu_c"),
                    gpuC = raw.optNullableDouble("gpu_c"),
                    skinC = raw.optNullableDouble("skin_c"),
                    batteryC = raw.optNullableDouble("battery_c"),
                    maxC = raw.optNullableDouble("max_c"),
                )
            is JSONArray -> {
                var maxTemp: Double? = null
                for (i in 0 until raw.length()) {
                    val t = raw.optJSONObject(i)?.optNullableDouble("temp_c")
                    if (t != null && (maxTemp == null || t > maxTemp)) {
                        maxTemp = t
                    }
                }
                ThermalStatus(maxC = maxTemp)
            }
            else -> ThermalStatus()
        }

    private fun parseBattery(obj: JSONObject?): BatteryStatus {
        if (obj == null) return BatteryStatus()
        val pct =
            when {
                !obj.isNull("percentage") -> obj.optInt("percentage", -1).takeIf { it >= 0 }
                !obj.isNull("capacity") -> obj.optInt("capacity", -1).takeIf { it >= 0 }
                else -> null
            }
        return BatteryStatus(
            percentage = pct,
            status = obj.optString("status", "UNKNOWN"),
            temperatureC = obj.optNullableDouble("temperature"),
        )
    }

    fun parseSettings(obj: JSONObject) = InferenceOffloadSettings(
        ssdOffloadMode = obj.optString("ssd_offload_mode").takeIf { it in setOf("auto", "on", "off") } ?: "auto",
        moeCacheFit = obj.optBoolean("moe_cache_fit", true),
        lazyMode = obj.optBoolean("lazy_mode", true),
        moeCacheHostMib = obj.optNullableInt("moe_cache_host_mib"),
        plePath = obj.optNullableString("ple_path"),
    )

    private fun parseCapabilities(obj: JSONObject) = LlamaCapabilities(
        supportsMoeCacheFit = obj.optBoolean("supports_moe_cache_fit"),
        supportsMoeCacheHostMib = obj.optBoolean("supports_moe_cache_host_mib"),
        supportsLazyMode = obj.optBoolean("supports_lazy_mode"),
        supportsLoadMode = obj.optBoolean("supports_load_mode"),
        supportsPle = obj.optBoolean("supports_ple"),
        supportsQwen4 = obj.optBoolean("supports_qwen4"),
        probed = obj.optBoolean("probed"),
        source = obj.optString("source", ""),
    )

    fun parseModels(json: JSONObject) = ModelsResponse(
        models = parseModelsArray(json.optJSONArray("models") ?: JSONArray(), json.optJSONObject("catalog_info")),
        llamaCapabilities = json.optJSONObject("llama_capabilities")?.let(::parseCapabilities),
        modelsDirFreeBytes = json.optLong("models_dir_free_bytes", -1).takeIf { it >= 0 },
    )

    private val digest = Regex("[a-fA-F0-9]{64}")

    fun parseModelsArray(arr: JSONArray, catalog: JSONObject? = null): List<ModelInfo> =
        buildList {
            val rows = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.associateBy { it.optString("id") }
            for (id in rows.keys + catalog?.keys()?.asSequence().orEmpty().toList()) {
                if (id.isBlank()) continue
                val obj = rows[id] ?: JSONObject()
                val metadata = catalog?.optJSONObject(id)
                val url = obj.optNullableString("url") ?: obj.optNullableString("catalog_url")
                    ?: metadata?.optNullableString("url")
                val entry = metadata?.takeIf { url != null && it.optString("url") == url }
                val specs = entry?.optJSONArray("files") ?: obj.optJSONArray("files") ?: JSONArray()
                val files = (0 until specs.length()).map { index ->
                    val file = specs.optJSONObject(index) ?: JSONObject()
                    ModelFileSpec(file.optString("url", ""), file.optNullableString("sha256"),
                        file.optLong("size_bytes").takeIf { it > 0 }, file.optString("role", ""))
                }
                val tags = obj.optJSONArray("tags") ?: entry?.optJSONArray("tags") ?: JSONArray()
                val installed = obj.optBoolean("installed")
                val count = obj.optInt("shard_count", files.count { !it.role.equals("ple", true) }).coerceAtLeast(1)
                val present = obj.optInt("shards_present", if (installed) count else 0)
                val size = obj.optLong("size_bytes")
                val total = entry?.optLong("size_bytes")?.takeIf { it > 0 }
                    ?: files.takeIf { it.isNotEmpty() && it.all { file -> file.sizeBytes != null } }
                        ?.sumOf { it.sizeBytes ?: 0L }
                add(ModelInfo(
                    id = id,
                    displayName = entry?.optNullableString("label") ?: obj.optString("display_name", id),
                    url = url,
                    checksumPinned = entry != null && if (files.isNotEmpty()) {
                        files.all { it.sha256?.matches(digest) == true }
                    } else entry.optString("sha256").matches(digest),
                    quant = obj.optNullableString("quant") ?: entry?.optNullableString("quant") ?: "Unknown",
                    installed = installed,
                    active = obj.optBoolean("active"),
                    path = obj.optNullableString("path"),
                    sizeBytes = if (installed && size > 0) size else total?.takeIf { it > 0 } ?: size,
                    offloadProfile = obj.optNullableString("offload_profile") ?: entry?.optNullableString("offload_profile"),
                    tags = (0 until tags.length()).mapNotNull { tags.opt(it) as? String },
                    files = files,
                    ramHint = entry?.optNullableString("ram_hint"),
                    shardCount = count,
                    shardsPresent = present,
                    complete = obj.optBoolean("complete", true) && (obj.isNull("shards_present") || present >= count),
                    partial = obj.optBoolean("partial", false),
                    partialBytes = obj.optLong("partial_bytes", 0L),
                    reportedShardFields = setOf("shard_count", "shards_present", "complete", "partial", "partial_bytes").filterTo(mutableSetOf()) {
                        !obj.isNull(it)
                    },
                ))
            }
        }

    fun parseBenchmark(obj: JSONObject): BenchmarkResult {
        val summary = obj.optJSONObject("summary") ?: JSONObject()
        val promptTps =
            obj.optNullableDouble("prompt_eval_tok_s")
                ?: summary.optNullableDouble("avg_prompt_tok_s")
                ?: 0.0
        val genTps =
            obj.optNullableDouble("generation_tok_s")
                ?: summary.optNullableDouble("avg_gen_tok_s")
                ?: 0.0
        val ttftMs = summary.optNullableDouble("avg_ttft_ms") ?: 0.0
        val ramUsed =
            obj.optNullableDouble("ram_used_mb")
                ?: summary.optNullableDouble("ram_used_mb")
                ?: 0.0
        return BenchmarkResult(
            id = obj.optString("id", ""),
            backend = obj.optString("backend", "unknown"),
            model = obj.optString("model", ""),
            ctxSize = obj.optInt("ctx_size", 8192),
            kvCache = obj.optString("kv_cache", "q8_0"),
            promptTokPerSec = promptTps,
            genTokPerSec = genTps,
            ttftMs = ttftMs,
            toolCallLatencyMs = obj.optNullableDouble("tool_call_latency_ms"),
            ramUsedMb = ramUsed,
            peakTempC = summary.optNullableDouble("peak_temp_c"),
            thermalDeltaC = obj.optNullableDouble("thermal_delta_c"),
            createdAt = obj.optDouble("created_at", 0.0),
        )
    }

    fun parseWorkspaceApks(json: JSONObject): List<WorkspaceApk> {
        val arr = json.optJSONArray("apks") ?: return emptyList()
        return List(arr.length()) { index ->
            val apk = arr.getJSONObject(index)
            WorkspaceApk(apk.getString("name"), apk.getString("path"), apk.getLong("size_bytes"), apk.getDouble("modified_at"))
        }
    }

    fun parseJobSummaryList(arr: JSONArray): List<JobSummary> =
        buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id", "")
                if (id.isBlank()) continue
                add(
                    JobSummary(
                        id = id,
                        kind = obj.optString("kind", ""),
                        target = obj.optString("target", "").takeIf { !obj.isNull("target") && it.isNotBlank() },
                        status = obj.optString("status", "unknown"),
                        progress = obj.optDouble("progress", 0.0).toFloat().coerceIn(0f, 100f),
                        message = if (obj.isNull("message")) "" else obj.optString("message", ""),
                        phase = if (obj.isNull("phase")) "" else obj.optString("phase", ""),
                    ),
                )
            }
        }

    fun parseTaskSummaryList(arr: JSONArray): List<TaskSummary> =
        buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                add(
                    TaskSummary(
                        id = obj.optString("id", ""),
                        title = obj.optString("title", "Untitled"),
                        status = obj.optString("status", "unknown"),
                        currentTurn = obj.optInt("current_turn", 1),
                        createdAt = obj.optDouble("created_at", 0.0),
                        updatedAt = obj.optDouble("updated_at", 0.0),
                        botId = obj.optNullableString("bot_id") ?: "astra",
                        preview = obj.optString("preview", ""),
                    ),
                )
            }
        }

    fun parseTaskDetail(obj: JSONObject): TaskDetail {
        val messages = mutableListOf<TaskMessage>()
        val msgArr = obj.optJSONArray("messages")
        if (msgArr != null) {
            for (i in 0 until msgArr.length()) {
                val m = msgArr.optJSONObject(i) ?: continue
                val tcArr = m.optJSONArray("tool_calls")
                messages.add(
                    TaskMessage(
                        id = m.optLong("id", i.toLong()),
                        turn = m.optInt("turn", 1),
                        role = m.optString("role", "assistant"),
                        content = m.optString("content", ""),
                        reasoning = m.optNullableString("reasoning"),
                        toolCallId = m.optNullableString("tool_call_id"),
                        name = m.optNullableString("name"),
                        toolCallsJson = if (tcArr != null && tcArr.length() > 0) tcArr.toString(2) else null,
                    ),
                )
            }
        }

        val events = mutableListOf<AstraTaskEvent>()
        val evArr = obj.optJSONArray("events")
        if (evArr != null) {
            for (i in 0 until evArr.length()) {
                val e = evArr.optJSONObject(i) ?: continue
                val type = e.optString("type", "")
                val payload = e.optJSONObject("payload") ?: continue
                parseTaskEvent(type, payload, e.optInt("seq", 0))?.let { events.add(it) }
            }
        }

        val metricsObj = obj.optJSONObject("metrics")
        return TaskDetail(
            activity = obj.liveActivity(),
            id = obj.optString("id", ""),
            title = obj.optString("title", "Untitled"),
            status = obj.optString("status", "unknown"),
            prompt = obj.optString("prompt", ""),
            currentTurn = obj.optInt("current_turn", 1),
            result = obj.optNullableString("result"),
            error = obj.optNullableString("error"),
            botId = obj.optNullableString("bot_id") ?: "astra",
            incognito = obj.optBoolean("incognito", false),
            messages = messages,
            events = events,
            metrics = metricsObj?.let { parseMetricsObject(it) },
        )
    }

    fun parseWorkspaceListing(obj: JSONObject): WorkspaceListing {
        val entries = mutableListOf<WorkspaceEntry>()
        val arr = obj.optJSONArray("entries")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val e = arr.optJSONObject(i) ?: continue
                entries.add(
                    WorkspaceEntry(
                        name = e.optString("name", ""),
                        relPath = e.optString("rel_path", ""),
                        isDir = e.optString("type", "file") == "dir",
                        sizeBytes = e.optLong("size_bytes", 0L),
                        mtime = e.optDouble("mtime", 0.0),
                    ),
                )
            }
        }
        return WorkspaceListing(
            root = obj.optString("root", ""),
            path = obj.optString("path", "."),
            entries = entries,
            truncated = obj.optBoolean("truncated", false),
        )
    }

    fun parseWorkspaceFile(obj: JSONObject): WorkspaceFileContent =
        WorkspaceFileContent(
            path = obj.optString("path", ""),
            sizeBytes = obj.optLong("size_bytes", 0L),
            mtime = obj.optDouble("mtime", 0.0),
            isBinary = obj.optBoolean("is_binary", false),
            truncated = obj.optBoolean("truncated", false),
            content = obj.optString("content", ""),
            previousContent = obj.opt("previous_content") as? String,
        )

    fun parseTaskEventFrame(frame: SseFrame): AstraTaskEvent? {
        if (frame.data.isBlank()) return null
        val payload = runCatching { JSONObject(frame.data) }.getOrNull() ?: return null
        val fallbackSeq = frame.id?.toIntOrNull() ?: 0
        return parseTaskEvent(frame.event, payload, fallbackSeq)
    }

    fun parseTaskEvent(eventType: String, payload: JSONObject, fallbackSeq: Int = 0): AstraTaskEvent? {
        val seq = payload.optInt("seq", fallbackSeq)
        val turn = payload.optInt("turn", 1)
        return when (eventType) {
            "device_action" -> DeviceActionProposal.parse(payload)?.let { AstraTaskEvent.DeviceAction(seq, turn, it) }
            "step" ->
                AstraTaskEvent.Step(
                    activity = payload.liveActivity(),
                    seq = seq,
                    turn = turn,
                    phase = payload.optString("phase", ""),
                    message = payload.optString("message", ""),
                )
            "token" ->
                AstraTaskEvent.Token(
                    activity = payload.liveActivity(),
                    seq = seq,
                    turn = turn,
                    delta = payload.optString("delta", ""),
                    channel = payload.optString("channel", "content"),
                )
            "tool_call" -> {
                val argsAny = payload.opt("arguments")
                val argsPretty =
                    when (argsAny) {
                        is JSONObject -> argsAny.toString(2)
                        is JSONArray -> argsAny.toString(2)
                        else -> argsAny?.toString() ?: "{}"
                    }
                AstraTaskEvent.ToolCall(
                    activity = payload.liveActivity(),
                    seq = seq,
                    turn = turn,
                    callId = payload.optString("call_id", "call_$seq"),
                    name = payload.optString("name", "tool"),
                    argumentsJson = argsPretty,
                )
            }
            "tool_result" -> {
                val resAny = payload.opt("result")
                val resPretty =
                    when (resAny) {
                        is JSONObject -> resAny.toString(2)
                        is JSONArray -> resAny.toString(2)
                        else -> resAny?.toString() ?: "{}"
                    }
                AstraTaskEvent.ToolResult(
                    activity = payload.liveActivity(),
                    seq = seq,
                    turn = turn,
                    callId = payload.optString("call_id", "call_$seq"),
                    name = payload.optString("name", "tool"),
                    ok = payload.optBoolean("ok", true),
                    durationMs = payload.optLong("duration_ms", 0L),
                    resultJson = resPretty,
                )
            }
            "metrics" ->
                AstraTaskEvent.Metrics(
                    activity = payload.liveActivity(),
                    seq = seq,
                    turn = turn,
                    metrics = parseMetricsObject(payload),
                )
            "done" ->
                AstraTaskEvent.Done(
                    seq = seq,
                    turn = turn,
                    status = payload.optString("status", "completed"),
                    answer = payload.optString("answer", ""),
                    totalTurns = payload.optInt("total_turns", turn),
                )
            "error" ->
                AstraTaskEvent.Error(
                    seq = seq,
                    turn = turn,
                    code = payload.optString("code", "internal"),
                    message = payload.optString("message", "Unknown error"),
                )
            else -> null
        }
    }

    fun parseJobEventFrame(frame: SseFrame): AstraJobEvent? {
        if (frame.data.isBlank()) return null
        val payload = runCatching { JSONObject(frame.data) }.getOrNull() ?: return null
        val seq = frame.id?.toIntOrNull() ?: 0
        return when (frame.event) {
            "progress" ->
                AstraJobEvent.Progress(
                    phase = payload.optString("phase", ""),
                    percent = payload.optDouble("percent", 0.0).toFloat().coerceIn(0f, 100f),
                    message = payload.optString("message", ""),
                    seq = seq,
                )
            "log" -> AstraJobEvent.Log(line = payload.optString("line", ""), seq = seq)
            "done" ->
                AstraJobEvent.Done(
                    status = payload.optString("status", "failed"),
                    exitCode = payload.optInt("exit_code", -1),
                    seq = seq,
                )
            else -> null
        }
    }

    fun parseLogEventFrame(frame: SseFrame): AstraLogEvent? {
        if (frame.event != "log" || frame.data.isBlank()) return null
        val payload = runCatching { JSONObject(frame.data) }.getOrNull() ?: return null
        return AstraLogEvent(
            seq = frame.id?.toIntOrNull() ?: 0,
            source = payload.optString("source", "daemon"),
            line = payload.optString("line", ""),
            ts = payload.optDouble("ts", 0.0),
        )
    }

    private fun parseMetricsObject(obj: JSONObject): TaskMetrics =
        TaskMetrics(
            promptTokens = obj.optInt("prompt_tokens", 0),
            completionTokens = obj.optInt("completion_tokens", 0),
            promptTokPerSec = obj.optDouble("prompt_tok_per_sec", 0.0),
            genTokPerSec = obj.optDouble("gen_tok_per_sec", 0.0),
            ttftMs = obj.optLong("ttft_ms", 0L),
            elapsedMs = obj.optLong("elapsed_ms", 0L),
        )

    private fun JSONObject.optNullableString(key: String): String? =
        if (isNull(key)) null else optString(key, "").takeIf { it.isNotEmpty() }

    private fun JSONObject.optNullableInt(key: String): Int? {
        if (isNull(key)) return null
        return when (val v = opt(key)) {
            is Number -> v.toInt()
            is String -> v.trim().toIntOrNull()
            else -> null
        }
    }

    private fun JSONObject.optNullableDouble(key: String): Double? {
        if (isNull(key)) return null
        val v = optDouble(key, Double.NaN)
        return if (v.isNaN() || v.isInfinite()) null else v
    }
}

// --- OkHttp API + Real-Time SSE Client ---

internal class HttpError(val code: Int, message: String) : IllegalStateException("HTTP $code: $message")

private fun <T> withLegacyFallback(fallback: () -> T, request: () -> T): T =
    try {
        request()
    } catch (error: HttpError) {
        if (error.code != 404 && error.code != 501) throw error
        fallback()
    } catch (_: JSONException) {
        fallback()
    }

internal fun JSONObject.parseBotList(archived: Boolean = false): List<Bot> {
    val bots = optJSONArray("bots") ?: JSONArray()
    return (0 until bots.length()).mapNotNull { index ->
        val bot = bots.optJSONObject(index)?.parseBot() ?: return@mapNotNull null
        when {
            bot.id.isBlank() -> null
            !archived -> bot
            bot.isBuiltin || bot.chatCount > 0 -> bot.copy(isArchived = true)
            else -> null
        }
    }.ifEmpty { if (archived) emptyList() else listOf(defaultBotAstra()) }
}

internal fun JSONObject.parseToolProfiles(): List<ToolProfileInfo> {
    val profiles = optJSONArray("profiles") ?: optJSONArray("tool_profiles") ?: JSONArray()
    return (0 until profiles.length()).mapNotNull { index ->
        profiles.optJSONObject(index)?.parseToolProfileInfo()?.takeIf { it.id.isNotBlank() }
    }.ifEmpty { defaultToolProfiles() }
}

internal fun botsWithLegacyFallback(request: () -> List<Bot>) =
    withLegacyFallback({ listOf(defaultBotAstra()) }, request)

class AstraApi(private val prefs: AstraPreferences) {
    private val httpClient =
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()

    private val healthClient = httpClient.newBuilder().callTimeout(5, TimeUnit.SECONDS).build()

    private val benchmarkClient =
        httpClient.newBuilder()
            .readTimeout(300, TimeUnit.SECONDS)
            .build()

    private val sseClient =
        httpClient.newBuilder()
            // The daemon sends a keepalive every 15 s; a silent half-open socket must fail
            // so the stream can reconnect instead of blocking forever.
            .readTimeout(45, TimeUnit.SECONDS)
            .build()

    private val jsonType = "application/json; charset=utf-8".toMediaType()

    private fun buildUrl(path: String, query: Map<String, String> = emptyMap()): String {
        val base = AstraPreferences.normalizeBaseUrl(prefs.baseUrl)
        val parsed = "$base$path".toHttpUrl().newBuilder()
        query.forEach { (k, v) -> parsed.addQueryParameter(k, v) }
        return parsed.build().toString()
    }

    private fun baseRequest(path: String, query: Map<String, String> = emptyMap()): Request.Builder {
        return authenticatedRequest(buildUrl(path, query))
    }

    private fun authenticatedRequest(url: String): Request.Builder {
        val builder = Request.Builder().url(url)
        if (prefs.bearerToken.isNotBlank()) {
            builder.header("Authorization", "Bearer ${prefs.bearerToken}")
        }
        return builder
    }

    private fun executeJson(
        request: Request,
        client: OkHttpClient = httpClient,
    ): JSONObject {
        client.newCall(request).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val msg = runCatching { JSONObject(raw).optString("error", raw) }.getOrDefault(raw)
                throw HttpError(resp.code, msg.ifBlank { resp.message })
            }
            return if (raw.isBlank()) JSONObject() else JSONObject(raw)
        }
    }

    // --- Health & Status ---

    fun health(): HealthResponse {
        val startNs = System.nanoTime()
        return runCatching {
            val json = executeJson(baseRequest("/api/health").get().build(), healthClient)
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
            HealthResponse(
                ok = json.optString("status") == "ok",
                version = json.optString("version", ""),
                latencyMs = elapsedMs,
                pid = json.optLong("pid", 0L),
            ).also { if (it.ok && !prefs.stackProvisioned) prefs.stackProvisioned = true }
        }.getOrElse {
            HealthResponse(ok = false, version = "", latencyMs = (System.nanoTime() - startNs) / 1_000_000L)
        }
    }

    fun getRemoteInfo(): RemoteAccessInfo =
        AstraJsonParser.parseRemoteInfo(executeJson(baseRequest("/api/remote/info").get().build()))

    fun setRemoteAccess(enabled: Boolean): RemoteAccessInfo {
        val body = JSONObject().put("enabled", enabled).toString().toRequestBody(jsonType)
        return AstraJsonParser.parseRemoteInfo(executeJson(baseRequest("/api/remote/config").post(body).build()))
    }

    fun rotateRemoteToken(): String {
        val request = baseRequest("/api/remote/token/rotate").post("{}".toRequestBody(jsonType)).build()
        return executeJson(request).getString("token")
    }

    fun status(): DaemonStatus {
        val json = executeJson(baseRequest("/api/status").get().build())
        return AstraJsonParser.parseStatus(json).also {
            if (!prefs.stackProvisioned) prefs.stackProvisioned = true
        }
    }

    fun statusSummary(st: DaemonStatus): String {
        val llama = st.llamaServer
        return when {
            llama.healthy -> {
                val tps = llama.tokPerSec?.let { "%.1f tok/s".format(it) } ?: "ready"
                "${llama.backend.uppercase()} · $tps"
            }
            llama.status == "loading" || llama.status == "starting" -> "Model ${llama.status}…"
            else -> "Daemon online · llama-server stopped"
        }
    }

    fun getSettings(): InferenceOffloadSettings =
        AstraJsonParser.parseSettings(executeJson(baseRequest("/api/settings").get().build()))

    fun updateSettings(settings: InferenceOffloadSettings) {
        executeJson(baseRequest("/api/settings").post(settings.toJson().toString().toRequestBody(jsonType)).build())
    }

    // --- Server Lifecycle ---

    fun startServer(
        modelPath: String? = null,
        backend: String? = null,
        ctxSize: Int? = null,
        kvCache: String? = null,
        ssdOffloadMode: String? = null,
        moeCacheFit: Boolean? = null,
        lazyMode: Boolean? = null,
        moeCacheHostMib: Int? = null,
    ) = launchServer(
        "/api/server/start", modelPath, backend, ctxSize, kvCache,
        ssdOffloadMode, moeCacheFit, lazyMode, moeCacheHostMib,
    )

    fun restartServer(
        modelPath: String? = null,
        backend: String? = null,
        ctxSize: Int? = null,
        kvCache: String? = null,
        ssdOffloadMode: String? = null,
        moeCacheFit: Boolean? = null,
        lazyMode: Boolean? = null,
        moeCacheHostMib: Int? = null,
    ) = launchServer(
        "/api/server/restart", modelPath, backend, ctxSize, kvCache,
        ssdOffloadMode, moeCacheFit, lazyMode, moeCacheHostMib,
    )

    private fun launchServer(
        endpoint: String,
        modelPath: String?,
        backend: String?,
        ctxSize: Int?,
        kvCache: String?,
        ssdOffloadMode: String?,
        moeCacheFit: Boolean?,
        lazyMode: Boolean?,
        moeCacheHostMib: Int?,
    ) {
        val resolvedModel = modelPath ?: prefs.defaultModelPath
        val payload =
            JSONObject().apply {
                if (resolvedModel.isNotBlank()) put("model", resolvedModel)
                put("backend", backend ?: prefs.defaultBackend)
                put("ctx_size", ctxSize ?: prefs.ctxSize)
                put("kv_cache", kvCache ?: prefs.kvCache)
                ssdOffloadMode?.let { put("ssd_offload_mode", it) }
                moeCacheFit?.let { put("moe_cache_fit", it) }
                lazyMode?.let { put("lazy_mode", it) }
                if (ssdOffloadMode != null || moeCacheHostMib != null) {
                    put("moe_cache_host_mib", moeCacheHostMib ?: JSONObject.NULL)
                }
            }
        executeJson(
            baseRequest(endpoint)
                .post(payload.toString().toRequestBody(jsonType))
                .build(),
        )
    }

    fun stopAll() {
        executeJson(baseRequest("/api/daemon/stop-all").post("{}".toRequestBody(jsonType)).build())
    }

    fun stopServer() {
        executeJson(
            baseRequest("/api/server/stop")
                .post("{}".toRequestBody(jsonType))
                .build(),
        )
    }

    // --- Models & Setup Jobs ---

    fun modelsResponse(): ModelsResponse =
        AstraJsonParser.parseModels(executeJson(baseRequest("/api/models").get().build()))

    fun listModels(): List<ModelInfo> = modelsResponse().models

    fun deleteModel(modelId: String) {
        val encoded = URLEncoder.encode(modelId, "UTF-8").replace("+", "%20")
        executeJson(baseRequest("/api/models/$encoded").delete().build())
    }

    fun startSetupBootstrap(): String {
        val json = executeJson(baseRequest("/api/setup/bootstrap").post("{}".toRequestBody(jsonType)).build())
        return json.getString("job_id")
    }

    fun installAndroidSdk(force: Boolean = false): String {
        val body = JSONObject().put("force", force).toString().toRequestBody(jsonType)
        return executeJson(baseRequest("/api/setup/android-sdk").post(body).build()).getString("job_id")
    }

    fun listWorkspaceApks(): List<WorkspaceApk> =
        AstraJsonParser.parseWorkspaceApks(executeJson(baseRequest("/api/workspace/apks").build()))

    fun workspaceDownloadUrl(path: String): String = buildUrl("/api/workspace/download", mapOf("path" to path))

    fun downloadWorkspaceApk(apk: WorkspaceApk, cacheDir: File): File {
        val dir = File(cacheDir, "apks").apply { mkdirs() }
        val stale = System.currentTimeMillis() - TimeUnit.HOURS.toMillis(1)
        dir.listFiles()?.filter { it.name.startsWith("workspace-") && it.lastModified() < stale }?.forEach { it.delete() }
        val file = File.createTempFile("workspace-", ".apk", dir)
        try {
            val request = authenticatedRequest(workspaceDownloadUrl(apk.path)).build()
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw IOException("Download failed (HTTP ${response.code}).")
                val body = response.body ?: throw IOException("Empty APK response.")
                val bytes = file.outputStream().use { body.byteStream().copyTo(it) }
                if (bytes == 0L || bytes != apk.sizeBytes) throw IOException("APK size changed. Refresh and retry.")
            }
            return file
        } catch (e: Exception) {
            file.delete()
            throw e
        }
    }

    fun startLlamaBuild(): String {
        val json = executeJson(baseRequest("/api/setup/install-llama").post("{}".toRequestBody(jsonType)).build())
        return json.getString("job_id")
    }

    fun startModelDownload(modelId: String, url: String? = null): String {
        val payload =
            JSONObject().apply {
                put("id", modelId)
                if (!url.isNullOrBlank()) put("url", url)
            }
        val json =
            executeJson(
                baseRequest("/api/models/download")
                    .post(payload.toString().toRequestBody(jsonType))
                    .build(),
            )
        return json.getString("job_id")
    }

    // --- Tasks & Multi-turn Agent ---

    fun listJobs(status: String? = "running"): List<JobSummary> {
        val query = buildMap {
            put("limit", "500")
            if (status != null) put("status", status)
        }
        val json = executeJson(baseRequest("/api/jobs", query).get().build())
        return AstraJsonParser.parseJobSummaryList(json.optJSONArray("jobs") ?: JSONArray())
    }

    fun listBots(): List<Bot> = botsWithLegacyFallback {
        val active = executeJson(baseRequest("/api/bots").build()).parseBotList()
        val archived = withLegacyFallback({ emptyList() }) {
            executeJson(baseRequest("/api/bots", mapOf("archived" to "1")).build()).parseBotList(archived = true)
        }
        // Older daemons may ignore the archive query and return the active list again.
        (active + archived).distinctBy { it.id }
    }

    fun listToolProfiles(): List<ToolProfileInfo> = withLegacyFallback(::defaultToolProfiles) {
        executeJson(baseRequest("/api/bots/tool-profiles").build()).parseToolProfiles()
    }

    private fun botPath(id: String): String {
        require(id.matches(Regex("[A-Za-z0-9_-]+")))
        return "/api/bots/$id"
    }

    private fun executeBot(request: Request): Bot {
        val json = executeJson(request)
        return (json.optJSONObject("bot") ?: json).parseBot()
    }

    fun createBot(req: BotCreateRequest): Bot =
        executeBot(baseRequest("/api/bots").post(req.toJson().toString().toRequestBody(jsonType)).build())

    fun updateBot(id: String, req: BotUpdateRequest): Bot =
        executeBot(baseRequest(botPath(id)).patch(req.toJson().toString().toRequestBody(jsonType)).build())

    fun deleteBot(id: String, chats: String = "keep"): Boolean {
        require(chats == "keep" || chats == "move_to_astra")
        val json = executeJson(baseRequest(botPath(id), mapOf("chats" to chats)).delete().build())
        return json.optBoolean("ok", json.optBoolean("deleted", true))
    }

    fun resetBot(id: String): Bot =
        executeBot(baseRequest("${botPath(id)}/reset").post("{}".toRequestBody(jsonType)).build())

    fun listTasks(limit: Int): List<TaskSummary> = listTasks(botId = null, limit = limit)

    fun listTasks(botId: String? = null, limit: Int = 50): List<TaskSummary> {
        val query = mutableMapOf("limit" to limit.toString())
        if (botId != null) query["bot_id"] = botId
        val json = executeJson(baseRequest("/api/tasks", query).get().build())
        val arr = json.optJSONArray("tasks") ?: JSONArray()
        return AstraJsonParser.parseTaskSummaryList(arr)
    }

    fun getTask(id: String): TaskDetail {
        val json = executeJson(baseRequest("/api/tasks/$id").get().build())
        return AstraJsonParser.parseTaskDetail(json)
    }

    fun listMemories(query: String = "", limit: Int = 50): MemoryPage {
        val request = baseRequest("/api/memory", mapOf("q" to query, "limit" to limit.toString()))
        return AstraJsonParser.parseMemories(executeJson(request.build()))
    }

    fun workspaceIndex(enabled: Boolean? = null, reindex: Boolean = false): WorkspaceIndexStatus {
        val path = "/api/workspace/index" + if (reindex) "/reindex" else ""
        val request = baseRequest(path)
        if (enabled != null || reindex) {
            val body = JSONObject().apply { if (enabled != null) put("enabled", enabled) }
            request.post(body.toString().toRequestBody(jsonType))
        }
        return AstraJsonParser.parseWorkspaceIndex(executeJson(request.build()))
    }

    fun semanticMemory(): SemanticMemory =
        AstraJsonParser.parseSemanticMemory(executeJson(baseRequest("/api/semantic-memory").build()))

    fun setSemanticMemory(enabled: Boolean): SemanticMemory {
        val body = JSONObject().put("enabled", enabled).toString().toRequestBody(jsonType)
        return AstraJsonParser.parseSemanticMemory(executeJson(baseRequest("/api/semantic-memory").post(body).build()))
    }

    fun removeSemanticMemory(): SemanticMemory =
        AstraJsonParser.parseSemanticMemory(executeJson(baseRequest("/api/semantic-memory").delete().build()))

    fun saveMemory(content: String, category: String, tags: String): Memory {
        val body = JSONObject().put("content", content).put("category", category).put("tags", tags)
        val request = baseRequest("/api/memory").post(body.toString().toRequestBody(jsonType))
        return AstraJsonParser.parseMemory(executeJson(request.build()))
    }

    fun deleteMemory(id: String) {
        require(id.matches(Regex("[a-zA-Z0-9_-]+")))
        check(executeJson(baseRequest("/api/memory/$id").delete().build()).getBoolean("deleted"))
    }

    fun createTask(prompt: String, title: String? = null, incognito: Boolean = false, botId: String? = null): CreatedTask {
        val payload = taskPayload(prompt, title, incognito, botId)
        val json =
            executeJson(
                baseRequest("/api/tasks")
                    .post(payload.toString().toRequestBody(jsonType))
                    .build(),
            )
        return CreatedTask(
            taskId = json.getString("task_id"),
            turn = json.optInt("turn", 1),
            status = json.optString("status", "running"),
        )
    }

    fun sendTaskMessage(id: String, content: String): CreatedTask {
        val payload = JSONObject().put("content", content)
        val json =
            executeJson(
                baseRequest("/api/tasks/$id/messages")
                    .post(payload.toString().toRequestBody(jsonType))
                    .build(),
            )
        return CreatedTask(
            taskId = json.optString("task_id", id),
            turn = json.optInt("turn", 1),
            status = json.optString("status", "running"),
        )
    }

    fun cancelJob(id: String): Boolean {
        val json = executeJson(baseRequest("/api/jobs/$id/cancel").post("{}".toRequestBody(jsonType)).build())
        return json.optBoolean("cancelled", false)
    }

    fun cancelTask(id: String): Boolean {
        val json = executeJson(baseRequest("/api/tasks/$id/cancel").post("{}".toRequestBody(jsonType)).build())
        return json.optBoolean("cancelled", false)
    }

    // --- Workspace Inspector ---

    fun listWorkspaceFiles(path: String = "", recursive: Boolean = true, maxEntries: Int = 300): WorkspaceListing {
        val query =
            buildMap {
                if (path.isNotBlank()) put("path", path)
                put("recursive", if (recursive) "true" else "false")
                put("max_entries", maxEntries.toString())
            }
        val json = executeJson(baseRequest("/api/workspace/files", query).get().build())
        return AstraJsonParser.parseWorkspaceListing(json)
    }

    internal fun readArtifact(path: String, taskId: String): WorkspaceFileContent {
        val request = baseRequest("/api/workspace/artifact", mapOf("path" to path, "task_id" to taskId)).get().build()
        return AstraJsonParser.parseWorkspaceFile(executeJson(request))
    }

    fun readWorkspaceFile(path: String, maxBytes: Int = 262144): WorkspaceFileContent {
        val json =
            executeJson(
                baseRequest(
                    "/api/workspace/file",
                    mapOf("path" to path, "max_bytes" to maxBytes.toString()),
                ).get().build(),
            )
        return AstraJsonParser.parseWorkspaceFile(json)
    }

    // --- Benchmarks ---

    fun listBenchmarks(limit: Int = 20): List<BenchmarkResult> {
        val json = executeJson(baseRequest("/api/benchmarks", mapOf("limit" to limit.toString())).get().build())
        val rows = json.getJSONArray("benchmarks")
        return List(rows.length()) { AstraJsonParser.parseBenchmark(rows.getJSONObject(it)) }
    }

    fun runBenchmark(
        promptTokens: Int = 512,
        genTokens: Int = 128,
        runs: Int = 3,
        temperature: Double = 0.0,
    ): BenchmarkResult {
        val payload =
            JSONObject()
                .put("prompt_tokens", promptTokens)
                .put("gen_tokens", genTokens)
                .put("runs", runs)
                .put("temperature", temperature)
        val json =
            executeJson(
                baseRequest("/api/benchmarks/run")
                    .post(payload.toString().toRequestBody(jsonType))
                    .build(),
                client = benchmarkClient,
            )
        return AstraJsonParser.parseBenchmark(json)
    }

    // --- Real-Time OkHttp SSE Flows ---

    fun streamTaskEvents(taskId: String, afterSeq: Int = 0): Flow<AstraTaskEvent> =
        flow {
            val query = if (afterSeq > 0) mapOf("after" to afterSeq.toString()) else emptyMap()
            streamSseFrames(
                path = "/api/tasks/$taskId/stream",
                query = query,
                lastEventId = if (afterSeq > 0) afterSeq.toString() else null,
            ).collect { frame ->
                AstraJsonParser.parseTaskEventFrame(frame)?.let { emit(it) }
            }
        }

    fun streamJobEvents(jobId: String, afterSeq: Int = 0): Flow<AstraJobEvent> =
        flow {
            streamSseFrames(
                path = "/api/jobs/$jobId/stream",
                query = if (afterSeq > 0) mapOf("after" to afterSeq.toString()) else emptyMap(),
                lastEventId = if (afterSeq > 0) afterSeq.toString() else null,
            ).collect { frame ->
                AstraJsonParser.parseJobEventFrame(frame)?.let { emit(it) }
            }
        }

    fun streamLogs(source: String = "all", tail: Int = 100): Flow<AstraLogEvent> =
        flow {
            streamSseFrames(
                path = "/api/logs/stream",
                query = mapOf("source" to source, "tail" to tail.toString()),
            ).collect { frame ->
                AstraJsonParser.parseLogEventFrame(frame)?.let { emit(it) }
            }
        }

    private fun streamSseFrames(
        path: String,
        query: Map<String, String> = emptyMap(),
        lastEventId: String? = null,
    ): Flow<SseFrame> =
        flow {
            val reqBuilder =
                baseRequest(path, query)
                    .header("Accept", "text/event-stream")
                    .header("Cache-Control", "no-cache")
                    .get()
            if (!lastEventId.isNullOrBlank()) {
                reqBuilder.header("Last-Event-ID", lastEventId)
            }
            val call = sseClient.newCall(reqBuilder.build())
            // Cancel blocked reads immediately, before the reader itself can complete.
            val cancellation = Job(currentCoroutineContext()[Job])
            cancellation.invokeOnCompletion { call.cancel() }
            try {
                call.execute().use { resp ->
                    if (!resp.isSuccessful) {
                        val raw = resp.body?.string().orEmpty().take(300)
                        error("SSE HTTP ${resp.code}: ${raw.ifBlank { resp.message }}")
                    }
                    val source = resp.body?.source() ?: error("Empty SSE stream")
                    val parser = SseLineParser()
                    while (currentCoroutineContext().isActive) {
                        val line =
                            try {
                                source.readUtf8Line()
                            } catch (e: IOException) {
                                if (!currentCoroutineContext().isActive) {
                                    throw CancellationException("SSE stream cancelled", e)
                                }
                                throw e
                            } ?: break
                        val frame = parser.feedLine(line)
                        if (frame != null) {
                            emit(frame)
                        }
                    }
                    parser.flush()?.let { emit(it) }
                }
            } finally {
                cancellation.cancel()
            }
        }.flowOn(Dispatchers.IO)
}
