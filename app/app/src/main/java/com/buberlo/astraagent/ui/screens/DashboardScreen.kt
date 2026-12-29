package com.buberlo.astraagent.ui.screens

import android.app.NotificationManager
import android.os.PowerManager
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.buberlo.astraagent.data.BenchmarkResult
import com.buberlo.astraagent.data.SystemStatus
import com.buberlo.astraagent.data.RemoteAccessInfo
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
import com.buberlo.astraagent.ui.friendlyModelName
import com.buberlo.astraagent.ui.theme.AstraPalette
import com.buberlo.astraagent.ui.SettingsCategory
import com.buberlo.astraagent.ui.RamPressureLevel
import com.buberlo.astraagent.ui.ramPressureLevel
import com.buberlo.astraagent.viewmodel.AstraViewModel

@Composable
internal fun rememberProtectionChecklist(state: DashboardUiState): BackgroundSurvivalChecklist {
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
    return BackgroundSurvivalChecklist(battery, notifications, granted, state.allowExternalApps,
        state.daemonReachable, state.keepScreenAwake && android.os.Build.VERSION.SDK_INT >= 34)
}

@Composable
fun DashboardScreen(
    vm: AstraViewModel,
    status: AstraHealthState,
    checklist: BackgroundSurvivalChecklist,
    openChat: () -> Unit,
    openSetup: () -> Unit,
) {
    val state by vm.dashboard.collectAsState()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.refreshStatus() }
    val gap = Arrangement.spacedBy(16.dp)
    val working = status.level == AstraHealthLevel.Working
    val power = { vm.navigateToSettings(SettingsCategory.POWER_24_7) }
    val engine: @Composable () -> Unit = {
        EngineCard(state, vm)
        PerformanceCard(state, working, power)
    }
    val background: @Composable () -> Unit = {
        BackgroundHealthCard(state, checklist, power)
        RemoteSummary(state, vm)
    }
    val protection: @Composable () -> Unit = {
        if (checklist.unmet.isNotEmpty()) AstraCard {
            SurvivalChecklist(checklist, openSetup, unmetOnly = true)
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = gap) {
        HealthHeader(state, status, vm, openChat, openSetup, power)
        if (LocalWideLayout.current) {
            Row(horizontalArrangement = gap) {
                Column(Modifier.weight(.54f), verticalArrangement = gap) {
                    engine()
                    EngineDetails(state, working, vm)
                }
                Column(Modifier.weight(.46f), verticalArrangement = gap) {
                    protection()
                    background()
                }
            }
        } else {
            protection()
            engine()
            background()
            EngineDetails(state, working, vm)
        }
    }
}

@Composable
private fun HealthHeader(state: DashboardUiState, health: AstraHealthState, vm: AstraViewModel,
    chat: () -> Unit, setup: () -> Unit, power: () -> Unit) {
    val (message, action, click) = when {
        health.level == null -> Triple("Checking the local engine", "Refresh", vm::refreshStatus)
        !state.daemonReachable -> Triple("Background engine unavailable", "Open Setup", setup)
        state.noModelInstalled || (state.llama.binaryInstalled == false && state.engineStatus == EngineStatus.STANDBY) ->
            Triple("Finish setting up local AI", "Open Setup", setup)
        health.level == AstraHealthLevel.Offline -> Triple("Local AI engine stopped", "Start Engine", vm::startServer)
        health.level == AstraHealthLevel.Working -> Triple(
            when {
                state.benchmarkRunning -> "Benchmark in progress"
                !state.llama.healthy -> "Loading the local model"
                else -> "Processing a request locally"
            }, "View task", chat)
        health.level == AstraHealthLevel.NeedsAttention -> Triple("Review background protection", "Review", power)
        else -> Triple("Running locally and ready for your next task", "Open Chat", chat)
    }
    AstraCard {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatusDot(health.color)
                Text(health.label, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                if (LocalWideLayout.current) Button(click, Modifier.heightIn(min = 48.dp), enabled = !state.busy) { Text(action) }
            }
            Text(message, color = AstraPalette.Secondary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium)
            if (!LocalWideLayout.current) Button(click, Modifier.padding(top = 12.dp).fillMaxWidth().heightIn(min = 48.dp),
                enabled = !state.busy) { Text(action) }
        }
    }
}

