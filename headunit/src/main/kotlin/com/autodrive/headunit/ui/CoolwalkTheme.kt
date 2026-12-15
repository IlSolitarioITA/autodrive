package com.autodrive.headunit.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

object CoolwalkPalette {
    val CarbonBackground = Color(0xFF0B0E14)
    val ElevatedSurface = Color(0xFF151922)
    val ElevatedSurfaceTranslucent = Color(0xD9151922)
    val GlassBorderColor = Color.White.copy(alpha = 0.08f)
    val GlassBorder = BorderStroke(1.dp, GlassBorderColor)
    val AccentCyan = Color(0xFF00D2FF)
    val AccentBlue = Color(0xFF2979FF)
    val StatusOnline = Color(0xFF00E676)
    val StatusWarning = Color(0xFFFFB74D)
    val TextPrimary = Color(0xFFF5F7FA)
    val TextSecondary = Color(0xB3F5F7FA)
    val TextMuted = Color(0x80F5F7FA)

    val CardShape = RoundedCornerShape(24.dp)
    val PillShape = RoundedCornerShape(999.dp)
}

val AutomotiveDarkColorScheme = darkColorScheme(
    primary = CoolwalkPalette.AccentBlue,
    onPrimary = Color.White,
    secondary = CoolwalkPalette.AccentCyan,
    onSecondary = CoolwalkPalette.CarbonBackground,
    background = CoolwalkPalette.CarbonBackground,
    onBackground = CoolwalkPalette.TextPrimary,
    surface = CoolwalkPalette.ElevatedSurface,
    onSurface = CoolwalkPalette.TextPrimary,
    surfaceVariant = Color(0xFF1E2430),
    onSurfaceVariant = CoolwalkPalette.TextSecondary,
    outline = CoolwalkPalette.GlassBorderColor,
)
