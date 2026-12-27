package com.buberlo.astraagent.data

import android.content.Context

class AstraPreferences(context: Context) {
    private val prefs = context.getSharedPreferences("astra_prefs", Context.MODE_PRIVATE)

    var baseUrl: String
        get() = prefs.getString("base_url", "http://127.0.0.1:8765") ?: "http://127.0.0.1:8765"
        set(value) = prefs.edit().putString("base_url", value).apply()

    var bearerToken: String
        get() = prefs.getString("bearer_token", "") ?: ""
        set(value) = prefs.edit().putString("bearer_token", value).apply()

    var defaultBackend: String
        get() = prefs.getString("backend", "vulkan") ?: "vulkan"
        set(value) = prefs.edit().putString("backend", value).apply()

    var defaultModelPath: String
        get() = prefs.getString("model_path", "") ?: ""
        set(value) = prefs.edit().putString("model_path", value).apply()

    var ctxSize: Int
        get() = prefs.getInt("ctx_size", 8192)
        set(value) = prefs.edit().putInt("ctx_size", value).apply()

    var kvCache: String
        get() = prefs.getString("kv_cache", "q8_0") ?: "q8_0"
        set(value) = prefs.edit().putString("kv_cache", value).apply()
}