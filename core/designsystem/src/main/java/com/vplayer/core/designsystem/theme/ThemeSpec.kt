package com.vplayer.core.designsystem.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * Top-level switchable visual design templates for V-Player.
 * - [NOTHING_DOT]: original Nothing OS OLED monochrome + dot-matrix template (default, unchanged).
 * - [VELVET_DUSK]: warm dark plum, muted dusty rose & berry palette, soft rounded typography,
 *   larger rounded corners, wider spacing, and delicate heart ornaments.
 */
enum class VPlayerThemeStyle(val key: String) {
    NOTHING_DOT("nothing_dot"),
    VELVET_DUSK("velvet_dusk"),
    ;

    companion object {
        fun fromKey(raw: String?): VPlayerThemeStyle =
            entries.firstOrNull { it.key == raw } ?: NOTHING_DOT
    }
}

/**
 * Decorative pattern style rendered by unified theme ornament components (background grid,
 * dividers, status indicators, and progress track).
 */
enum class VPlayerOrnamentStyle {
    DOTS,
    HEARTS,
}

/**
 * Unified spacing tokens supplied via [LocalVPlayerSpacing].
 * [Default] matches NothingDot's original density exactly; [VelvetDusk] adds softer breathing room.
 */
@Immutable
data class VPlayerSpacing(
    val screenHorizontal: Dp = 16.dp,
    val cardPadding: Dp = 14.dp,
    val sectionSpacing: Dp = 12.dp,
    val itemSpacing: Dp = 8.dp,
    val rowVerticalPadding: Dp = 10.dp,
    val dividerVerticalPadding: Dp = 6.dp,
    val miniPlayerHorizontalPadding: Dp = 12.dp,
    val miniPlayerVerticalPadding: Dp = 8.dp,
    val miniPlayerElevation: Dp = 0.dp,
    val trackRowHorizontalMargin: Dp = 0.dp,
    val trackRowVerticalGap: Dp = 0.dp,
) {
    companion object {
        val NothingDot = VPlayerSpacing()
        val VelvetDusk = VPlayerSpacing(
            screenHorizontal = 20.dp,
            cardPadding = 18.dp,
            sectionSpacing = 18.dp,
            itemSpacing = 12.dp,
            rowVerticalPadding = 14.dp,
            dividerVerticalPadding = 10.dp,
            miniPlayerHorizontalPadding = 16.dp,
            miniPlayerVerticalPadding = 12.dp,
            miniPlayerElevation = 12.dp,
            trackRowHorizontalMargin = 16.dp,
            trackRowVerticalGap = 10.dp,
        )
    }
}

/**
 * Font family tokens supplied via [LocalVPlayerFonts] so screens never hardcode a theme-specific font.
 */
@Immutable
data class VPlayerThemeFonts(
    val display: FontFamily = DotMatrixFont,
    val body: FontFamily = VPlayerArabicFontFamily,
    val mono: FontFamily = VPlayerMonoFontFamily,
) {
    companion object {
        val NothingDot = VPlayerThemeFonts()
        val VelvetDusk = VPlayerThemeFonts(
            display = MarheyFontFamily,
            body = TajawalFontFamily,
            mono = TajawalFontFamily,
        )
    }
}

/**
 * Corner rounding presets applied app-wide through [MaterialTheme.shapes].
 */
enum class VPlayerCornerStyle(val key: String) {
    SHARP("sharp"),
    ROUNDED("rounded"),
    SOFT("soft"),
    ;

    companion object {
        fun fromKey(raw: String?): VPlayerCornerStyle =
            entries.firstOrNull { it.key == raw } ?: ROUNDED
    }
}

/**
 * Ready-made theme preset definition with Nothing OS black as the default.
 */
@Immutable
data class VPlayerThemePreset(
    val id: String,
    val isLight: Boolean,
    val accent: Color,
    val background: Color,
    val surface: Color,
)

/**
 * Built-in presets and 16-color curated palettes for accent, background, and card customization.
 */
object VPlayerThemePresets {
    const val ID_NOTHING_BLACK = "nothing_black"
    const val ID_CHARCOAL = "charcoal"
    const val ID_LIGHT = "light"
    const val ID_NAVY = "navy"
    const val ID_DARK_RED = "dark_red"
    const val ID_CUSTOM = "custom"

    val NothingBlack = VPlayerThemePreset(
        id = ID_NOTHING_BLACK,
        isLight = false,
        accent = Color(0xFFD71921),
        background = Color(0xFF000000),
        surface = Color(0xFF0D0D0D),
    )

