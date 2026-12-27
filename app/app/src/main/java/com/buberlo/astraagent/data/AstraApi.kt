package com.buberlo.astraagent.data

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class AstraApi(private val prefs: AstraPreferences) {
    private val client =
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .build()

    private val jsonType = "application/json".toMediaType()

    private fun baseRequest(path: String): Request.Builder {
        val b = Request.Builder().url("${prefs.baseUrl.trimEnd('/')}$path")
        if (prefs.bearerToken.isNotBlank()) {
            b.header("Authorization", "Bearer ${prefs.bearerToken}")
        }
        return b
    }

    fun health(): Boolean =
        runCatching {
            client.newCall(baseRequest("/api/health").get().build()).execute().use { it.isSuccessful }
        }.getOrDefault(false)

    fun statusJson(): JSONObject {
        client.newCall(baseRequest("/api/status").get().build()).execute().use { resp ->
            if (!resp.isSuccessful) error("status ${resp.code}")
            return JSONObject(resp.body?.string().orEmpty())
        }
    }

    fun fetchStatusSummary(): String {
        val s = statusJson()
        val llama = s.getJSONObject("llama_server")
        val backend = llama.optString("backend", "?")
        val tps = llama.optDouble("tok_per_sec", 0.0)
        val healthy = llama.optBoolean("healthy", false)
        return if (healthy) "Backend $backend · ${"%.1f".format(tps)} tok/s" else "Server offline"
    }

    fun startServer(modelPath: String) {
        val body =
            JSONObject()
                .put("model", modelPath)
                .put("backend", prefs.defaultBackend)
                .put("ctx_size", prefs.ctxSize)
                .put("kv_cache", prefs.kvCache)
                .toString()
                .toRequestBody(jsonType)
        client.newCall(baseRequest("/api/server/start").post(body).build()).execute().close()
    }

    fun stopServer() {
        client.newCall(baseRequest("/api/server/stop").post("{}".toRequestBody(jsonType)).build()).execute().close()
    }

    fun restartServerFromPrefs() {
        if (prefs.defaultModelPath.isBlank()) return
        val body =
            JSONObject()
                .put("model", prefs.defaultModelPath)
                .put("backend", prefs.defaultBackend)
                .put("ctx_size", prefs.ctxSize)
                .put("kv_cache", prefs.kvCache)
                .toString()
                .toRequestBody(jsonType)
        client.newCall(baseRequest("/api/server/restart").post(body).build()).execute().close()
    }

    fun createTask(prompt: String): String {
        val body = JSONObject().put("prompt", prompt).toString().toRequestBody(jsonType)
        client.newCall(baseRequest("/api/tasks").post(body).build()).execute().use { resp ->
            if (!resp.isSuccessful) error("task ${resp.code}")
            return JSONObject(resp.body?.string().orEmpty()).getString("task_id")
        }
    }

    fun listTasks(): JSONArray {
        client.newCall(baseRequest("/api/tasks").get().build()).execute().use { resp ->
            if (!resp.isSuccessful) error("tasks ${resp.code}")
            return JSONObject(resp.body?.string().orEmpty()).getJSONArray("tasks")
        }
    }

    fun runSetup(kind: String): String {
        val body = JSONObject().put("kind", kind).toString().toRequestBody(jsonType)
        client.newCall(baseRequest("/api/setup/run").post(body).build()).execute().use { resp ->
            if (!resp.isSuccessful) error("setup ${resp.code}")
            return JSONObject(resp.body?.string().orEmpty()).getString("job_id")
        }
    }

    fun bootstrapTermuxCommand(): String =
        "curl -fsSL https://raw.githubusercontent.com/buberlo/astra-agent-stack/main/termux/bootstrap.sh | bash"
}