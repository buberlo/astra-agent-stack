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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.buberlo.astraagent.data.*
import com.buberlo.astraagent.ui.CompanionPane
import com.buberlo.astraagent.ui.theme.AstraPalette
import com.buberlo.astraagent.ui.theme.BotAccentPalette
import com.buberlo.astraagent.viewmodel.AstraViewModel
import java.text.DateFormat
import java.util.Date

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
internal fun BotSidebar(vm: AstraViewModel, onCollapse: () -> Unit, onChosen: () -> Unit) {
    val bots by vm.bots.collectAsState()
    val id by vm.selectedBotId.collectAsState()
    val tasks by vm.tasksForSelectedBot.collectAsState()
    val state by vm.agent.collectAsState()
    val error by vm.botError.collectAsState()
    val statuses by vm.botStatuses.collectAsState()
    val chats = remember(tasks, id) {
        tasks.filter { it.botId == id }.sortedWith(compareByDescending<TaskSummary> { it.status == "running" }.thenByDescending { it.updatedAt })
    }
    Column(Modifier.fillMaxSize().background(AstraPalette.Background)) {
        Row(Modifier.height(56.dp).padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Bots", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            IconButton(onClick = onCollapse) { Icon(Icons.AutoMirrored.Filled.MenuOpen, "Collapse bots") }
        }
        LazyColumn {
            if (error != null) item { Text(error.orEmpty(), Modifier.padding(12.dp), color = AstraPalette.Amber) }
            items(bots, key = { "bot_${it.id}" }) { bot ->
                val selected = bot.id == id
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .background(if (selected) AstraPalette.SurfaceHighlight else AstraPalette.Background)
                        .drawBehind { if (selected) drawRect(AstraPalette.Accent, size = Size(2.dp.toPx(), size.height)) }
                        .clickable { vm.selectBot(bot.id); onChosen() }.padding(start = 12.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    BotAvatarView(bot)
                    Text(bot.name, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    when {
                        bot.runningCount > 0 || (selected && state.isStreaming) || statuses[bot.id] == "running" -> {
                            val alpha by rememberInfiniteTransition(label = "Bot").animateFloat(
                                .35f, 1f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "Running",
                            )
                            StatusDot(AstraPalette.Accent.copy(alpha = alpha))
                        }
                        statuses[bot.id] == "waiting" -> StatusDot(AstraPalette.Amber)
                        statuses[bot.id] == "failed" -> StatusDot(AstraPalette.Crimson)
                    }
                    BotMenu(vm, bot, onChosen)
                }
            }
            item {
                TextButton(onClick = { onChosen(); vm.openCompanionPane(CompanionPane.BotEditor()) }) {
                    Icon(Icons.Default.Add, null)
                    Text("New Bot")
                }
                HorizontalDivider(color = AstraPalette.Hairline)
                Text("Chats · ${bots.find { it.id == id }?.name ?: id}", Modifier.padding(16.dp), style = MaterialTheme.typography.titleSmall)
                TextButton(onClick = { vm.startNewTask(); onChosen() }) {
                    Icon(Icons.Default.Add, null)
                    Text("New chat")
                }
            }
            val date = DateFormat.getDateInstance(DateFormat.MEDIUM)
            chats.groupBy { if (it.status == "running") "Running" else date.format(Date((it.updatedAt * 1000).toLong())) }
                .forEach { (day, rows) ->
                    item { Text(day, Modifier.padding(12.dp), style = MaterialTheme.typography.labelSmall, color = AstraPalette.Secondary) }
                    items(rows, key = { "chat_${it.id}" }) { task ->
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .background(if (state.activeTaskId == task.id) AstraPalette.SurfaceElevated else AstraPalette.Background)
                            .clickable { vm.selectTask(task.id); onChosen() }.padding(horizontal = 16.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (task.status == "running") StatusDot(AstraPalette.Accent)
                            Text(task.title.ifBlank { task.preview }, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
        }
    }
}

@Composable
private fun BotMenu(vm: AstraViewModel, bot: Bot, onChosen: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<String?>(null) }
    Box {
        IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "Manage ${bot.name}") }
        DropdownMenu(menu, { menu = false }) {
            DropdownMenuItem({ Text("Edit") }, {
                menu = false
                onChosen()
                vm.openCompanionPane(CompanionPane.BotEditor(bot.id))
            })
            DropdownMenuItem({ Text("Duplicate") }, {
                menu = false
                val names = vm.bots.value.map { it.name.lowercase() }
                val name = generateSequence(1) { it + 1 }.map { bot.name + " copy" + if (it == 1) "" else " $it" }
                    .first { it.lowercase() !in names }
                vm.createBot(bot.createRequest().copy(name = name))
            })
            DropdownMenuItem({ Text("Delete") }, { menu = false; confirm = "Delete" }, enabled = bot.id != "astra")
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
