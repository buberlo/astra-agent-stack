package com.buberlo.astraagent.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.buberlo.astraagent.ui.theme.AstraPalette
import com.buberlo.astraagent.viewmodel.AstraViewModel

/** Lists built APKs with an Install action at the top of the Workspace sheet. */
@Composable
internal fun BuiltApksCard(vm: AstraViewModel) {
    val state by vm.workspaceApks.collectAsState()
    if (state.featured == null) return
    Column(Modifier.fillMaxWidth()) {
        if (state.pending != null) {
            Text("Allow ‘Install unknown apps’ for Astra Agent, then tap Install again.",
                style = MaterialTheme.typography.bodySmall, color = AstraPalette.Amber)
        }
        state.installError?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = AstraPalette.Crimson) }
        Column(Modifier.heightIn(max = 160.dp).verticalScroll(rememberScrollState())) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionTitle("Built APKs")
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
