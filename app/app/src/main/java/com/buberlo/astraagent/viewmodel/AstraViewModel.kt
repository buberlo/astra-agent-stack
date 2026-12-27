package com.buberlo.astraagent.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.buberlo.astraagent.data.AstraApi
import com.buberlo.astraagent.data.AstraPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

data class UiStatus(
    val healthy: Boolean = false,
    val backend: String = "—",
    val tokPerSec: Double = 0.0,
    val ramLine: String = "—",
    val thermalLine: String = "—",
    val batteryLine: String = "—",
    val error: String? = null,
)

data class ChatLine(val role: String, val text: String)

class AstraViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = AstraPreferences(app)
    private val api = AstraApi(prefs)

    private val _status = MutableStateFlow(UiStatus())
    val status: StateFlow<UiStatus> = _status.asStateFlow()

    private val _chat = MutableStateFlow<List<ChatLine>>(emptyList())
    val chat: StateFlow<List<ChatLine>> = _chat.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    val prefsState = prefs

    fun refreshStatus() {
        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val json = api.statusJson()
                    mapStatus(json)
                }
            }.onFailure { e ->
                _status.update { it.copy(healthy = false, error = e.message) }
            }
        }
    }

    private fun mapStatus(json: JSONObject) {
        val llama = json.getJSONObject("llama_server")
        val mem = json.getJSONObject("system").getJSONObject("meminfo_kb")
        val total = mem.optLong("MemTotal", 0)
        val avail = mem.optLong("MemAvailable", 0)
        val thermal = json.getJSONObject("system").getJSONArray("thermal")
        val temp =
            if (thermal.length() > 0) {
                thermal.getJSONObject(0).optDouble("temp_c", 0.0)
            } else {
                0.0
            }
        val battery = json.getJSONObject("system").getJSONObject("battery")
        _status.update {
            UiStatus(
                healthy = llama.optBoolean("healthy", false),
                backend = llama.optString("backend", "unknown"),
                tokPerSec = llama.optDouble("tok_per_sec", 0.0),
                ramLine = "${avail / 1024} MB free / ${total / 1024} MB",
                thermalLine = if (temp > 0) "${"%.1f".format(temp)} °C" else "n/a",
                batteryLine = battery.optString("percentage", battery.optString("capacity", "n/a")),
                error = null,
            )
        }
    }

    fun startServer() = serverAction { api.startServer(prefs.defaultModelPath) }

    fun stopServer() = serverAction { api.stopServer() }

    fun restartServer() = serverAction { api.restartServerFromPrefs() }

    private fun serverAction(block: () -> Unit) {
        viewModelScope.launch {
            _busy.value = true
            runCatching { withContext(Dispatchers.IO) { block() } }
                .onFailure { _status.update { s -> s.copy(error = it.message) } }
            refreshStatus()
            _busy.value = false
        }
    }

    fun sendPrompt(prompt: String) {
        if (prompt.isBlank()) return
        _chat.update { it + ChatLine("user", prompt) }
        viewModelScope.launch {
            _busy.value = true
            runCatching {
                val taskId = withContext(Dispatchers.IO) { api.createTask(prompt) }
                // Poll task list endpoint is minimal in v0.1; echo placeholder until SSE client lands.
                _chat.update { it + ChatLine("assistant", "Task queued: $taskId (stream in Logs)") }
            }.onFailure { e ->
                _chat.update { it + ChatLine("assistant", "Error: ${e.message}") }
            }
            _busy.value = false
        }
    }

    fun runSetup(kind: String) {
        viewModelScope.launch {
            _busy.value = true
            runCatching {
                val job = withContext(Dispatchers.IO) { api.runSetup(kind) }
                _chat.update { it + ChatLine("system", "Setup job started: $job") }
            }.onFailure { e ->
                _chat.update { it + ChatLine("system", "Setup failed: ${e.message}") }
            }
            _busy.value = false
        }
    }
}