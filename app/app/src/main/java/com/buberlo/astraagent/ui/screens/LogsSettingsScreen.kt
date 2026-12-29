package com.buberlo.astraagent.ui.screens

import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.compose.ui.platform.LocalContext
import com.buberlo.astraagent.service.AstraForegroundService
import com.buberlo.astraagent.viewmodel.DashboardUiState
import androidx.compose.foundation.BorderStroke
import com.buberlo.astraagent.ui.SettingsCategory
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.rememberCoroutineScope
import com.buberlo.astraagent.data.MemoryPage
import com.buberlo.astraagent.data.HttpError
import com.buberlo.astraagent.data.WorkspaceIndexStatus
import com.buberlo.astraagent.data.SemanticMemory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.material.icons.filled.VerticalAlignBottom
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import com.buberlo.astraagent.data.InferenceOffloadSettings
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.buberlo.astraagent.data.InferencePreset
import com.buberlo.astraagent.ui.initialHardwareSelection
import com.buberlo.astraagent.ui.theme.AstraPalette
import com.buberlo.astraagent.viewmodel.AstraViewModel
import com.buberlo.astraagent.viewmodel.LogSource

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material3.VerticalDivider
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.buberlo.astraagent.BuildConfig
import com.buberlo.astraagent.ui.BackgroundSurvivalChecklist

@Composable
fun LogsSettingsScreen(vm: AstraViewModel, checklist: BackgroundSurvivalChecklist, openSetup: () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        SettingsContent(vm, checklist, maxWidth >= 840.dp, openSetup)
    }
}

