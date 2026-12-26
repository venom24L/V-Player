package com.vplayer.core.designsystem.theme

import androidx.compose.ui.graphics.Color

/**
 * Nothing OS OLED visual tokens for V-Player.
 * Strict monochrome hierarchy with a single signature red accent (#D71921)
 * reserved strictly for active playback states and current indicators.
 * Light tokens are prepared for future theme toggling.
 */
object VPlayerColors {
    // Single signature accent (active playback / current indicator only)
    val NothingRed = Color(0xFFD71921)

    // Dark OLED palette (default)
    val DarkBackground = Color(0xFF000000)       // خلفية رئيسية: أسود نقي لشاشات OLED
    val DarkSurface = Color(0xFF0D0D0D)          // أسطح البطاقات والقوائم
    val DarkSurfaceElevated = Color(0xFF151517)  // سطح مرتفع خفيف لتفريق الطبقات
    val DarkOutline = Color(0xFF3C3C40)          // فواصل وحدود نقطية أوضح
    val DarkOutlineSubtle = Color(0xFF2B2B30)    // فواصل داخلية رفيعة
    val DarkTextPrimary = Color(0xFFFFFFFF)      // نص أساسي
    val DarkTextSecondary = Color(0xFFB2B2B8)    // نص ثانوي بتباين أعلى
    val DarkTextMuted = Color(0xFF898990)        // نص باهت مقروء
    val DarkDotGrid = Color(0xFF36363A)          // نقط الخلفية والفواصل

    // Light palette (crisp paper neutral with stronger borders and muted legibility)
    val LightBackground = Color(0xFFF5F5F7)
    val LightSurface = Color(0xFFFFFFFF)
    val LightSurfaceElevated = Color(0xFFEBEBEE)
    val LightOutline = Color(0xFFB2B2B8)
    val LightOutlineSubtle = Color(0xFFD0D0D6)
    val LightTextPrimary = Color(0xFF0A0A0A)
    val LightTextSecondary = Color(0xFF3E3E44)
    val LightTextMuted = Color(0xFF606066)
    val LightDotGrid = Color(0xFFBCBCC2)
}
