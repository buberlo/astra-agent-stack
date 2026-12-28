package com.buberlo.astraagent.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.buberlo.astraagent.data.AppUpdateLogic
import com.buberlo.astraagent.ui.theme.AstraPalette
import com.buberlo.astraagent.viewmodel.AstraViewModel

@Composable
internal fun BuiltApksCard(vm: AstraViewModel) {
    val state by vm.workspaceApks.collectAsState()
    AstraCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                SectionTitle("Built Android APKs")
                IconButton(onClick = vm::refreshWorkspaceApks) {
                    Icon(Icons.Default.Refresh, contentDescription = "Refresh APKs", tint = AstraPalette.Cyan)
                }
            }
            if (state.apks.isEmpty() && state.listError == null) {
                Text("Ask the agent to build an Android app to see its APK here.",
                    style = MaterialTheme.typography.bodySmall, color = AstraPalette.Secondary)
            }
            state.pending?.let {
                Text("Allow ‘Install unknown apps’ for Astra Agent, then tap Install again.",
                    style = MaterialTheme.typography.bodySmall, color = AstraPalette.Amber)
            }
            (state.listError ?: state.installError)?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = AstraPalette.Crimson)
            }
            state.apks.forEach { apk ->
                HorizontalDivider(color = AstraPalette.Outline)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(apk.name, style = MaterialTheme.typography.bodyMedium)
                        Text(apk.path, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, color = AstraPalette.Secondary)
                        Text(AppUpdateLogic.formatBytes(apk.sizeBytes), style = MaterialTheme.typography.labelSmall, color = AstraPalette.Cyan)
                    }
                    Button(onClick = { vm.installWorkspaceApk(apk) }, enabled = state.downloading == null, shape = MaterialTheme.shapes.medium) {
                        if (state.downloading == apk.path) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        } else {
                            Text("Install")
                        }
                    }
                }
            }
        }
    }
}