@Composable
private fun SettingsContent(vm: AstraViewModel, checklist: BackgroundSurvivalChecklist, wide: Boolean, openSetup: () -> Unit) {
    val confirmInterruption = rememberWorkConfirmation(vm)
    val logsState by vm.logs.collectAsState()
    val logListState = rememberLazyListState()

    var baseUrl by remember { mutableStateOf(vm.prefs.baseUrl) }
    var bearerToken by remember { mutableStateOf(vm.prefs.bearerToken) }
    var showToken by remember { mutableStateOf(false) }
    val dashboard by vm.dashboard.collectAsState()
    val llama = dashboard.llama
    val liveBackend = llama.backend.takeIf { dashboard.daemonReachable }
    val hardware = listOf("hexagon" to "Hexagon NPU", "vulkan" to "Vulkan GPU", "cpu" to "CPU")
    val activeBackend = liveBackend?.takeIf { id ->
        (llama.running || llama.healthy) && hardware.any { it.first == id }
    }
    var editedBackend by remember { mutableStateOf<String?>(null) }
    val backend = editedBackend ?: initialHardwareSelection(liveBackend, vm.prefs.defaultBackend)
    var modelPath by remember { mutableStateOf(vm.prefs.defaultModelPath) }
    var ctxSizeText by remember { mutableStateOf(vm.prefs.ctxSize.toString()) }
    var kvCache by remember { mutableStateOf(vm.prefs.kvCache) }
    var selectedPreset by remember {
        mutableStateOf(InferencePreset.fromId(vm.prefs.inferencePreset))
    }
    val savedOffload by vm.offloadSettings.collectAsState()
    val offloadNotice by vm.offloadNotice.collectAsState()
    // A non-null draft owns the form until save, even if a settings GET finishes mid-edit.
    var draft by remember { mutableStateOf<InferenceOffloadSettings?>(null) }
    var cacheDraft by remember { mutableStateOf<String?>(null) }
    val offload = draft ?: savedOffload
    val cacheText = if (offload.moeCacheFit) cacheDraft ?: offload.moeCacheHostMib?.toString().orEmpty() else ""
    val cacheMib = cacheText.toIntOrNull()?.takeIf { it > 0 }
    val currentOffload = offload.copy(moeCacheHostMib = cacheMib, plePath = savedOffload.plePath)
    val validCache = (cacheText.isBlank() || cacheMib != null) && currentOffload.hostCacheValid
    LaunchedEffect(dashboard.daemonReachable) {
        if (dashboard.daemonReachable) vm.refreshOffloadSettings()
    }
    var savedBanner by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(backend, modelPath, ctxSizeText, kvCache, selectedPreset, baseUrl, bearerToken, currentOffload, cacheText) {
        savedBanner = null
    }
    val category by vm.activeSettingsCategory.collectAsState()
    val speech by vm.speechSettings.collectAsState()
    val detail by vm.settingsDetailVisible.collectAsState()
    val showLogs = (wide || detail) && category == SettingsCategory.LIVE_LOGS
    BackHandler(!wide && detail) { vm.showSettingsList() }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) { vm.refreshStatus() }
    LifecycleResumeEffect(vm, showLogs) {
        if (showLogs) vm.startLogStream()
        onPauseOrDispose { if (showLogs) vm.stopLogStream() }
    }
    val updates by vm.appUpdate.collectAsState()
    val incognito by vm.defaultIncognito.collectAsState()
    var savedBackend by remember { mutableStateOf(initialHardwareSelection(liveBackend, vm.prefs.defaultBackend)) }
    LaunchedEffect(liveBackend) {
        if (liveBackend != null && liveBackend == editedBackend) editedBackend = null
        if (editedBackend == null) savedBackend = initialHardwareSelection(liveBackend, vm.prefs.defaultBackend)
    }
    val dirty = currentOffload != savedOffload || backend != savedBackend || selectedPreset.id != vm.prefs.inferencePreset ||
        ctxSizeText != vm.prefs.ctxSize.toString() || kvCache != vm.prefs.kvCache || modelPath != vm.prefs.defaultModelPath

    val filteredLines =
        remember(logsState.lines, logsState.filterText) {
            val q = logsState.filterText.trim()
            if (q.isEmpty()) {
                logsState.lines
            } else {
                logsState.lines.filter {
                    it.line.contains(q, ignoreCase = true) || it.source.contains(q, ignoreCase = true)
                }
            }
        }

    LaunchedEffect(filteredLines, logsState.autoScroll, showLogs, wide) {
        if (showLogs && logsState.autoScroll && filteredLines.isNotEmpty()) {
            logListState.scrollToItem(filteredLines.lastIndex)
        }
    }

    val logs: @Composable () -> Unit = {
        AstraCard {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        StatusDot(if (logsState.connected) AstraPalette.Emerald else AstraPalette.Crimson)
                        SectionTitle("Live Logs")
                    }
                }

                if (filteredLines.isNotEmpty()) {
                    logsState.error?.let { Text(it, color = AstraPalette.Crimson, style = MaterialTheme.typography.bodySmall) }
                }

                // Source filter chips: All / Daemon / llama-server
                Row(Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    LogSource.entries.forEach { src ->
                        FilterChip(
                            modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                            border = null,
                            selected = logsState.source == src,
                            onClick = { vm.setLogSource(src) },
                            label = { Text(src.label, fontSize = 12.sp) },
                            colors =
                                FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = AstraPalette.Cyan.copy(alpha = 0.14f),
                                    selectedLabelColor = AstraPalette.Cyan,
                                    containerColor = AstraPalette.SurfaceVariant,
                                    labelColor = AstraPalette.Secondary,
                                ),
                        )
                    }
                    IconToggleButton(modifier = Modifier.size(48.dp), checked = logsState.autoScroll, onCheckedChange = { vm.toggleLogAutoScroll() }) {
                        Icon(Icons.Default.VerticalAlignBottom, "Auto-scroll",
                            tint = if (logsState.autoScroll) AstraPalette.Cyan else AstraPalette.Secondary)
                    }
                    IconButton(
                        onClick = {
                            val text = filteredLines.joinToString("\n") { "[${it.source}] ${it.line}" }
                            vm.termuxBridge.copyToClipboard("astra-logs", text)
                        },
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(Icons.Default.ContentCopy, contentDescription = "Copy logs", modifier = Modifier.size(16.dp))
                    }
                    IconButton(
                        onClick = { vm.clearLogs() },
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(Icons.Default.DeleteSweep, contentDescription = "Clear logs", modifier = Modifier.size(16.dp))
                    }
                }

                OutlinedTextField(
                    value = logsState.filterText,
                    onValueChange = { vm.setLogFilter(it) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = { Text("Filter log lines…", color = AstraPalette.Secondary) },
                    shape = RoundedCornerShape(10.dp),
                    colors =
                        OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = AstraPalette.Cyan,
                            unfocusedBorderColor = AstraPalette.Outline,
                            focusedContainerColor = AstraPalette.SurfaceVariant,
                            unfocusedContainerColor = AstraPalette.SurfaceVariant,
                        ),
                )

                Surface(
                    color = AstraPalette.Background,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth().height(if (LocalWideLayout.current) 420.dp else 280.dp),
                ) {
                    if (filteredLines.isEmpty()) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text(
                                text = logsState.error ?: "Waiting for logs…",
                                style = MaterialTheme.typography.bodySmall,
                                color = AstraPalette.Secondary,
                            )
                        }
                    } else {
                        LazyColumn(
                            state = logListState,
                            modifier = Modifier.fillMaxSize().padding(8.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            items(filteredLines) { entry ->
                                val lineColor =
                                    when {
                                        entry.line.contains("ERROR", ignoreCase = true) ||
                                            entry.line.contains("Traceback", ignoreCase = true) -> AstraPalette.Crimson
                                        entry.line.contains("WARN", ignoreCase = true) -> AstraPalette.Amber
                                        entry.source == "llama" -> AstraPalette.Cyan
                                        else -> AstraPalette.Secondary
                                    }
                                Text(
                                    text = "[${entry.source}] ${entry.line}",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 12.sp,
                                    lineHeight = 18.sp,
                                    color = lineColor,
                                )
                            }
                        }
                    }
                }
            }
        }

    }

    fun save(restart: Boolean) {
        val ctx = (ctxSizeText.toIntOrNull() ?: 8192).coerceIn(512, 131072)
        ctxSizeText = ctx.toString()
        vm.saveSettingsAndRestart(baseUrl, bearerToken, backend, modelPath, ctx, kvCache, selectedPreset, restart, currentOffload)
        draft = null
        cacheDraft = null
        savedBackend = backend
        savedBanner = if (restart) "Settings saved. Restart requested." else "Saved without restarting."
    }

    val settings: @Composable () -> Unit = {
        if (category == SettingsCategory.AI_ENGINE) AstraCard {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SectionTitle("Context & performance")

                // Preset chips
                WrapRow {
                    InferencePreset.entries.forEach { preset ->
                        FilterChip(
                            modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                            border = null,
                            selected = selectedPreset == preset,
                            onClick = {
                                selectedPreset = preset
                                if (preset != InferencePreset.CUSTOM) {
                                    ctxSizeText = preset.ctxSize.toString()
                                    kvCache = preset.kvCache
                                }
                            },
                            label = { Text(preset.label, fontSize = 12.sp) },
                            colors =
                                FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = AstraPalette.Cyan.copy(alpha = 0.14f),
                                    selectedLabelColor = AstraPalette.Cyan,
                                    containerColor = AstraPalette.SurfaceVariant,
                                    labelColor = AstraPalette.Secondary,
                                ),
                        )
                    }
                }

                Text(
                    when (selectedPreset) {
                        InferencePreset.FAST -> "Shorter context for quick tasks."
                        InferencePreset.BALANCED -> "Everyday chats and coding tasks."
                        InferencePreset.LONG_CTX -> "More room for long conversations and files."
                        InferencePreset.CUSTOM -> "Adjust context and cache in Advanced."
                    },
                    style = MaterialTheme.typography.bodySmall, color = AstraPalette.Secondary,
                )
                Text("Hardware", style = MaterialTheme.typography.labelSmall, color = AstraPalette.Secondary)
                WrapRow {
                    hardware.forEach { (id, label) ->
                        FilterChip(
                            modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                            border = null,
                            selected = backend == id,
                            onClick = { editedBackend = id },
                            label = { Text(if (id == activeBackend) "$label · Active" else label, fontSize = 12.sp) },
                            colors =
                                FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = AstraPalette.Cyan.copy(alpha = 0.14f),
                                    selectedLabelColor = AstraPalette.Cyan,
                                    containerColor = AstraPalette.SurfaceVariant,
                                    labelColor = AstraPalette.Secondary,
                                ),
                        )
                    }
                }

                if (editedBackend != null && activeBackend != null && backend != activeBackend) {
                    Text("Selected ${backendDisplayLabel(backend)}. Tap Apply & Restart to switch.",
                        style = MaterialTheme.typography.bodySmall, color = AstraPalette.Secondary)
                }
                SectionTitle("SSD / MoE Offload")
                Text("Auto uses the model’s recommended offload mode.", style = MaterialTheme.typography.bodySmall,
                    color = AstraPalette.Secondary)
                WrapRow {
                    listOf("Auto", "On", "Off").forEach { label ->
                        FilterChip(
                            selected = offload.ssdOffloadMode == label.lowercase(),
                            onClick = { draft = offload.copy(ssdOffloadMode = label.lowercase()) },
                            label = { Text(label) },
                        )
                    }
                }
                OffloadToggle("MoE Cache Fit", "--moe-cache-fit", offload.moeCacheFit) {
                    draft = currentOffload.copy(moeCacheFit = it)
                    if (!it) cacheDraft = ""
                }
                OffloadToggle("Lazy Loading", "--lazy-mode", offload.lazyMode) {
                    draft = offload.copy(lazyMode = it)
                }
                OutlinedTextField(
                    value = cacheText,
                    onValueChange = { draft = offload; cacheDraft = it },
                    enabled = offload.moeCacheFit,
                    label = { Text("Host Expert Cache (MiB)") },
                    placeholder = { Text("Auto") },
                    supportingText = {
                        Text(when {
                            !offload.moeCacheFit -> "Requires MoE Cache Fit"
                            validCache -> "Leave blank for Auto · --moe-cache-host-mib"
                            else -> "Enter a positive whole number or clear for Auto."
                        })
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    isError = !validCache,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                offloadNotice?.let { Text(it, color = AstraPalette.Amber) }
                OutlinedButton(onClick = { save(false) }, enabled = validCache && dirty && !dashboard.busy,
                    modifier = Modifier.fillMaxWidth()) { Text("Save without restarting") }
                Button(onClick = { confirmInterruption("Apply & Restart") { save(true) } }, enabled = validCache && dirty && !dashboard.busy && dashboard.daemonReachable,
                    modifier = Modifier.fillMaxWidth()) { Text("Apply & Restart") }
                if (!dashboard.daemonReachable) {
                    Text("Engine offline. Settings can be saved locally.", color = AstraPalette.Secondary)
                }
                savedBanner?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = AstraPalette.Secondary) }
            }
        }
        if (category == SettingsCategory.SPEECH) SpeechSettingsPanel(vm, speech)
        if (category == SettingsCategory.MEMORY_PRIVACY) MemoryManager(vm, Modifier)
        if (category == SettingsCategory.REMOTE_ACCESS) RemoteAccessCard(vm, Modifier)
        if (category == SettingsCategory.POWER_24_7) AstraCard {
            Column {
                SectionTitle("Power & Background")
                BackgroundToggles(dashboard, vm)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Keep screen awake during tasks", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    Switch(checked = dashboard.keepScreenAwake, onCheckedChange = vm::setKeepScreenAwake)
                }
                SurvivalChecklist(checklist, openSetup)
                BackgroundServiceControls(dashboard, vm)
            }
        }
        if (category == SettingsCategory.UPDATES_ABOUT) AstraCard {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SectionTitle("Updates & About")
                DaemonSyncCard(vm)
                AppUpdateCard(vm)
            }
        }
        if (category == SettingsCategory.ADVANCED) AstraCard {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SectionTitle("Advanced")
                // Context Size & KV Cache Quantization
                OutlinedTextField(
                    value = ctxSizeText,
                    onValueChange = { value ->
                        ctxSizeText = value.filter { it.isDigit() }
                        selectedPreset =
                            InferencePreset.detect(ctxSizeText.toIntOrNull() ?: 8192, kvCache)
                    },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("Context Size (tokens)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    shape = RoundedCornerShape(10.dp),
                )

                Text(
                    "KV Cache Quantization",
                    style = MaterialTheme.typography.labelSmall,
                    color = AstraPalette.Secondary,
                )
                WrapRow {
                    listOf("q8_0", "q4_0", "f16").forEach { kv ->
                        FilterChip(
                            modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                            border = null,
                            selected = kvCache == kv,
                            onClick = {
                                kvCache = kv
                                selectedPreset =
                                    InferencePreset.detect(ctxSizeText.toIntOrNull() ?: 8192, kv)
                            },
                            label = { Text(kv.uppercase(), fontSize = 12.sp) },
                            colors =
                                FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = AstraPalette.Cyan.copy(alpha = 0.14f),
                                    selectedLabelColor = AstraPalette.Cyan,
                                    containerColor = AstraPalette.SurfaceVariant,
                                    labelColor = AstraPalette.Secondary,
                                ),
                        )
                    }
                }

                OutlinedTextField(
                    value = modelPath,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                    onValueChange = { modelPath = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("Default GGUF Model Path") },
                    shape = RoundedCornerShape(10.dp),
                )

                SectionTitle("Daemon connection")
                Text("Use the local daemon token here. Remote Access has a separate token.", color = AstraPalette.Secondary)

                OutlinedTextField(
                    value = baseUrl,
                    onValueChange = {
                        baseUrl = it
                        vm.prefs.baseUrl = it
                    },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("Daemon URL") },
                    shape = RoundedCornerShape(10.dp),
                )

                OutlinedTextField(
                    value = bearerToken,
                    onValueChange = {
                        bearerToken = it
                        vm.prefs.bearerToken = it
                    },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("Local daemon bearer token (optional)") },
                    visualTransformation =
                        if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showToken = !showToken }) {
                            Icon(
                                if (showToken) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                contentDescription = "Toggle token visibility",
                            )
                        }
                    },
                    shape = RoundedCornerShape(10.dp),
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    OutlinedButton(
                        onClick = { vm.testDaemonConnection() },
                        enabled = !logsState.testingConnection,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, AstraPalette.Outline),
                    ) {
                        if (logsState.testingConnection) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                                color = AstraPalette.Primary,
                            )
                            Spacer(Modifier.width(6.dp))
                        }
                        Text("Test Connection")
                    }
                    logsState.connectionTestResult?.let { res ->
                        Text(
                            text = res,
                            style = MaterialTheme.typography.labelSmall,
                            color =
                                if (res.startsWith("Connected")) {
                                    AstraPalette.Emerald
                                } else {
                                    AstraPalette.Crimson
                                },
                        )
                    }
                }
                OutlinedButton(onClick = { save(false) }, enabled = validCache) { Text("Save without restarting") }
                savedBanner?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = AstraPalette.Secondary) }
                DaemonSyncCard(vm, manual = true)
            }
        }
    }

    val titles = mapOf(
        SettingsCategory.AI_ENGINE to "AI Engine",
        SettingsCategory.SPEECH to "Voice & Speech",
        SettingsCategory.MEMORY_PRIVACY to "Memory & Privacy",
        SettingsCategory.REMOTE_ACCESS to "Remote Access",
        SettingsCategory.POWER_24_7 to "Power & 24/7",
        SettingsCategory.UPDATES_ABOUT to "Updates & About",
        SettingsCategory.LIVE_LOGS to "Live Logs",
        SettingsCategory.ADVANCED to "Advanced",
    )
    val remote = dashboard.remoteInfo?.takeIf { dashboard.daemonReachable }
    Row(Modifier.fillMaxSize()) {
        if (wide || !detail) {
            Column((if (wide) Modifier.width(260.dp) else Modifier.fillMaxWidth())
                .verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Settings", Modifier.padding(12.dp), style = MaterialTheme.typography.titleLarge)
                titles.forEach { (section, title) ->
                    val subtitle = when (section) {
                        SettingsCategory.AI_ENGINE -> "${selectedPreset.label} · ${backendDisplayLabel(backend)}"
                        SettingsCategory.SPEECH -> if (speech.enabled) speech.model.label else "Read replies aloud · Off"
                        SettingsCategory.MEMORY_PRIVACY -> if (incognito) "Incognito by default" else "Memory enabled by default"
                        SettingsCategory.REMOTE_ACCESS -> when {
                            remote == null -> "Unavailable"
                            !remote.enabled -> "Off"
                            remote.urls.isNotEmpty() -> "On · LAN"
                            remote.tailscaleUrls.isNotEmpty() -> "On · Tailscale"
                            else -> "On · No address"
                        }
                        SettingsCategory.POWER_24_7 -> if (checklist.allReady) "Protection OK" else checklist.summary
                        SettingsCategory.UPDATES_ABOUT -> "v${BuildConfig.VERSION_NAME}" + when {
                            updates.updateAvailable -> " · Update available"
                            updates.checking -> " · Checking…"
                            updates.latestVersion != null -> " · Latest"
                            else -> ""
                        }
                        SettingsCategory.LIVE_LOGS -> "${logsState.source.label} · ${logsState.lines.size} lines"
                        SettingsCategory.ADVANCED -> "$ctxSizeText tokens · ${kvCache.uppercase()}"
                    }
                    NavigationDrawerItem(label = {
                        Column {
                            Text(title)
                            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = AstraPalette.Secondary, maxLines = 1)
                        }
                    }, selected = wide && category == section, onClick = { vm.selectSettingsCategory(section) })
                }
            }
        }
        if (wide) VerticalDivider(color = AstraPalette.Hairline)
        if (wide || detail) androidx.compose.runtime.key(category) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (!wide) TextButton(vm::showSettingsList, Modifier.heightIn(min = 48.dp)) { Text("‹ Back to Settings") }
                if (showLogs) logs() else settings()
            }
        }
    }
}

