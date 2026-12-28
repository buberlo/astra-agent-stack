package com.buberlo.astraagent.ui.screens

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.buberlo.astraagent.ui.theme.AstraPalette
import com.buberlo.astraagent.viewmodel.AstraViewModel
import com.buberlo.astraagent.voice.VoiceInputState
import kotlin.math.roundToInt

@Composable
internal fun VoiceMic(vm: AstraViewModel, state: VoiceInputState) {
    var showDialog by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) vm.startVoiceRecording() else vm.voicePermissionDenied()
    }
    LaunchedEffect(state is VoiceInputState.Error, state == VoiceInputState.Idle) {
        if (state is VoiceInputState.Error || state == VoiceInputState.Idle) showDialog = false
    }
    IconButton(
        enabled = state !is VoiceInputState.Error && state != VoiceInputState.Transcribing,
        onClick = {
            when {
                state != VoiceInputState.Idle -> showDialog = true
                context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED ->
                    vm.startVoiceRecording()
                else -> permission.launch(Manifest.permission.RECORD_AUDIO)
            }
        },
    ) { Icon(Icons.Rounded.Mic, "Voice input") }
    if (showDialog && (state == VoiceInputState.ModelMissing || state is VoiceInputState.Downloading)) {
        AlertDialog(
            onDismissRequest = { showDialog = false },
            title = { Text("Parakeet TDT v3") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("100% offline speech recognition (DE, EN & 23 more languages, ~672 MB).")
                    if (state is VoiceInputState.Downloading) DownloadProgress(state)
                }
            },
            confirmButton = {
                if (state is VoiceInputState.Downloading) {
                    TextButton(onClick = { showDialog = false }) { Text("Hide") }
                } else {
                    Button(onClick = vm::downloadVoiceModel) { Text("Download") }
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    if (state is VoiceInputState.Downloading) vm.cancelVoiceModelDownload()
                    showDialog = false
                }) { Text("Cancel") }
            },
        )
    }
}

@Composable
internal fun VoiceStatus(vm: AstraViewModel, state: VoiceInputState) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, vm) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) vm.cancelVoiceRecording()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            vm.cancelVoiceRecording()
        }
    }
    when (state) {
        is VoiceInputState.Recording -> RecordingBar(vm, state)
        VoiceInputState.Transcribing -> Row(
            Modifier.padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            Text("Transcribing…", style = MaterialTheme.typography.bodySmall)
        }
        is VoiceInputState.Error -> VoiceError(state, vm)
        else -> Unit
    }
}

@Composable
private fun RecordingBar(vm: AstraViewModel, state: VoiceInputState.Recording) {
    val pulse by rememberInfiniteTransition(label = "Recording").animateFloat(
        0.35f, 1f, infiniteRepeatable(tween(600), RepeatMode.Reverse), label = "Microphone pulse",
    )
    val level by animateFloatAsState((state.level * 6).coerceAtMost(1f), tween(100), label = "Audio level")
    val seconds = state.durationMs / 1000
    Surface(Modifier.fillMaxWidth().padding(12.dp), shape = MaterialTheme.shapes.large, color = AstraPalette.SurfaceVariant) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.size(10.dp).alpha(pulse).background(AstraPalette.Crimson, CircleShape))
                Text("${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}")
                LinearProgressIndicator(progress = { level }, modifier = Modifier.weight(1f), color = AstraPalette.Cyan)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = vm::cancelVoiceRecording) { Text("Cancel") }
                Button(onClick = vm::stopVoiceRecording) { Text("Stop & Transcribe") }
            }
        }
    }
}

@Composable
private fun VoiceError(error: VoiceInputState.Error, vm: AstraViewModel) {
    val context = LocalContext.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        Text(error.message, color = AstraPalette.Amber, style = MaterialTheme.typography.bodySmall)
        Row(Modifier.align(Alignment.End)) {
            TextButton(onClick = vm::dismissVoiceError) { Text("Dismiss") }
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
private fun DownloadProgress(state: VoiceInputState.Downloading) {
    val mb = (state.bytesDownloaded / 1e6).roundToInt()
    val total = (state.totalBytes / 1e6).roundToInt()
    Text("$mb / $total MB · ${(state.progress * 100).toInt()}%", style = MaterialTheme.typography.labelMedium)
    LinearProgressIndicator(progress = { state.progress }, modifier = Modifier.fillMaxWidth(), color = AstraPalette.Cyan)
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
            SectionTitle("Voice Recognition (Parakeet v3)")
            Text("Optional · ~672 MB · DE, EN & 23 more languages offline",
                style = MaterialTheme.typography.bodySmall, color = AstraPalette.Secondary)
            when (val state = voice) {
                VoiceInputState.ModelMissing -> {
                    StatusPill("Not installed", AstraPalette.Secondary)
                    Button(onClick = vm::downloadVoiceModel) { Text("Download") }
                }
                is VoiceInputState.Downloading -> {
                    DownloadProgress(state)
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