@Composable
private fun EngineCard(state: DashboardUiState, vm: AstraViewModel) {
    val llama = state.llama
    val confirmInterruption = rememberWorkConfirmation(vm)
    AstraCard {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionTitle("AI Engine")
                Spacer(Modifier.weight(1f))
                StatusPill(backendDisplayLabel(llama.backend), AstraPalette.Accent)
            }
            if (llama.ssdOffloadActive) {
                StatusPill("SSD/MoE Offload · ${llama.ssdOffloadMode.uppercase()}", AstraPalette.Cyan)
            }
            // Keep the model slot read-only until the switcher is available.
            Text(friendlyModelName(llama.model.orEmpty().ifBlank { vm.prefs.defaultModelPath }),
                style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (state.engineStatus in listOf(EngineStatus.READY, EngineStatus.RUNNING)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("Stop", "Restart").forEach { action ->
                        FilledTonalButton(onClick = {
                            confirmInterruption(action) {
                                if (action == "Restart") vm.restartServer() else vm.stopServer()
                            }
                        },
                            enabled = !state.busy, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text(action) }
                    }
                }
            }
        }
    }
}

@Composable
private fun EngineDetails(state: DashboardUiState, working: Boolean, vm: AstraViewModel) {
    val llama = state.llama
    AstraCard {
        CollapsibleSection("Engine details & benchmark", if (state.benchmarkRunning) "Benchmark running…" else null) {
            Text("Backend ${backendDisplayLabel(llama.backend)} · Context ${llama.ctxSize} · KV cache ${llama.kvCache.uppercase()}")
            Text(llama.model ?: vm.prefs.defaultModelPath.ifBlank { "No model selected" },
                fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
            if (llama.capabilities.probed) {
                val features = buildList {
                    if (llama.capabilities.supportsQwen4) add("Qwen4")
                    if (llama.capabilities.supportsMoeCacheFit) add("Cache fit")
                    if (llama.capabilities.supportsLazyMode) add("Lazy loading")
                    if (llama.capabilities.supportsMoeCacheHostMib) add("Host cache")
                }
                Text("SSD/MoE mode ${llama.ssdOffloadMode} · " +
                    features.joinToString(" · ").ifEmpty { "No offload features detected" },
                    style = MaterialTheme.typography.bodySmall, color = AstraPalette.Secondary)
            }
            if (state.daemonReachable) llamaAttachmentLabel(llama)?.let { Text(it, color = AstraPalette.Secondary) }
            state.error?.let { Text(it, color = AstraPalette.Secondary) }
            BenchmarkCard(state.benchmarkRunning, state.daemonReachable && llama.healthy && !working && !state.busy,
                state.lastBenchmark, vm::runBenchmark)
        }
    }
}

@Composable
private fun PerformanceCard(state: DashboardUiState, working: Boolean, power: () -> Unit) {
    val online = state.daemonReachable
    val llama = state.llama
    val system = if (online) state.system else SystemStatus()
    val total = system.memTotalMb.takeIf { system.memAvailableKb in 0..system.memTotalKb } ?: 0L
    val used = system.memUsedMb
    val speed = llama.tokPerSec?.takeIf { online && it.isFinite() && it > 0 }
    val active = working && llama.healthy
    AstraCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SectionTitle("Performance")
            Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MetricBox("Generation", when {
                    !online -> "—"
                    active -> speed?.let { "%.1f tok/s".format(it) } ?: "Working"
                    else -> "Idle"
                }, Modifier.weight(1f), subtitle = if (active)
                    llama.promptTokPerSec?.takeIf { it.isFinite() }?.let { "Prompt %.1f".format(it) }
                    else speed?.let { "Last %.1f tok/s".format(it) })
                MetricBox("RAM", if (total > 0) "%.1f GB free".format(system.memAvailableMb / 1024.0) else "—",
                    Modifier.weight(1f), subtitle = if (total > 0) "%.1f / %.1f GB".format(used / 1024.0, total / 1024.0) else null,
                    progress = if (total > 0) (used.toFloat() / total).coerceIn(0f, 1f) else null,
                    progressColor = when (ramPressureLevel(used * 1048576L, total * 1048576L, llama.healthy)) {
                        RamPressureLevel.Calm -> AstraPalette.Accent
                        RamPressureLevel.Amber -> AstraPalette.Amber
                        RamPressureLevel.Crimson -> AstraPalette.Crimson
                    })
            }
            Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                val cpu = system.thermal.cpuC?.takeIf { it.isFinite() }
                val temp = cpu ?: system.thermal.maxC?.takeIf { it.isFinite() }
                MetricBox(if (cpu == null && temp != null) "Hottest sensor" else "CPU temperature",
                    temp?.let { "%.1f °C".format(it) } ?: "—", Modifier.weight(1f),
                    valueColor = when {
                        temp == null -> AstraPalette.Secondary
                        temp >= 80 -> AstraPalette.Crimson
                        temp >= 65 -> AstraPalette.Amber
                        else -> AstraPalette.Primary
                    })
                val battery = system.battery
                MetricBox("Battery", battery.percentage?.let { "$it%" } ?: "—", Modifier.weight(1f),
                    subtitle = battery.status.takeIf { online && it.isNotBlank() })
            }
            if (system.throttledCpuRatio != null) {
                Text("Performance limited · screen-off power saving", color = AstraPalette.Amber)
                TextButton(power) { Text("Manage keep-awake ›") }
            }
        }
    }
}

