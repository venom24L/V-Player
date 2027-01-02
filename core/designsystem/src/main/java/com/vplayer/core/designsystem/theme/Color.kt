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

    // VelvetDusk palette (warm dark plum background, muted dusty rose & berry accents, creamy text)
    val VelvetBackground = Color(0xFF1A1216)
    val VelvetSurface = Color(0xFF261A20)
    val VelvetSurfaceElevated = Color(0xFF31222A)
    val VelvetPrimary = Color(0xFFD48A9E)
    val VelvetOnPrimary = Color(0xFF210F16)
    val VelvetPrimaryContainer = Color(0xFF3D2430)
    val VelvetOnPrimaryContainer = Color(0xFFF8DCE4)
    val VelvetSecondary = Color(0xFF9C5A75)
    val VelvetOnSecondary = Color(0xFFFCF2F5)
    val VelvetSecondaryContainer = Color(0xFF351F29)
    val VelvetOnSecondaryContainer = Color(0xFFF0D5DF)
    val VelvetTextPrimary = Color(0xFFF3E6EA)
    val VelvetTextSecondary = Color(0xFFCBB4BD)
    val VelvetTextMuted = Color(0xFFA08691)
    val VelvetOutline = Color(0xFF4D3540)
    val VelvetOutlineSubtle = Color(0xFF36242C)
    val VelvetOrnamentGrid = Color(0xFF422834)
    val VelvetGradientTop = Color(0xFF331826)
    val VelvetGradientMid = Color(0xFF1F1219)
    val VelvetGradientBottom = Color(0xFF140C11)
    val VelvetError = Color(0xFFE88D96)
    val VelvetOnError = Color(0xFF2B0E12)

    // VelvetDusk light palette (solid light surfaces with high-contrast berry-plum ink)
    val VelvetLightSurface = Color(0xFFFFF8F9)
    val VelvetLightOutline = Color(0xFFEBCFD6)
    val VelvetLightTextPrimary = Color(0xFF2A161C)
    val VelvetLightTextSecondary = Color(0xFF6E505A)

    // Neutral artwork preview tile colors (used strictly for dark/light preview thumbnails)
    val PreviewDarkBackground = Color(0xFF0A0A0A)
    val PreviewDarkBorder = Color(0xFF2C2C30)
    val PreviewDarkCaption = Color(0xFFB8B8C0)
    val PreviewLightBackground = Color(0xFFFFFFFF)
    val PreviewLightBorder = Color(0xFFD0D0D6)
    val PreviewLightCaption = Color(0xFF55555C)
    val PreviewSoftDivider = Color(0xFF888890)
}
