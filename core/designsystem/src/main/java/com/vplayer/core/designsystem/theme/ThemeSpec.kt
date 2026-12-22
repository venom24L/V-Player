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
import androidx.compose.ui.unit.dp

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
 * Built-in presets and curated OLED-friendly color swatches for customization.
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
        background = Color(0xFFF4F4F4),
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

    val accentSwatches: List<Long> = listOf(
        0xFFD71921L, // Nothing Red
        0xFFFF3B47L, // Crimson
        0xFFFF7A00L, // Amber Orange
        0xFFE6C229L, // Warm Gold
        0xFF28C76FL, // Emerald
        0xFF00B8D4L, // Cyan
        0xFF4E9FFFL, // Electric Blue
        0xFF9B6BFFL, // Violet
        0xFFFFFFFFL, // Pure White
    )

    val backgroundSwatches: List<Long> = listOf(
        0xFF000000L, // Pure OLED Black
        0xFF0E0E10L, // Deep Obsidian
        0xFF18191CL, // Charcoal Gray
        0xFF0A1220L, // Midnight Navy
        0xFF081A16L, // Deep Forest
        0xFF170708L, // Dark Burgundy
        0xFF191221L, // Night Plum
        0xFFF4F4F4L, // Soft Light
    )

    val cardSwatches: List<Long> = listOf(
        0xFF0D0D0DL, // OLED Card
        0xFF1A1A1EL, // Slate Card
        0xFF25262CL, // Raised Gray
        0xFF131F36L, // Navy Surface
        0xFF112923L, // Forest Surface
        0xFF260E10L, // Crimson Surface
        0xFF261C33L, // Plum Surface
        0xFFFFFFFFL, // Pure White Card
    )
}

/**
 * Full runtime theme specification consumed by [VPlayerTheme] across all modules.
 */
@Immutable
data class VPlayerThemeSpec(
    val presetId: String = VPlayerThemePresets.ID_NOTHING_BLACK,
    val customAccentArgb: Long? = null,
    val customBackgroundArgb: Long? = null,
    val customCardArgb: Long? = null,
    val cornerStyle: VPlayerCornerStyle = VPlayerCornerStyle.ROUNDED,
    val fontScale: Float = 1.0f,
    val backgroundImagePath: String? = null,
    val backgroundDimPercent: Int = DEFAULT_BACKGROUND_DIM_PERCENT,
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
 * Resolved color, shape, typography, and readability shadow values derived from [VPlayerThemeSpec].
 */
@Immutable
data class ResolvedVPlayerTheme(
    val isLightBackground: Boolean,
    val isLightSurface: Boolean,
    val colorScheme: ColorScheme,
    val extendedColors: VPlayerExtendedColors,
    val shapes: Shapes,
    val typography: Typography,
    val textShadow: Shadow?,
)

fun resolveVPlayerTheme(spec: VPlayerThemeSpec): ResolvedVPlayerTheme {
    val preset = VPlayerThemePresets.byId(spec.presetId)
    val accent = spec.customAccentArgb?.let(::toOpaqueColor) ?: preset.accent
    val background = spec.customBackgroundArgb?.let(::toOpaqueColor) ?: preset.background
    val surface = spec.customCardArgb?.let(::toOpaqueColor) ?: preset.surface

    val isLightBg = background.luminance() > 0.5f
    val isLightSurface = surface.luminance() > 0.5f
    val isLightAccent = accent.luminance() > 0.55f

    val onBackground = if (isLightBg) Color(0xFF0A0A0A) else Color(0xFFFFFFFF)
    val onBackgroundVariant = if (isLightBg) Color(0xFF525252) else Color(0xFFA0A0A6)
    val onSurface = if (isLightSurface) Color(0xFF0A0A0A) else Color(0xFFFFFFFF)
    val onSurfaceVariant = if (isLightSurface) Color(0xFF5A5A5A) else Color(0xFF9A9AA0)
    val onPrimary = if (isLightAccent) Color(0xFF0A0A0A) else Color(0xFFFFFFFF)

    val outline = when {
        isLightSurface -> Color(0xFFD0D0D0)
        isLightBg -> Color(0xFFC8C8C8)
        else -> blendColors(surface, Color.White, 0.16f)
    }
    val outlineSubtle = when {
        isLightSurface -> Color(0xFFE3E3E3)
        else -> blendColors(surface, Color.White, 0.10f)
    }
    val dotGrid = if (isLightBg) {
        Color(0xFFC6C6C6)
    } else {
        blendColors(background, Color.White, 0.15f)
    }
    val textMuted = if (isLightBg) Color(0xFF7D7D7D) else Color(0xFF626268)

    val colorScheme = if (isLightBg) {
        lightColorScheme(
            primary = accent,
            onPrimary = onPrimary,
            primaryContainer = surface,
            onPrimaryContainer = onSurface,
            secondary = onBackground,
            onSecondary = background,
            secondaryContainer = surface,
            onSecondaryContainer = onSurface,
            background = background,
            onBackground = onBackground,
            surface = surface,
            onSurface = onSurface,
            surfaceVariant = surface,
            onSurfaceVariant = onSurfaceVariant,
            outline = outline,
            outlineVariant = outlineSubtle,
        )
    } else {
        darkColorScheme(
            primary = accent,
            onPrimary = onPrimary,
            primaryContainer = surface,
            onPrimaryContainer = onSurface,
            secondary = onBackground,
            onSecondary = background,
            secondaryContainer = surface,
            onSecondaryContainer = onSurface,
            background = background,
            onBackground = onBackground,
            surface = surface,
            onSurface = onSurface,
            surfaceVariant = surface,
            onSurfaceVariant = onSurfaceVariant,
            outline = outline,
            outlineVariant = outlineSubtle,
        )
    }

    val extendedColors = VPlayerExtendedColors(
        dotGrid = dotGrid,
        outlineSubtle = outlineSubtle,
        textMuted = textMuted,
        accentRed = accent,
    )

    val shapes = buildShapes(spec.cornerStyle)
    val textShadow = computeReadabilityShadow(
        hasBackgroundImage = spec.hasBackgroundImage,
        dimPercent = spec.safeDimPercent,
    )
    val typography = buildScaledTypography(
        base = VPlayerTypography,
        scale = spec.safeFontScale,
        shadow = textShadow,
    )

    return ResolvedVPlayerTheme(
        isLightBackground = isLightBg,
        isLightSurface = isLightSurface,
        colorScheme = colorScheme,
        extendedColors = extendedColors,
        shapes = shapes,
        typography = typography,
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

private fun buildScaledTypography(
    base: Typography,
    scale: Float,
    shadow: Shadow?,
): Typography {
    if (scale == 1.0f && shadow == null) return base
    fun TextStyle.applySpec(): TextStyle = copy(
        fontSize = fontSize * scale,
        lineHeight = lineHeight * scale,
        shadow = shadow,
    )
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
