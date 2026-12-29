package com.buberlo.astraagent.ui.screens

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.buberlo.astraagent.ui.theme.AstraPalette
import com.buberlo.astraagent.viewmodel.AgentUiState
import com.buberlo.astraagent.viewmodel.AstraViewModel
import com.buberlo.astraagent.voice.HandsFreeLoop
import com.buberlo.astraagent.voice.VoiceInputState
import kotlin.math.roundToInt

private enum class ComposerMode { Draft, Recording, Transcribing }

@Composable
internal fun ChatComposer(vm: AstraViewModel, state: AgentUiState, botName: String, onAttach: () -> Unit) {
    val voice by vm.voiceState.collectAsState()
    val speech by vm.speechState.collectAsState()
    val handsFree by vm.handsFree.collectAsState()
    val vad by vm.vadDownload.state.collectAsState()
    val automatic = handsFree && vad.installed && voice !is VoiceInputState.ModelMissing
    val voiceTurnInProgress = when ((voice as? VoiceInputState.HandsFree)?.stage) {
        HandsFreeLoop.Stage.Capturing, HandsFreeLoop.Stage.Transcribing, HandsFreeLoop.Stage.Sending -> true
        else -> false
    }
    val draft = vm.getDraft()
    val mode = when (voice) {
        is VoiceInputState.Recording -> ComposerMode.Recording
        VoiceInputState.Transcribing -> ComposerMode.Transcribing
        else -> ComposerMode.Draft
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, vm) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) vm.stopHandsFree()
            if (event == Lifecycle.Event.ON_STOP) vm.cancelVoiceRecording()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            vm.stopHandsFree()
            vm.cancelVoiceRecording()
        }
    }
    var showDialog by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val lifecycleState by lifecycle.currentStateAsState()
    var requestingHandsFree by rememberSaveable { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val auto = requestingHandsFree
        requestingHandsFree = false
        if (!granted) {
            if (auto) vm.setHandsFree(false)
            vm.voicePermissionDenied()
        } else if (!auto) vm.startVoiceRecording()
    }
    LaunchedEffect(automatic, lifecycleState, voice == VoiceInputState.Idle, requestingHandsFree, state.activeTaskId) {
        if (automatic && lifecycle.currentState == Lifecycle.State.RESUMED && voice == VoiceInputState.Idle && !requestingHandsFree) {
            if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                vm.startHandsFree()
            } else {
                requestingHandsFree = true
                permission.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
    }
    fun activateMic() {
        vm.dismissVoiceError()
        when {
            vm.voiceState.value != VoiceInputState.Idle -> showDialog = true
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED ->
                vm.startVoiceRecording()
            else -> permission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
    LaunchedEffect(voice is VoiceInputState.Error, voice == VoiceInputState.Idle) {
        if (voice is VoiceInputState.Error || voice == VoiceInputState.Idle) showDialog = false
        if (automatic && voice is VoiceInputState.Error) vm.setHandsFree(false)
    }
    Column(Modifier.fillMaxWidth().padding(10.dp)) {
        if (state.isStreaming) {
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 24.dp).height(2.dp),
                color = AstraPalette.Accent, trackColor = AstraPalette.Hairline)
            Spacer(Modifier.height(6.dp))
        }
        (voice as? VoiceInputState.HandsFree)?.let { active ->
            AssistChip(
                onClick = { vm.setHandsFree(false) },
                label = { Text("Hands-free · ${active.stage.name} · Stop") },
                leadingIcon = { Icon(Icons.Default.StopCircle, contentDescription = null) },
            )
        }
        if (speech.speaking) {
            OutlinedButton({ vm.stopSpeaking(mute = true) }, Modifier.align(Alignment.End).heightIn(min = 48.dp)) {
                Icon(Icons.Default.StopCircle, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text("Stop speaking")
            }
        }
        speech.error?.let { message ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(message, Modifier.weight(1f), color = AstraPalette.Amber, style = MaterialTheme.typography.bodySmall)
                TextButton({ vm.stopSpeaking() }) { Text("Dismiss") }
            }
        }
        (voice as? VoiceInputState.Error)?.let { VoiceError(it, vm, if (automatic || state.isStreaming) null else ::activateMic) }
        Surface(color = AstraPalette.SurfaceElevated, shape = RoundedCornerShape(32.dp), modifier = Modifier.fillMaxWidth()) {
            Crossfade(mode, label = "Voice input") { stage ->
                Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 6.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                    when (stage) {
                        ComposerMode.Recording -> (voice as? VoiceInputState.Recording)?.let { RecordingBar(vm, it) }
                        ComposerMode.Transcribing -> {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            Text("Transcribing…", Modifier.padding(start = 10.dp))
                        }
                        ComposerMode.Draft -> {
                            IconButton(onClick = onAttach) { Icon(Icons.Default.Add, "Attach Workspace file") }
                            TextField(
                                value = draft, onValueChange = { vm.setDraft(it) }, modifier = Modifier.weight(1f),
                                placeholder = { Text("Message $botName…", maxLines = 1) }, maxLines = 4,
                                colors = TextFieldDefaults.colors(
                                    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                                    focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                                ),
                            )
                            IconButton(onClick = ::activateMic, enabled = !automatic && !state.isStreaming && voice !is VoiceInputState.Error) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(Icons.Rounded.Mic, "Voice input")
                                    (voice as? VoiceInputState.Downloading)?.let {
                                        CircularProgressIndicator({ it.progress }, Modifier.size(36.dp), strokeWidth = 2.dp)
                                    }
                                }
                            }
                            FilledIconButton(
                                modifier = Modifier.size(48.dp),
                                enabled = if (state.isStreaming) state.activity?.stopping == false
                                    else draft.isNotBlank() && state.activeTaskStatus != "loading" && !voiceTurnInProgress,
                                onClick = { if (state.isStreaming) vm.cancelActiveTask() else vm.sendAgentPrompt(draft) },
                            ) {
                                if (state.isStreaming) Icon(Icons.Default.StopCircle, "Stop")
                                else Icon(Icons.AutoMirrored.Filled.Send, "Send")
                            }
                        }
                    }
                }
            }
        }
    }
    val current = voice
    if (showDialog && (voice == VoiceInputState.ModelMissing || current is VoiceInputState.Downloading)) {
        AlertDialog(
            onDismissRequest = { showDialog = false },
            title = { Text("Enable offline voice") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("100% offline speech recognition (DE, EN & 23 more languages, ~672 MB).")
                    if (current is VoiceInputState.Downloading) DownloadProgress(current.bytesDownloaded, current.totalBytes)
                }
            },
            confirmButton = {
                if (current is VoiceInputState.Downloading) {
                    TextButton(onClick = { showDialog = false }) { Text("Hide") }
                } else {
                    Button(onClick = vm::downloadVoiceModel) { Text("Download") }
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    if (current is VoiceInputState.Downloading) vm.cancelVoiceModelDownload()
                    showDialog = false
                }) { Text(if (current is VoiceInputState.Downloading) "Cancel" else "Later") }
            },
        )
    }
}

