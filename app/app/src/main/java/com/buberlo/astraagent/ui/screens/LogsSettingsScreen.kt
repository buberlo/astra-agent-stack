package com.buberlo.astraagent.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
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
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun LogsSettingsScreen(vm: AstraViewModel) {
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
    LaunchedEffect(liveBackend) {
        if (liveBackend != null && liveBackend == editedBackend) editedBackend = null
    }
    var modelPath by remember { mutableStateOf(vm.prefs.defaultModelPath) }
    var ctxSizeText by remember { mutableStateOf(vm.prefs.ctxSize.toString()) }
    var kvCache by remember { mutableStateOf(vm.prefs.kvCache) }
    var selectedPreset by remember {
        mutableStateOf(InferencePreset.fromId(vm.prefs.inferencePreset))
    }
    var savedBanner by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(backend, modelPath, ctxSizeText, kvCache, selectedPreset, baseUrl, bearerToken) {
        savedBanner = null
    }
    val wide = LocalWideLayout.current
    var showLogs by rememberSaveable { mutableStateOf(false) }
    val category by vm.activeSettingsCategory.collectAsState()
    val target = remember { BringIntoViewRequester() }
    fun anchor(section: SettingsCategory) =
        if (!wide && category == section) Modifier.bringIntoViewRequester(target) else Modifier
    LaunchedEffect(category) {
        showLogs = category == SettingsCategory.LIVE_LOGS
        if (!wide) {
            androidx.compose.runtime.withFrameNanos { }
            target.bringIntoView()
        }
    }
    DisposableEffect(vm, wide, showLogs) {
        if (showLogs) vm.startLogStream()
        onDispose { vm.stopLogStream() }
    }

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
        AstraCard(anchor(SettingsCategory.LIVE_LOGS)) {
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
                    IconToggleButton(checked = logsState.autoScroll, onCheckedChange = { vm.toggleLogAutoScroll() }) {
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
        vm.saveSettingsAndRestart(baseUrl, bearerToken, backend, modelPath, ctx, kvCache, selectedPreset, restart)
        savedBanner = if (restart) "Settings saved. Restart requested." else "Saved without restarting."
    }

    val settings: @Composable () -> Unit = {
        if (!wide || category == SettingsCategory.AI_ENGINE) AstraCard(anchor(SettingsCategory.AI_ENGINE)) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SectionTitle("AI Engine & Performance")

                // Preset chips
                WrapRow {
                    InferencePreset.entries.forEach { preset ->
                        FilterChip(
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
                Button(onClick = { save(true) }, enabled = !dashboard.busy && dashboard.daemonReachable,
                    modifier = Modifier.fillMaxWidth()) { Text("Apply & Restart") }
                if (!dashboard.daemonReachable) {
                    Text("Engine offline. Save without restarting in Advanced.", color = AstraPalette.Secondary)
                }
                savedBanner?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = AstraPalette.Secondary) }
            }
        }
        if (!wide || category == SettingsCategory.MEMORY_PRIVACY) MemoryManager(vm, anchor(SettingsCategory.MEMORY_PRIVACY))
        if (!wide || category == SettingsCategory.REMOTE_ACCESS) RemoteAccessCard(vm, anchor(SettingsCategory.REMOTE_ACCESS))
        if (!wide || category == SettingsCategory.POWER_24_7) AstraCard(anchor(SettingsCategory.POWER_24_7)) {
            Column {
                SectionTitle("Power & Background")
                BackgroundToggles(dashboard, vm)
            }
        }
        if (!wide || category == SettingsCategory.UPDATES_ABOUT) AstraCard(anchor(SettingsCategory.UPDATES_ABOUT)) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SectionTitle("Updates & About")
                DaemonSyncCard(vm)
                AppUpdateCard(vm)
            }
        }
        if (!wide || category == SettingsCategory.ADVANCED) AstraCard(anchor(SettingsCategory.ADVANCED)) {
            CollapsibleSection(
                "Advanced", "Context, model, connection and daemon sources",
                initiallyExpanded = category == SettingsCategory.ADVANCED,
            ) {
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
                    label = { Text("Bearer Token (optional)") },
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
                OutlinedButton(onClick = { save(false) }) { Text("Save without restarting") }
                savedBanner?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = AstraPalette.Secondary) }
                DaemonSyncCard(vm, manual = true)
            }
        }
    }

    if (wide) {
        Row(Modifier.fillMaxSize().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.width(232.dp).verticalScroll(rememberScrollState()).padding(vertical = 16.dp)) {
                SettingsCategory.entries.forEach { section ->
                    val title = when (section) {
                        SettingsCategory.AI_ENGINE -> "AI Engine"
                        SettingsCategory.MEMORY_PRIVACY -> "Memory & Privacy"
                        SettingsCategory.REMOTE_ACCESS -> "Remote Access"
                        SettingsCategory.POWER_24_7 -> "Power & 24/7"
                        SettingsCategory.UPDATES_ABOUT -> "Updates & About"
                        SettingsCategory.LIVE_LOGS -> "Live Logs"
                        SettingsCategory.ADVANCED -> "Advanced"
                    }
                    NavigationDrawerItem(label = { Text(title) }, selected = category == section,
                        onClick = { vm.selectSettingsCategory(section) })
                }
            }
            androidx.compose.runtime.key(category) {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 16.dp)) {
                    if (category == SettingsCategory.LIVE_LOGS) logs() else settings()
                }
            }
        }
    } else {
        val settingsScroll = rememberScrollState()
        val logsScroll = rememberScrollState()
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                listOf("Settings", "Logs").forEachIndexed { index, label ->
                    SegmentedButton(
                        selected = showLogs == (index == 1),
                        onClick = { showLogs = index == 1 },
                        shape = SegmentedButtonDefaults.itemShape(index, 2),
                    ) { Text(label) }
                }
            }
            Column(
                Modifier.weight(1f).verticalScroll(if (showLogs) logsScroll else settingsScroll).padding(vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                if (showLogs) logs() else settings()
            }
        }
    }
}

@Composable
private fun MemoryManager(vm: AstraViewModel, modifier: Modifier) {
    var expanded by rememberSaveable { mutableStateOf(false) }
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
