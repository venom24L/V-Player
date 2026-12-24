package com.vplayer.core.player.service

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import androidx.annotation.OptIn
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import com.vplayer.core.data.local.mediastore.EmbeddedTrackArtwork
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/**
 * Memory-bounded [BitmapLoader] producing crisp 512px per-track embedded album art for the
 * MediaStyle notification, lock screen, and Samsung One UI Now Bar.
 *
 * Strictly ignores MediaStore's shared `albumId` artwork URI so unrelated songs never display
 * another song's cover art. Caches by `(trackId, dateModifiedSec)` and falls back to the
 * Nothing-style [DefaultVinylArtwork] when no embedded picture exists.
 */
@OptIn(UnstableApi::class)
class NotificationArtworkBitmapLoader(
    private val context: Context,
    private val accentArgbProvider: () -> Int = { DefaultVinylArtwork.DEFAULT_ACCENT_ARGB },
) : BitmapLoader {

    private val executor = MoreExecutors.listeningDecorator(
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "vplayer-notif-art").apply { isDaemon = true }
        },
    )

    private val cache = object : LruCache<String, Bitmap>(MAX_CACHE_ENTRIES) {
        override fun sizeOf(key: String, value: Bitmap): Int = 1
    }

    override fun supportsMimeType(mimeType: String): Boolean =
        mimeType.startsWith("image/")

    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> =
        executor.submit(Callable {
            decodeDownsampledBytes(data, TARGET_ART_PX)
                ?: DefaultVinylArtwork.getOrCreateNotificationBitmap(
                    context = context,
                    sizePx = TARGET_ART_PX,
                )
        })

    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> =
        executor.submit(Callable {
            val raw = uri.toString()
            val embeddedRequest = EmbeddedTrackArtwork.parseUri(raw)
            if (embeddedRequest != null) {
                val key = embeddedRequest.cacheKey
                cache.get(key)?.takeIf { !it.isRecycled }?.let { return@Callable it }
                val loaded = EmbeddedTrackArtwork.loadBitmap(context, embeddedRequest, TARGET_ART_PX)
                if (loaded != null) {
                    cache.put(key, loaded)
                    return@Callable loaded
                }
            }
            DefaultVinylArtwork.getOrCreateNotificationBitmap(
                context = context,
                sizePx = TARGET_ART_PX,
            )
        })

    override fun loadBitmapFromMetadata(metadata: MediaMetadata): ListenableFuture<Bitmap> {
        val artworkData = metadata.artworkData
        val extras = metadata.extras
        val trackId = extras?.getLong(PlaybackService.EXTRA_TRACK_ID, -1L) ?: -1L
        val dateModifiedSec = extras?.getLong(PlaybackService.EXTRA_DATE_MODIFIED_SEC, 0L) ?: 0L
        val contentUriRaw = extras?.getString(PlaybackService.EXTRA_CONTENT_URI)?.takeIf { it.isNotBlank() }
        val embeddedRequest = metadata.artworkUri?.toString()?.let { EmbeddedTrackArtwork.parseUri(it) }
            ?: if (trackId > 0L && contentUriRaw != null) {
                EmbeddedTrackArtwork.ArtRequest(
                    trackId = trackId,
                    dateModifiedSec = dateModifiedSec,
                    contentUri = contentUriRaw,
                )
            } else {
                null
            }

        if (artworkData == null && embeddedRequest == null) {
            return Futures.immediateFuture(
                DefaultVinylArtwork.getOrCreateNotificationBitmap(
                    context = context,
                    sizePx = TARGET_ART_PX,
                ),
            )
        }

        val cacheKey = embeddedRequest?.cacheKey
            ?: "bytes:${artworkData.contentHashCode()}:${artworkData?.size ?: 0}"
        cache.get(cacheKey)?.takeIf { !it.isRecycled }?.let { cached ->
            return Futures.immediateFuture(cached)
        }

        return executor.submit(Callable {
            cache.get(cacheKey)?.takeIf { !it.isRecycled }?.let { return@Callable it }

            var bitmap: Bitmap? = null
            if (artworkData != null && artworkData.isNotEmpty()) {
                bitmap = decodeDownsampledBytes(artworkData, TARGET_ART_PX)
            }
            if (bitmap == null && embeddedRequest != null) {
                bitmap = EmbeddedTrackArtwork.loadBitmap(context, embeddedRequest, TARGET_ART_PX)
            }
            if (bitmap != null) {
                cache.put(cacheKey, bitmap)
                return@Callable bitmap
            }
            DefaultVinylArtwork.getOrCreateNotificationBitmap(
                context = context,
                sizePx = TARGET_ART_PX,
            )
        })
    }

    fun release() {
        executor.shutdownNow()
        cache.evictAll()
    }

    private fun decodeDownsampledBytes(data: ByteArray, targetPx: Int): Bitmap? {
        if (data.isEmpty()) return null
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, boundsOpts)
        if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) return null
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = computeInSampleSize(boundsOpts.outWidth, boundsOpts.outHeight, targetPx)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return runCatching {
            BitmapFactory.decodeByteArray(data, 0, data.size, decodeOpts)
        }.getOrNull()
    }

    private fun computeInSampleSize(rawWidth: Int, rawHeight: Int, targetPx: Int): Int {
        var inSampleSize = 1
        var maxDim = maxOf(rawWidth, rawHeight)
        while (maxDim / 2 >= targetPx) {
            inSampleSize *= 2
            maxDim /= 2
        }
        return inSampleSize.coerceAtLeast(1)
    }

    private companion object {
        const val TARGET_ART_PX = 512
        const val MAX_CACHE_ENTRIES = 4
    }
}
