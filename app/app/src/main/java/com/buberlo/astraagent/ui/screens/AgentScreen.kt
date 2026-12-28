package com.buberlo.astraagent.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.ui.platform.LocalContext
import com.buberlo.astraagent.data.DeviceActionProposal
import com.buberlo.astraagent.data.verb
import com.buberlo.astraagent.ui.CompanionPane
import com.buberlo.astraagent.ui.StarterPrompt
import com.buberlo.astraagent.ui.theme.BotAccentPalette
import com.buberlo.astraagent.data.DeviceActionType
import com.buberlo.astraagent.ui.runDeviceAction
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.buberlo.astraagent.ui.starterPrompts
import com.buberlo.astraagent.ui.theme.AstraPalette
import com.buberlo.astraagent.ui.toolLabel
import com.buberlo.astraagent.ui.workspaceBreadcrumbs
import com.buberlo.astraagent.ui.workspaceChildren
import com.buberlo.astraagent.viewmodel.AstraViewModel
import com.buberlo.astraagent.viewmodel.TimelineItem
import com.buberlo.astraagent.voice.VoiceInputState
import com.buberlo.astraagent.voice.appendTranscript

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AgentScreen(vm: AstraViewModel) {
    val state by vm.agent.collectAsState()
    val apks by vm.workspaceApks.collectAsState()
    val unseen by vm.unseenWorkspaceCount.collectAsState()
    val pane by vm.companionPane.collectAsState()
    val botId by vm.selectedBotId.collectAsState()
    val tasks by vm.tasksForSelectedBot.collectAsState()
    val bots by vm.bots.collectAsState()
    val selectedBot = bots.firstOrNull { it.id == botId }
    val dashboard by vm.dashboard.collectAsState()
    LaunchedEffect(dashboard.daemonReachable, state.isStreaming) {
        if (dashboard.daemonReachable && !state.isStreaming) vm.loadWorkspaceFiles(state.workspaceListing?.path ?: ".")
    }
    val prompt = vm.getDraft(botId, state.activeTaskId)
    val voice by vm.voiceState.collectAsState()
    LaunchedEffect(vm) {
        vm.voiceTranscripts.collect { vm.setDraft(appendTranscript(vm.getDraft(), it)) }
    }
    var showTasksSheet by remember { mutableStateOf(false) }
    val showWorkspaceSheet = pane == CompanionPane.Workspace
    LaunchedEffect(showWorkspaceSheet, state.workspaceListing, apks.apks) {
        if (showWorkspaceSheet) vm.markWorkspaceSeen()
    }
    val listState = rememberLazyListState()

    LaunchedEffect(state.timeline.size, state.isStreaming) {
        if (state.timeline.isNotEmpty()) {
            listState.animateScrollToItem(state.timeline.size)
        }
    }

    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .padding(horizontal = if (LocalWideLayout.current) 48.dp else 0.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f)) {
                Surface(
                    onClick = {
                        vm.refreshBots()
                        vm.refreshTasks()
                        showTasksSheet = true
                    },
                    color = AstraPalette.SurfaceElevated,
                    shape = CircleShape,
                ) {
                    Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(if (bots.size > 1) "${selectedBot?.name ?: botId} · ${state.activeTaskTitle}" else state.activeTaskTitle,
                            Modifier.weight(1f, fill = false),
                            style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Icon(Icons.Default.ExpandMore, "Task History", Modifier.size(18.dp))
                    }
                }
            }
            var confirmMode by remember { mutableStateOf(false) }
            FilterChip(
                selected = state.incognito,
                enabled = !state.isStreaming,
                onClick = {
                    if (state.activeTaskId == null) vm.startNewTask(!state.incognito) else confirmMode = true
                },
                leadingIcon = { Icon(Icons.Default.VisibilityOff, null, Modifier.size(16.dp)) },
                label = { Text(if (state.incognito) "Incognito · On" else "Incognito") },
            )
            if (confirmMode) {
                AlertDialog(
                    onDismissRequest = { confirmMode = false },
                    title = { Text(if (state.incognito) "Resume memory?" else "Pause memory?") },
                    text = { Text("Switching modes starts a new chat. Your current chat stays in history.") },
                    confirmButton = {
                        TextButton(onClick = {
                            confirmMode = false
                            vm.startNewTask(!state.incognito)
                        }) { Text("New chat") }
                    },
                    dismissButton = { TextButton(onClick = { confirmMode = false }) { Text("Cancel") } },
                )
            }
            IconButton(onClick = {
                vm.startNewTask()
            }) { Icon(Icons.Default.Add, "New chat") }
            IconButton(onClick = {
                vm.openCompanionPane(CompanionPane.Workspace)
            }) {
                Box {
                    Icon(Icons.Default.FolderOpen, "Workspace")
                    if (unseen > 0) {
                        Box(Modifier.align(Alignment.TopEnd).size(7.dp).background(AstraPalette.Cyan, CircleShape))
                    }
                }
            }
        }

        state.error?.takeUnless { it == (state.timeline.lastOrNull() as? TimelineItem.ErrorCard)?.message }?.let { message ->
            val reconnecting = message.startsWith("Stream interrupted")
            val color = if (reconnecting) AstraPalette.Amber else AstraPalette.Crimson
            Surface(color = color.copy(alpha = 0.12f), modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (reconnecting) {
                        CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = color)
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(message, color = color, style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        // Timeline
        if (state.timeline.isEmpty()) {
            val columns = if (LocalWideLayout.current) 2 else 1
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
            ) {
                Text(if (botId == "astra") "What can I help you build?" else selectedBot?.name.orEmpty(),
                    style = MaterialTheme.typography.displaySmall)
                Text(selectedBot?.description?.takeIf { it.isNotBlank() } ?: "Runs privately on this device.", style = MaterialTheme.typography.bodyMedium, color = AstraPalette.Secondary)
                Spacer(Modifier.height(12.dp))
                val suggestions = selectedBot?.starterPrompts.orEmpty().map { StarterPrompt(it, it) }
                    .ifEmpty { if (botId == "astra") starterPrompts else emptyList() }
                suggestions.chunked(columns).forEach { prompts ->
                    Row(Modifier.widthIn(max = if (columns == 2) 640.dp else 360.dp).fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        prompts.forEach { starter ->
                            Surface(
                                onClick = { vm.setDraft(starter.prompt) },
                                enabled = !state.isStreaming,
                                modifier = Modifier.weight(1f),
                                shape = MaterialTheme.shapes.large,
                                color = AstraPalette.SurfaceElevated,
                            ) {
                                Text(starter.label, Modifier.padding(14.dp), style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                item { Spacer(Modifier.height(4.dp)) }
                items(state.timeline, key = { it.itemId }) { item ->
                    when (item) {
                        is TimelineItem.Confirmation -> {
                            val key = "${state.activeTaskId}:${item.proposal.id}"
                            if (key !in state.handledActions) {
                                ConfirmationCard(item.proposal) { vm.markDeviceActionHandled(key) }
                            }
                        }
                        is TimelineItem.UserBubble -> UserBubbleView(item)
                        is TimelineItem.AssistantBubble -> AssistantBubbleView(item)
                        is TimelineItem.ToolCallCard -> {
                            ToolCallCardView(item, vm)
                            item.builtApkPath?.let { path ->
                                val apk = apks.apks.firstOrNull { it.path == path }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(apk?.let { "${it.name} · ${formatByteSize(it.sizeBytes)}" } ?: "File unavailable",
                                        Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                                    if (apk != null) TextButton(
                                        onClick = { vm.installWorkspaceApk(apk) },
                                        enabled = apks.downloading == null,
                                    ) { Text("Install") }
                                    TextButton(onClick = { vm.openCompanionPane(CompanionPane.Workspace) }) {
                                        Text("Workspace")
                                    }
                                }
                                apks.installError?.let { Text(it, color = AstraPalette.Crimson) }
                            }
                        }
                        is TimelineItem.StepChip -> StepChipView(item)
                        is TimelineItem.ErrorCard -> ErrorCardView(item)
                    }
                }
                item { Spacer(Modifier.height(6.dp)) }
            }
        }

        VoiceStatus(vm, voice)
        if (voice !is VoiceInputState.Recording) Surface(
            color = AstraPalette.SurfaceElevated,
            shape = RoundedCornerShape(28.dp),
            modifier = Modifier.fillMaxWidth().padding(12.dp),
        ) {
            Row(Modifier.fillMaxWidth().padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                TextField(
                    value = prompt,
                    onValueChange = { vm.setDraft(it, botId, state.activeTaskId) },
                    modifier = Modifier.weight(1f),
                    placeholder = {
                        Text(
                            if (state.incognito) {
                                "Memory paused · Chat history saved"
                            } else if (state.activeTaskId == null) {
                                "Ask ${selectedBot?.name ?: "Astra"} to build or run something…"
                            } else {
                                "Send follow-up reply…"
                            },
                            color = AstraPalette.Secondary,
                        )
                    },
                    maxLines = 4,
                    shape = RoundedCornerShape(24.dp),
                    colors =
                        TextFieldDefaults.colors(
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                            focusedContainerColor = AstraPalette.SurfaceElevated,
                            unfocusedContainerColor = AstraPalette.SurfaceElevated,
                        ),
                )
                VoiceMic(vm, voice)
                Button(
                    onClick = {
                        if (state.isStreaming) {
                            vm.cancelActiveTask()
                        } else {
                            vm.sendAgentPrompt(prompt)
                        }
                    },
                    enabled = if (state.isStreaming) state.activeTaskId != null else prompt.isNotBlank(),
                    shape = CircleShape,
                    contentPadding = PaddingValues(0.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (state.isStreaming) AstraPalette.Crimson else AstraPalette.Primary,
                        contentColor = AstraPalette.OnPrimary,
                    ),
                    modifier = Modifier.size(40.dp),
                ) {
                    if (state.isStreaming) {
                        Icon(Icons.Default.StopCircle, contentDescription = "Stop task")
                    } else {
                        Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send")
                    }
                }
            }
        }
    }

    // Task Switcher Bottom Sheet
    if (showTasksSheet) {
        ModalBottomSheet(
            onDismissRequest = { showTasksSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = AstraPalette.Surface,
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Task History",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Button(
                        onClick = {
                            vm.startNewTask()
                            showTasksSheet = false
                        },
                        shape = RoundedCornerShape(10.dp),
                        colors =
                            ButtonDefaults.buttonColors(
                                containerColor = AstraPalette.Primary,
                                contentColor = AstraPalette.OnPrimary,
                            ),
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("New chat")
                    }
                }

                val botError by vm.botError.collectAsState()
                botError?.let { Text(it, color = AstraPalette.Crimson) }
                if (bots.size > 1) {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        bots.forEach { bot ->
                            FilterChip(
                                selected = bot.id == botId,
                                onClick = { vm.selectBot(bot.id) },
                                label = { Text(bot.name, color = BotAccentPalette.parse(bot.accentColor)) },
                            )
                        }
                    }
                }
                if (tasks.isEmpty()) {
                    Text(
                        "No saved tasks yet.",
                        color = AstraPalette.Secondary,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(vertical = 16.dp),
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().height(340.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(tasks, key = { it.id }) { task ->
                            val selected = task.id == state.activeTaskId
                            val dotColor =
                                when (task.status) {
                                    "completed" -> AstraPalette.Emerald
                                    "running" -> AstraPalette.Amber
                                    "cancelled" -> AstraPalette.Muted
                                    else -> AstraPalette.Crimson
                                }
                            Surface(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            vm.selectTask(task.id)
                                            showTasksSheet = false
                                        },
                                color = if (selected) AstraPalette.Cyan.copy(alpha = 0.08f) else AstraPalette.SurfaceElevated,
                                shape = RoundedCornerShape(12.dp),
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Box(
                                        modifier =
                                            Modifier
                                                .size(8.dp)
                                                .clip(CircleShape)
                                                .background(dotColor),
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = task.title,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            color = AstraPalette.Primary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = "${task.status} · turn ${task.currentTurn}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = AstraPalette.Secondary,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }

    // Workspace Inspector Bottom Sheet
    if (showWorkspaceSheet) {
        ModalBottomSheet(
            onDismissRequest = { vm.closeCompanionPane() },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = AstraPalette.Surface,
        ) {
            WorkspaceInspectorSheetContent(vm = vm, onClose = { vm.closeCompanionPane() })
        }
    }
}

@Composable
private fun WorkspaceInspectorSheetContent(
    vm: AstraViewModel,
    onClose: () -> Unit,
) {
    val state by vm.agent.collectAsState()
    val selectedFile = state.selectedWorkspaceFile
    val directory = state.workspaceListing?.path ?: "."
    val crumbs = workspaceBreadcrumbs(directory)
    val canGoBack = selectedFile != null || crumbs.size > 1
    fun goBack() {
        if (selectedFile != null) vm.closeWorkspaceFile()
        else if (crumbs.size > 1) vm.loadWorkspaceFiles(crumbs[crumbs.lastIndex - 1].path)
    }
    BackHandler(enabled = canGoBack) { goBack() }

    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.82f)
                .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f),
            ) {
                if (canGoBack) {
                    IconButton(onClick = ::goBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
                Column {
                    Text(
                        text = selectedFile?.path ?: "Agent Workspace",
                        fontFamily = if (selectedFile != null) FontFamily.Monospace else FontFamily.Default,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text =
                            if (selectedFile != null) {
                                formatByteSize(selectedFile.sizeBytes) +
                                    if (selectedFile.truncated) " (truncated)" else ""
                            } else {
                                state.workspaceListing?.root?.ifBlank { "~/astra-workspace" }
                                    ?: "~/astra-workspace"
                            },
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = AstraPalette.Secondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Row {
                if (selectedFile != null) {
                    IconButton(
                        onClick = { vm.termuxBridge.copyToClipboard(selectedFile.path, selectedFile.content) },
                    ) {
                        Icon(Icons.Default.ContentCopy, contentDescription = "Copy file")
                    }
                } else {
                    IconButton(onClick = {
                        vm.loadWorkspaceFiles(directory)
                        vm.refreshWorkspaceApks()
                    }) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh workspace")
                    }
                }
                IconButton(onClick = onClose) {
                    Icon(Icons.Default.Close, contentDescription = "Close")
                }
            }
        }

        if (selectedFile == null) {
            BuiltApksCard(vm, workspace = true)
            val apkState by vm.workspaceApks.collectAsState()
            apkState.listError?.let { Text(it, color = AstraPalette.Crimson) }
        }
        state.workspaceError?.let { err ->
            Text(err, color = AstraPalette.Crimson, style = MaterialTheme.typography.bodySmall)
        }

        when {
            state.workspaceFileLoading || state.workspaceLoading -> {
                Box(modifier = Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = AstraPalette.Cyan)
                }
            }

            selectedFile != null -> {
                Surface(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    color = AstraPalette.Background,
                    shape = RoundedCornerShape(12.dp),
                ) {
                    if (selectedFile.isBinary) {
                        Box(Modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.Center) {
                            Text(
                                "Binary file (${formatByteSize(selectedFile.sizeBytes)}) cannot be previewed as text.",
                                color = AstraPalette.Secondary,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    } else {
                        Box(
                            modifier =
                                Modifier
                                    .fillMaxSize()
                                    .verticalScroll(rememberScrollState())
                                    .horizontalScroll(rememberScrollState())
                                    .padding(12.dp),
                        ) {
                            Text(
                                text = selectedFile.content.ifEmpty { "(empty file)" },
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp,
                                lineHeight = 17.sp,
                                color = AstraPalette.Primary,
                            )
                        }
                    }
                }
            }

            else -> {
                val breadcrumbScroll = rememberScrollState()
                LaunchedEffect(directory, breadcrumbScroll.maxValue) {
                    breadcrumbScroll.scrollTo(breadcrumbScroll.maxValue)
                }
                Row(Modifier.horizontalScroll(breadcrumbScroll), verticalAlignment = Alignment.CenterVertically) {
                    crumbs.forEachIndexed { index, crumb ->
                        if (index > 0) Text("/", color = AstraPalette.Secondary)
                        TextButton(onClick = { vm.loadWorkspaceFiles(crumb.path) }, enabled = index < crumbs.lastIndex) {
                            Text(crumb.label, color = if (index == crumbs.lastIndex) AstraPalette.Primary else AstraPalette.Cyan)
                        }
                    }
                }
                val entries = workspaceChildren(directory, state.workspaceListing?.entries.orEmpty())
                if (state.workspaceListing?.truncated == true) {
                    Text("Showing the first ${entries.size} entries.", style = MaterialTheme.typography.labelSmall)
                }
                if (entries.isEmpty()) {
                    Box(modifier = Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                        Text(
                            "This folder is empty.",
                            color = AstraPalette.Secondary,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(entries, key = { it.relPath }) { entry ->
                            Surface(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            if (entry.isDir) vm.loadWorkspaceFiles(entry.relPath)
                                            else vm.openWorkspaceFile(entry.relPath)
                                        },
                                color = AstraPalette.SurfaceElevated,
                                shape = RoundedCornerShape(10.dp),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Icon(
                                        imageVector =
                                            if (entry.isDir) Icons.Default.Folder else Icons.Default.Description,
                                        contentDescription = null,
                                        tint = if (entry.isDir) AstraPalette.Cyan else AstraPalette.Secondary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = entry.name,
                                            style = MaterialTheme.typography.bodySmall,
                                            fontFamily = FontFamily.Monospace,
                                            color = AstraPalette.Primary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        if (!entry.isDir) {
                                            Text(
                                                text = formatByteSize(entry.sizeBytes),
                                                style = MaterialTheme.typography.labelSmall,
                                                fontFamily = FontFamily.Monospace,
                                                color = AstraPalette.Secondary,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
    }
}

@Composable
private fun UserBubbleView(item: TimelineItem.UserBubble) {
    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
        Surface(
            color = AstraPalette.SurfaceElevated,
            shape = RoundedCornerShape(20.dp, 20.dp, 4.dp, 20.dp),
            modifier = Modifier.widthIn(max = maxWidth * 0.84f),
        ) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                Text(item.text, style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

@Composable
private fun AssistantBubbleView(item: TimelineItem.AssistantBubble) {
    var reasoningExpanded by remember(item.itemId) { mutableStateOf(false) }

    Column(Modifier.fillMaxWidth().padding(4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (item.reasoning.isNotBlank()) {
            Row(Modifier.clickable { reasoningExpanded = !reasoningExpanded }.padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text("Thought process", style = MaterialTheme.typography.labelMedium, color = AstraPalette.Secondary)
                Icon(if (reasoningExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null,
                    Modifier.size(16.dp), tint = AstraPalette.Secondary)
            }
            AnimatedVisibility(reasoningExpanded) {
                Text(item.reasoning, style = MaterialTheme.typography.bodySmall, color = AstraPalette.Secondary)
            }
        }
        if (item.text.isNotBlank()) Text(item.text, style = MaterialTheme.typography.bodyLarge, lineHeight = 26.sp)
        if (item.streaming) {
            val pulse = rememberInfiniteTransition(label = "Streaming")
            val alpha by pulse.animateFloat(0.3f, 1f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "Opacity")
            StatusDot(AstraPalette.Emerald.copy(alpha = alpha))
        }
        item.metrics?.let { m ->
            var details by rememberSaveable { mutableStateOf(false) }
            Text(
                "%.1f tok/s".format(m.genTokPerSec) + if (details) " · ${m.completionTokens} tok · ${m.ttftMs} ms TTFT" else "",
                Modifier.clickable { details = !details }.padding(vertical = 4.dp),
                style = MaterialTheme.typography.labelSmall,
                color = AstraPalette.Secondary,
            )
        }
    }
}

@Composable
private fun ToolCallCardView(
    item: TimelineItem.ToolCallCard,
    vm: AstraViewModel,
) {
    var expanded by remember(item.itemId) { mutableStateOf(false) }
    val (status, accent) = when {
        item.inProgress -> "Running" to AstraPalette.Amber
        item.ok == false -> "Failed" to AstraPalette.Crimson
        item.ok == true -> "OK" to AstraPalette.Emerald
        else -> "No result" to AstraPalette.Secondary
    }

    Column {
        Surface(color = AstraPalette.SurfaceElevated, shape = CircleShape, onClick = { expanded = !expanded }) {
            Row(
                Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (item.inProgress) {
                    CircularProgressIndicator(Modifier.size(14.dp), color = accent, strokeWidth = 2.dp)
                } else {
                    val icon = when (item.ok) {
                        true -> Icons.Default.Check
                        false -> Icons.Default.Close
                        null -> Icons.Default.Build
                    }
                    Icon(icon, status, Modifier.size(16.dp), tint = accent)
                }
                Text(toolLabel(item.name, item.ok), Modifier.weight(1f, fill = false),
                    style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                item.durationMs?.let {
                    Text("$it ms", style = MaterialTheme.typography.labelSmall, color = AstraPalette.Secondary)
                }
                Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null, Modifier.size(16.dp))
            }
        }
        AnimatedVisibility(visible = expanded) {
            Column(
                modifier = Modifier.padding(top = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("${item.name} · Arguments", style = MaterialTheme.typography.labelSmall, color = AstraPalette.Secondary)
                    IconButton(
                        onClick = {
                            val combined =
                                "Tool: ${item.name}\nArgs:\n${item.argumentsJson}\nResult:\n${item.resultJson ?: "(running)"}"
                            vm.termuxBridge.copyToClipboard(item.name, combined)
                        },
                        modifier = Modifier.size(24.dp),
                    ) {
                        Icon(
                            Icons.Default.ContentCopy,
                            contentDescription = "Copy",
                            tint = AstraPalette.Secondary,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
                Surface(
                    color = AstraPalette.Background,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = remember(item.argumentsJson) { formattedJson(item.argumentsJson) },
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = AstraPalette.Secondary,
                        modifier = Modifier.padding(8.dp),
                    )
                }
                item.resultJson?.let { res ->
                    Text("Result", style = MaterialTheme.typography.labelSmall, color = AstraPalette.Secondary)
                    Surface(
                        color = AstraPalette.Background,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = remember(res) { formattedJson(res) },
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            color = if (item.ok == false) AstraPalette.Crimson else AstraPalette.Primary,
                            modifier = Modifier.padding(8.dp),
                        )
                    }
                }
            }
        }
    }
}

private fun formattedJson(raw: String): String {
    if (raw.length > 8000) return raw.take(8000) + "\n… Copy to read the full output."
    return runCatching {
        when (raw.trimStart().firstOrNull()) {
            '{' -> org.json.JSONObject(raw).toString(2)
            '[' -> org.json.JSONArray(raw).toString(2)
            else -> raw
        }
    }.getOrDefault(raw)
}

@Composable
private fun StepChipView(item: TimelineItem.StepChip) {
    Surface(
        color = AstraPalette.Cyan.copy(alpha = 0.08f),
        shape = CircleShape,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(12.dp),
                strokeWidth = 1.5.dp,
                color = AstraPalette.Cyan,
            )
            Text(
                text = item.message.ifBlank { item.phase },
                style = MaterialTheme.typography.labelSmall,
                color = AstraPalette.Secondary,
            )
        }
    }
}

@Composable
private fun ErrorCardView(item: TimelineItem.ErrorCard) {
    Surface(
        color = AstraPalette.Crimson.copy(alpha = 0.08f),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, AstraPalette.Crimson.copy(alpha = 0.28f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                "ERROR · ${item.code}",
                style = MaterialTheme.typography.labelSmall,
                color = AstraPalette.Crimson,
            )
            Text(item.message, style = MaterialTheme.typography.bodySmall, color = AstraPalette.Primary)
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

@Composable
private fun ConfirmationCard(action: DeviceActionProposal, onHandled: () -> Unit) {
    val context = LocalContext.current
    val icon = when (action.type) {
        DeviceActionType.COPY_CLIPBOARD -> Icons.Default.ContentCopy
        DeviceActionType.SET_ALARM -> Icons.Default.Alarm
        DeviceActionType.CREATE_CALENDAR_EVENT -> Icons.Default.CalendarToday
        DeviceActionType.OPEN_URL -> Icons.Default.Link
        DeviceActionType.SHARE_TEXT -> Icons.Default.Share
    }
    AstraCard(border = BorderStroke(1.dp, AstraPalette.Cyan.copy(alpha = 0.4f))) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(icon, null, tint = AstraPalette.Cyan)
                Text(action.summary, style = MaterialTheme.typography.titleSmall)
            }
            if (action.details.isNotBlank()) {
                Text(
                    action.details, Modifier.heightIn(max = 144.dp).verticalScroll(rememberScrollState()),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onHandled) { Text("Dismiss") }
                Button(onClick = { if (context.runDeviceAction(action)) onHandled() }) { Text(action.type.verb()) }
            }
        }
    }
}
