package com.vplayer.core.designsystem.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.sp
import com.vplayer.core.designsystem.R

/**
 * Bundled local font families (zero runtime network fetch):
 * - [DotMatrixFont] (Doto): Latin display titles, large numerals, and time counters only.
 * - [VPlayerArabicFontFamily] (IBM Plex Sans Arabic): Arabic headings, labels, and body copy.
 * - [VPlayerMonoFontFamily] (JetBrains Mono): file details, durations, paths, and audio quality.
 */
val DotMatrixFont = FontFamily(
    Font(resId = R.font.doto, weight = FontWeight.Normal),
    Font(resId = R.font.doto, weight = FontWeight.Medium),
    Font(resId = R.font.doto, weight = FontWeight.Bold),
)

val VPlayerArabicFontFamily = FontFamily(
    Font(resId = R.font.ibm_plex_sans_arabic, weight = FontWeight.Normal),
    Font(resId = R.font.ibm_plex_sans_arabic, weight = FontWeight.Medium),
    Font(resId = R.font.ibm_plex_sans_arabic, weight = FontWeight.SemiBold),
    Font(resId = R.font.ibm_plex_sans_arabic, weight = FontWeight.Bold),
)

val VPlayerMonoFontFamily = FontFamily(
    Font(resId = R.font.jetbrains_mono, weight = FontWeight.Normal),
    Font(resId = R.font.jetbrains_mono, weight = FontWeight.Medium),
    Font(resId = R.font.jetbrains_mono, weight = FontWeight.Bold),
)

/**
 * Bundled full Arabic + Latin font families used exclusively by the VelvetDusk theme:
 * - [MarheyFontFamily]: expressive soft display font for headings and titles.
 * - [TajawalFontFamily]: clean, airy rounded font for body text, metadata, and labels.
 */
val MarheyFontFamily = FontFamily(
    Font(resId = R.font.marhey, weight = FontWeight.Normal),
    Font(resId = R.font.marhey, weight = FontWeight.Medium),
    Font(resId = R.font.marhey, weight = FontWeight.SemiBold),
    Font(resId = R.font.marhey, weight = FontWeight.Bold),
)

val TajawalFontFamily = FontFamily(
    Font(resId = R.font.tajawal_regular, weight = FontWeight.Normal),
    Font(resId = R.font.tajawal_medium, weight = FontWeight.Medium),
    Font(resId = R.font.tajawal_medium, weight = FontWeight.SemiBold),
    Font(resId = R.font.tajawal_bold, weight = FontWeight.Bold),
)

val VPlayerTypography = Typography(
    // Large Latin headlines & numeric displays (Dot-Matrix)
    displayLarge = TextStyle(
        fontFamily = DotMatrixFont,
        fontWeight = FontWeight.Bold,
        fontSize = 44.sp,
        lineHeight = 50.sp,
        letterSpacing = 1.5.sp,
        fontFeatureSettings = "tnum",
    ),
    displaySmall = TextStyle(
        fontFamily = DotMatrixFont,
        fontWeight = FontWeight.Bold,
        fontSize = 30.sp,
        lineHeight = 36.sp,
        letterSpacing = 1.2.sp,
        fontFeatureSettings = "tnum",
    ),
    // Arabic headings & titles (IBM Plex Sans Arabic)
    headlineSmall = TextStyle(
        fontFamily = VPlayerArabicFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp,
        lineHeight = 30.sp,
        textDirection = TextDirection.ContentOrRtl,
    ),
    // Latin brand header & player counter title (Dot-Matrix)
    titleLarge = TextStyle(
        fontFamily = DotMatrixFont,
        fontWeight = FontWeight.Bold,
        fontSize = 22.sp,
        lineHeight = 28.sp,
        letterSpacing = 1.2.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = VPlayerArabicFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 24.sp,
        textDirection = TextDirection.ContentOrRtl,
    ),
    bodyLarge = TextStyle(
        fontFamily = VPlayerArabicFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp,
        textDirection = TextDirection.ContentOrRtl,
    ),
    bodyMedium = TextStyle(
        fontFamily = VPlayerArabicFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 19.sp,
        textDirection = TextDirection.ContentOrRtl,
    ),
    labelLarge = TextStyle(
        fontFamily = VPlayerArabicFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        textDirection = TextDirection.ContentOrRtl,
    ),
    // Monospace technical metadata: durations, paths, bitrates, sample rates
    labelMedium = TextStyle(
        fontFamily = VPlayerMonoFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.7.sp,
        fontFeatureSettings = "tnum",
    ),
    labelSmall = TextStyle(
        fontFamily = VPlayerMonoFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.6.sp,
        fontFeatureSettings = "tnum",
    ),
)

/**
 * Expressive, soft feminine typography for VelvetDusk supporting both Arabic and English:
 * - [MarheyFontFamily] on all display, headline, and titleLarge heading slots.
 * - [TajawalFontFamily] on all body, titleMedium/Small, label, duration, and detail slots.
 */
