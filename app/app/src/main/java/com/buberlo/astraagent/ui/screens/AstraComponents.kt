package com.buberlo.astraagent.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.buberlo.astraagent.ui.hasLiveServer
import com.buberlo.astraagent.ui.theme.AstraPalette
import com.buberlo.astraagent.viewmodel.DashboardUiState

internal enum class EngineStatus { OFFLINE, STANDBY, RUNNING, READY }

internal val DashboardUiState.engineStatus: EngineStatus
    get() = when {
        !daemonReachable -> EngineStatus.OFFLINE
        llama.healthy -> EngineStatus.READY
        llama.hasLiveServer || llama.status == "loading" || llama.status == "starting" -> EngineStatus.RUNNING
        else -> EngineStatus.STANDBY
    }

enum class AstraHealthLevel { Ready, Working, NeedsAttention, Offline }

data class AstraHealthState(val level: AstraHealthLevel?, val label: String, val color: Color)

fun deriveAstraHealthState(
    state: DashboardUiState,
    protectionUnmet: Boolean = false,
    streaming: Boolean = false,
): AstraHealthState {
    val engine = state.engineStatus
    val failed = state.llama.status in setOf("error", "failed")
    return when {
        !state.statusChecked && !state.daemonReachable -> AstraHealthState(null, "Checking…", AstraPalette.Muted)
        engine == EngineStatus.OFFLINE || failed ->
            AstraHealthState(AstraHealthLevel.Offline, "Offline", if (failed) AstraPalette.Crimson else AstraPalette.Muted)
        engine == EngineStatus.STANDBY && !state.noModelInstalled ->
            AstraHealthState(AstraHealthLevel.Offline, "Offline", AstraPalette.Muted)
        engine == EngineStatus.RUNNING || streaming || state.runningTasks > 0 ||
            state.llama.isProcessing || state.benchmarkRunning ->
            AstraHealthState(AstraHealthLevel.Working, "Working", AstraPalette.Accent)
        protectionUnmet || state.noModelInstalled ->
            AstraHealthState(AstraHealthLevel.NeedsAttention, "Needs attention", AstraPalette.Amber)
        else -> AstraHealthState(AstraHealthLevel.Ready, "Ready", AstraPalette.Emerald)
    }
}

internal val LocalWideLayout = compositionLocalOf { false }

@Composable
internal fun AdaptivePanes(first: @Composable () -> Unit, second: @Composable () -> Unit) {
    val gap = Arrangement.spacedBy(16.dp)
    val scroll = Modifier.verticalScroll(rememberScrollState()).padding(vertical = 16.dp)
    val frame = Modifier.fillMaxSize().padding(horizontal = 16.dp)
    if (LocalWideLayout.current) {
        Row(frame, horizontalArrangement = gap) {
            Column(Modifier.weight(1f).then(scroll), verticalArrangement = gap) { first() }
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 16.dp),
                verticalArrangement = gap,
            ) { second() }
        }
    } else {
        Column(frame.then(scroll), verticalArrangement = gap) {
            first()
            second()
        }
    }
}

@Composable
internal fun SectionTitle(title: String) {
    Text(title, style = MaterialTheme.typography.titleMedium, color = AstraPalette.Primary)
}

@Composable
internal fun AstraCard(modifier: Modifier = Modifier, border: BorderStroke? = null, content: @Composable () -> Unit) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = AstraPalette.Surface,
        border = border,
    ) {
        Box(Modifier.padding(16.dp)) { content() }
    }
}

@Composable
internal fun StatusPill(text: String, color: Color) {
    Surface(
        modifier = Modifier.height(26.dp),
        color = color.copy(alpha = 0.12f),
        border = BorderStroke(1.dp, color.copy(alpha = 0.25f)),
        shape = CircleShape,
    ) {
        Row(
            Modifier.padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Box(Modifier.size(6.dp).background(color, CircleShape))
            Text(text, style = MaterialTheme.typography.labelMedium, fontFamily = FontFamily.Default, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WrapRow(content: @Composable () -> Unit) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) { content() }
}

@Composable
internal fun CollapsibleSection(
    title: String,
    summary: String? = null,
    initiallyExpanded: Boolean = false,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    var expanded by rememberSaveable(initiallyExpanded) { mutableStateOf(initiallyExpanded) }
    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().clickable(onClickLabel = if (expanded) "Collapse" else "Expand") {
                expanded = !expanded
            }.heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                SectionTitle(title)
                summary?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = AstraPalette.Secondary) }
            }
            Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null, tint = AstraPalette.Secondary)
        }
        AnimatedVisibility(expanded) {
            Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) { content() }
        }
    }
}

@Composable
internal fun StatusDot(color: Color) {
    Box(Modifier.size(9.dp).background(color, CircleShape))
}
