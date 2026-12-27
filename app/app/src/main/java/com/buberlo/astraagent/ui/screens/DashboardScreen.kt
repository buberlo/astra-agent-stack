package com.buberlo.astraagent.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.buberlo.astraagent.viewmodel.AstraViewModel

@Composable
fun DashboardScreen(vm: AstraViewModel) {
    val status by vm.status.collectAsState()
    val busy by vm.busy.collectAsState()

    Column(
        Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Dashboard", style = MaterialTheme.typography.headlineMedium)
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (status.healthy) "● Online" else "○ Offline", color = MaterialTheme.colorScheme.primary)
                Text("Backend: ${backendLabel(status.backend)}")
                Text("Throughput: ${"%.1f".format(status.tokPerSec)} tok/s")
                Text("RAM: ${status.ramLine}")
                Text("Thermal: ${status.thermalLine}")
                Text("Battery: ${status.batteryLine}")
                status.error?.let { Text("Error: $it", color = MaterialTheme.colorScheme.error) }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { vm.startServer() }, enabled = !busy) { Text("Start") }
            Button(onClick = { vm.stopServer() }, enabled = !busy) { Text("Stop") }
            Button(onClick = { vm.restartServer() }, enabled = !busy) { Text("Restart") }
        }
    }
}

private fun backendLabel(backend: String): String =
    when (backend.lowercase()) {
        "hexagon" -> "Hexagon v79 NPU"
        "vulkan" -> "Adreno 830 Vulkan"
        "cpu" -> "ARMv9 CPU"
        else -> backend
    }