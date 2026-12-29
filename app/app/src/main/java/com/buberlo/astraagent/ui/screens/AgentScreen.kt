package com.buberlo.astraagent.ui.screens

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.activity.findViewTreeOnBackPressedDispatcherOwner
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.*
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.slideInHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.buberlo.astraagent.data.*
import com.buberlo.astraagent.ui.CompanionPane
import com.buberlo.astraagent.ui.SidebarPage
import com.buberlo.astraagent.ui.chatListTitle
import com.buberlo.astraagent.ui.runDeviceAction
import com.buberlo.astraagent.ui.shouldAutoCollapseBotSidebar
import com.buberlo.astraagent.ui.showTopBarBotControls
import com.buberlo.astraagent.ui.theme.AstraPalette
import com.buberlo.astraagent.ui.toolLabel
import com.buberlo.astraagent.viewmodel.AgentUiState
import com.buberlo.astraagent.viewmodel.AstraViewModel
import com.buberlo.astraagent.viewmodel.TimelineItem
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AgentScreen(vm: AstraViewModel) {
    val state by vm.agent.collectAsState()
    val dashboard by vm.dashboard.collectAsState()
    val bots by vm.bots.collectAsState()
    val botId by vm.selectedBotId.collectAsState()
    val bot = bots.find { it.id == botId } ?: defaultBotAstra()
    val pane by vm.companionPane.collectAsState()
    val expanded by vm.botSidebarExpanded.collectAsState()
    val wide = LocalWideLayout.current
    val ime = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    var sheetPage by rememberSaveable { mutableStateOf<SidebarPage?>(null) }
    var focusPath by rememberSaveable { mutableStateOf<String?>(null) }
    var attaching by rememberSaveable { mutableStateOf(false) }
    fun workspace(path: String? = null, attach: Boolean = false) {
        focusPath = path
        attaching = attach
        vm.openCompanionPane(CompanionPane.Workspace)
    }
    val artifacts = remember(state.timeline) {
        state.timeline.asReversed().mapNotNull { (it as? TimelineItem.ToolCallCard)?.artifact }
            .distinctBy { it.path }
    }
    val history = remember(state.activeTaskId) { CanvasHistory() }
    var canvasPreference by rememberSaveable(wide, state.chatSession) { mutableStateOf<Boolean?>(null) }
    val canvas = pane == CompanionPane.None && (canvasPreference ?: (wide && artifacts.isNotEmpty()))
    val canvasPanel: @Composable () -> Unit = {
        key(state.activeTaskId) {
            CanvasPanel(vm, state.activeTaskId, artifacts, history, close = { canvasPreference = false }) { path ->
                if (!wide) canvasPreference = false
                workspace()
                vm.loadWorkspaceFiles(path.substringBeforeLast('/', "."))
                vm.openWorkspaceFile(path)
            }
        }
    }
    LaunchedEffect(dashboard.daemonReachable, state.isStreaming) {
        if (dashboard.daemonReachable && !state.isStreaming) vm.loadWorkspaceFiles(state.workspaceListing?.path ?: ".")
    }
    BackHandler(pane != CompanionPane.None) { vm.closeCompanionPane() }
    val panel: @Composable () -> Unit = {
        when (val current = pane) {
            is CompanionPane.BotEditor -> key(current.botId) { BotEditorSheet(vm, current.botId) }
            CompanionPane.Workspace -> WorkspacePanel(vm, focusPath, attaching)
            CompanionPane.None -> Unit
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize().background(AstraPalette.Background)) {
        val auto = shouldAutoCollapseBotSidebar((maxWidth + 84.dp).value.toInt(), pane != CompanionPane.None || canvas, ime)
        val sidebar = wide && expanded && !auto
        LaunchedEffect(sidebar) {
            if (sidebar) sheetPage = null
        }
        fun openSidebar(page: SidebarPage) {
            vm.refreshBots()
            vm.refreshTasks()
            if (page == SidebarPage.Chats && wide && !auto) vm.setBotSidebarExpanded(true)
            else sheetPage = page
        }
        Row(Modifier.fillMaxSize()) {
            if (sidebar) {
                Row(Modifier.width(272.dp)) {
                    Box(Modifier.weight(1f)) {
                        var page by rememberSaveable { mutableStateOf(sheetPage ?: SidebarPage.Chats) }
                        BackHandler(page == SidebarPage.Bots) { page = SidebarPage.Chats }
                        BotSidebar(vm, page, onPageChange = { page = it }, inSheet = false,
                            onCollapse = { vm.setBotSidebarExpanded(false) })
                    }
                    VerticalDivider(color = AstraPalette.Hairline)
                }
            }
            Column(Modifier.weight(1f).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                ChatTopBar(vm, state, bot, sidebar, ::openSidebar, { workspace() }, canvas) {
                    vm.closeCompanionPane()
                    canvasPreference = !canvas
                }
                Column(Modifier.widthIn(max = 800.dp).fillMaxSize()) {
                    if (!sidebar && sheetPage == null && bot.isArchived && bot.isBuiltin && state.activeTaskId != null) {
                        BotErrorMessage(vm)
                    }
                    state.error?.takeUnless { it == (state.timeline.lastOrNull() as? TimelineItem.ErrorCard)?.message }?.let {
                        Text(it, Modifier.padding(12.dp), color = AstraPalette.Amber, maxLines = 3)
                    }
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        if (state.timeline.isEmpty() && !state.isStreaming && state.activeTaskId == null) EmptyChat(bot, vm, ime)
                        else key(botId, state.activeTaskId) { Timeline(vm, state, bot.name) { workspace(it) } }
                    }
                    if (!bot.isArchived || state.activeTaskId != null) {
                        ChatComposer(vm, state, bot.name) { workspace(attach = true) }
                    }
                }
            }
            if (wide && canvas) {
                VerticalDivider(color = AstraPalette.Hairline)
                Surface(Modifier.weight(.88f).fillMaxHeight(), color = AstraPalette.Surface) { canvasPanel() }
            }
            if (wide) {
                val width = if (pane is CompanionPane.BotEditor) 440.dp else 420.dp
                AnimatedVisibility(pane != CompanionPane.None, enter = expandHorizontally(expandFrom = Alignment.End) +
                    slideInHorizontally { it }, exit = ExitTransition.None) {
                    Row(Modifier.width(width).fillMaxHeight().background(AstraPalette.Surface)) {
                        VerticalDivider(color = AstraPalette.Hairline)
                        panel()
                    }
                }
            }
        }
        if (!wide && canvas) {
            androidx.compose.ui.window.Dialog(
                onDismissRequest = { canvasPreference = false },
                properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
            ) {
                Surface(Modifier.fillMaxSize(), color = AstraPalette.Surface) {
                    Box(Modifier.fillMaxSize().safeDrawingPadding()) { canvasPanel() }
                }
            }
        }
        val page = sheetPage
        if (!sidebar && page != null) {
            SidebarSheet(vm, page) { sheetPage = it }
        } else if (!wide && pane != CompanionPane.None) {
            ModalBottomSheet(onDismissRequest = vm::closeCompanionPane, containerColor = AstraPalette.Surface,
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) { panel() }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SidebarSheet(vm: AstraViewModel, page: SidebarPage, onPageChange: (SidebarPage?) -> Unit) {
    ModalBottomSheet(
        onDismissRequest = { onPageChange(null) },
        containerColor = AstraPalette.Background,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        properties = ModalBottomSheetProperties(shouldDismissOnBackPress = false),
    ) {
        // Handle Back in the dialog window. On Android 13+ the sheet's own platform
        // callback would otherwise take precedence over BackHandler.
        val owner = LocalView.current.findViewTreeOnBackPressedDispatcherOwner()
            ?: LocalOnBackPressedDispatcherOwner.current
        if (owner != null) {
            CompositionLocalProvider(LocalOnBackPressedDispatcherOwner provides owner) {
                BackHandler { onPageChange(page.onBack()) }
            }
        }
        BotSidebar(vm, page, onPageChange = onPageChange, inSheet = true, onCollapse = { onPageChange(null) })
    }
}

internal fun AgentUiState.chatTopBarTitle(bot: Bot): String {
    val taskId = activeTaskId ?: return bot.name
    val preview = tasks.find { it.id == taskId && it.botId == bot.id }?.preview.orEmpty()
    return chatListTitle(activeTaskTitle, preview)
}

@Composable
private fun ChatTopBar(vm: AstraViewModel, state: AgentUiState, bot: Bot, sidebar: Boolean,
    openSidebar: (SidebarPage) -> Unit, workspace: () -> Unit, canvas: Boolean, toggleCanvas: () -> Unit) {
    val unseen by vm.unseenWorkspaceCount.collectAsState()
    var menu by remember(bot.id, bot.isArchived) { mutableStateOf(false) }
    var confirm by remember(bot.id, bot.isArchived) { mutableStateOf<String?>(null) }
    BoxWithConstraints(Modifier.fillMaxWidth().height(56.dp)) {
        val compact = maxWidth < 398.dp || (maxWidth < 438.dp && state.incognito)
        val showControls = showTopBarBotControls(sidebar)
        val canRestart = !state.isStreaming && !bot.isArchived
        Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            if (showControls) {
                IconButton(onClick = { openSidebar(SidebarPage.Chats) }) { Icon(Icons.Default.Menu, "Show chats") }
                Row(Modifier.weight(1f).height(48.dp).clickable { openSidebar(SidebarPage.Bots) }.padding(start = 4.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    BotAvatarView(bot)
                    BotLabel(bot, Modifier.weight(1f, fill = false))
                    Icon(Icons.Default.ExpandMore, "Switch bot", Modifier.size(18.dp))
                }
                if (!compact && !bot.isArchived) IconButton(onClick = { vm.startNewTask() }) {
                    Icon(Icons.Default.Edit, "New chat")
                }
            } else {
                val title = remember(state.activeTaskId, state.activeTaskTitle, state.tasks, bot.id, bot.name) {
                    state.chatTopBarTitle(bot)
                }
                Text(title, Modifier.weight(1f).padding(start = 16.dp),
                    style = MaterialTheme.typography.titleSmall,
                    color = if (state.activeTaskId == null) AstraPalette.Secondary else AstraPalette.Primary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            IconButton(onClick = toggleCanvas) {
                Icon(Icons.Default.VerticalSplit, if (canvas) "Hide canvas" else "Open canvas",
                    tint = if (canvas) AstraPalette.Accent else AstraPalette.Secondary)
            }
            if (state.incognito && !compact) {
                Surface(onClick = { confirm = "mode" }, enabled = canRestart,
                    color = AstraPalette.Incognito.copy(alpha = .16f), shape = CircleShape) {
                    Text("Incognito", Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                        style = MaterialTheme.typography.labelMedium, color = AstraPalette.Incognito)
                }
            } else IconButton(onClick = { confirm = "mode" }, enabled = canRestart) {
                Icon(Icons.Default.VisibilityOff, "Incognito", tint = if (state.incognito) AstraPalette.Incognito else AstraPalette.Secondary)
            }
            IconButton(onClick = workspace) {
                Box {
                    Icon(Icons.Default.FolderOpen, "Workspace")
                    if (unseen > 0) Box(Modifier.align(Alignment.TopEnd).size(7.dp).background(AstraPalette.Accent, CircleShape))
                }
            }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "Chat options") }
                DropdownMenu(menu, { menu = false }) {
                    if (bot.isArchived) {
                        DropdownMenuItem({ Text("Back to Astra") }, { menu = false; vm.selectBot("astra") })
                        if (bot.isBuiltin) DropdownMenuItem({ Text("Reset bot") }, { menu = false; confirm = "reset" })
                    } else {
                        if (showControls && compact) DropdownMenuItem({ Text("New chat") },
                            { menu = false; vm.startNewTask() })
                        DropdownMenuItem({ Text("Bot settings") }, {
                            menu = false
                            vm.openCompanionPane(CompanionPane.BotEditor(bot.id))
                        })
                        DropdownMenuItem({ Text("Clear chat") }, { menu = false; confirm = "clear" }, enabled = canRestart)
                    }
                }
            }
        }
    }
    confirm?.let { action ->
        if (action == "reset") {
            BotConfirmation(vm, bot, "Reset", { confirm = null })
            return@let
        }
        val mode = action == "mode"
        AlertDialog(onDismissRequest = { confirm = null },
            title = { Text(if (!mode) "Clear chat?" else if (state.incognito) "Resume memory?" else "Start incognito chat?") },
            text = { Text(if (mode && !state.incognito) "Memory paused · Chat history saved. This starts a new chat."
                else "Start a new chat? Your current chat stays in history.") },
            confirmButton = {
                TextButton(onClick = {
                    confirm = null
                    if (!mode) vm.setDraft("")
                    vm.startNewTask(if (mode) !state.incognito else state.incognito)
                }) { Text("New chat") }
            }, dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } })
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EmptyChat(bot: Bot, vm: AstraViewModel, ime: Boolean) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        if (bot.isArchived) {
            var reset by remember(bot.id) { mutableStateOf(false) }
            val error by vm.botError.collectAsState()
            Text("Archived bot", style = MaterialTheme.typography.headlineSmall)
            Text(if (bot.chatCount > 0) "Choose an existing chat from history." else "No saved chats.",
                color = AstraPalette.Secondary)
            error?.let { Text(it, color = AstraPalette.Amber) }
            TextButton(onClick = { vm.selectBot("astra") }) { Text("Back to Astra") }
            if (bot.isBuiltin) {
                TextButton(onClick = { reset = true }) { Text("Reset bot") }
                if (reset) BotConfirmation(vm, bot, "Reset", { reset = false })
            }
            return@Column
        }
        Text("What can I help you do?", style = MaterialTheme.typography.headlineSmall)
        Text(if (bot.id == "astra") "Running on your tablet" else listOf(bot.name, bot.description).filter(String::isNotBlank).joinToString(" · "),
            Modifier.padding(vertical = 10.dp), color = AstraPalette.Secondary)
        if (!ime && vm.getDraft().isBlank()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), maxItemsInEachRow = 2) {
                bot.starterPrompts.forEach { prompt ->
                    SuggestionChip(onClick = { vm.setDraft(prompt) }, label = { Text(prompt) })
                }
            }
        }
    }
}

