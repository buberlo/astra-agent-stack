package com.buberlo.astraagent.ui.screens

import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.buberlo.astraagent.data.BenchmarkResult
import com.buberlo.astraagent.data.hasFullScreenIntentAccess
import com.buberlo.astraagent.data.llamaAttachmentLabel
import com.buberlo.astraagent.data.openFullScreenIntentSettings
import com.buberlo.astraagent.service.AstraForegroundService
import com.buberlo.astraagent.ui.fullScreenIntentBannerState
import com.buberlo.astraagent.ui.showFullScreenIntentWarning
import com.buberlo.astraagent.ui.theme.AstraPalette
import com.buberlo.astraagent.viewmodel.AstraViewModel

@Composable
fun DashboardScreen(vm: AstraViewModel) {
    val state by vm.dashboard.collectAsState()
    val context = LocalContext.current
    var granted by remember(context) { mutableStateOf(context.hasFullScreenIntentAccess()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        granted = context.hasFullScreenIntentAccess()
    }

    val (healthLabel, healthColor) =
        when {
            !state.daemonReachable -> "OFFLINE" to AstraPalette.Crimson
            state.llama.healthy -> "ONLINE" to AstraPalette.Emerald
            state.llama.status == "loading" || state.llama.status == "starting" ->
                state.llama.status.uppercase() to AstraPalette.Amber
            else -> "STANDBY" to AstraPalette.Amber
        }

    AdaptivePanes(first = {
        AstraCard {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Inference", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    StatusPill(healthLabel, healthColor)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MetricBox(
                        "Generation · tok/s",
                        state.llama.tokPerSec?.let { "%.1f".format(it) } ?: if (state.llama.healthy) "0.0" else "—",
                        Modifier.weight(1f),
                        prominent = true,
                    )
                    MetricBox(
                        "Prompt · tok/s",
                        state.llama.promptTokPerSec?.let { "%.1f".format(it) } ?: "—",
                        Modifier.weight(1f),
                        prominent = true,
                    )
                }
                if (state.daemonReachable) {
                    state.system.throttledCpuRatio?.let { ratio ->
                        Text(
                            text = "CPU capped to ${"%.0f".format(ratio * 100)}% (screen off or power policy). " +
                                "Generation may be ~5× slower. Keep the screen on for full speed.",
                            color = AstraPalette.Amber,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("Keep screen awake while tasks run", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "Screen-off power limits can slow inference. If Astra is in the background, tap Keep awake in the notification to open a dim screen.",
                            style = MaterialTheme.typography.bodySmall,
                            color = AstraPalette.Secondary,
                        )
                    }
                    Switch(checked = state.keepScreenAwake, onCheckedChange = vm::setKeepScreenAwake)
                }
                if (showFullScreenIntentWarning(state.keepScreenAwake, granted)) {
                    SetupBanner(fullScreenIntentBannerState(granted)) {
                        context.openFullScreenIntentSettings()
                    }
                }
                WrapRow {
                    MetaChip(backendDisplayLabel(state.llama.backend))
                    MetaChip("CTX ${state.llama.ctxSize}")
                    MetaChip("KV ${state.llama.kvCache.uppercase()}")
                }
                val modelName =
                    state.llama.model
                        ?.substringAfterLast('/')
                        ?.takeIf { it.isNotBlank() }
                        ?: vm.prefs.defaultModelPath.substringAfterLast('/').ifBlank { "No model loaded" }
                Text(
                    text = modelName,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = AstraPalette.Secondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )

                if (state.daemonReachable) {
                    llamaAttachmentLabel(state.llama)?.let { label ->
                        StatusPill(label, AstraPalette.Secondary)
                    }
                }

                // Start / Stop / Restart Controls
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = { vm.startServer() },
                        enabled = !state.busy && state.daemonReachable,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(4.dp),
                        colors =
                            ButtonDefaults.buttonColors(
                                containerColor = AstraPalette.Primary,
                                contentColor = AstraPalette.OnPrimary,
                            ),
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Start")
                    }
                    OutlinedButton(
                        onClick = { vm.stopServer() },
                        enabled = !state.busy && state.daemonReachable,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(4.dp),
                        border = BorderStroke(1.dp, AstraPalette.Outline),
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Icon(Icons.Default.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Stop")
                    }
                    OutlinedButton(
                        onClick = { vm.restartServer() },
                        enabled = !state.busy && state.daemonReachable,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(4.dp),
                        border = BorderStroke(1.dp, AstraPalette.Outline),
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Restart")
                    }
                }
            }
        }

        // Benchmark Card
        BenchmarkCard(
            running = state.benchmarkRunning,
            enabled = state.daemonReachable && state.llama.healthy && !state.benchmarkRunning,
            result = state.lastBenchmark,
            onRun = { vm.runBenchmark() },
        )

        // Error Banner
        state.error?.let { err ->
            Surface(
                color = AstraPalette.Crimson.copy(alpha = 0.14f),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, AstraPalette.Crimson.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = err,
                    color = AstraPalette.Crimson,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }
    }, second = {
        // Telemetry Cards: RAM / Thermal / Battery
        val ramTotal = state.system.memTotalMb
        val ramUsed = state.system.memUsedMb
        val ramFraction =
            if (ramTotal > 0L) (ramUsed.toFloat() / ramTotal.toFloat()).coerceIn(0f, 1f) else 0f

        AstraCard {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Default.Memory,
                            contentDescription = null,
                            tint = AstraPalette.Cyan,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("MEMORY", style = MaterialTheme.typography.labelMedium, color = AstraPalette.Secondary)
                    }
                    Text(
                        text =
                            if (ramTotal > 0L) {
                                "${"%.1f".format(ramUsed / 1024.0)} / ${"%.1f".format(ramTotal / 1024.0)} GB"
                            } else {
                                "n/a"
                            },
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodyMedium,
                        color = AstraPalette.Primary,
                    )
                }
                LinearProgressIndicator(
                    progress = { ramFraction },
                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                    color = if (ramFraction > 0.85f) AstraPalette.Crimson else AstraPalette.Cyan,
                    trackColor = AstraPalette.SurfaceElevated,
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val thermal = state.system.thermal
            val primaryTemp = thermal.cpuC ?: thermal.maxC
            val tempColor =
                when {
                    primaryTemp == null -> AstraPalette.Secondary
                    primaryTemp >= 80.0 -> AstraPalette.Crimson
                    primaryTemp >= 65.0 -> AstraPalette.Amber
                    else -> AstraPalette.Emerald
                }
            TelemetrySmallCard(
                modifier = Modifier.weight(1f),
                icon = Icons.Default.Thermostat,
                iconTint = tempColor,
                label = if (thermal.cpuC != null) "CPU" else "THERMAL",
                value = primaryTemp?.let { "${"%.1f".format(it)} °C" } ?: "n/a",
                valueColor = tempColor,
                subtitle =
                    buildString {
                        thermal.skinC?.let { append("Skin ${"%.1f".format(it)}°C  ") }
                        thermal.gpuC?.let { append("GPU ${"%.0f".format(it)}° ") }
                        thermal.maxC?.let { append("Peak ${"%.0f".format(it)}°") }
                    }.ifBlank { "SoC sensors" },
            )

            val bat = state.system.battery
            val batColor =
                when {
                    bat.percentage == null -> AstraPalette.Secondary
                    bat.percentage <= 15 -> AstraPalette.Crimson
                    bat.percentage <= 30 -> AstraPalette.Amber
                    else -> AstraPalette.Emerald
                }
            TelemetrySmallCard(
                modifier = Modifier.weight(1f),
                icon = Icons.Default.BatteryChargingFull,
                iconTint = batColor,
                label = "BATTERY",
                value = bat.percentage?.let { "$it%" } ?: "n/a",
                valueColor = AstraPalette.Primary,
                subtitle =
                    buildString {
                        append(bat.status.lowercase().replaceFirstChar { it.uppercase() })
                        bat.temperatureC?.let { append(" · ${"%.1f".format(it)}°C") }
                    },
            )
        }

        AstraCard {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SectionTitle("Background service")
                Text(
                    "The foreground service monitors the daemon and holds the app wake lock while running.",
                    style = MaterialTheme.typography.bodySmall,
                    color = AstraPalette.Secondary,
                )
                WrapRow {
                    StatusPill(
                        if (state.appWakeLockHeld) "App lock held" else "App lock off",
                        if (state.appWakeLockHeld) AstraPalette.Emerald else AstraPalette.Secondary,
                    )
                    StatusPill(
                        when {
                            !state.daemonReachable -> "Termux lock unknown"
                            state.system.termuxWakeLockActive -> "Termux lock held"
                            else -> "Termux lock off"
                        },
                        if (state.daemonReachable && state.system.termuxWakeLockActive) AstraPalette.Emerald else AstraPalette.Secondary,
                    )
                }
                OutlinedButton(
                    onClick = {
                        val intent = Intent(context, AstraForegroundService::class.java)
                        if (state.appServiceRunning) context.stopService(intent)
                        else ContextCompat.startForegroundService(context, intent)
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                ) {
                    Text(if (state.appServiceRunning) "Stop foreground service" else "Start foreground service")
                }
            }
        }
    })
}