@Composable
private fun BackgroundHealthCard(state: DashboardUiState, checks: BackgroundSurvivalChecklist, power: () -> Unit) {
    val wifiHeld by AstraForegroundService.wifiLockHeld.collectAsState()
    val recovering by AstraForegroundService.recovering.collectAsState()
    val restarts by AstraForegroundService.watchdogRestartCount.collectAsState()
    val recovered by AstraForegroundService.watchdogLastRecoveryMs.collectAsState()
    val service = state.appServiceRunning
    AstraCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionTitle("Background")
            if (checks.allReady) Text("✓ Background protection: OK", color = AstraPalette.Emerald)
            else if (checks.unmet.isEmpty()) Text("Termux protection unknown", color = AstraPalette.Secondary)
            val armed = service && state.daemonReachable && state.keepScreenAwake && checks.unmet.none {
                it.setting == Setting.FULL_SCREEN || it.setting == Setting.NOTIFICATIONS
            }
            listOf(
                "Service" to if (service) "Running" else "Stopped",
                "Watchdog" to when {
                    !state.watchdogEnabled -> "Off"
                    !service -> "Inactive"
                    recovering -> "Recovering…"
                    else -> "Active"
                },
                "Start on boot" to if (state.autoStartOnBoot) "On" else "Off",
                "Wi-Fi lock" to if (wifiHeld) "Held" else "Released",
                "Keep awake" to if (state.keepScreenAwake) "During tasks" else "Off",
                "Remote wake" to if (armed) "Armed" else "Inactive",
            ).forEach { (label, value) ->
                Row {
                    Text(label, Modifier.weight(1f), color = AstraPalette.Secondary)
                    Text(value)
                }
            }
            CollapsibleSection("Background details") {
                val last = recovered?.let { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(it)) }
                Text("Watchdog restarts: $restarts · Last recovery: ${last ?: "None"}")
            }
            TextButton(power, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Manage background ›") }
        }
    }
}

