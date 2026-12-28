package com.buberlo.astraagent.ui.screens

import android.app.NotificationManager
import android.content.Intent
import android.os.PowerManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.buberlo.astraagent.data.BenchmarkResult
import com.buberlo.astraagent.data.SystemStatus
import com.buberlo.astraagent.data.hasFullScreenIntentAccess
import com.buberlo.astraagent.data.llamaAttachmentLabel
import com.buberlo.astraagent.data.openFullScreenIntentSettings
import com.buberlo.astraagent.service.AstraForegroundService
import com.buberlo.astraagent.data.TermuxCommandHelper
import com.buberlo.astraagent.data.openAppInfo
import com.buberlo.astraagent.data.openBatterySettings
import com.buberlo.astraagent.data.openNotificationSettings
import com.buberlo.astraagent.ui.BackgroundSurvivalChecklist
import com.buberlo.astraagent.ui.BackgroundSurvivalChecklist.Setting
import com.buberlo.astraagent.viewmodel.DashboardUiState
import java.text.DateFormat
import java.util.Date
import com.buberlo.astraagent.ui.modelDisplayLabel
import com.buberlo.astraagent.ui.theme.AstraPalette
import com.buberlo.astraagent.ui.SettingsCategory
import com.buberlo.astraagent.ui.RamPressureLevel
import com.buberlo.astraagent.ui.ramPressureLevel
import com.buberlo.astraagent.viewmodel.AstraViewModel

@Composable
internal fun rememberProtectionChecklist(allowExternalApps: Boolean): BackgroundSurvivalChecklist {
    val context = LocalContext.current
    fun isBatteryUnrestricted() =
        context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) == true
    fun areNotificationsAllowed() =
        context.getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() == true
    var granted by remember(context) { mutableStateOf(context.hasFullScreenIntentAccess()) }
    var battery by remember(context) { mutableStateOf(isBatteryUnrestricted()) }
    var notifications by remember(context) { mutableStateOf(areNotificationsAllowed()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        granted = context.hasFullScreenIntentAccess()
        battery = isBatteryUnrestricted()
        notifications = areNotificationsAllowed()
    }
    return BackgroundSurvivalChecklist(battery, notifications, granted, allowExternalApps)
}

