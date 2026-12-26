package com.vplayer.core.designsystem.theme

import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import com.vplayer.core.designsystem.R

/**
 * Bundled full-charset Google Fonts for per-track custom title rendering inside the app only.
 * Notification titles always use the plain OS system font.
 *
 * - Arabic display/calligraphy fonts (full Arabic + Latin + digits): Amiri, Reem Kufi, Lalezar, Aref Ruqaa.
 * - Latin display/script fonts: Playfair Display, Bebas Neue, Pacifico.
 * Unsupported cross-script glyphs automatically fall back to system fonts via Compose/Android shaping.
 */
val AmiriFontFamily = FontFamily(
    Font(resId = R.font.amiri, weight = FontWeight.Normal),
    Font(resId = R.font.amiri, weight = FontWeight.Medium),
    Font(resId = R.font.amiri, weight = FontWeight.SemiBold),
    Font(resId = R.font.amiri, weight = FontWeight.Bold),
)

val ReemKufiFontFamily = FontFamily(
    Font(resId = R.font.reem_kufi, weight = FontWeight.Normal),
    Font(resId = R.font.reem_kufi, weight = FontWeight.Medium),
    Font(resId = R.font.reem_kufi, weight = FontWeight.SemiBold),
    Font(resId = R.font.reem_kufi, weight = FontWeight.Bold),
)

val LalezarFontFamily = FontFamily(
    Font(resId = R.font.lalezar, weight = FontWeight.Normal),
    Font(resId = R.font.lalezar, weight = FontWeight.Medium),
    Font(resId = R.font.lalezar, weight = FontWeight.SemiBold),
    Font(resId = R.font.lalezar, weight = FontWeight.Bold),
)

val ArefRuqaaFontFamily = FontFamily(
    Font(resId = R.font.aref_ruqaa, weight = FontWeight.Normal),
    Font(resId = R.font.aref_ruqaa, weight = FontWeight.Medium),
    Font(resId = R.font.aref_ruqaa, weight = FontWeight.SemiBold),
    Font(resId = R.font.aref_ruqaa, weight = FontWeight.Bold),
)

val PlayfairDisplayFontFamily = FontFamily(
    Font(resId = R.font.playfair_display, weight = FontWeight.Normal),
    Font(resId = R.font.playfair_display, weight = FontWeight.Medium),
    Font(resId = R.font.playfair_display, weight = FontWeight.SemiBold),
    Font(resId = R.font.playfair_display, weight = FontWeight.Bold),
)

val BebasNeueFontFamily = FontFamily(
    Font(resId = R.font.bebas_neue, weight = FontWeight.Normal),
    Font(resId = R.font.bebas_neue, weight = FontWeight.Medium),
    Font(resId = R.font.bebas_neue, weight = FontWeight.SemiBold),
    Font(resId = R.font.bebas_neue, weight = FontWeight.Bold),
)

val PacificoFontFamily = FontFamily(
    Font(resId = R.font.pacifico, weight = FontWeight.Normal),
    Font(resId = R.font.pacifico, weight = FontWeight.Medium),
    Font(resId = R.font.pacifico, weight = FontWeight.SemiBold),
    Font(resId = R.font.pacifico, weight = FontWeight.Bold),
)

/**
 * Selectable font choices stored in `track_overrides.fontKey`.
 */
enum class TrackTitleFontOption(
    val key: String,
    val labelResId: Int,
    val previewSample: String,
    val fontFamily: FontFamily?,
    val isArabicFont: Boolean = false,
) {
    DEFAULT(
        key = "",
        labelResId = R.string.font_option_default,
        previewSample = "Aa أب",
        fontFamily = null,
    ),
    AMIRI(
        key = "amiri",
        labelResId = R.string.font_option_amiri,
        previewSample = "أميري",
        fontFamily = AmiriFontFamily,
        isArabicFont = true,
    ),
    REEM_KUFI(
        key = "reem_kufi",
        labelResId = R.string.font_option_reem_kufi,
        previewSample = "ريم كوفي",
        fontFamily = ReemKufiFontFamily,
        isArabicFont = true,
    ),
    LALEZAR(
        key = "lalezar",
        labelResId = R.string.font_option_lalezar,
        previewSample = "لاليزار",
        fontFamily = LalezarFontFamily,
        isArabicFont = true,
    ),
    AREF_RUQAA(
        key = "aref_ruqaa",
        labelResId = R.string.font_option_aref_ruqaa,
        previewSample = "عارف رقعة",
        fontFamily = ArefRuqaaFontFamily,
        isArabicFont = true,
    ),
    PLAYFAIR_DISPLAY(
        key = "playfair_display",
        labelResId = R.string.font_option_playfair_display,
        previewSample = "Playfair",
        fontFamily = PlayfairDisplayFontFamily,
    ),
    BEBAS_NEUE(
        key = "bebas_neue",
        labelResId = R.string.font_option_bebas_neue,
        previewSample = "BEBAS NEUE",
        fontFamily = BebasNeueFontFamily,
    ),
    PACIFICO(
        key = "pacifico",
        labelResId = R.string.font_option_pacifico,
        previewSample = "Pacifico",
        fontFamily = PacificoFontFamily,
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
