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
    val Background = Color(0xFF0A0B0E)
    val Surface = Color(0xFF13161C)
    val SurfaceVariant = Color(0xFF1C2029)
    val SurfaceElevated = Color(0xFF1C2029)
    val OutlineSubtle = Color(0xFF232834)
    val Outline = OutlineSubtle
    val Primary = Color(0xFFF4F6FA)
    val OnPrimary = Color(0xFF0A0B0E)
    val Secondary = Color(0xFF9AA3B2)
    val Muted = Color(0xFF6B7385)

    val Emerald = Color(0xFF34D399)
    val Amber = Color(0xFFFBBF24)
    val Crimson = Color(0xFFFB7185)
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
        surfaceContainer = AstraPalette.Surface,
        surfaceContainerHigh = AstraPalette.SurfaceElevated,
        surfaceContainerHighest = AstraPalette.SurfaceElevated,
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
    headlineSmall = type(24, 30, FontWeight.Bold),
    titleLarge = type(22, 28, FontWeight.SemiBold),
    titleMedium = type(17, 24, FontWeight.SemiBold),
    titleSmall = type(15, 20, FontWeight.SemiBold),
    bodyLarge = type(16, 25),
    bodyMedium = type(14, 21),
    bodySmall = type(13, 19),
    labelLarge = type(14, 20, FontWeight.SemiBold),
    labelMedium = type(12, 17, FontWeight.Medium),
    labelSmall = type(12, 16, FontWeight.Medium),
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
