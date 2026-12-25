package com.vplayer.core.designsystem.theme

import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import com.vplayer.core.designsystem.R

/**
 * Bundled Google Fonts for per-track custom title rendering inside the app only.
 * Notification titles always use the plain OS system font.
 *
 * Unsupported glyphs automatically fall back to system fonts via Compose/Android shaping.
 */
val SpaceGroteskFontFamily = FontFamily(
    Font(resId = R.font.space_grotesk, weight = FontWeight.Normal),
    Font(resId = R.font.space_grotesk, weight = FontWeight.Medium),
    Font(resId = R.font.space_grotesk, weight = FontWeight.SemiBold),
    Font(resId = R.font.space_grotesk, weight = FontWeight.Bold),
)

val CairoFontFamily = FontFamily(
    Font(resId = R.font.cairo, weight = FontWeight.Normal),
    Font(resId = R.font.cairo, weight = FontWeight.Medium),
    Font(resId = R.font.cairo, weight = FontWeight.SemiBold),
    Font(resId = R.font.cairo, weight = FontWeight.Bold),
)

val TajawalFontFamily = FontFamily(
    Font(resId = R.font.tajawal, weight = FontWeight.Normal),
    Font(resId = R.font.tajawal, weight = FontWeight.Medium),
    Font(resId = R.font.tajawal, weight = FontWeight.Bold),
)

/**
 * Selectable font choices stored in `track_overrides.fontKey`.
 */
enum class TrackTitleFontOption(
    val key: String,
    val labelResId: Int,
    val previewSample: String,
    val fontFamily: FontFamily?,
) {
    DEFAULT(
        key = "",
        labelResId = R.string.font_option_default,
        previewSample = "Aa أب",
        fontFamily = null,
    ),
    SPACE_GROTESK(
        key = "space_grotesk",
        labelResId = R.string.font_option_space_grotesk,
        previewSample = "Space Grotesk",
        fontFamily = SpaceGroteskFontFamily,
    ),
    IBM_PLEX_SANS_ARABIC(
        key = "ibm_plex_sans_arabic",
        labelResId = R.string.font_option_ibm_plex_arabic,
        previewSample = "أبجد هوز 123",
        fontFamily = VPlayerArabicFontFamily,
    ),
    CAIRO(
        key = "cairo",
        labelResId = R.string.font_option_cairo,
        previewSample = "أبجد هوز 123",
        fontFamily = CairoFontFamily,
    ),
    TAJAWAL(
        key = "tajawal",
        labelResId = R.string.font_option_tajawal,
        previewSample = "أبجد هوز 123",
        fontFamily = TajawalFontFamily,
    ),
    ;

    companion object {
        fun fromKey(key: String?): TrackTitleFontOption {
            if (key.isNullOrBlank()) return DEFAULT
            return entries.firstOrNull { it.key == key } ?: DEFAULT
        }
    }
}

/**
 * Resolves the effective Compose [FontFamily] for a track title given an optional `fontKey`.
 * Falls back cleanly to [defaultFontFamily] when [fontKey] is null, blank, or unrecognized.
 */
fun resolveTrackTitleFontFamily(
    fontKey: String?,
    defaultFontFamily: FontFamily,
): FontFamily = TrackTitleFontOption.fromKey(fontKey).fontFamily ?: defaultFontFamily
