package com.buberlo.astraagent.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.buberlo.astraagent.ui.theme.AstraPalette
import com.buberlo.astraagent.viewmodel.AstraViewModel

@Composable
internal fun BuiltApksCard(vm: AstraViewModel, workspace: Boolean = false) {
    val state by vm.workspaceApks.collectAsState()
    val featured = state.featured ?: return
    var expanded by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(horizontal = if (workspace) 0.dp else 12.dp)) {
        if (!workspace) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(Icons.Default.Android, null, Modifier.size(20.dp), tint = AstraPalette.Emerald)
            Text(
                "Ready to install: ${featured.name}",
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (state.apks.size > 1) {
                TextButton(onClick = { expanded = !expanded }) {
                    Text(if (expanded) "Hide" else "All (${state.apks.size})")
                }
            }
            FilledTonalButton(onClick = { vm.installWorkspaceApk(featured) }, enabled = state.downloading == null) {
                if (state.downloading == featured.path) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                else Text("Install")
            }
        }
        if (state.pending != null) {
            Text("Allow ‘Install unknown apps’ for Astra Agent, then tap Install again.",
                style = MaterialTheme.typography.bodySmall, color = AstraPalette.Amber)
        }
        state.installError?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = AstraPalette.Crimson) }
        if (workspace || (expanded && state.apks.size > 1)) {
            Column(Modifier.heightIn(max = 160.dp).verticalScroll(rememberScrollState())) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SectionTitle("Built APKs")
                    if (!workspace) IconButton(onClick = vm::refreshWorkspaceApks) { Icon(Icons.Default.Refresh, "Refresh APKs") }
                }
                state.apks.forEach { apk ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(apk.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(apk.path, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(formatByteSize(apk.sizeBytes), style = MaterialTheme.typography.labelSmall)
                        }
                        TextButton(onClick = { vm.installWorkspaceApk(apk) }, enabled = state.downloading == null) {
                            Text(if (state.downloading == apk.path) "Installing…" else "Install")
                        }
                    }
                }
            }
        }
    }
}