@Composable
private fun WorkspaceIndexRow(vm: AstraViewModel) {
    var status by remember { mutableStateOf<WorkspaceIndexStatus?>(null) }
    var pending by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    fun change(enabled: Boolean? = null) {
        pending = true
        scope.launch {
            try {
                status = vm.workspaceIndex(enabled, reindex = enabled == null)
                failure = null
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                failure = e.message ?: "Could not update workspace index"
            } finally {
                pending = false
            }
        }
    }

    LaunchedEffect(pending) {
        if (pending) return@LaunchedEffect
        if (failure != null) delay(3_000L)
        while (true) {
            try {
                status = vm.workspaceIndex()
                failure = null
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (e is HttpError && e.code == 404) {
                    status = null
                    return@LaunchedEffect
                }
                delay(5_000L)
                continue
            }
            delay(if (status?.state == "indexing") 1_000L else 15_000L)
        }
    }

    val current = status ?: return
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Workspace index")
            val last = current.lastIndexed?.let {
                java.text.DateFormat.getDateTimeInstance().format(java.util.Date(it * 1000L))
            } ?: "Never"
            val details = if (current.enabled) {
                "${current.files} files · ${current.chunks} chunks · ${current.embedded} embedded\n" +
                    "Last indexed: $last"
            } else "Index workspace text for agent search"
            Text(details, color = AstraPalette.Secondary, style = MaterialTheme.typography.bodySmall)
            (failure ?: current.error)?.let {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
        }
        Switch(checked = current.enabled, enabled = !pending, onCheckedChange = { change(it) })
    }
    if (current.enabled) {
        TextButton(enabled = !pending && current.state != "indexing", onClick = { change() }) {
            Text(if (current.state == "indexing") "Indexing…" else "Reindex")
        }
    }
}

