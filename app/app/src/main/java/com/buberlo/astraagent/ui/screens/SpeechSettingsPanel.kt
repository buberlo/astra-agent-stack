package com.buberlo.astraagent.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.buberlo.astraagent.ui.theme.AstraPalette
import com.buberlo.astraagent.viewmodel.AstraViewModel
import com.buberlo.astraagent.voice.KokoroSpeaker
import com.buberlo.astraagent.voice.SpeechModel
import com.buberlo.astraagent.voice.SpeechSettings
import kotlin.math.roundToInt

@Composable
internal fun SpeechSettingsPanel(vm: AstraViewModel, settings: SpeechSettings) {
    val selected by vm.speechDownloads.getValue(settings.model).state.collectAsState()
    AstraCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionTitle("Offline speech")
            Row(Modifier.fillMaxWidth().toggleable(settings.enabled, role = Role.Switch,
                onValueChange = { vm.updateSpeechSettings(settings.copy(enabled = it)) }),
                verticalAlignment = Alignment.CenterVertically) {
                Text("Read replies aloud", Modifier.weight(1f))
                Switch(settings.enabled, onCheckedChange = null)
            }
            Text("Choose the language of your replies. Speech runs on this device.",
                style = MaterialTheme.typography.bodySmall, color = AstraPalette.Secondary)
            WrapRow {
                SpeechModel.entries.forEach { model ->
                    FilterChip(settings.model == model, { vm.updateSpeechSettings(settings.copy(model = model)) },
                        label = { Text(model.label) }, modifier = Modifier.heightIn(min = 48.dp))
                }
            }
            if (settings.model == SpeechModel.ENGLISH) {
                Text("US English speaker", style = MaterialTheme.typography.labelLarge)
                WrapRow {
                    KokoroSpeaker.entries.forEach { speaker ->
                        FilterChip(settings.speaker == speaker, { vm.updateSpeechSettings(settings.copy(speaker = speaker)) },
                            label = { Text(speaker.label) }, modifier = Modifier.heightIn(min = 48.dp))
                    }
                }
            }
            if (!selected.installed) {
                Text("Download ${settings.model.label} below to hear replies.", color = AstraPalette.Amber)
            }
        }
    }
    SpeechModelCards(vm)
}

@Composable
internal fun SpeechModelCards(vm: AstraViewModel) {
    SpeechModel.entries.forEach { model ->
        val download = vm.speechDownloads.getValue(model)
        val state by download.state.collectAsState()
        var confirm by rememberSaveable(model) { mutableStateOf(false) }
        AstraCard {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionTitle(model.label)
                Text("Optional · ${(model.totalBytes / 1e6).roundToInt()} MB · Offline speech",
                    style = MaterialTheme.typography.bodySmall, color = AstraPalette.Secondary)
                state.error?.let { Text(it, color = AstraPalette.Crimson) }
                val progress = state.progress
                when {
                    state.deleting -> Text("Removing…")
                    progress != null -> {
                        DownloadProgress(progress.bytesDownloaded, progress.totalBytes)
                        TextButton(download::cancel) { Text("Cancel") }
                    }
                    state.installed -> {
                        StatusPill("Installed", AstraPalette.Emerald)
                        OutlinedButton({ confirm = true }) { Text("Remove") }
                    }
                    else -> {
                        StatusPill("Not installed", AstraPalette.Secondary)
                        Button(download::download) { Text(if (state.error == null) "Download" else "Retry") }
                    }
                }
                if (confirm) AlertDialog(
                    onDismissRequest = { confirm = false },
                    title = { Text("Remove ${model.label}?") },
                    text = { Text("You’ll need to download this voice again to use it.") },
                    confirmButton = {
                        TextButton({ confirm = false; vm.deleteSpeechModel(model) }) { Text("Remove", color = AstraPalette.Crimson) }
                    },
                    dismissButton = { TextButton({ confirm = false }) { Text("Cancel") } },
                )
            }
        }
    }
}
