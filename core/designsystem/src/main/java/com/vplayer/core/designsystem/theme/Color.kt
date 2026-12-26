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
    val DarkSurfaceElevated = Color(0xFF141414)  // سطح مرتفع خفيف لتفريق الطبقات
    val DarkOutline = Color(0xFF333333)          // فواصل وحدود نقطية أوضح
    val DarkOutlineSubtle = Color(0xFF242424)    // فواصل داخلية رفيعة
    val DarkTextPrimary = Color(0xFFFFFFFF)      // نص أساسي
    val DarkTextSecondary = Color(0xFFA1A1A6)    // نص ثانوي بتباين أعلى
    val DarkTextMuted = Color(0xFF7A7A80)        // نص باهت مقروء
    val DarkDotGrid = Color(0xFF2E2E2E)          // نقط الخلفية والفواصل

    // Light palette (prepared for future theme toggle)
    val LightBackground = Color(0xFFF4F4F4)
    val LightSurface = Color(0xFFFFFFFF)
    val LightSurfaceElevated = Color(0xFFEBEBEB)
    val LightOutline = Color(0xFFC0C0C0)
    val LightOutlineSubtle = Color(0xFFDADADA)
    val LightTextPrimary = Color(0xFF0A0A0A)
    val LightTextSecondary = Color(0xFF4A4A4F)
    val LightTextMuted = Color(0xFF6E6E73)
    val LightDotGrid = Color(0xFFC8C8C8)
}
