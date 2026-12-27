package com.buberlo.astraagent.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object AstraPalette {
    val Background = Color(0xFF050506)
    val Surface = Color(0xFF0D0D10)
    val SurfaceVariant = Color(0xFF16161B)
    val SurfaceElevated = Color(0xFF1C1C23)
    val Outline = Color(0xFF26262E)
    val Primary = Color(0xFFF4F4F6)
    val OnPrimary = Color(0xFF050506)
    val Secondary = Color(0xFF9A9AA6)
    val Muted = Color(0xFF6E6E7A)

    val Emerald = Color(0xFF22C55E)
    val Amber = Color(0xFFF59E0B)
    val Crimson = Color(0xFFEF4444)
    val Cyan = Color(0xFF38BDF8)
}

private val AstraDarkColorScheme =
    darkColorScheme(
        primary = AstraPalette.Primary,
        onPrimary = AstraPalette.OnPrimary,
        primaryContainer = AstraPalette.SurfaceElevated,
        onPrimaryContainer = AstraPalette.Primary,
        secondary = AstraPalette.Secondary,
        onSecondary = AstraPalette.Background,
        secondaryContainer = AstraPalette.SurfaceVariant,
        onSecondaryContainer = AstraPalette.Primary,
        tertiary = AstraPalette.Cyan,
        onTertiary = AstraPalette.Background,
        background = AstraPalette.Background,
        onBackground = AstraPalette.Primary,
        surface = AstraPalette.Surface,
        onSurface = AstraPalette.Primary,
        surfaceVariant = AstraPalette.SurfaceVariant,
        onSurfaceVariant = AstraPalette.Secondary,
        outline = AstraPalette.Outline,
        outlineVariant = Color(0xFF1E1E26),
        error = AstraPalette.Crimson,
        onError = AstraPalette.Primary,
    )

@Composable
fun AstraTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = AstraDarkColorScheme,
        content = content,
    )
}