internal fun groupActivity(timeline: List<TimelineItem>): List<List<TimelineItem>> {
    val groups = mutableListOf<MutableList<TimelineItem>>()
    var activity = false
    for (item in timeline) {
        val step = item is TimelineItem.ToolCallCard || item is TimelineItem.StepChip
        if (step && activity) groups.last().add(item) else groups.add(mutableListOf(item))
        activity = step
    }
    return groups
}

@Composable
private fun Timeline(vm: AstraViewModel, state: AgentUiState, botName: String, openBuild: (String) -> Unit) {
    val groups = remember(state.timeline, state.isStreaming) {
        // The live card replaces ephemeral step chips while the turn is in flight.
        groupActivity(if (state.isStreaming) state.timeline.filterNot { it is TimelineItem.StepChip } else state.timeline)
    }
    val live = state.activity
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var follow by remember { mutableStateOf(true) }
    val threshold = with(LocalDensity.current) { 64.dp.roundToPx() }
    LaunchedEffect(list, threshold) {
        snapshotFlow {
            val info = list.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()
            val nearEnd = last != null && last.index >= info.totalItemsCount - 2 &&
                last.offset + last.size <= info.viewportEndOffset + threshold
            list.isScrollInProgress to nearEnd
        }.collect { (scrolling, nearEnd) ->
            if (scrolling || nearEnd) follow = nearEnd
        }
    }
    suspend fun latest() {
        list.scrollToItem(groups.size + if (live != null) 1 else 0)
    }
    val loading = state.activeTaskStatus == "loading"
    LaunchedEffect(live != null, loading) {
        if (live != null && !loading) {
            list.animateScrollToItem(groups.size + 1)
            follow = true
        }
    }
    LaunchedEffect(groups, live?.target, live?.tokens == 0) {
        if (follow && !list.isScrollInProgress) latest()
    }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp), state = list,
            contentPadding = PaddingValues(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            itemsIndexed(groups, key = { _, group -> group.first().itemId }) { index, group ->
                when (val item = group.first()) {
                    is TimelineItem.UserBubble -> UserBubbleView(item)
                    is TimelineItem.AssistantBubble -> AssistantBubbleView(item)
                    is TimelineItem.Confirmation -> DeviceActionCard(vm, state, item.proposal)
                    is TimelineItem.ErrorCard -> ErrorCardView(item, vm, state)
                    else -> AgentActivityGroup(vm, group, state.isStreaming && index == groups.lastIndex &&
                        (group.last() as? TimelineItem.ToolCallCard)?.inProgress == true, openBuild)
                }
            }
            if (live != null) item(key = "activity") { ActivityBanner(live, botName) }
            // A stable end target also works when the last response is taller than the viewport.
            item(key = "end") { Spacer(Modifier.height(1.dp)) }
        }
        if (!follow && list.canScrollForward) FilledTonalButton(
            onClick = { scope.launch { latest(); follow = true } }, modifier = Modifier.align(Alignment.BottomCenter),
        ) { Text("↓ Latest") }
    }
}