    val Charcoal = VPlayerThemePreset(
        id = ID_CHARCOAL,
        isLight = false,
        accent = Color(0xFFFFFFFF),
        background = Color(0xFF141416),
        surface = Color(0xFF212126),
    )

    val Light = VPlayerThemePreset(
        id = ID_LIGHT,
        isLight = true,
        accent = Color(0xFFD71921),
        background = Color(0xFFF5F5F7),
        surface = Color(0xFFFFFFFF),
    )

    val Navy = VPlayerThemePreset(
        id = ID_NAVY,
        isLight = false,
        accent = Color(0xFF4E9FFF),
        background = Color(0xFF0A1220),
        surface = Color(0xFF131F36),
    )

    val DarkRed = VPlayerThemePreset(
        id = ID_DARK_RED,
        isLight = false,
        accent = Color(0xFFFF3B47),
        background = Color(0xFF170708),
        surface = Color(0xFF260E10),
    )

    val all: List<VPlayerThemePreset> = listOf(
        NothingBlack,
        Charcoal,
        Light,
        Navy,
        DarkRed,
    )

    fun byId(id: String?): VPlayerThemePreset =
        all.firstOrNull { it.id == id } ?: NothingBlack

    // 28 accent colors (7x4 grid)
    val accentSwatches: List<Long> = listOf(
        0xFFD71921L, // Nothing Red
        0xFFFF3B47L, // Crimson
        0xFFFF7A00L, // Amber Orange
        0xFFE6C229L, // Warm Gold
        0xFF28C76FL, // Emerald
        0xFF00C896L, // Mint
        0xFF00B8D4L, // Cyan
        0xFF4E9FFFL, // Electric Blue
        0xFF3A7BD5L, // Cobalt
        0xFF6366F1L, // Indigo
        0xFF9B6BFFL, // Violet
        0xFFD946EFL, // Magenta
        0xFFFF5C8AL, // Rose Pink
        0xFFD48A9EL, // Dusty Rose
        0xFFC29B61L, // Sand Gold
        0xFFFFFFFFL, // Pure White
        0xFFFF6B6BL, // Soft Coral
        0xFFFF9F68L, // Warm Peach
        0xFFFFD166L, // Buttercream Gold
        0xFF7AE582L, // Soft Sage
        0xFF2EC4B6L, // Aqua Teal
        0xFF64B5F6L, // Sky Blue
        0xFF818CF8L, // Periwinkle
        0xFFC084FCL, // Lavender
        0xFFE879F9L, // Soft Orchid
        0xFFF48FB1L, // Blush Pink
        0xFF9C5A75L, // Deep Berry
        0xFFEAD7D1L, // Warm Champagne
    )

    // 40 background colors (10x4 grid: 9 dark tonal rows + 1 light row, keeping all prior colors + new curated tones)
    val backgroundSwatches: List<Long> = listOf(
        // Row 0: Pure Blacks & Neutral Charcoals
        0xFF000000L, // Pure OLED Black
        0xFF0A0A0CL, // Deep Obsidian
        0xFF121215L, // Carbon
        0xFF18191CL, // Charcoal Gray
        // Row 1: Midnight Blues & Deep Slates
        0xFF0A1220L, // Midnight Navy
        0xFF0C1821L, // Abyss Slate
        0xFF101926L, // Twilight Indigo
        0xFF12182BL, // Deep Sapphire
        // Row 2: Velvet Plum, Rose & Mauve
        0xFF1A1216L, // Velvet Dusk
        0xFF21141EL, // Deep Mauve
        0xFF241319L, // Rosewood Dark
        0xFF2B2226L, // Smoky Mauve
        // Row 3: Burgundy, Wine, Plum & Amethyst
        0xFF170708L, // Dark Burgundy
        0xFF1D0D12L, // Wine Shadow
        0xFF191221L, // Night Plum
        0xFF1D1528L, // Dark Amethyst
        // Row 4: Deep Teal, Peacock & Emerald Nights
        0xFF071A19L, // Deep Teal
        0xFF0E1D21L, // Deep Peacock
        0xFF081A16L, // Deep Forest
        0xFF0D1E19L, // Midnight Emerald
        // Row 5: Warm Espresso, Mocha, Garnet & Dusk Lavender
        0xFF1A1612L, // Espresso
        0xFF1E1715L, // Dark Mocha
        0xFF241818L, // Warm Garnet
        0xFF1F1924L, // Dusk Lavender
        // Row 6: Clean Light & Pastel Backgrounds
        0xFFFFFFFFL, // Pure White
        0xFFF4F4F4L, // Soft Light
        0xFFEBE8E2L, // Warm Paper
        0xFFFAF0F4L, // Soft Blush Light
        // Row 7: Earthy Moss, Pine, Olive & Cocoa
        0xFF12190EL, // Dark Moss
        0xFF11211AL, // Velvet Pine
        0xFF1C1B14L, // Dark Olive
        0xFF241812L, // Roasted Cocoa
        // Row 8: Curated Midnight Violet, Nordic Slate, Berry Velvet & Ocean Teal
        0xFF130F26L, // Midnight Violet
        0xFF141B24L, // Nordic Blue Slate
        0xFF211018L, // Deep Berry Velvet
        0xFF0B191EL, // Deep Ocean Teal
        // Row 9: Warm Ivory & Soft Mist Light Backgrounds
        0xFFE8E6E1L, // Warm Paper Classic
        0xFFFBF7F0L, // Cream Ivory
        0xFFF2EDF7L, // Soft Lavender Mist
        0xFFEEF3F8L, // Cool Mist Blue
    )