@Composable
fun DashboardScreen(
    vm: AstraViewModel,
    status: AstraHealthState,
    checklist: BackgroundSurvivalChecklist,
    openSetup: () -> Unit,
) {
    val state by vm.dashboard.collectAsState()
    val context = LocalContext.current
    val wifiHeld by AstraForegroundService.wifiLockHeld.collectAsState()
    val restarts by AstraForegroundService.watchdogRestartCount.collectAsState()
    val recovered by AstraForegroundService.watchdogLastRecoveryMs.collectAsState()
    val llama = state.llama
    val online = state.daemonReachable
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.refreshStatus() }
    var confirmStop by remember { mutableStateOf(false) }
    if (confirmStop) {
        AlertDialog(
            onDismissRequest = { confirmStop = false },
            title = { Text("Stop all engines?") },
            text = { Text("This stops the local AI and background engines. Running tasks may be interrupted. Restart the background engine in Setup.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmStop = false
                    vm.stopAll()
                }) { Text("Stop all") }
            },
            dismissButton = { TextButton(onClick = { confirmStop = false }) { Text("Cancel") } },
        )
    }

    AdaptivePanes(first = {
        AstraCard {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    StatusDot(status.color)
                    Text(status.label, style = MaterialTheme.typography.headlineSmall)
                }
                val model = modelDisplayLabel(llama.model.orEmpty().ifBlank { vm.prefs.defaultModelPath })
                Text(model, color = AstraPalette.Secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                when {
                    !online || state.noModelInstalled -> Button(onClick = openSetup, modifier = Modifier.fillMaxWidth()) { Text("Open Setup") }
                    state.engineStatus == EngineStatus.STANDBY -> Button(onClick = vm::startServer, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) {
                        Text("Start AI Engine")
                    }
                    else -> Row(verticalAlignment = Alignment.CenterVertically) {
                        FilledTonalButton(onClick = vm::stopServer, enabled = !state.busy, modifier = Modifier.weight(1f)) {
                            Text("Stop Engine")
                        }
                        IconButton(onClick = vm::restartServer, enabled = !state.busy) {
                            Icon(Icons.Default.Refresh, "Restart engine")
                        }
                    }
                }
                state.error?.let { error ->
                    if (online) Text(error, color = AstraPalette.Crimson)
                    else CollapsibleSection("Connection details") { Text(error, color = AstraPalette.Secondary) }
                }
            }
        }
        if (online) state.system.throttledCpuRatio?.let { ratio ->
            Surface(color = AstraPalette.Amber.copy(alpha = 0.12f), shape = MaterialTheme.shapes.medium) {
                CollapsibleSection("CPU capped at ${"%.0f".format(ratio * 100)}%", modifier = Modifier.padding(horizontal = 12.dp)) {
                    Text("Screen-off power limits can make generation about five times slower. Keep the screen on for full speed.",
                        Modifier.padding(bottom = 12.dp), color = AstraPalette.Amber)
                }
            }
        }
        // Avoid presenting stale sensor readings after a disconnect.
        val system = if (online) state.system else SystemStatus()
        val total = system.memTotalMb
        val used = system.memUsedMb
        Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            MetricBox("Speed", llama.tokPerSec?.let { "%.1f tok/s".format(it) } ?: "—", Modifier.weight(1f),
                subtitle = llama.promptTokPerSec?.let { "Prompt %.1f tok/s".format(it) } ?: "Prompt —")
            MetricBox("Memory", if (total > 0) "%.1f / %.1f GB".format(used / 1024.0, total / 1024.0) else "—",
                Modifier.weight(1f),
                progress = if (total > 0) (used.toFloat() / total).coerceIn(0f, 1f) else null,
                progressColor = when (ramPressureLevel(used * 1048576L, total * 1048576L, llama.healthy)) {
                    RamPressureLevel.Calm -> AstraPalette.Accent
                    RamPressureLevel.Amber -> AstraPalette.Amber
                    RamPressureLevel.Crimson -> AstraPalette.Crimson
                },
            )
        }
        Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            val thermal = system.thermal
            val primaryTemp = thermal.cpuC ?: thermal.maxC
            val tempColor =
                when {
                    primaryTemp == null -> AstraPalette.Secondary
                    primaryTemp >= 80.0 -> AstraPalette.Crimson
                    primaryTemp >= 65.0 -> AstraPalette.Amber
                    else -> AstraPalette.Emerald
                }
            MetricBox(
                modifier = Modifier.weight(1f),
                label = "Temperature",
                value = primaryTemp?.let { "${"%.1f".format(it)} °C" } ?: "n/a",
                valueColor = tempColor,
                subtitle =
                    buildString {
                        thermal.skinC?.let { append("Skin ${"%.1f".format(it)}°C  ") }
                        thermal.gpuC?.let { append("GPU ${"%.0f".format(it)}° ") }
                        thermal.maxC?.let { append("Peak ${"%.0f".format(it)}°") }
                    }.ifBlank { "SoC sensors" },
            )

            val bat = system.battery
            MetricBox(
                modifier = Modifier.weight(1f),
                label = "Battery",
                value = bat.percentage?.let { "$it%" } ?: "n/a",
                valueColor = AstraPalette.Primary,
                subtitle =
                    buildString {
                        append(bat.status.lowercase().replaceFirstChar { it.uppercase() })
                        bat.temperatureC?.let { append(" · ${"%.1f".format(it)}°C") }
                    },
            )
        }

    }, second = {
        AstraCard {
            CollapsibleSection("Power & Background", checklist.summary) {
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
                BackgroundToggles(state, vm)
                SectionTitle("Background service")
                val lastRecovery = recovered?.let { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(it)) }
                Text(
                    "Watchdog restarts: $restarts · Last recovery: ${lastRecovery ?: "None"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = AstraPalette.Secondary,
                )
                WrapRow {
                    StatusPill(
                        if (state.appWakeLockHeld) "App lock held" else "App lock off",
                        if (state.appWakeLockHeld) AstraPalette.Emerald else AstraPalette.Secondary,
                    )
                    StatusPill(
                        if (wifiHeld) "Wi-Fi lock held" else "Wi-Fi lock off",
                        if (wifiHeld) AstraPalette.Emerald else AstraPalette.Secondary,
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

                TextButton(onClick = { confirmStop = true }, enabled = online && !state.busy) { Text("Stop all") }
                SurvivalChecklist(checklist, openSetup)
                TextButton(onClick = { vm.navigateToSettings(SettingsCategory.POWER_24_7) }) {
                    Text("Manage background")
                }
            }
        }
        AstraCard {
            Column {
                SectionTitle("Remote access")
                Text(when (state.remoteInfo?.enabled) {
                    true -> "Enabled"
                    false -> "Off"
                    null -> "Unavailable"
                }, color = AstraPalette.Secondary)
                TextButton(onClick = { vm.navigateToSettings(SettingsCategory.REMOTE_ACCESS) }) {
                    Text("Manage access")
                }
            }
        }
        AstraCard {
            CollapsibleSection("Engine Details & Benchmark", if (state.benchmarkRunning) "Benchmark running…" else null) {
                Text("${backendDisplayLabel(llama.backend)} · CTX ${llama.ctxSize} · KV ${llama.kvCache.uppercase()}")
                llama.model?.let {
                    Text(
                        it, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                if (online) llamaAttachmentLabel(llama)?.let { Text(it, color = AstraPalette.Secondary) }
                BenchmarkCard(state.benchmarkRunning, online && llama.healthy && !state.benchmarkRunning,
                    state.lastBenchmark, vm::runBenchmark)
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
                modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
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
                modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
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

@Composable
private fun MetricBox(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    valueColor: Color = AstraPalette.Primary,
    progress: Float? = null,
    progressColor: Color = AstraPalette.Accent,
) {
    Surface(modifier.fillMaxHeight(), color = AstraPalette.SurfaceVariant, shape = MaterialTheme.shapes.medium) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = AstraPalette.Secondary)
            Text(value, style = MaterialTheme.typography.titleSmall, fontFamily = FontFamily.Monospace, color = valueColor)
            subtitle?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = AstraPalette.Secondary) }
            progress?.let {
                LinearProgressIndicator(
                    progress = { it },
                    modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp).height(4.dp),
                    color = progressColor,
                    trackColor = AstraPalette.Background,
                )
            }
        }
    }
}

