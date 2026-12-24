package com.vplayer.core.designsystem.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.vplayer.core.designsystem.R as DsR
import kotlin.math.roundToInt

private object DefaultCoverEmblemCache {
    private val cache = LruCache<Int, ImageBitmap>(3)

    fun getOrDecode(context: Context, maxTargetPx: Int): ImageBitmap? {
        val bucketSize = when {
            maxTargetPx <= 192 -> 192
            maxTargetPx <= 320 -> 320
            else -> 512
        }
        synchronized(cache) {
            cache.get(bucketSize)?.let { return it }
        }
        val res = context.resources
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching {
            BitmapFactory.decodeResource(res, DsR.drawable.ic_default_cover_emblem, boundsOpts)
        }.onFailure { return null }

        var sampleSize = 1
        if (boundsOpts.outWidth > 0 && boundsOpts.outHeight > 0) {
            var halfW = boundsOpts.outWidth / 2
            var halfH = boundsOpts.outHeight / 2
            while (halfW >= bucketSize && halfH >= bucketSize) {
                sampleSize *= 2
                halfW /= 2
                halfH /= 2
            }
        }
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize.coerceAtLeast(1)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = runCatching {
            BitmapFactory.decodeResource(res, DsR.drawable.ic_default_cover_emblem, decodeOpts)
        }.getOrNull() ?: return null

        val imageBitmap = decoded.asImageBitmap()
        synchronized(cache) {
            cache.put(bucketSize, imageBitmap)
        }
        return imageBitmap
    }
}

/**
 * Universal default cover emblem cached at bucketed resolution and tinted cleanly to match
 * every dark, light, and custom color theme for library rows, albums, artists, mini player,
 * and queue thumbnails.
 */
@Composable
fun VinylArtworkPlaceholder(
    modifier: Modifier = Modifier,
    backdropColor: Color = MaterialTheme.colorScheme.surfaceVariant,
    emblemColor: Color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.88f),
    accentGlowColor: Color = MaterialTheme.colorScheme.primary.copy(alpha = 0.08f),
) {
    val context = LocalContext.current
    Box(
        modifier = modifier
            .fillMaxSize()
            .testTag("default_cover_emblem")
            .drawWithCache {
                val widthPx = size.width.roundToInt().coerceAtLeast(0)
                val heightPx = size.height.roundToInt().coerceAtLeast(0)
                val minDim = minOf(widthPx, heightPx)
                val emblem = if (minDim > 0) {
                    DefaultCoverEmblemCache.getOrDecode(context, minDim)
                } else {
                    null
                }
                val padPx = (minDim * 0.12f).roundToInt()
                val drawSide = (minDim - padPx * 2).coerceAtLeast(1)
                val dstOffset = IntOffset(
                    x = ((widthPx - drawSide) / 2f).roundToInt(),
                    y = ((heightPx - drawSide) / 2f).roundToInt(),
                )
                val dstSize = IntSize(drawSide, drawSide)
                val tintFilter = ColorFilter.tint(emblemColor, blendMode = BlendMode.SrcIn)
                val glowRadius = (minDim * 0.55f).coerceAtLeast(1f)
                val glowBrush = androidx.compose.ui.graphics.Brush.radialGradient(
                    colors = listOf(accentGlowColor, Color.Transparent),
                    center = androidx.compose.ui.geometry.Offset(size.width / 2f, size.height / 2f),
                    radius = glowRadius,
                )

                onDrawBehind {
                    drawRect(color = backdropColor)
                    drawRect(brush = glowBrush)
                    if (emblem != null && widthPx > 0 && heightPx > 0) {
                        drawImage(
                            image = emblem,
                            dstOffset = dstOffset,
                            dstSize = dstSize,
                            colorFilter = tintFilter,
                        )
                    }
                }
            },
    )
}

