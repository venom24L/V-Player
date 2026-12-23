package com.vplayer.core.player.service

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.LruCache
import com.vplayer.core.player.engine.AppThemePreferences
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Generates and caches a crisp Nothing-style vinyl record default album cover [Bitmap]
 * for notifications, lock screen, and the home screen Glance widget.
 * Low-RAM safe: tiny bounded cache keyed by `(accentArgb, sizePx)`.
 */
object DefaultVinylArtwork {
    const val DEFAULT_ACCENT_ARGB: Int = 0xFFD71921.toInt()
    const val DEFAULT_NOTIFICATION_PX: Int = 512
    const val DEFAULT_WIDGET_PX: Int = 192

    private val bitmapCache = object : LruCache<String, Bitmap>(4) {
        override fun sizeOf(key: String, value: Bitmap): Int = 1
    }

    /**
     * Resolves the current theme accent color without pulling Compose into `:core:player`.
     */
    fun resolveAccentArgb(theme: AppThemePreferences): Int {
        theme.customAccentArgb?.let { return it.toInt() }
        return when (theme.presetId) {
            "charcoal" -> 0xFFFFFFFF.toInt()
            "navy" -> 0xFF4E9FFF.toInt()
            "dark_red" -> 0xFFFF3B47.toInt()
            "light", "nothing_black" -> DEFAULT_ACCENT_ARGB
            else -> DEFAULT_ACCENT_ARGB
        }
    }

    fun getOrCreateBitmap(
        accentArgb: Int = DEFAULT_ACCENT_ARGB,
        sizePx: Int = DEFAULT_NOTIFICATION_PX,
    ): Bitmap {
        val safeSize = sizePx.coerceIn(64, 512)
        val key = "$accentArgb:$safeSize"
        bitmapCache.get(key)?.takeIf { !it.isRecycled }?.let { return it }

        val bitmap = renderVinylBitmap(accentArgb = accentArgb, sizePx = safeSize)
        bitmapCache.put(key, bitmap)
        return bitmap
    }

    private fun renderVinylBitmap(accentArgb: Int, sizePx: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val f = sizePx.toFloat()
        val cx = f / 2f
        val cy = f / 2f
        val outerR = f * 0.43f
        val labelR = outerR * 0.36f
        val spindleR = (labelR * 0.24f).coerceAtLeast(2f)
        val isCompact = sizePx < 160

        val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        // OLED backdrop
        paint.style = Paint.Style.FILL
        paint.color = Color.rgb(0x0D, 0x0D, 0x0F)
        canvas.drawRect(0f, 0f, f, f, paint)

        // Subtle Nothing corner dots
        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(115, 0x8E, 0x8E, 0x95)
        }
        val cornerPad = f * 0.09f
        val cornerR = (f * 0.01f).coerceAtLeast(1.8f)
        canvas.drawCircle(cornerPad, cornerPad, cornerR, dotPaint)
        canvas.drawCircle(f - cornerPad, cornerPad, cornerR, dotPaint)
        canvas.drawCircle(cornerPad, f - cornerPad, cornerR, dotPaint)
        canvas.drawCircle(f - cornerPad, f - cornerPad, cornerR, dotPaint)

        // Main vinyl body
        paint.style = Paint.Style.FILL
        paint.color = Color.rgb(0x14, 0x14, 0x17)
        canvas.drawCircle(cx, cy, outerR, paint)

        // Outer rim
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = (f * 0.01f).coerceAtLeast(1.2f)
        paint.color = Color.rgb(0x34, 0x34, 0x3A)
        canvas.drawCircle(cx, cy, outerR, paint)

        // Concentric grooves
        paint.strokeWidth = (f * 0.0055f).coerceAtLeast(1f)
        paint.color = Color.argb(185, 0x2F, 0x2F, 0x35)
        val grooveFractions = if (isCompact) {
            floatArrayOf(0.80f, 0.60f)
        } else {
            floatArrayOf(0.90f, 0.80f, 0.70f, 0.60f, 0.50f)
        }
        for (frac in grooveFractions) {
            canvas.drawCircle(cx, cy, outerR * frac, paint)
        }

        // Subtle light sheen diagonal stroke
        if (!isCompact) {
            val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeCap = Paint.Cap.ROUND
                strokeWidth = f * 0.045f
                color = Color.argb(16, 255, 255, 255)
            }
            canvas.drawLine(
                cx - outerR * 0.66f,
                cy - outerR * 0.66f,
                cx + outerR * 0.20f,
                cy + outerR * 0.20f,
                sheenPaint,
            )
        }

        // Nothing dot ring around grooves
        val ringCount = if (isCompact) 14 else 28
        val ringR = outerR * 0.72f
        val ringDotR = (f * (if (isCompact) 0.012f else 0.007f)).coerceAtLeast(1.2f)
        dotPaint.color = Color.argb(145, 0x8E, 0x8E, 0x96)
        for (i in 0 until ringCount) {
            val angle = (2.0 * PI * i) / ringCount
            canvas.drawCircle(
                cx + (ringR * cos(angle)).toFloat(),
                cy + (ringR * sin(angle)).toFloat(),
                ringDotR,
                dotPaint,
            )
        }

        // Center accent label
        paint.style = Paint.Style.FILL
        paint.color = accentArgb
        canvas.drawCircle(cx, cy, labelR, paint)

        // Subtle inner ring on label
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = (f * 0.008f).coerceAtLeast(1f)
        paint.color = Color.argb(65, 255, 255, 255)
        canvas.drawCircle(cx, cy, labelR * 0.78f, paint)

        // Crisp white micro dot on label
        if (!isCompact) {
            paint.style = Paint.Style.FILL
            paint.color = Color.argb(230, 255, 255, 255)
            canvas.drawCircle(
                cx + labelR * 0.56f,
                cy - labelR * 0.42f,
                (labelR * 0.10f).coerceAtLeast(2f),
                paint,
            )
        }

        // Center spindle hole
        paint.style = Paint.Style.FILL
        paint.color = Color.rgb(0x11, 0x11, 0x13)
        canvas.drawCircle(cx, cy, spindleR, paint)
        paint.color = Color.rgb(0x0D, 0x0D, 0x0F)
        canvas.drawCircle(cx, cy, spindleR * 0.58f, paint)

        return bitmap
    }
}
