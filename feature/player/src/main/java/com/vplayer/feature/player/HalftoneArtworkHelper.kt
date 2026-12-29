package com.vplayer.feature.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.vplayer.core.data.local.mediastore.EmbeddedTrackArtwork
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

/**
 * Cached pair of original & Nothing-style grayscale halftone artwork bitmaps.
 * Computed at most once per `(trackId, dateModifiedSec)` or custom `coverPath` off the main thread.
 */
data class CachedArtworkPair(
    val original: ImageBitmap,
    val halftone: ImageBitmap,
)

/**
 * Lightweight per-track embedded & custom cover bitmap loader and grayscale halftone processor
 * tuned for 4GB RAM. Never loads shared MediaStore `albumId` artwork URIs.
 * Caches up to 8 processed covers keyed by unique versioned `coverPath` or `(trackId, dateModifiedSec)`.
 */
object HalftoneArtworkHelper {

    private const val TARGET_DIMENSION_PX = 420
    private const val HALFTONE_CELL_PX = 7
    private val artworkCache = LruCache<String, CachedArtworkPair>(8)

    private val invalidationListener: (Long) -> Unit = { trackId ->
        invalidateTrack(trackId)
    }

    init {
        EmbeddedTrackArtwork.registerInvalidationListener(invalidationListener)
    }

    fun invalidateTrack(trackId: Long) {
        if (trackId <= 0L) return
        val prefix = "${trackId}_"
        runCatching {
            artworkCache.snapshot().keys
                .filter { it.startsWith(prefix) }
                .forEach { artworkCache.remove(it) }
        }
    }

    fun clearCache() {
        runCatching { artworkCache.evictAll() }
    }

    @androidx.annotation.VisibleForTesting
    fun cacheArtworkForTest(
        trackId: Long,
        dateModifiedSec: Long,
        original: ImageBitmap,
        halftone: ImageBitmap = original,
        sizeBytes: Long = 0L,
    ) {
        val cacheKey = EmbeddedTrackArtwork.cacheKeyFor(trackId, dateModifiedSec, sizeBytes)
        artworkCache.put(cacheKey, CachedArtworkPair(original = original, halftone = halftone))
    }

    @androidx.annotation.VisibleForTesting
    fun peekCachedForTest(
        trackId: Long,
        dateModifiedSec: Long,
        sizeBytes: Long = 0L,
    ): CachedArtworkPair? =
        artworkCache.get(EmbeddedTrackArtwork.cacheKeyFor(trackId, dateModifiedSec, sizeBytes))

    suspend fun loadOrCreateArtwork(
        context: Context,
        trackId: Long?,
        dateModifiedSec: Long,
        contentUri: String?,
        coverPath: String? = null,
        includeHalftone: Boolean = true,
        sizeBytes: Long = 0L,
    ): CachedArtworkPair? {
        val normalizedCoverPath = coverPath?.trim()?.takeIf { it.isNotEmpty() }
        if (normalizedCoverPath != null) {
            val customKey = "custom:$normalizedCoverPath"
            artworkCache.get(customKey)?.let { cached ->
                if (!includeHalftone || cached.halftone !== cached.original) return cached
            }

            val customRaw = withContext(Dispatchers.IO) {
                decodeDownsampledCoverFile(normalizedCoverPath, TARGET_DIMENSION_PX)
            }
            if (customRaw != null) {
                val squared = withContext(Dispatchers.Default) {
                    cropAndScaleSquare(customRaw, TARGET_DIMENSION_PX)
                }
                val originalImage = squared.asImageBitmap()
                val halftoneImage = if (includeHalftone) {
                    withContext(Dispatchers.Default) {
                        renderGrayscaleHalftone(squared, HALFTONE_CELL_PX)
                    }.asImageBitmap()
                } else {
                    originalImage
                }
                val pair = CachedArtworkPair(
                    original = originalImage,
                    halftone = halftoneImage,
                )
                artworkCache.put(customKey, pair)
                return pair
            }
        }

        if (trackId == null || trackId <= 0L || contentUri.isNullOrBlank()) return null
        val cacheKey = EmbeddedTrackArtwork.cacheKeyFor(trackId, dateModifiedSec, sizeBytes)
        artworkCache.get(cacheKey)?.let { cached ->
            if (!includeHalftone || cached.halftone !== cached.original) return cached
        }

        val raw = withContext(Dispatchers.IO) {
            EmbeddedTrackArtwork.loadBitmap(
                context = context,
                trackId = trackId,
                dateModifiedSec = dateModifiedSec,
                contentUri = contentUri,
                targetPx = TARGET_DIMENSION_PX,
                sizeBytes = sizeBytes,
            )
        } ?: return null

        val squared = withContext(Dispatchers.Default) {
            cropAndScaleSquare(raw, TARGET_DIMENSION_PX)
        }
        val originalImage = squared.asImageBitmap()
        val halftoneImage = if (includeHalftone) {
            withContext(Dispatchers.Default) {
                renderGrayscaleHalftone(squared, HALFTONE_CELL_PX)
            }.asImageBitmap()
        } else {
            originalImage
        }

        val pair = CachedArtworkPair(
            original = originalImage,
            halftone = halftoneImage,
        )
        artworkCache.put(cacheKey, pair)
        return pair
    }

    suspend fun loadOrCreateArtwork(
        context: Context,
        albumArtUri: String?,
    ): CachedArtworkPair? {
        val request = EmbeddedTrackArtwork.parseUri(albumArtUri) ?: return null
        return loadOrCreateArtwork(
            context = context,
            trackId = request.trackId,
            dateModifiedSec = request.dateModifiedSec,
            contentUri = request.contentUri,
            sizeBytes = request.sizeBytes,
        )
    }

    private fun decodeDownsampledCoverFile(path: String, targetPx: Int): Bitmap? {
        val file = File(path)
        if (!file.isFile || !file.canRead()) return null
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, boundsOpts)
        if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) return null

        var inSampleSize = 1
        var longest = maxOf(boundsOpts.outWidth, boundsOpts.outHeight)
        while ((longest / 2) >= targetPx) {
            inSampleSize *= 2
            longest /= 2
        }
        val decodeOpts = BitmapFactory.Options().apply {
            this.inSampleSize = inSampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return runCatching {
            BitmapFactory.decodeFile(file.absolutePath, decodeOpts)
        }.getOrNull()
    }

    private fun cropAndScaleSquare(raw: Bitmap, targetSizePx: Int): Bitmap {
        val side = minOf(raw.width, raw.height)
        val xOffset = (raw.width - side) / 2
        val yOffset = (raw.height - side) / 2
        val squared = Bitmap.createBitmap(raw, xOffset, yOffset, side, side)
        if (squared !== raw) raw.recycle()
        return if (side != targetSizePx) {
            val scaled = Bitmap.createScaledBitmap(squared, targetSizePx, targetSizePx, true)
            if (scaled !== squared) squared.recycle()
            scaled
        } else {
            squared
        }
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