    // 40 card/surface colors (10x4 grid: 9 elevated dark tonal rows + 1 light row, keeping all prior colors + new curated tones)
    val cardSwatches: List<Long> = listOf(
        // Row 0: Neutral Dark Surfaces
        0xFF0D0D0DL, // OLED Card
        0xFF16161AL, // Graphite Card
        0xFF1E1F24L, // Slate Card
        0xFF282930L, // Raised Gray
        // Row 1: Navy, Steel & Indigo Surfaces
        0xFF131F36L, // Navy Surface
        0xFF162836L, // Steel Blue Surface
        0xFF1A283DL, // Twilight Surface
        0xFF1F273FL, // Sapphire Surface
        // Row 2: Velvet Plum, Mauve & Rosewood Surfaces
        0xFF261A20L, // Velvet Dusk Surface
        0xFF33212BL, // Plum Dusk Surface
        0xFF381E27L, // Rosewood Surface
        0xFF3C3035L, // Smoky Mauve Surface
        // Row 3: Crimson, Wine, Plum & Amethyst Surfaces
        0xFF260E10L, // Crimson Surface
        0xFF311620L, // Wine Surface
        0xFF261C33L, // Plum Surface
        0xFF2C213BL, // Amethyst Surface
        // Row 4: Deep Teal, Peacock & Emerald Surfaces
        0xFF0E2B29L, // Teal Surface
        0xFF172D33L, // Peacock Surface
        0xFF112923L, // Forest Surface
        0xFF173028L, // Emerald Surface
        // Row 5: Warm Espresso, Mocha, Garnet & Dusk Surfaces
        0xFF2B241DL, // Espresso Surface
        0xFF322520L, // Mocha Surface
        0xFF332224L, // Garnet Surface
        0xFF2B2433L, // Dusk Lavender Surface
        // Row 6: Clean Light & Blush Cards
        0xFFFFFFFFL, // Pure White Card
        0xFFF1F1F3L, // Soft Light Card
        0xFFE4E0D9L, // Warm Sand Card
        0xFFF5E3EBL, // Blush Cream Card
        // Row 7: Earthy Moss, Pine, Olive & Cocoa Surfaces
        0xFF1E2918L, // Moss Surface
        0xFF1A3027L, // Pine Surface
        0xFF29281DL, // Olive Surface
        0xFF34241CL, // Cocoa Surface
        // Row 8: Curated Royal Indigo, Nordic Slate, Berry Velvet & Ocean Teal Surfaces
        0xFF201A38L, // Royal Indigo Surface
        0xFF1D2734L, // Nordic Slate Surface
        0xFF321926L, // Berry Velvet Surface
        0xFF14272EL, // Ocean Teal Surface
        // Row 9: Warm Ivory & Soft Mist Light Cards
        0xFFE2DED7L, // Warm Sand Classic
        0xFFF5EFE6L, // Warm Ivory Card
        0xFFEAE3F2L, // Soft Lavender Card
        0xFFE3ECF5L, // Cool Mist Card
    )
}

/**
 * Full runtime theme specification consumed by [VPlayerTheme] across all modules.
 */
