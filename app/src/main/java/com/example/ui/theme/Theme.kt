package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.example.data.model.AppThemeMode

/**
 * Centralized semantic color tokens for BL BUS supporting both Midnight Blue (dark)
 * and modern Light Grey (light) themes without hardcoding colors inside screens.
 */
@Immutable
data class BlBusPalette(
    val isDark: Boolean,
    val bg: Color,
    val bgSecondary: Color,
    val surface: Color,
    val surfaceElevated: Color,
    val surfaceGlass: Color,
    val border: Color,
    val divider: Color,
    val accent: Color,
    val accentStrong: Color,
    val accentSoft: Color,
    val onAccent: Color,
    val stopBlue: Color,
    val destGreen: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    val live: Color,
    val liveBg: Color,
    val warning: Color,
    val warningBg: Color,
    val error: Color,
    val errorBg: Color,
    val unavailable: Color,
    val attributionBg: Color,
)

val BlBusDarkPalette = BlBusPalette(
    isDark = true,
    bg = MidnightBg,
    bgSecondary = MidnightBgSecondary,
    surface = MidnightSurface,
    surfaceElevated = MidnightSurfaceElevated,
    surfaceGlass = MidnightSurfaceGlass,
    border = MidnightBorder,
    divider = MidnightBorderSoft,
    accent = MidnightBlueAccent,
    accentStrong = MidnightBlueAccentStrong,
    accentSoft = MidnightBlueAccentSoft,
    onAccent = Color.White,
    stopBlue = StopLightBlue,
    destGreen = Color(0xFF34D399),
    textPrimary = TextPrimaryLight,
    textSecondary = TextSecondaryLight,
    textMuted = TextMutedLight,
    live = StatusLiveGreen,
    liveBg = StatusLiveGreenBg,
    warning = StatusMockAmber,
    warningBg = StatusMockAmberBg,
    error = StatusErrorRed,
    errorBg = StatusErrorRedBg,
    unavailable = StatusUnavailableGray,
    attributionBg = MidnightBg.copy(alpha = 0.72f),
)

val BlBusLightPalette = BlBusPalette(
    isDark = false,
    bg = LightBg,
    bgSecondary = LightBgSecondary,
    surface = LightSurface,
    surfaceElevated = LightSurfaceElevated,
    surfaceGlass = LightSurfaceGlass,
    border = LightBorder,
    divider = LightDivider,
    accent = LightPrimaryBlue,
    accentStrong = LightPrimaryBlueStrong,
    accentSoft = LightPrimaryBlueSoft,
    onAccent = Color.White,
    stopBlue = LightPrimaryBlue,
    destGreen = LightStatusLiveGreen,
    textPrimary = LightTextPrimary,
    textSecondary = LightTextSecondary,
    textMuted = LightTextMuted,
    live = LightStatusLiveGreen,
    liveBg = LightStatusLiveGreenBg,
    warning = LightStatusWarningAmber,
    warningBg = LightStatusWarningAmberBg,
    error = LightStatusErrorRed,
    errorBg = LightStatusErrorRedBg,
    unavailable = LightStatusUnavailableGray,
    attributionBg = LightSurface.copy(alpha = 0.86f),
)

val LocalBlBusPalette = staticCompositionLocalOf { BlBusLightPalette }

private val BlBusMidnightColorScheme = darkColorScheme(
    primary = MidnightBlueAccent,
    onPrimary = MidnightBg,
    primaryContainer = MidnightBlueAccentSoft,
    onPrimaryContainer = TextPrimaryLight,
    secondary = StopLightBlue,
    onSecondary = MidnightBg,
    secondaryContainer = MidnightSurfaceElevated,
    onSecondaryContainer = TextPrimaryLight,
    tertiary = StatusLiveGreen,
    onTertiary = MidnightBg,
    tertiaryContainer = StatusLiveGreenBg,
    onTertiaryContainer = StatusLiveGreen,
    background = MidnightBg,
    onBackground = TextPrimaryLight,
    surface = MidnightSurface,
    onSurface = TextPrimaryLight,
    surfaceVariant = MidnightSurfaceElevated,
    onSurfaceVariant = TextSecondaryLight,
    outline = MidnightBorder,
    outlineVariant = MidnightBorderSoft,
    error = StatusErrorRed,
    onError = MidnightBg,
    errorContainer = StatusErrorRedBg,
    onErrorContainer = StatusErrorRed,
)

private val BlBusLightColorScheme = lightColorScheme(
    primary = LightPrimaryBlue,
    onPrimary = Color.White,
    primaryContainer = LightPrimaryBlueSoft,
    onPrimaryContainer = LightTextPrimary,
    secondary = LightPrimaryBlue,
    onSecondary = Color.White,
    secondaryContainer = LightBgSecondary,
    onSecondaryContainer = LightTextPrimary,
    tertiary = LightStatusLiveGreen,
    onTertiary = Color.White,
    tertiaryContainer = LightStatusLiveGreenBg,
    onTertiaryContainer = LightStatusLiveGreen,
    background = LightBg,
    onBackground = LightTextPrimary,
    surface = LightSurface,
    onSurface = LightTextPrimary,
    surfaceVariant = LightSurfaceElevated,
    onSurfaceVariant = LightTextSecondary,
    outline = LightBorder,
    outlineVariant = LightDivider,
    error = LightStatusErrorRed,
    onError = Color.White,
    errorContainer = LightStatusErrorRedBg,
    onErrorContainer = LightStatusErrorRed,
)

private val BlBusShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

/**
 * Pure helper resolving whether the dark Midnight Blue theme should be active.
 */
fun resolveIsDarkTheme(themeMode: AppThemeMode, systemIsDark: Boolean): Boolean = when (themeMode) {
    AppThemeMode.DARK -> true
    AppThemeMode.LIGHT -> false
    AppThemeMode.SYSTEM -> systemIsDark
}

object BlBusThemeTokens {
    val colors: BlBusPalette
        @Composable
        @ReadOnlyComposable
        get() = LocalBlBusPalette.current
}

@Composable
fun BlBusTheme(
    themeMode: AppThemeMode = AppThemeMode.LIGHT,
    content: @Composable () -> Unit,
) {
    val isDark = resolveIsDarkTheme(themeMode, isSystemInDarkTheme())
    val palette = if (isDark) BlBusDarkPalette else BlBusLightPalette
    val colorScheme = if (isDark) BlBusMidnightColorScheme else BlBusLightColorScheme

    CompositionLocalProvider(LocalBlBusPalette provides palette) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = BlBusTypography,
            shapes = BlBusShapes,
            content = content,
        )
    }
}
