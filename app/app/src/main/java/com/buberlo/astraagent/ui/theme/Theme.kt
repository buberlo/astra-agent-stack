package com.buberlo.astraagent.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val AstraColors =
    darkColorScheme(
        primary = Color(0xFFE5E5E5),
        onPrimary = Color(0xFF0A0A0B),
        background = Color(0xFF0A0A0B),
        surface = Color(0xFF121214),
        onBackground = Color(0xFFECECEC),
        onSurface = Color(0xFFECECEC),
        outline = Color(0xFF2A2A2E),
    )

@Composable
fun AstraTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = AstraColors, content = content)
}