@Immutable
data class VPlayerThemeSpec(
    val themeStyle: VPlayerThemeStyle = VPlayerThemeStyle.NOTHING_DOT,
    val presetId: String = VPlayerThemePresets.ID_NOTHING_BLACK,
    val customAccentArgb: Long? = null,
    val customBackgroundArgb: Long? = null,
    val customCardArgb: Long? = null,
    val cornerStyle: VPlayerCornerStyle = VPlayerCornerStyle.ROUNDED,
    val fontScale: Float = 1.0f,
    val backgroundImagePath: String? = null,
    val backgroundDimPercent: Int = DEFAULT_BACKGROUND_DIM_PERCENT,
    val showMiniPlayerHeart: Boolean = true,
) {
    val safeFontScale: Float
        get() = fontScale.coerceIn(MIN_FONT_SCALE, MAX_FONT_SCALE)

    val safeDimPercent: Int
        get() = backgroundDimPercent.coerceIn(0, 100)

    val hasBackgroundImage: Boolean
        get() = !backgroundImagePath.isNullOrBlank()

    companion object {
        const val MIN_FONT_SCALE = 0.85f
        const val MAX_FONT_SCALE = 1.30f
        const val DEFAULT_BACKGROUND_DIM_PERCENT = 65

        val Default = VPlayerThemeSpec()
    }
}

/**
 * Scaled auxiliary typography tokens outside [MaterialTheme.typography] so durations,
 * file metadata, and numeric counters obey the user's custom font size everywhere.
 */
@Immutable
data class VPlayerScaledTextStyles(
    val timeCounter: TextStyle = VPlayerTimeCounterStyle,
    val duration: TextStyle = VPlayerDurationTextStyle,
    val monoDetail: TextStyle = VPlayerMonoDetailStyle,
)

/**
 * Resolved color, shape, typography, spacing, ornament, and readability shadow values
 * derived from [VPlayerThemeSpec].
 */
@Immutable
data class ResolvedVPlayerTheme(
    val style: VPlayerThemeStyle,
    val ornamentStyle: VPlayerOrnamentStyle,
    val spacing: VPlayerSpacing,
    val fonts: VPlayerThemeFonts,
    val isLightBackground: Boolean,
    val isLightSurface: Boolean,
    val colorScheme: ColorScheme,
    val extendedColors: VPlayerExtendedColors,
    val shapes: Shapes,
    val typography: Typography,
    val scaledTextStyles: VPlayerScaledTextStyles,
    val textShadow: Shadow?,
)

/**
 * Parses a HEX color string accepting `#RGB`, `RGB`, `#RRGGBB`, `RRGGBB`, `#AARRGGBB`, or `AARRGGBB`.
 * Returns an opaque ARGB Long (`0xFFRRGGBBL`), or `null` when invalid.
 */
fun parseHexColor(raw: String): Long? {
    val cleaned = raw.trim().removePrefix("#").uppercase(Locale.US)
    if (cleaned.isEmpty() || !cleaned.all { it in '0'..'9' || it in 'A'..'F' }) return null
    val rgbHex = when (cleaned.length) {
        3 -> buildString(6) {
            for (ch in cleaned) {
                append(ch)
                append(ch)
            }
        }
        6 -> cleaned
        8 -> cleaned.substring(2)
        else -> return null
    }
    return rgbHex.toLongOrNull(16)?.let { (it and 0x00FFFFFFL) or 0xFF000000L }
}

/**
 * Formats a Compose [Color] as an uppercase `#RRGGBB` string.
 */
fun formatHexColor(color: Color): String {
    val r = (color.red * 255f).toInt().coerceIn(0, 255)
    val g = (color.green * 255f).toInt().coerceIn(0, 255)
    val b = (color.blue * 255f).toInt().coerceIn(0, 255)
    return String.format(Locale.US, "#%02X%02X%02X", r, g, b)
}

/**
 * Computes WCAG 2.1 contrast ratio between two opaque colors (range `1.0f..21.0f`).
 */
fun contrastRatio(foreground: Color, background: Color): Float {
    val l1 = foreground.luminance()
    val l2 = background.luminance()
    val lighter = max(l1, l2)
    val darker = min(l1, l2)
    return (lighter + 0.05f) / (darker + 0.05f)
}

/**
 * Picks whichever ink yields higher WCAG contrast against [background], guaranteeing legibility
 * for any arbitrary user-picked HEX color (light, dark, neon, pastel, or mid-tone).
 */
fun bestReadableInk(
    background: Color,
    darkInk: Color = Color(0xFF0A0A0A),
    lightInk: Color = Color(0xFFFFFFFF),
): Color {
    val darkRatio = contrastRatio(darkInk, background)
    val lightRatio = contrastRatio(lightInk, background)
    return if (darkRatio >= lightRatio) darkInk else lightInk
}

