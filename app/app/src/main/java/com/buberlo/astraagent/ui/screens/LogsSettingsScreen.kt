package com.buberlo.astraagent.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.buberlo.astraagent.data.InferencePreset
import com.buberlo.astraagent.ui.theme.AstraPalette
import com.buberlo.astraagent.viewmodel.AstraViewModel
import com.buberlo.astraagent.viewmodel.LogSource

@Composable
fun LogsSettingsScreen(vm: AstraViewModel) {
    val logsState by vm.logs.collectAsState()
    val logListState = rememberLazyListState()

    var baseUrl by remember { mutableStateOf(vm.prefs.baseUrl) }
    var bearerToken by remember { mutableStateOf(vm.prefs.bearerToken) }
    var showToken by remember { mutableStateOf(false) }
    var backend by remember { mutableStateOf(vm.prefs.defaultBackend) }
    var modelPath by remember { mutableStateOf(vm.prefs.defaultModelPath) }
    var ctxSizeText by remember { mutableStateOf(vm.prefs.ctxSize.toString()) }
    var kvCache by remember { mutableStateOf(vm.prefs.kvCache) }
    var selectedPreset by remember {
        mutableStateOf(InferencePreset.fromId(vm.prefs.inferencePreset))
    }
    var savedBanner by remember { mutableStateOf<String?>(null) }

    DisposableEffect(Unit) {
        vm.startLogStream()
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

    LaunchedEffect(filteredLines.size, logsState.autoScroll) {
        if (logsState.autoScroll && filteredLines.isNotEmpty()) {
            logListState.scrollToItem(filteredLines.lastIndex)
        }
    }

    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .background(AstraPalette.Background)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            "LOGS & SETTINGS",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.sp,
        )

        // Live SSE Log Terminal Card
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
                        Box(
                            modifier =
                                Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(if (logsState.connected) AstraPalette.Emerald else AstraPalette.Crimson),
                        )
                        Text(
                            "LIVE SSE LOGS",
                            style = MaterialTheme.typography.labelMedium,
                            fontFamily = FontFamily.Monospace,
                            color = AstraPalette.Cyan,
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "Auto-scroll",
                            style = MaterialTheme.typography.labelSmall,
                            color = AstraPalette.Secondary,
                        )
                        Spacer(Modifier.width(4.dp))
                        Switch(
                            checked = logsState.autoScroll,
                            onCheckedChange = { vm.toggleLogAutoScroll() },
                        )
                    }
                }

                // Source filter chips: All / Daemon / llama-server
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LogSource.entries.forEach { src ->
                        FilterChip(
                            selected = logsState.source == src,
                            onClick = { vm.setLogSource(src) },
                            label = { Text(src.label, fontSize = 12.sp) },
                            colors =
                                FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = AstraPalette.Primary,
                                    selectedLabelColor = AstraPalette.OnPrimary,
                                    containerColor = AstraPalette.SurfaceVariant,
                                    labelColor = AstraPalette.Secondary,
                                ),
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    IconButton(
                        onClick = {
                            val text = filteredLines.joinToString("\n") { "[${it.source}] ${it.line}" }
                            vm.termuxBridge.copyToClipboard("astra-logs", text)
                        },
                        modifier = Modifier.size(32.dp),
                    ) {
                        Icon(Icons.Default.ContentCopy, contentDescription = "Copy logs", modifier = Modifier.size(16.dp))
                    }
                    IconButton(
                        onClick = { vm.clearLogs() },
                        modifier = Modifier.size(32.dp),
                    ) {
                        Icon(Icons.Default.DeleteSweep, contentDescription = "Clear logs", modifier = Modifier.size(16.dp))
                    }
                }

                OutlinedTextField(
                    value = logsState.filterText,
                    onValueChange = { vm.setLogFilter(it) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = { Text("Filter log lines…", color = AstraPalette.Muted) },
                    shape = RoundedCornerShape(10.dp),
                    colors =
                        OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = AstraPalette.Primary,
                            unfocusedBorderColor = AstraPalette.Outline,
                            focusedContainerColor = AstraPalette.SurfaceVariant,
                            unfocusedContainerColor = AstraPalette.SurfaceVariant,
                        ),
                )

                Surface(
                    color = AstraPalette.Background,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, AstraPalette.Outline),
                    modifier = Modifier.fillMaxWidth().height(230.dp),
                ) {
                    if (filteredLines.isEmpty()) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text(
                                text = logsState.error ?: "Waiting for SSE log stream…",
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = AstraPalette.Muted,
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
                                    fontSize = 11.sp,
                                    lineHeight = 15.sp,
                                    color = lineColor,
                                )
                            }
                        }
                    }
                }
            }
        }

        // Daemon Connection Settings Card
        AstraCard {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "DAEMON CONNECTION",
                    style = MaterialTheme.typography.labelMedium,
                    fontFamily = FontFamily.Monospace,
                    color = AstraPalette.Cyan,
                )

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
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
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
                            fontFamily = FontFamily.Monospace,
                            color =
                                if (res.startsWith("Connected")) {
                                    AstraPalette.Emerald
                                } else {
                                    AstraPalette.Crimson
                                },
                        )
                    }
                }
            }
        }

        // Inference Presets & Engine Settings Card
        AstraCard {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "INFERENCE PRESETS",
                    style = MaterialTheme.typography.labelMedium,
                    fontFamily = FontFamily.Monospace,
                    color = AstraPalette.Cyan,
                )

                // Preset chips
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    InferencePreset.entries.forEach { preset ->
                        FilterChip(
                            selected = selectedPreset == preset,
                            onClick = {
                                selectedPreset = preset
                                if (preset != InferencePreset.CUSTOM) {
                                    ctxSizeText = preset.ctxSize.toString()
                                    kvCache = preset.kvCache
                                }
                            },
                            label = { Text(preset.label, fontSize = 11.sp) },
                            colors =
                                FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = AstraPalette.Primary,
                                    selectedLabelColor = AstraPalette.OnPrimary,
                                    containerColor = AstraPalette.SurfaceVariant,
                                    labelColor = AstraPalette.Secondary,
                                ),
                        )
                    }
                }

                // Backend chips: hexagon / vulkan / cpu
                Text("Backend", style = MaterialTheme.typography.labelSmall, color = AstraPalette.Secondary)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf("hexagon" to "Hexagon v79", "vulkan" to "Vulkan", "cpu" to "CPU").forEach { (id, label) ->
                        FilterChip(
                            selected = backend == id,
                            onClick = { backend = id },
                            label = { Text(label, fontSize = 12.sp) },
                            colors =
                                FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = AstraPalette.Cyan,
                                    selectedLabelColor = AstraPalette.OnPrimary,
                                    containerColor = AstraPalette.SurfaceVariant,
                                    labelColor = AstraPalette.Secondary,
                                ),
                        )
                    }
                }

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
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf("q8_0", "q4_0", "f16").forEach { kv ->
                        FilterChip(
                            selected = kvCache == kv,
                            onClick = {
                                kvCache = kv
                                selectedPreset =
                                    InferencePreset.detect(ctxSizeText.toIntOrNull() ?: 8192, kv)
                            },
                            label = { Text(kv.uppercase(), fontFamily = FontFamily.Monospace, fontSize = 12.sp) },
                            colors =
                                FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = AstraPalette.Primary,
                                    selectedLabelColor = AstraPalette.OnPrimary,
                                    containerColor = AstraPalette.SurfaceVariant,
                                    labelColor = AstraPalette.Secondary,
                                ),
                        )
                    }
                }

                OutlinedTextField(
                    value = modelPath,
                    onValueChange = { modelPath = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("Default GGUF Model Path") },
                    shape = RoundedCornerShape(10.dp),
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = {
                            val parsedCtx = (ctxSizeText.toIntOrNull() ?: 8192).coerceIn(512, 131072)
                            ctxSizeText = parsedCtx.toString()
                            vm.saveSettingsAndRestart(
                                baseUrl = baseUrl,
                                bearerToken = bearerToken,
                                backend = backend,
                                modelPath = modelPath,
                                ctxSize = parsedCtx,
                                kvCache = kvCache,
                                preset = selectedPreset,
                                restart = false,
                            )
                            savedBanner = "Settings saved."
                        },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, AstraPalette.Outline),
                    ) {
                        Text("Save")
                    }
                    Button(
                        onClick = {
                            val parsedCtx = (ctxSizeText.toIntOrNull() ?: 8192).coerceIn(512, 131072)
                            ctxSizeText = parsedCtx.toString()
                            vm.saveSettingsAndRestart(
                                baseUrl = baseUrl,
                                bearerToken = bearerToken,
                                backend = backend,
                                modelPath = modelPath,
                                ctxSize = parsedCtx,
                                kvCache = kvCache,
                                preset = selectedPreset,
                                restart = true,
                            )
                            savedBanner = "Saved & restarting llama-server…"
                        },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                        colors =
                            ButtonDefaults.buttonColors(
                                containerColor = AstraPalette.Primary,
                                contentColor = AstraPalette.OnPrimary,
                            ),
                    ) {
                        Text("Save & Restart")
                    }
                }

                savedBanner?.let { msg ->
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.labelSmall,
                        color = AstraPalette.Emerald,
                    )
                }
            }
        }

        // In-app update from GitHub Releases
        DaemonSyncCard(vm)
        AppUpdateCard(vm)
    }
}
