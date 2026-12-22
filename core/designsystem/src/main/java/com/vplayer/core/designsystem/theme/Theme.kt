package com.vplayer.core.designsystem.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection

@Immutable
data class VPlayerExtendedColors(
    val dotGrid: Color = VPlayerColors.DarkDotGrid,
    val outlineSubtle: Color = VPlayerColors.DarkOutlineSubtle,
    val textMuted: Color = VPlayerColors.DarkTextMuted,
    val accentRed: Color = VPlayerColors.NothingRed,
)

val LocalVPlayerExtendedColors = staticCompositionLocalOf { VPlayerExtendedColors() }

private val VPlayerDarkColorScheme = darkColorScheme(
    primary = VPlayerColors.NothingRed,
    onPrimary = Color.White,
    primaryContainer = VPlayerColors.DarkSurface,
    onPrimaryContainer = Color.White,
    secondary = VPlayerColors.DarkTextPrimary,
    onSecondary = VPlayerColors.DarkBackground,
    secondaryContainer = VPlayerColors.DarkSurface,
    onSecondaryContainer = VPlayerColors.DarkTextPrimary,
    background = VPlayerColors.DarkBackground,
    onBackground = VPlayerColors.DarkTextPrimary,
    surface = VPlayerColors.DarkSurface,
    onSurface = VPlayerColors.DarkTextPrimary,
    surfaceVariant = VPlayerColors.DarkSurface,
    onSurfaceVariant = VPlayerColors.DarkTextSecondary,
    outline = VPlayerColors.DarkOutline,
    outlineVariant = VPlayerColors.DarkOutlineSubtle,
)

private val VPlayerLightColorScheme = lightColorScheme(
    primary = VPlayerColors.NothingRed,
    onPrimary = Color.White,
    secondary = VPlayerColors.LightTextPrimary,
    onSecondary = VPlayerColors.LightSurface,
    secondaryContainer = VPlayerColors.LightSurfaceElevated,
    onSecondaryContainer = VPlayerColors.LightTextPrimary,
    background = VPlayerColors.LightBackground,
    onBackground = VPlayerColors.LightTextPrimary,
    surface = VPlayerColors.LightSurface,
    onSurface = VPlayerColors.LightTextPrimary,
    surfaceVariant = VPlayerColors.LightSurfaceElevated,
    onSurfaceVariant = VPlayerColors.LightTextSecondary,
    outline = VPlayerColors.LightOutline,
    outlineVariant = VPlayerColors.LightOutlineSubtle,
)

/**
 * Root theme for V-Player.
 * Defaults to pure OLED dark mode and enforces RTL layout direction across the UI
 * (including song rows with English titles, per product specification).
 */
@Composable
fun VPlayerTheme(
    darkTheme: Boolean = true,
    layoutDirection: LayoutDirection = LayoutDirection.Rtl,
    content: @Composable () -> Unit,
) {
    val colorScheme = if (darkTheme) VPlayerDarkColorScheme else VPlayerLightColorScheme
    val extendedColors = if (darkTheme) {
        VPlayerExtendedColors(
            dotGrid = VPlayerColors.DarkDotGrid,
            outlineSubtle = VPlayerColors.DarkOutlineSubtle,
            textMuted = VPlayerColors.DarkTextMuted,
            accentRed = VPlayerColors.NothingRed,
        )
    } else {
        VPlayerExtendedColors(
            dotGrid = VPlayerColors.LightDotGrid,
            outlineSubtle = VPlayerColors.LightOutlineSubtle,
            textMuted = VPlayerColors.LightTextMuted,
            accentRed = VPlayerColors.NothingRed,
        )
    }

    val animationsEnabled = rememberAnimationsEnabled()

    CompositionLocalProvider(
        LocalLayoutDirection provides layoutDirection,
        LocalVPlayerExtendedColors provides extendedColors,
        LocalAnimationsEnabled provides animationsEnabled,
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = VPlayerTypography,
            shapes = VPlayerShapes,
            content = content,
        )
    }
}

object VPlayerThemeExtras {
    val colors: VPlayerExtendedColors
        @Composable get() = LocalVPlayerExtendedColors.current
}
