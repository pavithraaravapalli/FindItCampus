package com.lpu.finditcampus.core.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val DarkColorScheme = darkColorScheme(
    primary = BrandOrange,
    onPrimary = WarmWhite,
    primaryContainer = BrandOrangeDark.copy(alpha = 0.35f),
    onPrimaryContainer = WarmWhite,
    secondary = BrandNavy,
    onSecondary = WarmWhite,
    secondaryContainer = Color(0xFF283548),
    onSecondaryContainer = WarmWhite,
    background = BackgroundDark,
    surface = SurfaceDark,
    surfaceVariant = Color(0xFF253244),
    onBackground = OnSurfaceDark,
    onSurface = OnSurfaceDark,
    onSurfaceVariant = Color(0xFFD0D7E2),
    outline = OutlineDark,
    outlineVariant = OutlineDark,
    error = ErrorColor
)

private val LightColorScheme = lightColorScheme(
    primary = BrandOrange,
    onPrimary = WarmWhite,
    primaryContainer = Color(0xFFFFEDE4),
    onPrimaryContainer = BrandOrangeDark,
    secondary = BrandNavy,
    onSecondary = WarmWhite,
    secondaryContainer = Color(0xFFE7ECF2),
    onSecondaryContainer = BrandNavy,
    background = BackgroundLight,
    surface = SurfaceLight,
    surfaceVariant = Color(0xFFF5EEE8),
    onBackground = OnSurfaceLight,
    onSurface = OnSurfaceLight,
    onSurfaceVariant = Color(0xFF4B5563),
    outline = OutlineLight,
    outlineVariant = OutlineLight,
    error = ErrorColor
)

@Composable
fun FindItTheme(
    darkTheme: Boolean = false,
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        content = content
    )
}
