package com.buberlo.astraagent.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.buberlo.astraagent.data.*
import com.buberlo.astraagent.ui.theme.AstraPalette
import com.buberlo.astraagent.ui.theme.BotAccentPalette
import com.buberlo.astraagent.viewmodel.AstraViewModel
import kotlin.math.roundToInt

internal fun Bot.createRequest() = BotCreateRequest(
    name.trim(), description, avatar, accentColor, systemPrompt, temperature, maxTokens,
    modelId, toolProfile, allowedTools, memoryMode, starterPrompts,
)

internal fun Bot.updateRequest() = BotUpdateRequest(
    name.trim(), description, avatar, accentColor, systemPrompt, temperature, maxTokens,
    toolProfile = toolProfile, allowedTools = allowedTools, memoryMode = memoryMode, starterPrompts = starterPrompts,
    clearTemperature = temperature == null, clearMaxTokens = maxTokens == null, clearAllowedTools = allowedTools == null,
)

private const val MaxBotNameLength = 40

internal fun duplicateBotName(name: String, bots: List<Bot>): String {
    val names = bots.filterNot { it.isArchived }.map { it.name.trim().lowercase() }.toSet()
    return generateSequence(1) { it + 1 }.map { n ->
        val suffix = if (n == 1) " copy" else " copy $n"
        name.take(MaxBotNameLength - suffix.length).trimEnd { it.isWhitespace() || it.isHighSurrogate() } + suffix
    }.first { it.lowercase() !in names }
}

internal fun botNameError(name: String, id: String?, bots: List<Bot>) = when {
    name.isBlank() -> "Name is required"
    name.length > MaxBotNameLength -> "Name must be $MaxBotNameLength characters or fewer"
    bots.any { !it.isArchived && it.id != id && it.name.trim().equals(name.trim(), ignoreCase = true) } -> "Name already in use"
    else -> null
}

internal fun botDescriptionError(description: String) =
    if (description.length > 140) "Description must be 140 characters or fewer" else null

internal fun botPromptError(prompt: String) =
    if (prompt.length > 8000) "Instructions must be 8000 characters or fewer" else null