val VelvetDuskTypography = Typography(
    displayLarge = TextStyle(
        fontFamily = MarheyFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 42.sp,
        lineHeight = 52.sp,
        letterSpacing = 0.2.sp,
        fontFeatureSettings = "tnum",
    ),
    displayMedium = TextStyle(
        fontFamily = MarheyFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 34.sp,
        lineHeight = 44.sp,
        letterSpacing = 0.2.sp,
        fontFeatureSettings = "tnum",
    ),
    displaySmall = TextStyle(
        fontFamily = MarheyFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 28.sp,
        lineHeight = 38.sp,
        letterSpacing = 0.2.sp,
        fontFeatureSettings = "tnum",
    ),
    headlineLarge = TextStyle(
        fontFamily = MarheyFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 30.sp,
        lineHeight = 40.sp,
        textDirection = TextDirection.ContentOrRtl,
    ),
    headlineMedium = TextStyle(
        fontFamily = MarheyFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 26.sp,
        lineHeight = 35.sp,
        textDirection = TextDirection.ContentOrRtl,
    ),
    headlineSmall = TextStyle(
        fontFamily = MarheyFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp,
        lineHeight = 31.sp,
        textDirection = TextDirection.ContentOrRtl,
    ),
    titleLarge = TextStyle(
        fontFamily = MarheyFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp,
        lineHeight = 30.sp,
        letterSpacing = 0.2.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = TajawalFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 16.sp,
        lineHeight = 24.sp,
        textDirection = TextDirection.ContentOrRtl,
    ),
    titleSmall = TextStyle(
        fontFamily = TajawalFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        textDirection = TextDirection.ContentOrRtl,
    ),
    bodyLarge = TextStyle(
        fontFamily = TajawalFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 15.5.sp,
        lineHeight = 24.sp,
        textDirection = TextDirection.ContentOrRtl,
    ),
    bodyMedium = TextStyle(
        fontFamily = TajawalFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 13.5.sp,
        lineHeight = 20.sp,
        textDirection = TextDirection.ContentOrRtl,
    ),
    bodySmall = TextStyle(
        fontFamily = TajawalFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 18.sp,
        textDirection = TextDirection.ContentOrRtl,
    ),
    labelLarge = TextStyle(
        fontFamily = TajawalFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 13.5.sp,
        lineHeight = 19.sp,
        textDirection = TextDirection.ContentOrRtl,
    ),
    labelMedium = TextStyle(
        fontFamily = TajawalFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.2.sp,
        fontFeatureSettings = "tnum",
    ),
    labelSmall = TextStyle(
        fontFamily = TajawalFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 11.5.sp,
        lineHeight = 15.sp,
        letterSpacing = 0.2.sp,
        fontFeatureSettings = "tnum",
    ),
)

/**
 * Dot-Matrix style dedicated strictly to numeric playback time counters (LTR).
 */
val VPlayerTimeCounterStyle = TextStyle(
    fontFamily = DotMatrixFont,
    fontWeight = FontWeight.Bold,
    fontSize = 20.sp,
    lineHeight = 24.sp,
    letterSpacing = 1.sp,
    fontFeatureSettings = "tnum",
    textDirection = TextDirection.Ltr,
)

/**
 * Tabular monospace style for track durations to prevent horizontal jitter during playback ticks.
 */
val VPlayerDurationTextStyle = TextStyle(
    fontFamily = VPlayerMonoFontFamily,
    fontWeight = FontWeight.Normal,
    fontSize = 12.sp,
    lineHeight = 16.sp,
    letterSpacing = 0.4.sp,
    fontFeatureSettings = "tnum",
    textDirection = TextDirection.Ltr,
)

/**
 * Monospace style for file paths, codecs, bitrates, and audio quality details (e.g. FLAC · 96kHz).
 */
val VPlayerMonoDetailStyle = TextStyle(
    fontFamily = VPlayerMonoFontFamily,
    fontWeight = FontWeight.Normal,
    fontSize = 11.sp,
    lineHeight = 16.sp,
    letterSpacing = 0.5.sp,
    textDirection = TextDirection.Ltr,
)

val VelvetDuskTimeCounterStyle = TextStyle(
    fontFamily = MarheyFontFamily,
    fontWeight = FontWeight.SemiBold,
    fontSize = 20.sp,
    lineHeight = 26.sp,
    letterSpacing = 0.2.sp,
    fontFeatureSettings = "tnum",
    textDirection = TextDirection.Ltr,
)

val VelvetDuskDurationTextStyle = TextStyle(
    fontFamily = TajawalFontFamily,
    fontWeight = FontWeight.Medium,
    fontSize = 12.5.sp,
    lineHeight = 17.sp,
    letterSpacing = 0.2.sp,
    fontFeatureSettings = "tnum",
    textDirection = TextDirection.Ltr,
)

val VelvetDuskMonoDetailStyle = TextStyle(
    fontFamily = TajawalFontFamily,
    fontWeight = FontWeight.Normal,
    fontSize = 12.sp,
    lineHeight = 16.sp,
    letterSpacing = 0.2.sp,
    fontFeatureSettings = "tnum",
    textDirection = TextDirection.Ltr,
)