fun backendDisplayLabel(backend: String): String =
    when (backend.lowercase()) {
        "hexagon" -> "Hexagon v79"
        "vulkan" -> "Vulkan"
        "cpu" -> "CPU"
        else -> backend.ifBlank { "Unknown" }
    }

@Composable
internal fun BackgroundToggles(state: DashboardUiState, vm: AstraViewModel) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("Auto-start on boot", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
        Switch(checked = state.autoStartOnBoot, onCheckedChange = vm::setAutoStartOnBoot)
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("Self-healing watchdog", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
        Switch(checked = state.watchdogEnabled, onCheckedChange = vm::setWatchdogEnabled)
    }
}

@Composable
private fun SurvivalChecklist(checklist: BackgroundSurvivalChecklist, openSetup: () -> Unit) {
    val context = LocalContext.current
    Column {
        SectionTitle("Background checklist · ${checklist.summary}")
        checklist.items.forEach { item ->
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable {
                    when (item.setting) {
                        Setting.BATTERY -> context.openBatterySettings()
                        Setting.NOTIFICATIONS -> context.openNotificationSettings()
                        Setting.FULL_SCREEN -> context.openFullScreenIntentSettings()
                        Setting.TERMUX -> openSetup()
                    }
                },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(item.setting.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                StatusPill(item.status, if (item.ready) AstraPalette.Emerald else AstraPalette.Amber)
            }
        }
        Text("RedMagicOS 11", style = MaterialTheme.typography.titleSmall)
        Text(
            "Lock Astra & Termux in Recents and allow Auto-Start in App Info",
            style = MaterialTheme.typography.bodySmall,
            color = AstraPalette.Secondary,
        )
        WrapRow {
            TextButton(onClick = { context.openAppInfo() }) { Text("Astra App Info") }
            TextButton(onClick = { context.openAppInfo(TermuxCommandHelper.TERMUX_PACKAGE) }) { Text("Termux App Info") }
        }
    }
}
