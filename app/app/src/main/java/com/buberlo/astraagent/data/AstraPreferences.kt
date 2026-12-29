package com.buberlo.astraagent.data

import android.content.Context
import android.content.SharedPreferences
import com.buberlo.astraagent.voice.KokoroSpeaker
import com.buberlo.astraagent.voice.SpeechModel
import com.buberlo.astraagent.voice.SpeechSettings

enum class InferencePreset(
    val id: String,
    val label: String,
    val ctxSize: Int,
    val kvCache: String,
) {
    FAST("fast", "Fast", 4096, "q8_0"),
    BALANCED("balanced", "Balanced", 8192, "q8_0"),
    LONG_CTX("long_ctx", "Long Context", 16384, "q4_0"),
    CUSTOM("custom", "Custom", 8192, "q8_0"),
    ;

    companion object {
        fun fromId(id: String?): InferencePreset =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: BALANCED

        fun detect(ctxSize: Int, kvCache: String): InferencePreset =
            when {
                ctxSize == FAST.ctxSize && kvCache == FAST.kvCache -> FAST
                ctxSize == BALANCED.ctxSize && kvCache == BALANCED.kvCache -> BALANCED
                ctxSize == LONG_CTX.ctxSize && kvCache == LONG_CTX.kvCache -> LONG_CTX
                else -> CUSTOM
            }
    }
}

class AstraPreferences(context: Context) {
    private val prefs = context.getSharedPreferences("astra_prefs", Context.MODE_PRIVATE)

    var offloadSyncPending: Boolean
        get() = prefs.getBoolean("offload_sync_pending", false)
        set(value) = prefs.edit().putBoolean("offload_sync_pending", value).apply()

    var offloadSettings: InferenceOffloadSettings
        get() = InferenceOffloadSettings(
            ssdOffloadMode = prefs.getString("ssd_offload_mode", "auto") ?: "auto",
            moeCacheFit = prefs.getBoolean("moe_cache_fit", true),
            lazyMode = prefs.getBoolean("lazy_mode", true),
            moeCacheHostMib = prefs.getInt("moe_cache_host_mib", -1).takeIf { it >= 0 },
        )
        set(value) = prefs.edit()
            .putString("ssd_offload_mode", value.ssdOffloadMode)
            .putBoolean("moe_cache_fit", value.moeCacheFit)
            .putBoolean("lazy_mode", value.lazyMode)
            .putInt("moe_cache_host_mib", value.moeCacheHostMib ?: -1)
            .apply()

    var handsFree: Boolean
        get() = prefs.getBoolean("hands_free", false)
        set(value) = prefs.edit().putBoolean("hands_free", value).apply()

    var speechSettings: SpeechSettings
        get() = SpeechSettings(
            enabled = prefs.getBoolean("read_replies", false),
            model = SpeechModel.entries.find { it.id == prefs.getString("speech_model", null) } ?: SpeechModel.ENGLISH,
            speaker = KokoroSpeaker.fromId(prefs.getInt("kokoro_speaker", KokoroSpeaker.HEART.sid)),
        )
        set(value) = prefs.edit()
            .putBoolean("read_replies", value.enabled)
            .putString("speech_model", value.model.id)
            .putInt("kokoro_speaker", value.speaker.sid)
            .apply()

    var selectedBotId: String
        get() = prefs.getString("selected_bot_id", "astra") ?: "astra"
        set(value) = prefs.edit().putString("selected_bot_id", value).apply()

    var botSidebarExpanded: Boolean
        get() = prefs.getBoolean("bot_sidebar_expanded", true)
        set(value) = prefs.edit().putBoolean("bot_sidebar_expanded", value).apply()

    var defaultIncognito: Boolean
        get() = prefs.getBoolean("default_incognito", false)
        set(value) = prefs.edit().putBoolean("default_incognito", value).apply()

    var handledDeviceActions: Set<String>
        get() = prefs.getStringSet("handled_device_actions", emptySet()).orEmpty().toSet()
        set(value) = prefs.edit().putStringSet("handled_device_actions", value).apply()

    var seenWorkspacePaths: Set<String>
        get() = prefs.getStringSet("seen_workspace_paths", emptySet()).orEmpty().toSet()
        set(value) = prefs.edit().putStringSet("seen_workspace_paths", value).apply()

    var watchdogEnabled: Boolean
        get() = prefs.getBoolean("watchdog_enabled", true)
        set(value) = prefs.edit().putBoolean("watchdog_enabled", value).apply()

    var autoStartOnBoot: Boolean
        get() = prefs.getBoolean("auto_start_on_boot", true)
        set(value) = prefs.edit().putBoolean("auto_start_on_boot", value).apply()

    var stackProvisioned: Boolean
        get() = prefs.getBoolean("stack_provisioned", false)
        set(value) = prefs.edit().putBoolean("stack_provisioned", value).apply()

    var keepScreenAwake: Boolean
        get() = prefs.getBoolean(KEEP_SCREEN_AWAKE, true)
        set(value) = prefs.edit().putBoolean(KEEP_SCREEN_AWAKE, value).apply()

    fun observeKeepScreenAwake(onChange: (Boolean) -> Unit): () -> Unit {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == KEEP_SCREEN_AWAKE) onChange(keepScreenAwake)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        return { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    var baseUrl: String
        get() = prefs.getString("base_url", DEFAULT_BASE_URL) ?: DEFAULT_BASE_URL
        set(value) = prefs.edit().putString("base_url", normalizeBaseUrl(value)).apply()

    var bearerToken: String
        get() = prefs.getString("bearer_token", "") ?: ""
        set(value) = prefs.edit().putString("bearer_token", value.trim()).apply()

    var defaultBackend: String
        get() = prefs.getString("backend", "vulkan") ?: "vulkan"
        set(value) = prefs.edit().putString("backend", value.lowercase()).apply()

    var defaultModelPath: String
        get() = prefs.getString("model_path", "") ?: ""
        set(value) = prefs.edit().putString("model_path", value.trim()).apply()

    var ctxSize: Int
        get() = prefs.getInt("ctx_size", 8192)
        set(value) = prefs.edit().putInt("ctx_size", value.coerceIn(512, 131072)).apply()

    var kvCache: String
        get() = prefs.getString("kv_cache", "q8_0") ?: "q8_0"
        set(value) = prefs.edit().putString("kv_cache", value.lowercase()).apply()

    var inferencePreset: String
        get() = prefs.getString("inference_preset", InferencePreset.detect(ctxSize, kvCache).id) ?: "balanced"
        set(value) = prefs.edit().putString("inference_preset", value).apply()

    fun applyPreset(preset: InferencePreset) {
        inferencePreset = preset.id
        if (preset != InferencePreset.CUSTOM) {
            ctxSize = preset.ctxSize
            kvCache = preset.kvCache
        }
    }

    companion object {
        private const val KEEP_SCREEN_AWAKE = "keep_screen_awake"
        const val DEFAULT_BASE_URL = "http://127.0.0.1:8765"

        fun normalizeBaseUrl(raw: String): String {
            val trimmed = raw.trim().trimEnd('/')
            if (trimmed.isEmpty()) return DEFAULT_BASE_URL
            return if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
                trimmed
            } else {
                "http://$trimmed"
            }
        }
    }
}