@Composable
private fun SemanticMemoryRow(vm: AstraViewModel, onChange: () -> Unit) {
    var status by remember { mutableStateOf<SemanticMemory?>(null) }
    var pending by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    var generation by remember { mutableStateOf(0) }
    val scope = rememberCoroutineScope()

    fun apply(next: SemanticMemory) {
        val before = status
        status = next
        if (before != null && (before.enabled != next.enabled || (before.busy && !next.busy))) onChange()
    }

    fun update(block: suspend () -> SemanticMemory) {
        pending = true
        generation++
        failure = null
        scope.launch {
            try {
                apply(block())
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                failure = e.message ?: "Could not change semantic search"
            } finally {
                pending = false
            }
        }
    }

    val busy = status?.busy == true
    LaunchedEffect(busy, pending) {
        if (pending) return@LaunchedEffect
        var attempts = 0
        while (true) {
            val seen = generation
            try {
                val next = vm.semanticMemory()
                attempts = 0
                if (seen == generation) apply(next)
                if (!next.busy) return@LaunchedEffect
                delay(1_000L)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                // Give up quietly when the daemon is unreachable or predates this feature.
                                if (++attempts >= 4 && !busy) return@LaunchedEffect
                delay(2_000L)
            }
        }
    }

    val current = status ?: return
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Semantic search")
            Text(failure ?: current.label, color = AstraPalette.Secondary, style = MaterialTheme.typography.bodySmall)
        }
        Switch(checked = current.enabled || current.state == "downloading", enabled = !pending,
            onCheckedChange = { on -> update { vm.setSemanticMemory(on) } })
    }
    if (current.installed && !current.enabled && !current.busy) {
        TextButton(enabled = !pending, onClick = { update { vm.removeSemanticMemory() } }) {
            Text("Remove embedding model")
        }
    }
}

