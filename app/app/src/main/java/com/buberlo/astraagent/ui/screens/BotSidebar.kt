package com.buberlo.astraagent.ui.screens

import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.filled.MenuOpen
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.buberlo.astraagent.data.*
import com.buberlo.astraagent.ui.ChatIndicator
import com.buberlo.astraagent.ui.CompanionPane
import com.buberlo.astraagent.ui.SidebarPage
import com.buberlo.astraagent.ui.botIndicator
import com.buberlo.astraagent.ui.chatIndicator
import com.buberlo.astraagent.ui.chatListTitle
import com.buberlo.astraagent.ui.description
import com.buberlo.astraagent.ui.relativeChatTime
import com.buberlo.astraagent.ui.spokenChatTime
import com.buberlo.astraagent.ui.theme.AstraPalette
import com.buberlo.astraagent.ui.theme.BotAccentPalette
import com.buberlo.astraagent.viewmodel.AstraViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

internal val avatarIcons = mapOf(
    "spark" to Icons.Default.AutoAwesome, "android" to Icons.Default.Android,
    "translate" to Icons.Default.Translate, "pen" to Icons.Default.Edit,
    "code" to Icons.Default.Code, "book" to Icons.AutoMirrored.Filled.MenuBook,
    "brain" to Icons.Default.Psychology, "wrench" to Icons.Default.Build,
    "chat" to Icons.AutoMirrored.Filled.Chat, "star" to Icons.Default.Star,
)

@Composable
internal fun BotAvatarView(bot: Bot) {
    val tint = BotAccentPalette.parse(bot.accentColor)
    Box(Modifier.size(32.dp).background(tint.copy(alpha = .16f), CircleShape), contentAlignment = Alignment.Center) {
        if (bot.avatar.kind == "emoji") Text(bot.avatar.value, maxLines = 1)
        else Icon(avatarIcons[bot.avatar.value] ?: Icons.Default.AutoAwesome, null, Modifier.size(19.dp), tint)
    }
}

