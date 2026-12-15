package com.autodrive.phone.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

object PhoneAutomotivePalette {
    val CarbonBackground = Color(0xFF0B0E14)
    val CardSurface = Color(0xFF151922)
    val CardSurfaceAlt = Color(0xFF1B212E)
    val GlassBorderColor = Color.White.copy(alpha = 0.08f)
    val GlassBorder = BorderStroke(1.dp, GlassBorderColor)
    val AccentCyan = Color(0xFF00D2FF)
    val AccentBlue = Color(0xFF2979FF)
    val StatusOnline = Color(0xFF00E676)
    val StatusSearching = Color(0xFF00D2FF)
    val StatusOffline = Color(0xFF6B7280)
    val ErrorRed = Color(0xFFFF5C7A)
    val TextPrimary = Color(0xFFF5F7FA)
    val TextSecondary = Color(0xB3F5F7FA)
    val TextMuted = Color(0x80F5F7FA)

    val CardShape = RoundedCornerShape(20.dp)
    val ButtonShape = RoundedCornerShape(14.dp)
    val PillShape = RoundedCornerShape(999.dp)
}

val PhoneAutomotiveColorScheme = darkColorScheme(
    primary = PhoneAutomotivePalette.AccentBlue,
    onPrimary = Color.White,
    secondary = PhoneAutomotivePalette.AccentCyan,
    onSecondary = PhoneAutomotivePalette.CarbonBackground,
    background = PhoneAutomotivePalette.CarbonBackground,
    onBackground = PhoneAutomotivePalette.TextPrimary,
    surface = PhoneAutomotivePalette.CardSurface,
    onSurface = PhoneAutomotivePalette.TextPrimary,
    surfaceVariant = PhoneAutomotivePalette.CardSurfaceAlt,
    onSurfaceVariant = PhoneAutomotivePalette.TextSecondary,
    outline = PhoneAutomotivePalette.GlassBorderColor,
    error = PhoneAutomotivePalette.ErrorRed,
)