@Composable
private fun ActivityBanner(live: LiveActivity, botName: String) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                now = System.currentTimeMillis()
                delay(1000)
            }
        }
    }
    val pulse = rememberInfiniteTransition(label = "Live activity")
    val opacity by pulse.animateFloat(.35f, 1f,
        infiniteRepeatable(tween(850), RepeatMode.Reverse), label = "Pulse")
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp), color = AstraPalette.Surface,
        border = BorderStroke(1.dp, AstraPalette.Accent.copy(alpha = .32f))) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                Box(Modifier.size(10.dp).drawBehind { drawCircle(AstraPalette.Accent, alpha = opacity) })
                Surface(shape = CircleShape, color = AstraPalette.Accent.copy(alpha = .12f),
                    modifier = Modifier.weight(1f, fill = false)) {
                    Text(botName, Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                        style = MaterialTheme.typography.labelMedium, color = AstraPalette.Accent,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.weight(1f))
                Text(live.elapsed(now), fontFamily = FontFamily.Monospace, color = AstraPalette.Accent)
            }
            Text(live.label, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (live.phase == "tool_running" && live.target.isNotBlank()) {
                Text(live.target, fontFamily = FontFamily.Monospace, color = AstraPalette.Secondary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(live.telemetry, style = MaterialTheme.typography.bodySmall, color = AstraPalette.Secondary)
        }
    }
}