@Composable
internal fun BotLabel(bot: Bot, modifier: Modifier) {
    Column(modifier) {
        Text(bot.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (bot.isArchived) {
            Text("Archived", style = MaterialTheme.typography.labelSmall, color = AstraPalette.Secondary)
        }
    }
}

@Composable
internal fun BotErrorMessage(vm: AstraViewModel) {
    val error by vm.botError.collectAsState()
    error?.let {
        Text(it, Modifier.padding(horizontal = 12.dp, vertical = 4.dp), color = AstraPalette.Amber,
            style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun BotSidebar(
    vm: AstraViewModel,
    page: SidebarPage,
    onPageChange: (SidebarPage) -> Unit,
    inSheet: Boolean,
    onCollapse: () -> Unit,
) {
    val bots by vm.bots.collectAsState()
    val id by vm.selectedBotId.collectAsState()
    val active = bots.find { it.id == id } ?: defaultBotAstra()
    val switching = page == SidebarPage.Bots
    val onChosen = {
        if (inSheet) onCollapse() else onPageChange(SidebarPage.Chats)
    }

    Column(Modifier.fillMaxSize().background(AstraPalette.Background)) {
        Row(Modifier.height(56.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).fillMaxHeight().clickable(
                    role = Role.Button,
                    onClickLabel = if (switching) "Show chats" else "Switch bot",
                    onClick = {
                        if (!switching) vm.refreshBots()
                        onPageChange(if (switching) SidebarPage.Chats else SidebarPage.Bots)
                    },
                ).padding(start = 12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                BotAvatarView(active)
                BotLabel(active, Modifier.weight(1f))
                Icon(if (switching) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null,
                    Modifier.size(18.dp), tint = AstraPalette.Secondary)
            }
            IconButton(onClick = onCollapse) {
                if (inSheet) Icon(Icons.Default.Close, "Close sidebar")
                else Icon(Icons.AutoMirrored.Filled.MenuOpen, "Collapse sidebar")
            }
        }
        BotErrorMessage(vm)
        if (switching) {
            BotSwitcher(vm, bots, id, onChosen)
        } else {
            if (!active.isArchived) FilledTonalButton(
                onClick = { vm.startNewTask(); onChosen() },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
            ) {
                Icon(Icons.Default.Add, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("New chat")
            }
            Text("Chats", Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp).semantics { heading() },
                style = MaterialTheme.typography.labelMedium, color = AstraPalette.Secondary)
            key(id) { ChatList(vm, id, onChosen) }
        }
    }
}

@Composable
private fun BotSwitcher(vm: AstraViewModel, bots: List<Bot>, id: String, onChosen: () -> Unit) {
    val streaming by remember(vm) { vm.agent.map { it.isStreaming }.distinctUntilChanged() }
        .collectAsState(initial = vm.agent.value.isStreaming)
    val statuses by vm.botStatuses.collectAsState()
    LazyColumn {
        items(bots, key = { it.id }) { bot ->
            val active = bot.id == id
            val indicator = botIndicator(statuses[bot.id].orEmpty(), bot.runningCount > 0 || (active && streaming))
            Row(
                Modifier.fillMaxWidth().background(if (active) AstraPalette.SurfaceElevated else AstraPalette.Background),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    Modifier.weight(1f).heightIn(min = 48.dp)
                        .clickable { vm.selectBot(bot.id); onChosen() }
                        .semantics {
                            selected = active
                            indicator.description(active)?.let { stateDescription = it }
                        }.padding(start = 12.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    BotAvatarView(bot)
                    BotLabel(bot, Modifier.weight(1f))
                    IndicatorDot(indicator)
                    if (active) Icon(Icons.Default.Check, null, Modifier.size(18.dp), tint = AstraPalette.Accent)
                }
                BotMenu(vm, bot, onChosen)
            }
        }
        item {
            HorizontalDivider(color = AstraPalette.Hairline)
            TextButton(onClick = { onChosen(); vm.openCompanionPane(CompanionPane.BotEditor()) },
                modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Default.Add, null)
                Text("New Bot")
            }
        }
    }
}

@Composable
private fun ChatList(vm: AstraViewModel, botId: String, onChosen: () -> Unit) {
    val tasks by vm.tasksForSelectedBot.collectAsState()
    val activeTaskId by remember(vm) { vm.agent.map { it.activeTaskId }.distinctUntilChanged() }
        .collectAsState(initial = vm.agent.value.activeTaskId)
    val chats = remember(tasks, botId) {
        tasks.filter { it.botId == botId }.sortedByDescending { it.updatedAt }
    }
    if (chats.isEmpty()) {
        Text("No chats yet", Modifier.padding(16.dp), color = AstraPalette.Secondary,
            style = MaterialTheme.typography.bodySmall)
        return
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val now by produceState(System.currentTimeMillis(), lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                value = System.currentTimeMillis()
                delay(60_000)
            }
        }
    }
    LazyColumn {
        items(chats, key = { it.id }) { task ->
            ChatRow(task, task.id == activeTaskId, now) { vm.selectTask(task.id); onChosen() }
        }
    }
}

@Composable
private fun ChatRow(task: TaskSummary, active: Boolean, now: Long, onClick: () -> Unit) {
    val indicator = chatIndicator(task.status)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .background(if (active) AstraPalette.SurfaceElevated else AstraPalette.Background)
            .clickable(onClick = onClick)
            .semantics {
                selected = active
                indicator.description(active)?.let { stateDescription = it }
            }.padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.size(8.dp), contentAlignment = Alignment.Center) {
            IndicatorDot(indicator)
        }
        Text(remember(task.title, task.preview) { chatListTitle(task.title, task.preview) },
            Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        val time = relativeChatTime(task.updatedAt, now)
        if (time.isNotEmpty()) Text(time, Modifier.clearAndSetSemantics { text = AnnotatedString(spokenChatTime(time)) },
            style = MaterialTheme.typography.labelSmall, color = AstraPalette.Secondary, maxLines = 1)
    }
}

@Composable
private fun IndicatorDot(indicator: ChatIndicator) {
    when (indicator) {
        ChatIndicator.Running -> {
            val alpha by rememberInfiniteTransition(label = "Chat").animateFloat(
                .4f, 1f, infiniteRepeatable(tween(850), RepeatMode.Reverse), label = "Running",
            )
            Box(Modifier.size(8.dp).drawBehind { drawCircle(AstraPalette.Accent, alpha = alpha) })
        }
        ChatIndicator.Waiting -> Box(Modifier.size(6.dp).background(AstraPalette.Amber, CircleShape))
        ChatIndicator.Failed -> Box(Modifier.size(6.dp).background(AstraPalette.Crimson.copy(alpha = .7f), CircleShape))
        ChatIndicator.None -> Unit
    }
}

@Composable
private fun BotMenu(vm: AstraViewModel, bot: Bot, onChosen: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<String?>(null) }
    Box {
        IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "Manage ${bot.name}") }
        DropdownMenu(menu, { menu = false }) {
            if (!bot.isArchived) DropdownMenuItem({ Text("Edit") }, {
                menu = false
                onChosen()
                vm.openCompanionPane(CompanionPane.BotEditor(bot.id))
            })
            DropdownMenuItem({ Text("Duplicate") }, {
                menu = false
                val name = duplicateBotName(bot.name, vm.bots.value)
                vm.createBot(bot.createRequest().copy(name = name))
            })
            if (!bot.isArchived) DropdownMenuItem({ Text("Delete") }, { menu = false; confirm = "Delete" }, enabled = bot.id != "astra")
            if (bot.isBuiltin) DropdownMenuItem({ Text("Reset") }, { menu = false; confirm = "Reset" })
        }
    }
    confirm?.let { BotConfirmation(vm, bot, it, { confirm = null }) }
}

@Composable
internal fun BotConfirmation(vm: AstraViewModel, bot: Bot, action: String, dismiss: () -> Unit, after: () -> Unit = {}) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("$action ${bot.name}?") },
        text = { Text(if (action == "Reset") "Restore the built-in settings?" else "Your chats will be kept.") },
        confirmButton = {
            TextButton(onClick = {
                dismiss()
                if (action == "Reset") vm.resetBot(bot.id, after) else vm.deleteBot(bot.id, onSuccess = after)
            }) { Text(action, color = AstraPalette.Crimson) }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } },
    )
}
