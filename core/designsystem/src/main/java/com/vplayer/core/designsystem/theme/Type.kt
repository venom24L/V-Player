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
