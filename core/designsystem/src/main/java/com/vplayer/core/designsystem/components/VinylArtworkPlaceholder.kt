package com.vplayer.core.designsystem.components

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.util.LruCache
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.IntSize
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

private data class VinylBitmapKey(
    val sizePx: Int,
    val isCompact: Boolean,
    val accentArgb: Int,
    val discArgb: Int,
    val backdropArgb: Int,
    val grooveArgb: Int,
    val dotArgb: Int,
)

private object VinylArtworkBitmapCache {
    private val cache = LruCache<VinylBitmapKey, ImageBitmap>(12)

    fun getOrCreate(
        rawSizePx: Int,
        accentColor: Color,
        discColor: Color,
        backdropColor: Color,
        grooveColor: Color,
        dotColor: Color,
    ): ImageBitmap {
        val bucketSize = when {
            rawSizePx <= 64 -> 64
            rawSizePx <= 128 -> 128
            rawSizePx <= 192 -> 192
            rawSizePx <= 256 -> 256
            rawSizePx <= 384 -> 384
            rawSizePx <= 512 -> 512
            else -> 640
        }
        val isCompact = bucketSize < 140
        val key = VinylBitmapKey(
            sizePx = bucketSize,
            isCompact = isCompact,
            accentArgb = accentColor.toArgb(),
            discArgb = discColor.toArgb(),
            backdropArgb = backdropColor.toArgb(),
            grooveArgb = grooveColor.toArgb(),
            dotArgb = dotColor.toArgb(),
        )
        synchronized(cache) {
            cache.get(key)?.let { return it }
            val created = renderVinylBitmap(key)
            cache.put(key, created)
            return created
        }
    }

