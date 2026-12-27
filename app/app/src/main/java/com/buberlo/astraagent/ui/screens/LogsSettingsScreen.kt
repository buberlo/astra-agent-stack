package com.buberlo.astraagent.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.buberlo.astraagent.viewmodel.AstraViewModel

@Composable
fun LogsSettingsScreen(vm: AstraViewModel) {
    val prefs = vm.prefsState
    var baseUrl by remember { mutableStateOf(prefs.baseUrl) }
    var token by remember { mutableStateOf(prefs.bearerToken) }
    var model by remember { mutableStateOf(prefs.defaultModelPath) }
    var backend by remember { mutableStateOf(prefs.defaultBackend) }

    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Logs & Settings")
        Text("Live log SSE: GET /api/logs/stream?source=daemon|llama")
        OutlinedTextField(value = baseUrl, onValueChange = { baseUrl = it; prefs.baseUrl = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Daemon URL") })
        OutlinedTextField(value = token, onValueChange = { token = it; prefs.bearerToken = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Bearer token") })
        OutlinedTextField(value = model, onValueChange = { model = it; prefs.defaultModelPath = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Default model path") })
        OutlinedTextField(value = backend, onValueChange = { backend = it; prefs.defaultBackend = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Backend (hexagon|vulkan|cpu)") })
    }
}