internal fun activitySummary(group: List<TimelineItem>, running: Boolean): String {
    val tools = group.filterIsInstance<TimelineItem.ToolCallCard>()
    val count = tools.size.coerceAtLeast(1)
    val failures = tools.count { it.ok == false }
    val writes = tools.count { it.name == "write_file" && it.ok == true }
    val last = group.lastOrNull()
    val label = when {
        last is TimelineItem.StepChip -> last.message.ifBlank { last.phase }
        last is TimelineItem.ToolCallCard && last.name == "build_android_apk" && last.inProgress -> "Building Android app"
        last is TimelineItem.ToolCallCard -> toolLabel(last.name, last.ok)
        else -> "Working"
    }
    return if (running) "$label · Step $count" else buildString {
        append(if (count == 1) "1 step completed" else "$count steps completed")
        if (failures > 0) append(" · $failures failed")
        if (writes > 0) append(if (writes == 1) " · 1 file created" else " · $writes files created")
    }
}

@Composable
private fun AgentActivityGroup(vm: AstraViewModel, group: List<TimelineItem>, running: Boolean, openBuild: (String) -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val tools = group.filterIsInstance<TimelineItem.ToolCallCard>()
    val summary = if (running) "Tool details · ${tools.size}" else activitySummary(group, false)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.heightIn(min = 48.dp).clickable { expanded = !expanded },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null)
            Text(summary, color = AstraPalette.Secondary, style = MaterialTheme.typography.bodySmall)
        }
        if (expanded) group.forEach { item ->
            when (item) {
                is TimelineItem.ToolCallCard -> ToolCallCardView(item, vm)
                is TimelineItem.StepChip -> Text(item.message.ifBlank { item.phase })
                else -> Unit
            }
        }
        tools.forEach { tool -> tool.builtApkPath?.let { ApkResultCard(vm, it, openBuild) } }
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
            Row(Modifier.clickable { reasoningExpanded = !reasoningExpanded }.heightIn(min = 48.dp),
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
            Box(
                Modifier.clickable { details = !details }.heightIn(min = 48.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(
                    "%.1f tok/s".format(m.genTokPerSec) + if (details) " · ${m.completionTokens} tok · ${m.ttftMs} ms TTFT" else "",
                    style = MaterialTheme.typography.labelSmall,
                    color = AstraPalette.Secondary,
                )
            }
        }
    }
}