    private fun renderVinylBitmap(key: VinylBitmapKey): ImageBitmap {
        val s = key.sizePx
        val bitmap = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        val minDim = s.toFloat()
        val cx = minDim / 2f
        val cy = minDim / 2f
        val outerRadius = minDim * 0.44f
        val labelRadius = outerRadius * 0.36f
        val spindleRadius = (labelRadius * 0.24f).coerceAtLeast(1.8f)

        // Backdrop
        canvas.drawColor(key.backdropArgb)

        // Subtle diagonal corner dots (Nothing signature) on larger artwork frames
        if (!key.isCompact) {
            val pad = minDim * 0.09f
            val dotRadius = (minDim * 0.008f).coerceAtLeast(1.25f)
            paint.style = Paint.Style.FILL
            paint.color = withAlpha(key.dotArgb, 0.45f)
            canvas.drawCircle(pad, pad, dotRadius, paint)
            canvas.drawCircle(minDim - pad, pad, dotRadius, paint)
            canvas.drawCircle(pad, minDim - pad, dotRadius, paint)
            canvas.drawCircle(minDim - pad, minDim - pad, dotRadius, paint)
        }

        // Main vinyl disc body
        paint.style = Paint.Style.FILL
        paint.color = key.discArgb
        canvas.drawCircle(cx, cy, outerRadius, paint)

        // Crisp outer rim
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = (minDim * 0.012f).coerceAtLeast(1f)
        paint.color = withAlpha(key.grooveArgb, 0.9f)
        canvas.drawCircle(cx, cy, outerRadius, paint)

        // Concentric record grooves
        paint.strokeWidth = (minDim * 0.007f).coerceAtLeast(0.8f)
        paint.color = withAlpha(key.grooveArgb, 0.72f)
        val grooveRadii = if (key.isCompact) {
            floatArrayOf(outerRadius * 0.80f, outerRadius * 0.62f)
        } else {
            floatArrayOf(
                outerRadius * 0.90f,
                outerRadius * 0.80f,
                outerRadius * 0.70f,
                outerRadius * 0.60f,
                outerRadius * 0.50f,
            )
        }
        for (r in grooveRadii) {
            canvas.drawCircle(cx, cy, r, paint)
        }

        // Soft matte light reflection across top-left on larger frames
        if (!key.isCompact) {
            paint.style = Paint.Style.STROKE
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeWidth = minDim * 0.045f
            paint.color = withAlpha(0xFFFFFFFF.toInt(), 0.06f)
            canvas.drawLine(
                cx - outerRadius * 0.68f,
                cy - outerRadius * 0.68f,
                cx + outerRadius * 0.2f,
                cy + outerRadius * 0.2f,
                paint,
            )
        }

        // Nothing dot matrix ring around grooves
        val dotCount = if (key.isCompact) 12 else 28
        val dotRadiusRing = outerRadius * 0.72f
        val ringDotRadius = (minDim * (if (key.isCompact) 0.011f else 0.0065f)).coerceAtLeast(0.9f)
        paint.style = Paint.Style.FILL
        paint.color = withAlpha(key.dotArgb, 0.55f)
        for (i in 0 until dotCount) {
            val angle = (2.0 * PI * i) / dotCount
            val dx = cx + (dotRadiusRing * cos(angle)).toFloat()
            val dy = cy + (dotRadiusRing * sin(angle)).toFloat()
            canvas.drawCircle(dx, dy, ringDotRadius, paint)
        }

        // Theme accent center vinyl label
        paint.style = Paint.Style.FILL
        paint.color = key.accentArgb
        canvas.drawCircle(cx, cy, labelRadius, paint)

        // Subtle inner label ring
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = (minDim * 0.01f).coerceAtLeast(1f)
        paint.color = withAlpha(0xFFFFFFFF.toInt(), 0.22f)
        canvas.drawCircle(cx, cy, labelRadius * 0.78f, paint)

        // Signature crisp white micro dot on label
        paint.style = Paint.Style.FILL
        if (!key.isCompact) {
            paint.color = withAlpha(0xFFFFFFFF.toInt(), 0.9f)
            canvas.drawCircle(
                cx + labelRadius * 0.56f,
                cy - labelRadius * 0.42f,
                (labelRadius * 0.10f).coerceAtLeast(2f),
                paint,
            )
        }

        // Center spindle hole
        paint.color = key.discArgb
        canvas.drawCircle(cx, cy, spindleRadius, paint)
        paint.color = withAlpha(key.backdropArgb, 0.75f)
        canvas.drawCircle(cx, cy, spindleRadius * 0.62f, paint)

        return bitmap.asImageBitmap()
    }

    private fun withAlpha(argb: Int, alphaFraction: Float): Int {
        val alpha = (alphaFraction.coerceIn(0f, 1f) * 255f).roundToInt()
        return (argb and 0x00FFFFFF) or (alpha shl 24)
    }
}

/**
 * Lightweight Nothing-style vinyl record default album artwork backed by a single shared
 * cached [ImageBitmap] per bucketed size and theme palette for smooth list scrolling.
 */
@Composable
fun VinylArtworkPlaceholder(
    modifier: Modifier = Modifier,
    accentColor: Color = MaterialTheme.colorScheme.primary,
    discColor: Color = Color(0xFF111113),
    backdropColor: Color = MaterialTheme.colorScheme.surface,
    grooveColor: Color = Color(0xFF2B2B30),
    dotColor: Color = Color(0xFF6B6B73),
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .drawWithCache {
                val widthPx = size.width.roundToInt()
                val heightPx = size.height.roundToInt()
                val minDim = minOf(widthPx, heightPx)
                val cached = if (minDim > 0) {
                    VinylArtworkBitmapCache.getOrCreate(
                        rawSizePx = minDim,
                        accentColor = accentColor,
                        discColor = discColor,
                        backdropColor = backdropColor,
                        grooveColor = grooveColor,
                        dotColor = dotColor,
                    )
                } else {
                    null
                }
                val dstSize = IntSize(widthPx.coerceAtLeast(0), heightPx.coerceAtLeast(0))
                onDrawBehind {
                    if (cached != null && dstSize.width > 0 && dstSize.height > 0) {
                        drawImage(image = cached, dstSize = dstSize)
                    }
                }
            },
    )
}
