package com.buberlo.astraagent.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.buberlo.astraagent.data.*
import com.buberlo.astraagent.ui.theme.AstraPalette
import com.buberlo.astraagent.viewmodel.AstraViewModel

@Composable
internal fun WorkspaceBuildsSection(vm: AstraViewModel, focusPath: String?) {
    val state by vm.workspaceApks.collectAsState()
    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            state.listError?.let { Text(it, color = AstraPalette.Amber) }
            if (state.apks.isEmpty() && state.listError == null) Text("No builds yet")
        }
        items(state.apks.sortedByDescending { it.path == focusPath }, key = { it.path }) { apk ->
            Column {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Default.Android, null, tint = AstraPalette.Emerald)
                    Column(Modifier.weight(1f)) {
                        Text(apk.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(apk.path, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                        Text(formatByteSize(apk.sizeBytes), style = MaterialTheme.typography.labelSmall)
                    }
                    InstallButton(vm, apk)
                }
                InstallFeedback(vm, apk.path)
            }
        }
    }
}

@Composable
private fun InstallButton(vm: AstraViewModel, apk: WorkspaceApk) {
    val state by vm.workspaceApks.collectAsState()
    FilledTonalButton(onClick = { vm.installWorkspaceApk(apk) }, enabled = state.downloading == null) {
        if (state.downloading == apk.path) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
        else Text("Install")
    }
}

@Composable
private fun InstallFeedback(vm: AstraViewModel, path: String) {
    val state by vm.workspaceApks.collectAsState()
    if (state.pending?.first?.path == path) {
        TextButton(onClick = vm::openInstallPermissionSettings) { Text("Allow app installs, then tap Install again") }
    }
    if (state.errorPath == path) state.installError?.let { Text(it, color = AstraPalette.Amber) }
}

@Composable
internal fun ApkResultCard(vm: AstraViewModel, apkPath: String, onOpen: (String) -> Unit) {
    val state by vm.workspaceApks.collectAsState()
    val apk = state.resolve(apkPath)
    AstraCard {
        Column {
            Text("Android app · ${apkPath.substringAfterLast('/')}", style = MaterialTheme.typography.titleSmall)
            Text(apk?.let { formatByteSize(it.sizeBytes) } ?: "File unavailable", color = AstraPalette.Secondary)
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (apk != null) InstallButton(vm, apk)
                TextButton(onClick = { onOpen(apkPath) }) { Text("Open in Workspace") }
            }
            InstallFeedback(vm, apkPath)
        }
    }
}

fun formatByteSize(bytes: Long): String =
    when {
        bytes >= 1_073_741_824L -> "%.2f GB".format(bytes / 1_073_741_824.0)
        bytes >= 1_048_576L -> "%.1f MB".format(bytes / 1_048_576.0)
        bytes >= 1_024L -> "%.1f KB".format(bytes / 1_024.0)
        else -> "$bytes B"
    }