@Composable
private fun RowScope.RecordingBar(vm: AstraViewModel, state: VoiceInputState.Recording) {
    val levels = remember { mutableStateListOf<Float>() }
    LaunchedEffect(state.durationMs) {
        if (levels.size >= 100) levels.removeAt(0)
        levels.add((state.level * 6).coerceIn(.08f, 1f))
    }
    val seconds = state.durationMs / 1000
    TextButton(onClick = vm::cancelVoiceRecording) { Text("Cancel") }
    Box(Modifier.size(8.dp).background(AstraPalette.Crimson, CircleShape))
    Text("${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}", Modifier.padding(start = 6.dp))
    Canvas(Modifier.weight(1f).padding(horizontal = 8.dp).height(32.dp)) {
        val step = 5.dp.toPx()
        repeat((size.width / step).toInt()) { i ->
            val x = size.width - (i + .5f) * step
            val h = (levels.getOrNull(levels.lastIndex - i) ?: .06f) * size.height * .45f
            drawLine(AstraPalette.Accent, Offset(x, center.y - h), Offset(x, center.y + h), 3.dp.toPx(), StrokeCap.Round)
        }
    }
    TextButton(onClick = vm::stopVoiceRecording) { Text("Done") }
}

@Composable
private fun VoiceError(error: VoiceInputState.Error, vm: AstraViewModel, retry: (() -> Unit)? = null) {
    val context = LocalContext.current
    Column(Modifier.fillMaxWidth().background(AstraPalette.Amber.copy(alpha = .09f), MaterialTheme.shapes.medium).padding(8.dp)) {
        Text(error.message, color = AstraPalette.Amber, style = MaterialTheme.typography.bodySmall)
        Row(Modifier.align(Alignment.End)) {
            TextButton(onClick = vm::dismissVoiceError) { Text("Dismiss") }
            if (error.canRetry && retry != null) TextButton(onClick = retry) { Text("Retry") }
            if (error.openSettings) {
                TextButton(onClick = {
                    val uri = Uri.fromParts("package", context.packageName, null)
                    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri))
                }) { Text("Open Settings") }
            }
        }
    }
}

