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
    val DarkSurfaceElevated = Color(0xFF0D0D0D)  // إبقاء السطح موحداً وبسيطاً بدون تدرجات
    val DarkOutline = Color(0xFF262626)          // فواصل وحدود نقطية
    val DarkOutlineSubtle = Color(0xFF262626)    // فواصل داخلية رفيعة
    val DarkTextPrimary = Color(0xFFFFFFFF)      // نص أساسي
    val DarkTextSecondary = Color(0xFF8E8E93)    // نص ثانوي
    val DarkTextMuted = Color(0xFF4D4D4D)        // نص باهت
    val DarkDotGrid = Color(0xFF262626)          // نقط الخلفية والفواصل

    // Light palette (prepared for future theme toggle)
    val LightBackground = Color(0xFFF4F4F4)
    val LightSurface = Color(0xFFFFFFFF)
    val LightSurfaceElevated = Color(0xFFEBEBEB)
    val LightOutline = Color(0xFFD0D0D0)
    val LightOutlineSubtle = Color(0xFFE2E2E2)
    val LightTextPrimary = Color(0xFF0A0A0A)
    val LightTextSecondary = Color(0xFF5A5A5A)
    val LightTextMuted = Color(0xFF8C8C8C)
    val LightDotGrid = Color(0xFFD0D0D0)
}