// Status only needs the origin. Never surface credentials, query strings or tokenized paths.
internal fun RemoteAccessInfo.preferredLanUrl(): String? {
    if (!enabled) return null
    return urls.firstNotNullOfOrNull { url ->
        runCatching {
            val uri = java.net.URI(url)
            if (uri.scheme !in listOf("http", "https") || uri.host == null) return@runCatching null
            java.net.URI(uri.scheme, null, uri.host, uri.port, null, null, null).toString()
        }.getOrNull()
    }
}

@Composable
private fun RemoteSummary(state: DashboardUiState, vm: AstraViewModel) {
    val info = state.remoteInfo?.takeIf { state.daemonReachable }
    val url = info?.preferredLanUrl()
    AstraCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionTitle("Remote access")
            Text(when {
                info == null -> "Unavailable"
                state.remoteBusy && !info.enabled -> "Enabling…"
                !info.enabled -> "Off"
                url != null -> "Enabled · LAN address available"
                else -> "Enabled · No network address"
            }, color = AstraPalette.Secondary)
            if (url != null) Row(verticalAlignment = Alignment.CenterVertically) {
                Text(url, Modifier.weight(1f), fontFamily = FontFamily.Monospace)
                TextButton({ vm.termuxBridge.copyToClipboard("LAN", url) }, Modifier.size(width = 72.dp, height = 48.dp)) {
                    Text("Copy")
                }
            }
            TextButton({ vm.navigateToSettings(SettingsCategory.REMOTE_ACCESS) }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text("Manage access ›")
            }
        }
    }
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
        "hexagon" -> "Hexagon"
        "vulkan" -> "Vulkan"
        "cpu" -> "CPU"
        else -> backend.ifBlank { "Unknown" }
    }

@Composable
internal fun SurvivalChecklist(checklist: BackgroundSurvivalChecklist, openSetup: () -> Unit, unmetOnly: Boolean = false) {
    val context = LocalContext.current
    Column {
        SectionTitle(if (unmetOnly) "Background protection" else "Background checklist · ${checklist.summary}")
        (if (unmetOnly) checklist.unmet else checklist.items).forEach { item ->
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(item.setting.label, style = MaterialTheme.typography.bodyMedium)
                    if (!unmetOnly) Text(item.status, style = MaterialTheme.typography.labelSmall,
                        color = if (item.ready) AstraPalette.Emerald else AstraPalette.Secondary)
                }
                if (item in checklist.unmet) TextButton(onClick = {
                    when (item.setting) {
                        Setting.BATTERY -> context.openBatterySettings()
                        Setting.NOTIFICATIONS -> context.openNotificationSettings()
                        Setting.FULL_SCREEN -> context.openFullScreenIntentSettings()
                        Setting.TERMUX -> openSetup()
                    }
                }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Open") }
            }
        }
        if (!unmetOnly) CollapsibleSection("RedMagicOS 11 guidance") {
            Text("Lock Astra and Termux in Recents and allow Auto-Start in App Info.")
            WrapRow {
                TextButton(onClick = { context.openAppInfo() }) { Text("Astra App Info") }
                TextButton(onClick = { context.openAppInfo(TermuxCommandHelper.TERMUX_PACKAGE) }) { Text("Termux App Info") }
            }
        }
    }
}

@Composable
internal fun rememberWorkConfirmation(vm: AstraViewModel): (String, () -> Unit) -> Unit {
    var pending by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }
    pending?.let { (label, action) ->
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text("$label?") },
            text = { Text("This will interrupt active work.") },
            confirmButton = { TextButton({ pending = null; action() }) { Text(label) } },
            dismissButton = { TextButton({ pending = null }) { Text("Cancel") } },
        )
    }
    return { label, action ->
        if (vm.engineWorking()) pending = label to action else action()
    }
}