/**
 * Derives a secondary text color guaranteed to keep at least [minContrast] against [background]
 * when possible, falling back gracefully toward the highest-contrast ink.
 */
private fun accessibleVariantInk(
    background: Color,
    primaryInk: Color,
    minContrast: Float = 4.5f,
): Color {
    var factor = 0.68f
    while (factor <= 1.0f) {
        val candidate = blendColors(background, primaryInk, factor)
        if (contrastRatio(candidate, background) >= minContrast) {
            return candidate
        }
        factor += 0.08f
    }
    return primaryInk
}

fun resolveVPlayerTheme(spec: VPlayerThemeSpec): ResolvedVPlayerTheme {
    val textShadow = computeReadabilityShadow(
        hasBackgroundImage = spec.hasBackgroundImage,
        dimPercent = spec.safeDimPercent,
    )
    val scale = spec.safeFontScale

    if (spec.themeStyle == VPlayerThemeStyle.VELVET_DUSK) {
        val accent = spec.customAccentArgb?.let(::toOpaqueColor) ?: VPlayerColors.VelvetPrimary
        val background = spec.customBackgroundArgb?.let(::toOpaqueColor) ?: VPlayerColors.VelvetBackground

        val onBackground = if (spec.customBackgroundArgb == null) {
            VPlayerColors.VelvetTextPrimary
        } else {
            bestReadableInk(
                background,
                darkInk = VPlayerColors.VelvetLightTextPrimary,
                lightInk = VPlayerColors.VelvetTextPrimary,
            )
        }
        val isLightBg = onBackground.luminance() < 0.5f

        val surface = spec.customCardArgb?.let(::toOpaqueColor)
            ?: if (isLightBg) VPlayerColors.VelvetLightSurface else VPlayerColors.VelvetSurface

        val onSurface = if (spec.customCardArgb == null) {
            if (isLightBg) VPlayerColors.VelvetLightTextPrimary else VPlayerColors.VelvetTextPrimary
        } else {
            bestReadableInk(
                surface,
                darkInk = VPlayerColors.VelvetLightTextPrimary,
                lightInk = VPlayerColors.VelvetTextPrimary,
            )
        }
        val onPrimary = bestReadableInk(
            accent,
            darkInk = VPlayerColors.VelvetOnPrimary,
            lightInk = VPlayerColors.VelvetTextPrimary,
        )
        val isLightSurface = onSurface.luminance() < 0.5f

        val hasCustomAccent = spec.customAccentArgb != null
        val secondary = if (hasCustomAccent) {
            blendColors(accent, background, if (isLightBg) 0.25f else 0.30f)
        } else {
            VPlayerColors.VelvetSecondary
        }
        val onSecondary = if (hasCustomAccent) {
            bestReadableInk(secondary)
        } else {
            VPlayerColors.VelvetOnSecondary
        }

        val onBackgroundVariant = when {
            spec.customBackgroundArgb == null -> VPlayerColors.VelvetTextSecondary
            isLightBg && contrastRatio(VPlayerColors.VelvetLightTextSecondary, background) >= 4.5f ->
                VPlayerColors.VelvetLightTextSecondary
            else -> accessibleVariantInk(background, onBackground, minContrast = 4.6f)
        }
        val onSurfaceVariant = when {
            spec.customCardArgb == null && isLightSurface -> VPlayerColors.VelvetLightTextSecondary
            spec.customCardArgb == null -> VPlayerColors.VelvetTextSecondary
            isLightSurface && contrastRatio(VPlayerColors.VelvetLightTextSecondary, surface) >= 4.5f ->
                VPlayerColors.VelvetLightTextSecondary
            else -> accessibleVariantInk(surface, onSurface, minContrast = 4.6f)
        }
        val outline = when {
            spec.customCardArgb == null && isLightSurface -> VPlayerColors.VelvetLightOutline
            spec.customCardArgb == null -> VPlayerColors.VelvetOutline
            isLightSurface -> blendColors(surface, onSurface, 0.20f)
            else -> blendColors(surface, onSurface, 0.24f)
        }
        val outlineSubtle = when {
            spec.customCardArgb == null && isLightSurface -> blendColors(surface, VPlayerColors.VelvetLightOutline, 0.65f)
            spec.customCardArgb == null -> VPlayerColors.VelvetOutlineSubtle
            isLightSurface -> blendColors(surface, onSurface, 0.12f)
            else -> blendColors(surface, onSurface, 0.14f)
        }
        val ornamentGrid = blendColors(background, accent, if (isLightBg) 0.26f else 0.24f)
        val textMuted = when {
            spec.customBackgroundArgb == null -> VPlayerColors.VelvetTextMuted
            isLightBg && contrastRatio(VPlayerColors.VelvetLightTextSecondary, background) >= 4.5f ->
                VPlayerColors.VelvetLightTextSecondary
            else -> blendColors(background, onBackground, 0.60f)
        }
        val primaryOnSurface = if (contrastRatio(accent, surface) >= 3.0f) accent else onSurface
        val primaryContainer = if (spec.customCardArgb == null && !hasCustomAccent && !isLightSurface) {
            VPlayerColors.VelvetPrimaryContainer
        } else {
            blendColors(surface, accent, if (isLightSurface) 0.16f else 0.22f)
        }
        val onPrimaryContainer = if (spec.customCardArgb == null && !hasCustomAccent && !isLightSurface) {
            VPlayerColors.VelvetOnPrimaryContainer
        } else {
            bestReadableInk(
                primaryContainer,
                darkInk = VPlayerColors.VelvetLightTextPrimary,
                lightInk = VPlayerColors.VelvetTextPrimary,
            )
        }
        val secondaryContainer = if (spec.customCardArgb == null && !hasCustomAccent && !isLightSurface) {
            VPlayerColors.VelvetSecondaryContainer
        } else {
            blendColors(surface, secondary, if (isLightSurface) 0.14f else 0.22f)
        }
        val onSecondaryContainer = if (spec.customCardArgb == null && !hasCustomAccent && !isLightSurface) {
            VPlayerColors.VelvetOnSecondaryContainer
        } else {
            bestReadableInk(
                secondaryContainer,
                darkInk = VPlayerColors.VelvetLightTextPrimary,
                lightInk = VPlayerColors.VelvetTextPrimary,
            )
        }
        val surfaceVariant = if (spec.customCardArgb == null && !hasCustomAccent && !isLightSurface) {
            VPlayerColors.VelvetSurfaceElevated
        } else {
            blendColors(surface, accent, if (isLightSurface) 0.08f else 0.12f)
        }

        val velvetColorScheme = if (isLightBg) {
            lightColorScheme(
                primary = accent,
                onPrimary = onPrimary,
                primaryContainer = primaryContainer,
                onPrimaryContainer = onPrimaryContainer,
                secondary = secondary,
                onSecondary = onSecondary,
                secondaryContainer = secondaryContainer,
                onSecondaryContainer = onSecondaryContainer,
                background = background,
                onBackground = onBackground,
                surface = surface,
                onSurface = onSurface,
                surfaceVariant = surfaceVariant,
                onSurfaceVariant = onSurfaceVariant,
                outline = outline,
                outlineVariant = outlineSubtle,
                error = Color(0xFFB3261E),
                onError = Color.White,
            )
        } else {
            darkColorScheme(
                primary = accent,
                onPrimary = onPrimary,
                primaryContainer = primaryContainer,
                onPrimaryContainer = onPrimaryContainer,
                secondary = secondary,
                onSecondary = onSecondary,
                secondaryContainer = secondaryContainer,
                onSecondaryContainer = onSecondaryContainer,
                background = background,
                onBackground = onBackground,
                surface = surface,
                onSurface = onSurface,
                surfaceVariant = surfaceVariant,
                onSurfaceVariant = onSurfaceVariant,
                outline = outline,
                outlineVariant = outlineSubtle,
                error = VPlayerColors.VelvetError,
                onError = VPlayerColors.VelvetOnError,
            )
        }

        val velvetExtendedColors = VPlayerExtendedColors(
            dotGrid = ornamentGrid,
            outlineSubtle = outlineSubtle,
            textMuted = textMuted,
            accentRed = accent,
            readableAccentOnSurface = primaryOnSurface,
            onBackgroundVariant = onBackgroundVariant,
            secondaryAccent = secondary,
        )

        val velvetShapes = when (spec.cornerStyle) {
            VPlayerCornerStyle.SHARP -> buildShapes(VPlayerCornerStyle.ROUNDED)
            VPlayerCornerStyle.ROUNDED -> VelvetDuskShapes
            VPlayerCornerStyle.SOFT -> buildShapes(VPlayerCornerStyle.SOFT)
        }
        val velvetTypography = buildScaledTypography(
            base = VelvetDuskTypography,
            scale = scale,
            shadow = textShadow,
        )
        val velvetScaledTextStyles = VPlayerScaledTextStyles(
            timeCounter = VelvetDuskTimeCounterStyle.applyScaleAndShadow(scale, textShadow),
            duration = VelvetDuskDurationTextStyle.applyScaleAndShadow(scale, textShadow),
            monoDetail = VelvetDuskMonoDetailStyle.applyScaleAndShadow(scale, textShadow),
        )

        return ResolvedVPlayerTheme(
            style = VPlayerThemeStyle.VELVET_DUSK,
            ornamentStyle = VPlayerOrnamentStyle.HEARTS,
            spacing = VPlayerSpacing.VelvetDusk,
            fonts = VPlayerThemeFonts.VelvetDusk,
            isLightBackground = isLightBg,
            isLightSurface = isLightSurface,
            colorScheme = velvetColorScheme,
            extendedColors = velvetExtendedColors,
            shapes = velvetShapes,
            typography = velvetTypography,
            scaledTextStyles = velvetScaledTextStyles,
            textShadow = textShadow,
        )
    }

    val preset = VPlayerThemePresets.byId(spec.presetId)
    val accent = spec.customAccentArgb?.let(::toOpaqueColor) ?: preset.accent
    val background = spec.customBackgroundArgb?.let(::toOpaqueColor) ?: preset.background
    val surface = spec.customCardArgb?.let(::toOpaqueColor) ?: preset.surface

    val onBackground = bestReadableInk(background)
    val onSurface = bestReadableInk(surface)
    val onPrimary = bestReadableInk(accent)
    val isLightBg = onBackground.luminance() < 0.5f
    val isLightSurface = onSurface.luminance() < 0.5f

    val onBackgroundVariant = accessibleVariantInk(background, onBackground, minContrast = 4.6f)
    val onSurfaceVariant = accessibleVariantInk(surface, onSurface, minContrast = 4.6f)

    // Ensure outline, dot grid, and muted captions stay crisp across both dark and light themes.
    val outline = blendColors(surface, onSurface, if (isLightSurface) 0.29f else 0.25f)
    val outlineSubtle = blendColors(surface, onSurface, if (isLightSurface) 0.17f else 0.15f)
    val dotGrid = blendColors(background, onBackground, if (isLightBg) 0.22f else 0.20f)
    val textMuted = blendColors(background, onBackground, if (isLightBg) 0.60f else 0.57f)

    // Compute a readable accent variant for text labels placed directly on surface/background.
    val primaryOnSurface = if (contrastRatio(accent, surface) >= 3.0f) accent else onSurface

    val colorScheme = if (isLightBg) {
        lightColorScheme(
            primary = accent,
            onPrimary = onPrimary,
            primaryContainer = blendColors(surface, accent, 0.14f),
            onPrimaryContainer = bestReadableInk(blendColors(surface, accent, 0.14f)),
            secondary = onBackground,
            onSecondary = background,
            secondaryContainer = surface,
            onSecondaryContainer = onSurface,
            background = background,
            onBackground = onBackground,
            surface = surface,
            onSurface = onSurface,
            surfaceVariant = blendColors(surface, onSurface, 0.06f),
            onSurfaceVariant = onSurfaceVariant,
            outline = outline,
            outlineVariant = outlineSubtle,
            error = Color(0xFFB3261E),
            onError = Color.White,
        )
    } else {
        darkColorScheme(
            primary = accent,
            onPrimary = onPrimary,
            primaryContainer = blendColors(surface, accent, 0.18f),
            onPrimaryContainer = bestReadableInk(blendColors(surface, accent, 0.18f)),
            secondary = onBackground,
            onSecondary = background,
            secondaryContainer = surface,
            onSecondaryContainer = onSurface,
            background = background,
            onBackground = onBackground,
            surface = surface,
            onSurface = onSurface,
            surfaceVariant = blendColors(surface, onSurface, 0.06f),
            onSurfaceVariant = onSurfaceVariant,
            outline = outline,
            outlineVariant = outlineSubtle,
            error = Color(0xFFFF6B6B),
            onError = Color(0xFF1A0000),
        )
    }

    val extendedColors = VPlayerExtendedColors(
        dotGrid = dotGrid,
        outlineSubtle = outlineSubtle,
        textMuted = textMuted,
        accentRed = accent,
        readableAccentOnSurface = primaryOnSurface,
        onBackgroundVariant = onBackgroundVariant,
        secondaryAccent = accent,
    )

    val shapes = buildShapes(spec.cornerStyle)
    val typography = buildScaledTypography(
        base = VPlayerTypography,
        scale = scale,
        shadow = textShadow,
    )
    val scaledTextStyles = VPlayerScaledTextStyles(
        timeCounter = VPlayerTimeCounterStyle.applyScaleAndShadow(scale, textShadow),
        duration = VPlayerDurationTextStyle.applyScaleAndShadow(scale, textShadow),
        monoDetail = VPlayerMonoDetailStyle.applyScaleAndShadow(scale, textShadow),
    )

    return ResolvedVPlayerTheme(
        style = VPlayerThemeStyle.NOTHING_DOT,
        ornamentStyle = VPlayerOrnamentStyle.DOTS,
        spacing = VPlayerSpacing.NothingDot,
        fonts = VPlayerThemeFonts.NothingDot,
        isLightBackground = isLightBg,
        isLightSurface = isLightSurface,
        colorScheme = colorScheme,
        extendedColors = extendedColors,
        shapes = shapes,
        typography = typography,
        scaledTextStyles = scaledTextStyles,
        textShadow = textShadow,
    )
}