internal fun roundedTemperature(temperature: Float) = (temperature * 100f).roundToInt() / 100.0

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BotEditorSheet(vm: AstraViewModel, botId: String?) {
    val bots by vm.bots.collectAsState()
    val profiles by vm.toolProfiles.collectAsState()
    val saving by vm.savingBot.collectAsState()
    val error by vm.botError.collectAsState()
    val existing = bots.find { it.id == botId && !it.isArchived }
    if (botId != null && existing == null) {
        TextButton(onClick = vm::closeCompanionPane) { Text("Bot unavailable · Close") }
        return
    }
    val initial = existing ?: Bot("", "")
    var name by rememberSaveable { mutableStateOf(initial.name) }
    var description by rememberSaveable { mutableStateOf(initial.description) }
    var icon by rememberSaveable { mutableStateOf(initial.avatar.value.takeIf { initial.avatar.kind == "icon" } ?: "spark") }
    var emoji by rememberSaveable { mutableStateOf(initial.avatar.value.takeIf { initial.avatar.kind == "emoji" }.orEmpty()) }
    var accent by rememberSaveable { mutableStateOf(initial.accentColor) }
    var prompt by rememberSaveable { mutableStateOf(initial.systemPrompt) }
    var profile by rememberSaveable { mutableStateOf(initial.toolProfile) }
    var tools by rememberSaveable { mutableStateOf(initial.allowedTools.orEmpty().toList()) }
    var advanced by rememberSaveable { mutableStateOf(false) }
    var override by rememberSaveable { mutableStateOf(initial.temperature != null) }
    var temperature by rememberSaveable { mutableFloatStateOf(initial.temperature?.toFloat() ?: .7f) }
    var tokens by rememberSaveable { mutableStateOf(initial.maxTokens?.toString().orEmpty()) }
    var memory by rememberSaveable { mutableStateOf(initial.memoryMode) }
    var starters by rememberSaveable { mutableStateOf(List(4) { initial.starterPrompts.getOrNull(it).orEmpty() }) }
    var confirm by remember { mutableStateOf<String?>(null) }
    val nameError = botNameError(name, botId, bots)
    val descriptionError = botDescriptionError(description)
    val promptError = botPromptError(prompt)
    val invalidTokens = tokens.isNotBlank() && (tokens.toIntOrNull() ?: 0) <= 0
    val bot = initial.copy(
        name = name, description = description, accentColor = accent,
        avatar = if (emoji.isBlank()) BotAvatar(value = icon) else BotAvatar("emoji", emoji.trim()),
        systemPrompt = prompt, toolProfile = profile, allowedTools = tools.takeIf { profile == "custom" },
        temperature = roundedTemperature(temperature).takeIf { override }, maxTokens = tokens.toIntOrNull(),
        memoryMode = memory, starterPrompts = starters.map { it.trim() }.filter { it.isNotBlank() },
    )
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                BotAvatarView(bot)
                Column {
                    SectionTitle(name.ifBlank { "New Bot" })
                    if (description.isNotBlank()) Text(description, color = AstraPalette.Secondary, maxLines = 3)
                }
            }
            OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true,
                isError = nameError != null, supportingText = { nameError?.let { Text(it) } })
            OutlinedTextField(description, { description = it }, Modifier.fillMaxWidth(), label = { Text("Description") },
                isError = descriptionError != null, supportingText = { descriptionError?.let { Text(it) } })
            SectionTitle("Avatar")
            avatarIcons.entries.chunked(5).forEach { icons ->
                Row {
                    icons.forEach { (key, vector) ->
                        IconToggleButton(icon == key && emoji.isBlank(), { icon = key; emoji = "" }) {
                            Icon(vector, key)
                        }
                    }
                }
            }
            OutlinedTextField(emoji, { emoji = it }, Modifier.fillMaxWidth(), label = { Text("Custom emoji") }, singleLine = true)
            SectionTitle("Accent color")
            FlowRow {
                BotAccentPalette.all.forEach { hex ->
                    IconToggleButton(accent.equals(hex, true), { accent = hex }, Modifier.semantics { contentDescription = "Accent $hex" }) {
                        Box(Modifier.size(30.dp).background(BotAccentPalette.parse(hex), CircleShape), contentAlignment = Alignment.Center) {
                            if (accent.equals(hex, true)) Icon(Icons.Default.Check, null, tint = AstraPalette.Background)
                        }
                    }
                }
            }
            OutlinedTextField(prompt, { prompt = it }, Modifier.fillMaxWidth(), label = { Text("Instructions") },
                minLines = 4, isError = promptError != null,
                supportingText = { Text(promptError ?: "${prompt.length} characters") })
            SectionTitle("Tool profile")
            Choices(listOf("all" to "All tools", "coding" to "Coding/APK", "chat_only" to "Chat only",
                "memory" to "Memory", "custom" to "Custom…"), profile) { profile = it }
            if (profile == "custom") {
                profiles.flatMap { it.tools }.distinct().sorted().forEach { tool ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(tool in tools, role = Role.Checkbox) {
                        tools = if (it) tools + tool else tools - tool
                    }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(tool in tools, null)
                        Text(tool, Modifier.padding(start = 12.dp))
                    }
                }
            }
            TextButton(onClick = { advanced = !advanced }) {
                Text("Advanced")
                Icon(if (advanced) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null)
            }
            if (advanced) {
                SectionTitle("Temperature")
                Choices(listOf("inherit" to "Inherit", "override" to "Override"), if (override) "override" else "inherit") {
                    override = it == "override"
                }
                if (override) {
                    Text("%.2f".format(temperature))
                    Slider(temperature, { temperature = it }, valueRange = 0f..1.5f)
                }
                OutlinedTextField(tokens, { tokens = it }, Modifier.fillMaxWidth(), label = { Text("Max tokens (optional)") },
                    singleLine = true, isError = invalidTokens, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    supportingText = { if (invalidTokens) Text("Enter a positive integer") })
                SectionTitle("Memory mode")
                Choices(listOf("inherit" to "Inherit", "on" to "On", "off" to "Off"), memory) { memory = it }
                starters.forEachIndexed { index, text ->
                    OutlinedTextField(text, { starters = starters.toMutableList().apply { set(index, it) } },
                        Modifier.fillMaxWidth(), label = { Text("Starter prompt ${index + 1}") }, singleLine = true)
                }
            }
        }
        error?.let { Text(it, color = AstraPalette.Amber, maxLines = 3, overflow = TextOverflow.Ellipsis) }
        HorizontalDivider(color = AstraPalette.Hairline)
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (existing != null) {
                var menu by remember { mutableStateOf(false) }
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "Bot actions") }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem({ Text("Delete") }, { menu = false; confirm = "Delete" }, enabled = botId != "astra")
                        if (existing.isBuiltin) DropdownMenuItem({ Text("Reset") }, { menu = false; confirm = "Reset" })
                    }
                }
                confirm?.let { BotConfirmation(vm, existing, it, { confirm = null }, vm::closeCompanionPane) }
            }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = vm::closeCompanionPane) { Text("Cancel") }
            Button(enabled = nameError == null && descriptionError == null && promptError == null &&
                !invalidTokens && !saving, onClick = {
                if (botId == null) vm.createBot(bot.createRequest(), vm::closeCompanionPane)
                else vm.updateBot(botId, bot.updateRequest(), vm::closeCompanionPane)
            }) { Text(if (botId == null) "Create" else "Save") }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Choices(options: List<Pair<String, String>>, selected: String, choose: (String) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        options.forEach { (id, label) -> FilterChip(selected == id, { choose(id) }, { Text(label) }) }
    }
}