@Composable
private fun ToolCallCardView(
    item: TimelineItem.ToolCallCard,
    vm: AstraViewModel,
) {
    var expanded by rememberSaveable(item.itemId) { mutableStateOf(false) }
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
                    ) {
                        Icon(
                            Icons.Default.ContentCopy,
                            contentDescription = "Copy",
                            tint = AstraPalette.Secondary,
                            modifier = Modifier.size(16.dp),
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
private fun ErrorCardView(item: TimelineItem.ErrorCard, vm: AstraViewModel, state: AgentUiState) {
    var details by rememberSaveable { mutableStateOf(false) }
    AstraCard(border = BorderStroke(1.dp, AstraPalette.Crimson.copy(alpha = .28f))) {
        Column {
            Text(item.message, style = MaterialTheme.typography.bodyMedium)
            if (details) Text(item.code, color = AstraPalette.Crimson)
            Row {
                TextButton(onClick = { details = !details }) { Text("Details") }
                val prompt = state.timeline.takeWhile { it != item }.filterIsInstance<TimelineItem.UserBubble>().lastOrNull()
                if (prompt != null) TextButton(onClick = { vm.setDraft(prompt.text) }, enabled = vm.getDraft().isBlank()) {
                    Text("Edit prompt")
                }
            }
        }
    }
}

@Composable
private fun DeviceActionCard(vm: AstraViewModel, state: AgentUiState, action: DeviceActionProposal) {
    val context = LocalContext.current
    val key = "${state.activeTaskId}:${action.id}"
    if (key in state.handledActions) {
        if ("dismissed:$key" in state.handledActions) StatusPill("Dismissed", AstraPalette.Secondary)
        else StatusPill("✓ Done", AstraPalette.Emerald)
        return
    }
    var expanded by rememberSaveable(key) { mutableStateOf(false) }
    val icon = when (action.type) {
        DeviceActionType.COPY_CLIPBOARD -> Icons.Default.ContentCopy
        DeviceActionType.SET_ALARM -> Icons.Default.Alarm
        DeviceActionType.CREATE_CALENDAR_EVENT -> Icons.Default.CalendarToday
        DeviceActionType.OPEN_URL -> Icons.Default.Link
        DeviceActionType.SHARE_TEXT -> Icons.Default.Share
    }
    Surface(color = AstraPalette.Surface, shape = MaterialTheme.shapes.medium) {
        Column(Modifier.fillMaxWidth().drawBehind {
            drawRect(AstraPalette.Accent, size = Size(3.dp.toPx(), size.height))
        }.padding(12.dp)) {
            Row(Modifier.heightIn(min = 48.dp).clickable { expanded = !expanded },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(icon, null, tint = AstraPalette.Accent)
                Text(action.summary, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, "Details")
            }
            if (expanded) Text(listOf(action.summary, action.details).filter { it.isNotBlank() }.joinToString("\n"),
                Modifier.heightIn(max = 200.dp).verticalScroll(rememberScrollState()), style = MaterialTheme.typography.bodySmall)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { vm.markDeviceActionHandled(key, dismissed = true) }) { Text("Dismiss") }
                Button(onClick = {
                    if (!vm.isDeviceActionHandled(key) && context.runDeviceAction(action)) vm.markDeviceActionHandled(key)
                }) { Text(action.type.verb()) }
            }
        }
    }
}