@Composable
private fun MemoryManager(vm: AstraViewModel, modifier: Modifier) {
    var expanded by rememberSaveable { mutableStateOf(true) }
    var adding by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var page by remember { mutableStateOf<MemoryPage?>(null) }
    var limit by remember(query) { mutableStateOf(50) }
    var refresh by remember { mutableStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    fun change(block: suspend () -> Unit) {
        busy = true
        error = null
        scope.launch {
            try {
                block()
                refresh++
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                error = e.message ?: "Could not update memory"
            } finally {
                busy = false
            }
        }
    }

    AstraCard(modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { SectionTitle("Personal memory") }
                TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Close" else "Manage") }
            }
            val defaultIncognito by vm.defaultIncognito.collectAsState()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Default to Incognito", Modifier.weight(1f))
                Switch(checked = defaultIncognito, onCheckedChange = vm::setDefaultIncognito)
            }
            WorkspaceIndexRow(vm)
            SemanticMemoryRow(vm) { refresh++ }
            if (expanded) {
                LaunchedEffect(query, refresh, limit) {
                    page = null
                    error = null
                    if (query.isNotEmpty()) delay(250)
                    try {
                        page = vm.listMemories(query, limit)
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        error = e.message ?: "Could not load memories"
                    }
                }
                OutlinedTextField(
                    value = query, onValueChange = { query = it }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(), label = { Text("Search memories") },
                )
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    val count = page?.let { "${it.items.size} of ${it.total}" } ?: ""
                    Text(count, Modifier.weight(1f), color = AstraPalette.Secondary)
                    Button(onClick = { adding = true }, enabled = !busy) { Text("Add memory") }
                }
                error?.let { Text(it, color = AstraPalette.Crimson) }
                page?.let { result ->
                    if (result.items.isEmpty()) Text("No memories found")
                    LazyColumn(Modifier.heightIn(max = 320.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(result.items, key = { it.id }) { memory ->
                            Row(Modifier.fillMaxWidth()) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Surface(shape = RoundedCornerShape(8.dp), color = AstraPalette.SurfaceVariant) {
                                        Text(memory.category, Modifier.padding(6.dp), color = AstraPalette.Cyan,
                                            style = MaterialTheme.typography.labelSmall)
                                    }
                                    Text(memory.content)
                                    if (memory.tags.isNotBlank()) {
                                        Text(memory.tags, color = AstraPalette.Secondary, style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                                IconButton(enabled = !busy, onClick = { change { vm.deleteMemory(memory.id) } }) {
                                    Icon(Icons.Default.Delete, "Delete memory")
                                }
                            }
                        }
                        if (result.items.size < result.total && limit < 500) {
                            item { TextButton(onClick = { limit += 50 }) { Text("Show more") } }
                        }
                    }
                }
            }
        }
    }
    if (adding) {
        var content by remember { mutableStateOf("") }
        var tags by remember { mutableStateOf("") }
        var category by remember { mutableStateOf("fact") }
        var saveError by remember { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = { if (!busy) adding = false },
            title = { Text("Add memory") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(content, { content = it }, label = { Text("Memory (up to 500 characters)") }, maxLines = 5)
                    WrapRow {
                        listOf("fact", "preference", "project", "note").forEach { value ->
                            FilterChip(category == value, { category = value }, label = { Text(value) })
                        }
                    }
                    OutlinedTextField(tags, { tags = it }, label = { Text("Tags (optional, comma-separated)") })
                    saveError?.let { Text(it, color = AstraPalette.Crimson) }
                }
            },
            confirmButton = {
                Button(
                    enabled = !busy && content.isNotBlank() && content.trim().length <= 500 && tags.length <= 500,
                    onClick = {
                        busy = true
                        saveError = null
                        scope.launch {
                            try {
                                vm.saveMemory(content, category, tags)
                                query = ""
                                adding = false
                                refresh++
                            } catch (e: Exception) {
                                if (e is CancellationException) throw e
                                saveError = e.message ?: "Could not save memory"
                            } finally {
                                busy = false
                            }
                        }
                    },
                ) { Text("Save") }
            },
            dismissButton = { TextButton(enabled = !busy, onClick = { adding = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun RemoteAccessCard(vm: AstraViewModel, modifier: Modifier) {
    val state by vm.dashboard.collectAsState()
    val info = state.remoteInfo
    val ready = state.daemonReachable && !state.remoteBusy
    var visible by remember(info?.token) { mutableStateOf(false) }
    AstraCard(modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SectionTitle("Remote Web Access")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Remote Web UI & LAN Server", Modifier.weight(1f))
                Switch(
                    checked = info?.enabled == true,
                    onCheckedChange = vm::toggleRemoteAccess,
                    enabled = ready && info != null,
                )
            }
            Text("HTTP is unencrypted. Use only on trusted networks.", style = MaterialTheme.typography.bodySmall)
            state.remoteError?.let { Text(it, color = AstraPalette.Crimson) }
            if (info != null) {
                if (info.enabled) {
                    if (info.urls.isEmpty() && info.tailscaleUrls.isEmpty()) Text("No network address detected")
                    listOf("LAN" to info.urls, "Tailscale" to info.tailscaleUrls).forEach { (label, urls) ->
                        urls.forEach { url ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(label, style = MaterialTheme.typography.labelSmall)
                                    Text(url, color = AstraPalette.Cyan, fontFamily = FontFamily.Monospace)
                                }
                                IconButton(onClick = { vm.termuxBridge.copyToClipboard(label, url) }) {
                                    Icon(Icons.Default.ContentCopy, "Copy $label URL")
                                }
                            }
                        }
                    }
                }
                if (info.token.isNotEmpty()) {
                    Text("Access Token", style = MaterialTheme.typography.labelMedium)
                    Text(info.displayedToken(visible), fontFamily = FontFamily.Monospace)
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        TextButton(onClick = { visible = !visible }) { Text(if (visible) "Hide" else "Show") }
                        TextButton(onClick = { vm.termuxBridge.copyToClipboard("Access Token", info.token) }) {
                            Text("Copy")
                        }
                        TextButton(onClick = vm::rotateRemoteToken, enabled = ready) { Text("Rotate") }
                    }
                }
            }
            Text("The OpenAI-compatible /v1 API uses the same token.", color = AstraPalette.Secondary,
                style = MaterialTheme.typography.bodySmall)
        }
    }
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
internal fun BackgroundServiceControls(state: DashboardUiState, vm: AstraViewModel) {
    val context = LocalContext.current
    var confirmStop by remember { mutableStateOf(false) }
    OutlinedButton(onClick = {
        val intent = Intent(context, AstraForegroundService::class.java)
        if (state.appServiceRunning) context.stopService(intent)
        else ContextCompat.startForegroundService(context, intent)
    }, modifier = Modifier.fillMaxWidth()) {
        Text(if (state.appServiceRunning) "Stop foreground service" else "Start foreground service")
    }
    TextButton(onClick = { confirmStop = true }, enabled = state.daemonReachable && !state.busy) { Text("Stop all") }
    if (confirmStop) AlertDialog(
        onDismissRequest = { confirmStop = false },
        title = { Text("Stop all engines?") },
        text = { Text("Running tasks may be interrupted. Restart the background engine in Setup.") },
        confirmButton = { TextButton({ confirmStop = false; vm.stopAll() }) { Text("Stop all") } },
        dismissButton = { TextButton({ confirmStop = false }) { Text("Cancel") } },
    )
}

@Composable
private fun OffloadToggle(label: String, flag: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.titleSmall)
            Text(flag, style = MaterialTheme.typography.bodySmall, color = AstraPalette.Secondary)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
