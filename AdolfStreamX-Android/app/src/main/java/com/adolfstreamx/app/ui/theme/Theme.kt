package com.adolfstreamx.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object StreamXColors {
    val VoidBlack = Color(0xFF040705)
    val ObsidianSurface = Color(0xFF0A100C)
    val CardSurface = Color(0xFF101913)
    val CardElevated = Color(0xFF152219)
    val EmeraldBorder = Color(0xFF1D3525)
    val NeonEmerald = Color(0xFF00E676)
    val MintGlow = Color(0xFF69F0AE)
    val DeepEmerald = Color(0xFF0B2918)
    val TextPrimary = Color(0xFFEDF7F0)
    val TextSecondary = Color(0xFF8CA896)
    val TextMuted = Color(0xFF56705F)
    val DangerRed = Color(0xFFFF5252)
    val WarningAmber = Color(0xFFFFB74D)
}

private val AdolfDarkColorScheme = darkColorScheme(
    primary = StreamXColors.NeonEmerald,
    onPrimary = StreamXColors.VoidBlack,
    primaryContainer = StreamXColors.DeepEmerald,
    onPrimaryContainer = StreamXColors.MintGlow,
    secondary = StreamXColors.MintGlow,
    onSecondary = StreamXColors.VoidBlack,
    secondaryContainer = StreamXColors.CardElevated,
    onSecondaryContainer = StreamXColors.TextPrimary,
    background = StreamXColors.VoidBlack,
    onBackground = StreamXColors.TextPrimary,
    surface = StreamXColors.ObsidianSurface,
    onSurface = StreamXColors.TextPrimary,
    surfaceVariant = StreamXColors.CardSurface,
    onSurfaceVariant = StreamXColors.TextSecondary,
    outline = StreamXColors.EmeraldBorder,
    error = StreamXColors.DangerRed,
    onError = StreamXColors.VoidBlack,
)

private val AdolfTypography = Typography(
    headlineMedium = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 24.sp,
        lineHeight = 30.sp,
        letterSpacing = (-0.4).sp,
        color = StreamXColors.TextPrimary,
    ),
    titleLarge = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
        color = StreamXColors.TextPrimary,
    ),
    titleMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp,
        color = StreamXColors.TextPrimary,
    ),
    bodyMedium = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        color = StreamXColors.TextSecondary,
    ),
    labelMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        color = StreamXColors.TextSecondary,
    ),
    labelSmall = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.4.sp,
    ),
)

@Composable
fun AdolfStreamXTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = AdolfDarkColorScheme,
        typography = AdolfTypography,
        content = content,
    )
}
