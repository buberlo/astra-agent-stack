package com.buberlo.astraagent.ui.screens

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.buberlo.astraagent.ui.theme.AstraPalette
import com.buberlo.astraagent.viewmodel.AstraViewModel
import com.buberlo.astraagent.viewmodel.TimelineItem

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AgentScreen(vm: AstraViewModel) {
    val state by vm.agent.collectAsState()
    LaunchedEffect(vm) { vm.refreshWorkspaceApks() }
    var prompt by remember { mutableStateOf("") }
    var showTasksSheet by remember { mutableStateOf(false) }
    var showWorkspaceSheet by remember { mutableStateOf(false) }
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
        // Task switcher, workspace and cancellation
        Surface(
            color = AstraPalette.Surface,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Surface(
                    modifier =
                        Modifier
                            .weight(1f)
                            .clickable {
                                vm.refreshTasks()
                                showTasksSheet = true
                            },
                    color = AstraPalette.SurfaceVariant,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, AstraPalette.Outline),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            Icons.Default.History,
                            contentDescription = "Tasks",
                            tint = AstraPalette.Secondary,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = state.activeTaskTitle,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = AstraPalette.Primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Icon(
                            Icons.Default.ExpandMore,
                            contentDescription = null,
                            tint = AstraPalette.Muted,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }

                // Workspace Inspector Button
                OutlinedButton(
                    onClick = {
                        vm.closeWorkspaceFile()
                        vm.loadWorkspaceFiles()
                        showWorkspaceSheet = true
                    },
                    border = BorderStroke(1.dp, AstraPalette.Cyan.copy(alpha = 0.5f)),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Icon(
                        Icons.Default.Folder,
                        contentDescription = "Workspace",
                        tint = AstraPalette.Cyan,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text("Workspace", color = AstraPalette.Cyan, fontSize = 12.sp)
                }

                if (state.isStreaming) {
                    IconButton(enabled = state.activeTaskId != null, onClick = { vm.cancelActiveTask() }) {
                        Icon(
                            Icons.Default.StopCircle,
                            contentDescription = "Cancel Task",
                            tint = AstraPalette.Crimson,
                        )
                    }
                }
            }
        }
        HorizontalDivider(color = AstraPalette.Outline, thickness = 1.dp)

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
            Box(
                modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "What would you like to build?",
                        style = MaterialTheme.typography.titleLarge,
                        color = AstraPalette.Primary,
                    )
                    Text(
                        text = "Astra runs code and tools on this device.\nFind generated files in Workspace.",
                        style = MaterialTheme.typography.bodySmall,
                        color = AstraPalette.Secondary,
                    )
                    BuiltApksCard(vm)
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
                        is TimelineItem.UserBubble -> UserBubbleView(item)
                        is TimelineItem.AssistantBubble -> AssistantBubbleView(item)
                        is TimelineItem.ToolCallCard -> ToolCallCardView(item, vm)
                        is TimelineItem.StepChip -> StepChipView(item)
                        is TimelineItem.ErrorCard -> ErrorCardView(item)
                    }
                }
                item { BuiltApksCard(vm) }
                item { Spacer(Modifier.height(6.dp)) }
            }
        }

        // Composer
        HorizontalDivider(color = AstraPalette.Outline, thickness = 1.dp)
        Surface(color = AstraPalette.Surface, modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = prompt,
                    onValueChange = { prompt = it },
                    modifier = Modifier.weight(1f),
                    placeholder = {
                        Text(
                            if (state.activeTaskId == null) {
                                "Ask Astra to build or run something…"
                            } else {
                                "Send follow-up reply…"
                            },
                            color = AstraPalette.Secondary,
                        )
                    },
                    maxLines = 4,
                    shape = RoundedCornerShape(24.dp),
                    colors =
                        OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = AstraPalette.Cyan,
                            unfocusedBorderColor = AstraPalette.Outline,
                            focusedContainerColor = AstraPalette.SurfaceVariant,
                            unfocusedContainerColor = AstraPalette.SurfaceVariant,
                        ),
                )
                Button(
                    onClick = {
                        if (state.isStreaming) {
                            vm.cancelActiveTask()
                        } else {
                            vm.sendAgentPrompt(prompt)
                            prompt = ""
                        }
                    },
                    enabled = if (state.isStreaming) state.activeTaskId != null else prompt.isNotBlank(),
                    shape = CircleShape,
                    contentPadding = PaddingValues(0.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (state.isStreaming) AstraPalette.Crimson else AstraPalette.Primary,
                        contentColor = AstraPalette.OnPrimary,
                    ),
                    modifier = Modifier.size(56.dp),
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
                        Text("New Task")
                    }
                }

                if (state.tasks.isEmpty()) {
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
                        items(state.tasks, key = { it.id }) { task ->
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
                                color = if (selected) AstraPalette.Cyan.copy(alpha = 0.08f) else AstraPalette.SurfaceVariant,
                                shape = RoundedCornerShape(12.dp),
                                border =
                                    BorderStroke(
                                        1.dp,
                                        if (selected) AstraPalette.Cyan else AstraPalette.Outline,
                                    ),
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
                                            fontFamily = FontFamily.Monospace,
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
            onDismissRequest = { showWorkspaceSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = AstraPalette.Surface,
        ) {
            WorkspaceInspectorSheetContent(vm = vm, onClose = { showWorkspaceSheet = false })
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
                if (selectedFile != null) {
                    IconButton(onClick = { vm.closeWorkspaceFile() }) {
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
                                "${selectedFile.sizeBytes} bytes" +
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
                    IconButton(onClick = { vm.loadWorkspaceFiles() }) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh workspace")
                    }
                }
                IconButton(onClick = onClose) {
                    Icon(Icons.Default.Close, contentDescription = "Close")
                }
            }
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
                    border = BorderStroke(1.dp, AstraPalette.Outline),
                ) {
                    if (selectedFile.isBinary) {
                        Box(Modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.Center) {
                            Text(
                                "Binary file (${selectedFile.sizeBytes} bytes) cannot be previewed as text.",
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
                val entries = state.workspaceListing?.entries.orEmpty()
                if (entries.isEmpty()) {
                    Box(modifier = Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                        Text(
                            "Workspace is empty. Ask Astra to create files or build an app!",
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
                                        .clickable(enabled = !entry.isDir) {
                                            vm.openWorkspaceFile(entry.relPath)
                                        },
                                color = AstraPalette.SurfaceVariant,
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, AstraPalette.Outline),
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
                                            text = entry.relPath,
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
                Text("You", style = MaterialTheme.typography.labelSmall, color = AstraPalette.Secondary)
                Text(item.text, style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

@Composable
private fun AssistantBubbleView(item: TimelineItem.AssistantBubble) {
    var reasoningExpanded by remember(item.itemId) { mutableStateOf(false) }

    Column(Modifier.fillMaxWidth().padding(4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "ASTRA",
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                color = AstraPalette.Cyan,
            )
            if (item.streaming) {
                Text(
                    "● streaming",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = AstraPalette.Emerald,
                )
            }
        }

        if (item.reasoning.isNotBlank()) {
            Surface(
                color = AstraPalette.SurfaceVariant,
                shape = RoundedCornerShape(10.dp),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clickable { reasoningExpanded = !reasoningExpanded },
            ) {
                Column(modifier = Modifier.padding(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "Reasoning",
                            style = MaterialTheme.typography.labelSmall,
                            color = AstraPalette.Secondary,
                        )
                        Icon(
                            if (reasoningExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = null,
                            tint = AstraPalette.Muted,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                    AnimatedVisibility(visible = reasoningExpanded) {
                        Text(
                            text = item.reasoning,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = AstraPalette.Secondary,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                    }
                }
            }
        }

        val displayText = if (item.streaming) "${item.text}▌" else item.text
        if (displayText.isNotBlank()) {
            Text(
                text = displayText,
                style = MaterialTheme.typography.bodyLarge,
                color = AstraPalette.Primary,
            )
        }

        item.metrics?.let { m ->
            Text(
                text =
                    "${"%.1f".format(m.genTokPerSec)} tok/s · ${m.completionTokens} tok · " +
                        "${m.ttftMs} ms TTFT",
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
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

    Surface(
        color = AstraPalette.SurfaceVariant,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, AstraPalette.Outline),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clickable { expanded = !expanded },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    Icons.Default.Build,
                    contentDescription = null,
                    tint = AstraPalette.Secondary,
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = item.name,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                    color = AstraPalette.Primary,
                    modifier = Modifier.weight(1f),
                )
                StatusPill(status, accent)
                item.durationMs?.let { ms ->
                    Text(
                        text = "${ms} ms",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = AstraPalette.Secondary,
                    )
                }
                Icon(
                    if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = null,
                    tint = AstraPalette.Muted,
                    modifier = Modifier.size(18.dp),
                )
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
                        Text("ARGUMENTS", style = MaterialTheme.typography.labelSmall, color = AstraPalette.Secondary)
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
                        Text("RESULT", style = MaterialTheme.typography.labelSmall, color = AstraPalette.Secondary)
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
                fontFamily = FontFamily.Monospace,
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
                fontFamily = FontFamily.Monospace,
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
