package com.redline.reprobe8.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object ReProbeColors {
    val Charcoal = Color(0xFF0E0F12)
    val Steel = Color(0xFF181A20)
    val SteelRaised = Color(0xFF22252D)
    val Crimson = Color(0xFFD9232E)
    val CrimsonDim = Color(0xFF8E1820)
    val TextPrimary = Color(0xFFE6E8EC)
    val TextSecondary = Color(0xFF9AA0AA)
    val Border = Color(0xFF2B2F38)
    val Online = Color(0xFF34D399)
    val Warning = Color(0xFFF59E0B)
    val Danger = Color(0xFFEF4444)
}

private val ReProbeDarkColorScheme = darkColorScheme(
    primary = ReProbeColors.Crimson,
    onPrimary = Color.White,
    primaryContainer = ReProbeColors.CrimsonDim,
    onPrimaryContainer = Color.White,
    secondary = ReProbeColors.SteelRaised,
    onSecondary = ReProbeColors.TextPrimary,
    tertiary = ReProbeColors.Warning,
    onTertiary = ReProbeColors.Charcoal,
    background = ReProbeColors.Charcoal,
    onBackground = ReProbeColors.TextPrimary,
    surface = ReProbeColors.Steel,
    onSurface = ReProbeColors.TextPrimary,
    surfaceVariant = ReProbeColors.SteelRaised,
    onSurfaceVariant = ReProbeColors.TextSecondary,
    outline = ReProbeColors.Border,
    outlineVariant = ReProbeColors.Border,
    error = ReProbeColors.Danger,
    onError = Color.White,
    scrim = Color.Black,
)

private val ReProbeTypography = Typography(
    headlineMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Black,
        fontSize = 24.sp,
        letterSpacing = 1.2.sp,
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 20.sp,
        letterSpacing = 0.6.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 16.sp,
        letterSpacing = 0.3.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 19.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 11.5.sp,
        lineHeight = 16.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Bold,
        fontSize = 12.sp,
        letterSpacing = 0.8.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        letterSpacing = 0.6.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Medium,
        fontSize = 10.sp,
        letterSpacing = 0.5.sp,
    ),
)

@Composable
fun ReProbeTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = ReProbeDarkColorScheme,
        typography = ReProbeTypography,
        content = content,
    )
}
