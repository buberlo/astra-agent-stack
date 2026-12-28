package com.buberlo.astraagent.ui.screens

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.WrapText
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.buberlo.astraagent.data.*
import com.buberlo.astraagent.ui.theme.AstraPalette
import com.buberlo.astraagent.ui.workspaceBreadcrumbs
import com.buberlo.astraagent.ui.workspaceChildren
import com.buberlo.astraagent.viewmodel.AstraViewModel

@Composable
internal fun WorkspacePanel(vm: AstraViewModel, focusPath: String?, attaching: Boolean) {
    val state by vm.agent.collectAsState()
    val builds by vm.workspaceApks.collectAsState()
    val file = state.selectedWorkspaceFile
    val directory = state.workspaceListing?.path ?: "."
    val crumbs = workspaceBreadcrumbs(directory)
    var showBuilds by rememberSaveable(focusPath, attaching) { mutableStateOf(focusPath != null) }
    LaunchedEffect(state.workspaceListing, builds.apks) { vm.markWorkspaceSeen() }
    BackHandler {
        when {
            !showBuilds && (file != null || state.workspaceFileLoading) -> vm.closeWorkspaceFile()
            !showBuilds && crumbs.size > 1 -> vm.loadWorkspaceFiles(crumbs[crumbs.lastIndex - 1].path)
            else -> vm.closeCompanionPane()
        }
    }
    fun attach(path: String) {
        vm.setDraft(listOf(vm.getDraft(), "Workspace file: $path").filter(String::isNotBlank).joinToString("\n"))
        vm.closeCompanionPane()
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.height(56.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Workspace", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            IconButton(onClick = {
                vm.refreshWorkspaceApks()
                if (!showBuilds && file != null) vm.openWorkspaceFile(file.path) else vm.loadWorkspaceFiles(directory)
            }) { Icon(Icons.Default.Refresh, "Refresh") }
            IconButton(onClick = vm::closeCompanionPane) { Icon(Icons.Default.Close, "Close") }
        }
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            SegmentedButton(!showBuilds, { showBuilds = false }, SegmentedButtonDefaults.itemShape(0, 2)) { Text("Files") }
            SegmentedButton(showBuilds, { showBuilds = true }, SegmentedButtonDefaults.itemShape(1, 2)) {
                Text("Built APKs · ${builds.apks.size}")
            }
        }
        if (showBuilds) {
            key(focusPath) { WorkspaceBuildsSection(vm, focusPath) }
            return@Column
        }
        if (attaching) Text("Select a file to add its path to your draft", style = MaterialTheme.typography.bodySmall)
        val scroll = rememberScrollState()
        LaunchedEffect(directory, scroll.maxValue) { scroll.scrollTo(scroll.maxValue) }
        Row(Modifier.horizontalScroll(scroll), verticalAlignment = Alignment.CenterVertically) {
            crumbs.forEachIndexed { index, crumb ->
                if (index > 0) Text("/", color = AstraPalette.Secondary)
                TextButton(onClick = {
                    vm.closeWorkspaceFile()
                    vm.loadWorkspaceFiles(crumb.path)
                }) { Text(if (index == 0) "~/astra-workspace" else crumb.label) }
            }
        }
        state.workspaceError?.let { Text(it, color = AstraPalette.Amber) }
        when {
            state.workspaceLoading || state.workspaceFileLoading -> CircularProgressIndicator()
            file != null -> key(file.path) { FilePreview(vm, file, ::attach) }
            else -> {
                val entries = workspaceChildren(directory, state.workspaceListing?.entries.orEmpty())
                if (state.workspaceListing?.truncated == true) Text("Showing the first ${entries.size} entries")
                if (entries.isEmpty() && state.workspaceError == null) Text("This folder is empty.")
                LazyColumn {
                    items(entries, key = { it.relPath }) { entry ->
                        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable {
                            when {
                                entry.isDir -> vm.loadWorkspaceFiles(entry.relPath)
                                attaching -> attach(entry.relPath)
                                else -> vm.openWorkspaceFile(entry.relPath)
                            }
                        }.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Icon(if (entry.isDir) Icons.Default.Folder else Icons.Default.Description, null,
                                tint = if (entry.isDir) AstraPalette.Accent else AstraPalette.Secondary)
                            Text(entry.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (!entry.isDir) Text(formatByteSize(entry.sizeBytes), style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FilePreview(vm: AstraViewModel, file: WorkspaceFileContent, attach: (String) -> Unit) {
    val context = LocalContext.current
    var wrap by rememberSaveable { mutableStateOf(true) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(file.path.substringAfterLast('/'), Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        IconButton(onClick = { attach(file.path) }) { Icon(Icons.Default.AttachFile, "Attach to draft") }
        if (!file.isBinary) {
            IconButton(onClick = { vm.termuxBridge.copyToClipboard(file.path, file.content) }) { Icon(Icons.Default.ContentCopy, "Copy") }
            IconButton(onClick = {
                val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, file.content)
                context.startActivity(Intent.createChooser(intent, "Share preview"))
            }) { Icon(Icons.Default.Share, "Share") }
            IconToggleButton(wrap, { wrap = it }) { Icon(Icons.AutoMirrored.Filled.WrapText, "Wrap text") }
        }
    }
    if (file.isBinary) Text("Binary file · ${formatByteSize(file.sizeBytes)}")
    else {
        if (file.truncated) Text("Preview truncated", color = AstraPalette.Amber)
        Text(file.content.ifEmpty { "(empty file)" },
            Modifier.fillMaxSize().background(AstraPalette.Background, MaterialTheme.shapes.medium)
                .verticalScroll(rememberScrollState()).then(if (wrap) Modifier else Modifier.horizontalScroll(rememberScrollState()))
                .padding(12.dp), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, softWrap = wrap)
    }
}