@Composable
private fun BenchmarkCard(
    running: Boolean,
    enabled: Boolean,
    result: BenchmarkResult?,
    onRun: () -> Unit,
) {
    AstraCard {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SectionTitle("On-device benchmark")
            Button(
                onClick = onRun,
                modifier = Modifier.fillMaxWidth(),
                enabled = enabled,
                shape = RoundedCornerShape(10.dp),
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = AstraPalette.Primary,
                        contentColor = AstraPalette.OnPrimary,
                    ),
            ) {
                if (running) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = AstraPalette.OnPrimary,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("Running…")
                } else {
                    Text("Run Benchmark")
                }
            }

            if (result != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MetricBox(
                        label = "PROMPT",
                        value = "${"%.1f".format(result.promptTokPerSec)} tok/s",
                        modifier = Modifier.weight(1f),
                    )
                    MetricBox(
                        label = "GEN",
                        value = "${"%.1f".format(result.genTokPerSec)} tok/s",
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MetricBox(
                        label = "TOOL CALL",
                        value = result.toolCallLatencyMs?.let { "${"%.0f".format(it)} ms" } ?: "n/a",
                        modifier = Modifier.weight(1f),
                    )
                    MetricBox(
                        label = "RAM",
                        value = "${"%.0f".format(result.ramUsedMb)} MB",
                        modifier = Modifier.weight(1f),
                    )
                    MetricBox(
                        label = "THERMAL Δ",
                        value =
                            result.thermalDeltaC?.let {
                                val sign = if (it >= 0) "+" else ""
                                "$sign${"%.1f".format(it)} °C"
                            } ?: (result.peakTempC?.let { "${"%.1f".format(it)} °C" } ?: "n/a"),
                        modifier = Modifier.weight(1f),
                    )
                }
                Text(
                    text =
                        "TTFT ${"%.0f".format(result.ttftMs)} ms · ${backendDisplayLabel(result.backend)} · " +
                            "ctx ${result.ctxSize} · kv ${result.kvCache}",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = AstraPalette.Secondary,
                )
            } else {
                Text(
                    text = "Measures prompt eval tok/s, generation tok/s, tool-call latency, RAM usage, and thermal delta.",
                    style = MaterialTheme.typography.bodySmall,
                    color = AstraPalette.Secondary,
                )
            }
        }
    }
}

