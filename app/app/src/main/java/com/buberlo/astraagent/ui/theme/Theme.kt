package com.buberlo.astraagent.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object AstraPalette {
    // Surfaces (tonal steps, no shadows; tonalElevation = 0)
    val Background       = Color(0xFF07080B) // L0 canvas, rail, timeline
    val Surface          = Color(0xFF111319) // L1 cards, side panels, sheets
    val SurfaceElevated  = Color(0xFF181C25) // L2 composer, user bubble, starter chips, MetricBox
    val SurfaceHighlight = Color(0xFF212736) // L3 pressed / selected rows
    // Lines
    val Hairline         = Color(0xFF1F2430) // card borders, dividers
    val OutlineSubtle    = Color(0xFF262C3B) // inputs, tonal buttons
    val OutlineStrong    = Color(0xFF384156) // focused input
    // Text
    val Primary   = Color(0xFFF3F5F9)
    val OnPrimary = Color(0xFF07080B)
    val Secondary = Color(0xFF949EB0)
    val Muted     = Color(0xFF5E677A)
    // Semantic
    val Accent    = Color(0xFF38BDF8) // cyan: selection, links, waveform
    val Emerald   = Color(0xFF34D399) // ready / OK
    val Amber     = Color(0xFFFBBF24) // starting / needs attention / warm
    val Crimson   = Color(0xFFFB7185) // failure needing intervention
    val Incognito = Color(0xFFA78BFA) // violet, only for incognito state
    val Cyan = Accent
    val Outline = Hairline
    val SurfaceVariant = SurfaceHighlight
}

object BotAccentPalette {
    const val Cyan = "#38BDF8"
    const val Emerald = "#34D399"
    const val Violet = "#A78BFA"
    const val Amber = "#FBBF24"
    const val Rose = "#FB7185"
    const val Slate = "#949EB0"
    val all = listOf(Cyan, Emerald, Violet, Amber, Rose, Slate)

    fun parse(hex: String?): Color {
        val value = all.firstOrNull { it.equals(hex?.trim(), ignoreCase = true) } ?: return AstraPalette.Accent
        return Color(0xFF000000L or value.drop(1).toLong(16))
    }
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
        surfaceContainer = AstraPalette.Surface,
        surfaceContainerHigh = AstraPalette.SurfaceElevated,
        surfaceContainerHighest = AstraPalette.SurfaceHighlight,
        surfaceTint = Color.Transparent,
        onSurface = AstraPalette.Primary,
        surfaceVariant = AstraPalette.SurfaceVariant,
        onSurfaceVariant = AstraPalette.Secondary,
        outline = AstraPalette.Outline,
        outlineVariant = AstraPalette.OutlineSubtle,
        error = AstraPalette.Crimson,
        onError = AstraPalette.Primary,
    )

private fun type(size: Int, line: Int, weight: FontWeight = FontWeight.Normal) =
    TextStyle(fontSize = size.sp, lineHeight = line.sp, fontWeight = weight)

private val astraTypography = Typography(
    displaySmall = type(28, 34, FontWeight.Bold),
    headlineSmall = type(22, 28, FontWeight.SemiBold),
    titleLarge = type(22, 28, FontWeight.SemiBold),
    titleMedium = type(16, 22, FontWeight.SemiBold),
    titleSmall = type(14, 20, FontWeight.SemiBold),
    bodyLarge = type(16, 25),
    bodyMedium = type(14, 21),
    bodySmall = type(13, 18),
    labelLarge = type(14, 20, FontWeight.SemiBold),
    labelMedium = type(12, 16, FontWeight.Medium),
    labelSmall = type(11, 14, FontWeight.Medium),
)

private val astraShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

@Composable
fun AstraTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = AstraDarkColorScheme,
        typography = astraTypography,
        shapes = astraShapes,
        content = content,
    )
}