@Composable
internal fun DownloadProgress(bytes: Long, totalBytes: Long) {
    val mb = (bytes / 1e6).roundToInt()
    val total = (totalBytes / 1e6).roundToInt()
    val progress = (bytes.toFloat() / totalBytes.coerceAtLeast(1)).coerceIn(0f, 1f)
    Text("$mb / $total MB · ${(progress * 100).toInt()}%", style = MaterialTheme.typography.labelMedium)
    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth(), color = AstraPalette.Cyan)
}

private enum class ModelAction(val label: String, val confirmation: String) {
    Remove("Remove", "This deletes the ~672 MB model from this device. You’ll need to download it again to use voice input."),
    Reinstall("Reinstall", "This deletes the current model and downloads it again (~672 MB)."),
}

@Composable
internal fun VoiceModelCard(vm: AstraViewModel) {
    val voice by vm.voiceState.collectAsState()
    AstraCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionTitle("Parakeet TDT v3 Voice")
            Text("Optional · ~672 MB · DE, EN & 23 more languages offline",
                style = MaterialTheme.typography.bodySmall, color = AstraPalette.Secondary)
            when (val state = voice) {
                VoiceInputState.ModelMissing -> {
                    StatusPill("Not installed", AstraPalette.Secondary)
                    Button(onClick = vm::downloadVoiceModel) { Text("Download") }
                }
                is VoiceInputState.Downloading -> {
                    DownloadProgress(state.bytesDownloaded, state.totalBytes)
                    TextButton(onClick = vm::cancelVoiceModelDownload) { Text("Cancel") }
                }
                is VoiceInputState.Error -> VoiceError(state, vm)
                else -> {
                    StatusPill("Installed", AstraPalette.Emerald)
                    var pending by rememberSaveable(state) { mutableStateOf<ModelAction?>(null) }
                    val enabled = state == VoiceInputState.Idle
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { pending = ModelAction.Remove }, enabled = enabled) { Text("Remove") }
                        TextButton(onClick = { pending = ModelAction.Reinstall }, enabled = enabled) { Text("Reinstall") }
                    }
                    pending?.let { action ->
                        AlertDialog(
                            onDismissRequest = { pending = null },
                            title = { Text("${action.label} Parakeet v3?") },
                            text = { Text(action.confirmation) },
                            confirmButton = {
                                TextButton(enabled = enabled, onClick = {
                                    pending = null
                                    vm.setHandsFree(false)
                                    when (action) {
                                        ModelAction.Remove -> vm.deleteVoiceModel()
                                        ModelAction.Reinstall -> vm.downloadVoiceModel()
                                    }
                                }) { Text(action.label, color = AstraPalette.Crimson) }
                            },
                            dismissButton = { TextButton(onClick = { pending = null }) { Text("Cancel") } },
                        )
                    }
                }
            }
        }
    }
}
