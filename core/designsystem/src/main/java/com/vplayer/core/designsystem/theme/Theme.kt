package com.vplayer.core.designsystem.theme

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.res.Resources
import android.os.LocaleList
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.unit.LayoutDirection
import java.util.Locale

@Immutable
data class VPlayerExtendedColors(
    val dotGrid: Color = VPlayerColors.DarkDotGrid,
    val outlineSubtle: Color = VPlayerColors.DarkOutlineSubtle,
    val textMuted: Color = VPlayerColors.DarkTextMuted,
    val accentRed: Color = VPlayerColors.NothingRed,
    val readableAccentOnSurface: Color = VPlayerColors.NothingRed,
    val onBackgroundVariant: Color = VPlayerColors.DarkTextSecondary,
    val secondaryAccent: Color = VPlayerColors.NothingRed,
)

@Immutable
data class DefaultArtworkUiState(
    val uri: String? = null,
    val version: Long = 0L,
)

val LocalVPlayerExtendedColors = staticCompositionLocalOf { VPlayerExtendedColors() }
val LocalVPlayerThemeSpec = staticCompositionLocalOf { VPlayerThemeSpec.Default }
val LocalVPlayerScaledTextStyles = staticCompositionLocalOf { VPlayerScaledTextStyles() }
val LocalVPlayerThemeStyle = staticCompositionLocalOf { VPlayerThemeStyle.NOTHING_DOT }
val LocalVPlayerOrnamentStyle = staticCompositionLocalOf { VPlayerOrnamentStyle.DOTS }
val LocalVPlayerSpacing = staticCompositionLocalOf { VPlayerSpacing.NothingDot }
val LocalVPlayerFonts = staticCompositionLocalOf { VPlayerThemeFonts.NothingDot }
val LocalDefaultArtwork = staticCompositionLocalOf { DefaultArtworkUiState() }

/**
 * Context wrapper that overrides [getResources] with a configuration-localized [Resources]
 * instance while keeping [baseContext] intact so `findActivity()` and ActivityResult launchers
 * continue to resolve the host Activity without recreation.
 */
private class LocalizedContextWrapper(
    base: Context,
    private val localizedResources: Resources,
) : ContextWrapper(base) {
    override fun getResources(): Resources = localizedResources
}

/**
 * Produces a [Configuration] clone targeting [languageTag], or the real Android system locale list
 * when [languageTag] is `null`.
 */
fun resolveLocalizedConfiguration(
    baseConfiguration: Configuration,
    languageTag: String?,
): Configuration {
    val config = Configuration(baseConfiguration)
    val locales = if (languageTag.isNullOrBlank()) {
        Resources.getSystem().configuration.locales
    } else {
        LocaleList(Locale.forLanguageTag(languageTag))
    }
    config.setLocales(locales)
    return config
}

/**
 * Root theme for V-Player.
 * Defaults to pure OLED Nothing black mode and enforces [layoutDirection] independently of
 * [languageTag] so users can mix RTL/LTR, language, presets, custom colors, corner rounding,
 * font scale, and background images live without recreating the Activity or stopping playback.
 */
@Composable
fun VPlayerTheme(
    darkTheme: Boolean = true,
    layoutDirection: LayoutDirection = LayoutDirection.Rtl,
    languageTag: String? = null,
    themeSpec: VPlayerThemeSpec = if (darkTheme) {
        VPlayerThemeSpec.Default
    } else {
        VPlayerThemeSpec(presetId = VPlayerThemePresets.ID_LIGHT)
    },
    defaultArtwork: DefaultArtworkUiState = LocalDefaultArtwork.current,
    content: @Composable () -> Unit,
) {
    val baseContext = LocalContext.current
    val baseConfiguration = LocalConfiguration.current
    val localizedConfiguration = remember(baseConfiguration, languageTag) {
        resolveLocalizedConfiguration(baseConfiguration, languageTag)
    }
    val localizedResources = remember(baseContext, localizedConfiguration) {
        baseContext.createConfigurationContext(localizedConfiguration).resources
    }
    val localizedContext = remember(baseContext, localizedResources) {
        LocalizedContextWrapper(baseContext, localizedResources)
    }

    val resolved = remember(themeSpec) {
        resolveVPlayerTheme(themeSpec)
    }

    val animationsEnabled = rememberAnimationsEnabled()

    CompositionLocalProvider(
        LocalContext provides localizedContext,
        LocalConfiguration provides localizedConfiguration,
        LocalResources provides localizedResources,
        LocalLayoutDirection provides layoutDirection,
        LocalVPlayerExtendedColors provides resolved.extendedColors,
        LocalVPlayerThemeSpec provides themeSpec,
        LocalVPlayerScaledTextStyles provides resolved.scaledTextStyles,
        LocalVPlayerThemeStyle provides resolved.style,
        LocalVPlayerOrnamentStyle provides resolved.ornamentStyle,
        LocalVPlayerSpacing provides resolved.spacing,
        LocalVPlayerFonts provides resolved.fonts,
        LocalAnimationsEnabled provides animationsEnabled,
        LocalDefaultArtwork provides defaultArtwork,
    ) {
        MaterialTheme(
            colorScheme = resolved.colorScheme,
            typography = resolved.typography,
            shapes = resolved.shapes,
            content = content,
        )
    }
}

object VPlayerThemeExtras {
    val colors: VPlayerExtendedColors
        @Composable get() = LocalVPlayerExtendedColors.current

    val themeSpec: VPlayerThemeSpec
        @Composable get() = LocalVPlayerThemeSpec.current

    val textStyles: VPlayerScaledTextStyles
        @Composable get() = LocalVPlayerScaledTextStyles.current

    val themeStyle: VPlayerThemeStyle
        @Composable get() = LocalVPlayerThemeStyle.current

    val ornamentStyle: VPlayerOrnamentStyle
        @Composable get() = LocalVPlayerOrnamentStyle.current

    val spacing: VPlayerSpacing
        @Composable get() = LocalVPlayerSpacing.current

    val fonts: VPlayerThemeFonts
        @Composable get() = LocalVPlayerFonts.current
}