/**
 * Lightweight glyph shadow (NOT a live blur) applied strictly when a custom photo is visible
 * under low dimming (< 55%) so text stays crisp and legible over busy photos.
 */
fun computeReadabilityShadow(
    hasBackgroundImage: Boolean,
    dimPercent: Int,
): Shadow? {
    if (!hasBackgroundImage || dimPercent >= 55) return null
    val strength = (1f - (dimPercent / 55f)).coerceIn(0.2f, 1f)
    return Shadow(
        color = Color.Black.copy(alpha = 0.78f * strength),
        offset = Offset(0f, 1.5f),
        blurRadius = 4f * strength + 1f,
    )
}

fun buildShapes(style: VPlayerCornerStyle): Shapes = when (style) {
    VPlayerCornerStyle.SHARP -> Shapes(
        extraSmall = RoundedCornerShape(0.dp),
        small = RoundedCornerShape(2.dp),
        medium = RoundedCornerShape(4.dp),
        large = RoundedCornerShape(6.dp),
        extraLarge = RoundedCornerShape(8.dp),
    )

    VPlayerCornerStyle.ROUNDED -> VPlayerShapes

    VPlayerCornerStyle.SOFT -> Shapes(
        extraSmall = RoundedCornerShape(8.dp),
        small = RoundedCornerShape(14.dp),
        medium = RoundedCornerShape(22.dp),
        large = RoundedCornerShape(28.dp),
        extraLarge = RoundedCornerShape(36.dp),
    )
}

