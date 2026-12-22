package com.vplayer.feature.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Cached pair of original & Nothing-style grayscale halftone artwork bitmaps.
 * Computed at most once per album art URI off the main thread.
 */
data class CachedArtworkPair(
    val original: ImageBitmap,
    val halftone: ImageBitmap,
)

/**
 * Lightweight bitmap loader and grayscale halftone processor tuned for 4GB RAM devices.
 * Bounded LruCache holds at most 8 processed covers to prevent OOM during fast track skipping.
 */
object HalftoneArtworkHelper {

    private const val TARGET_DIMENSION_PX = 420
    private const val HALFTONE_CELL_PX = 7
    private val artworkCache = LruCache<String, CachedArtworkPair>(8)

    suspend fun loadOrCreateArtwork(
        context: Context,
        albumArtUri: String?,
    ): CachedArtworkPair? {
        if (albumArtUri.isNullOrBlank()) return null
        artworkCache.get(albumArtUri)?.let { return it }

        val decoded = withContext(Dispatchers.IO) {
            decodeDownsampledBitmap(context, albumArtUri, TARGET_DIMENSION_PX)
        } ?: return null

        val halftoneBitmap = withContext(Dispatchers.Default) {
            renderGrayscaleHalftone(decoded, HALFTONE_CELL_PX)
        }

        val pair = CachedArtworkPair(
            original = decoded.asImageBitmap(),
            halftone = halftoneBitmap.asImageBitmap(),
        )
        artworkCache.put(albumArtUri, pair)
        return pair
    }

    private fun decodeDownsampledBitmap(
        context: Context,
        uriString: String,
        targetSizePx: Int,
    ): Bitmap? {
        val uri = runCatching { Uri.parse(uriString) }.getOrNull() ?: return null
        return runCatching {
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, boundsOpts)
            }
            if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) return null

            var sampleSize = 1
            val maxDim = max(boundsOpts.outWidth, boundsOpts.outHeight)
            while (maxDim / (sampleSize * 2) >= targetSizePx) {
                sampleSize *= 2
            }

            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val raw = context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, decodeOpts)
            } ?: return null

            // Crop cleanly to square at targetSizePx for crisp dot-halftone alignment
            val side = minOf(raw.width, raw.height)
            val xOffset = (raw.width - side) / 2
            val yOffset = (raw.height - side) / 2
            val squared = Bitmap.createBitmap(raw, xOffset, yOffset, side, side)
            if (squared !== raw) raw.recycle()
            if (side != targetSizePx) {
                val scaled = Bitmap.createScaledBitmap(squared, targetSizePx, targetSizePx, true)
                if (scaled !== squared) squared.recycle()
                scaled
            } else {
                squared
            }
        }.getOrNull()
    }

    /**
     * Converts a bitmap into a crisp OLED monochrome dot-matrix halftone image ONCE.
     * Luminance drives dot radius per cell on a pure #0D0D0D surface.
     */
    private fun renderGrayscaleHalftone(source: Bitmap, cellSize: Int): Bitmap {
        val width = source.width
        val height = source.height
        val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        canvas.drawColor(Color.rgb(10, 10, 10))

        val pixels = IntArray(width * height)
        source.getPixels(pixels, 0, width, 0, 0, width, height)

        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        val maxRadius = cellSize * 0.46f

        var y = 0
        while (y < height) {
            val endY = (y + cellSize).coerceAtMost(height)
            var x = 0
            while (x < width) {
                val endX = (x + cellSize).coerceAtMost(width)
                var lumSum = 0f
                var count = 0

                for (py in y until endY) {
                    val rowOffset = py * width
                    for (px in x until endX) {
                        val c = pixels[rowOffset + px]
                        val r = (c shr 16) and 0xFF
                        val g = (c shr 8) and 0xFF
                        val b = c and 0xFF
                        lumSum += (0.299f * r + 0.587f * g + 0.114f * b) / 255f
                        count++
                    }
                }

                val avgLum = if (count > 0) lumSum / count else 0f
                // Mild S-curve contrast boost for authentic Nothing OS monochrome punch
                val boosted = ((avgLum - 0.12f) / 0.80f).coerceIn(0f, 1f)
                val radius = maxRadius * (0.18f + boosted * 0.82f)
                val shade = (55f + boosted * 200f).roundToInt().coerceIn(45, 255)

                if (boosted > 0.04f) {
                    dotPaint.color = Color.rgb(shade, shade, shade)
                    canvas.drawCircle(
                        x + (endX - x) / 2f,
                        y + (endY - y) / 2f,
                        radius,
                        dotPaint,
                    )
                }

                x += cellSize
            }
            y += cellSize
        }

        return output
    }
}