@Composable
private fun MetricBox(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    prominent: Boolean = false,
) {
    Surface(
        modifier = modifier,
        color = AstraPalette.SurfaceVariant,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, AstraPalette.Outline),
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = AstraPalette.Secondary,
                fontSize = 10.sp,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = value,
                style = if (prominent) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.bodyMedium,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
                color = AstraPalette.Primary,
            )
        }
    }
}

@Composable
private fun TelemetrySmallCard(
    modifier: Modifier,
    icon: ImageVector,
    iconTint: Color,
    label: String,
    value: String,
    valueColor: Color,
    subtitle: String,
) {
    AstraCard(modifier = modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(5.dp))
                Text(label, style = MaterialTheme.typography.labelSmall, color = AstraPalette.Secondary)
            }
            Text(
                text = value,
                style = MaterialTheme.typography.headlineSmall,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                color = valueColor,
            )
            Text(
                text = subtitle,
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.labelSmall,
                color = AstraPalette.Secondary,
            )
        }
    }
}

@Composable
private fun MetaChip(text: String) {
    Surface(
        color = AstraPalette.SurfaceVariant,
        shape = RoundedCornerShape(6.dp),
        border = BorderStroke(1.dp, AstraPalette.Outline),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontFamily = FontFamily.Monospace,
            color = AstraPalette.Secondary,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

fun backendDisplayLabel(backend: String): String =
    when (backend.lowercase()) {
        "hexagon" -> "Hexagon v79"
        "vulkan" -> "Vulkan"
        "cpu" -> "CPU"
        else -> backend.ifBlank { "Unknown" }
    }