private fun TextStyle.applyScaleAndShadow(scale: Float, shadow: Shadow?): TextStyle =
    if (scale == 1.0f && shadow == null) {
        this
    } else {
        copy(
            fontSize = fontSize * scale,
            lineHeight = lineHeight * scale,
            shadow = shadow,
        )
    }

private fun buildScaledTypography(
    base: Typography,
    scale: Float,
    shadow: Shadow?,
): Typography {
    if (scale == 1.0f && shadow == null) return base
    fun TextStyle.applySpec(): TextStyle = applyScaleAndShadow(scale, shadow)
    return Typography(
        displayLarge = base.displayLarge.applySpec(),
        displayMedium = base.displayMedium.applySpec(),
        displaySmall = base.displaySmall.applySpec(),
        headlineLarge = base.headlineLarge.applySpec(),
        headlineMedium = base.headlineMedium.applySpec(),
        headlineSmall = base.headlineSmall.applySpec(),
        titleLarge = base.titleLarge.applySpec(),
        titleMedium = base.titleMedium.applySpec(),
        titleSmall = base.titleSmall.applySpec(),
        bodyLarge = base.bodyLarge.applySpec(),
        bodyMedium = base.bodyMedium.applySpec(),
        bodySmall = base.bodySmall.applySpec(),
        labelLarge = base.labelLarge.applySpec(),
        labelMedium = base.labelMedium.applySpec(),
        labelSmall = base.labelSmall.applySpec(),
    )
}

private fun toOpaqueColor(argb: Long): Color {
    val opaque = (argb and 0x00FFFFFFL) or 0xFF000000L
    return Color(opaque)
}

private fun blendColors(base: Color, overlay: Color, fraction: Float): Color {
    val t = fraction.coerceIn(0f, 1f)
    return Color(
        red = base.red + (overlay.red - base.red) * t,
        green = base.green + (overlay.green - base.green) * t,
        blue = base.blue + (overlay.blue - base.blue) * t,
        alpha = 1f,
    )
}
