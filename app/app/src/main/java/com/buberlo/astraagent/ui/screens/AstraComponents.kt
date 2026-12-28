package com.buberlo.astraagent.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.buberlo.astraagent.ui.theme.AstraPalette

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
internal fun AstraCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = AstraPalette.Surface,
        border = BorderStroke(1.dp, AstraPalette.Outline),
    ) {
        Box(Modifier.padding(16.dp)) { content() }
    }
}

@Composable
internal fun StatusPill(text: String, color: Color) {
    Surface(color = color.copy(alpha = 0.1f), shape = MaterialTheme.shapes.large) {
        Row(
            Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(Modifier.size(6.dp).background(color, CircleShape))
            Text(text, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace, color = color)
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
