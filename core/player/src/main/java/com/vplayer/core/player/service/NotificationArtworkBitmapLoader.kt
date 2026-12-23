package com.vplayer.core.player.service

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.LruCache
import android.util.Size
import androidx.annotation.OptIn
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/**
 * Memory-bounded [BitmapLoader] producing crisp 512px album art for the MediaStyle notification,
 * lock screen, and Samsung One UI Now Bar without loading full-resolution covers on the main thread.
 *
 * Resolution order:
 * 1. Embedded [MediaMetadata.artworkData] (downsampled)
 * 2. [MediaMetadata.artworkUri] via `loadThumbnail` (API 29+) or downsampled `openInputStream`
 * 3. Embedded ID3 picture from the track's `EXTRA_CONTENT_URI` via [MediaMetadataRetriever]
 */
@OptIn(UnstableApi::class)
internal class NotificationArtworkBitmapLoader(
    private val context: Context,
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
                ?: throw IllegalArgumentException("Failed to decode notification artwork bytes")
        })

    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> =
        executor.submit(Callable {
            val cacheKey = "uri:$uri"
            cache.get(cacheKey)?.takeIf { !it.isRecycled }?.let { return@Callable it }
            val loaded = loadFromUri(context.contentResolver, uri, TARGET_ART_PX)
                ?: throw IllegalStateException("Unable to load notification artwork from $uri")
            cache.put(cacheKey, loaded)
            loaded
        })

    override fun loadBitmapFromMetadata(metadata: MediaMetadata): ListenableFuture<Bitmap>? {
        val artworkData = metadata.artworkData
        val artworkUri = metadata.artworkUri
        val contentUriRaw = metadata.extras
            ?.getString(PlaybackService.EXTRA_CONTENT_URI)
            ?.takeIf { it.isNotBlank() }

        if (artworkData == null && artworkUri == null && contentUriRaw == null) {
            return null
        }

        val cacheKey = when {
            artworkUri != null -> "uri:$artworkUri"
            contentUriRaw != null -> "embedded:$contentUriRaw"
            else -> "bytes:${artworkData.contentHashCode()}:${artworkData?.size ?: 0}"
        }
        cache.get(cacheKey)?.takeIf { !it.isRecycled }?.let { cached ->
            return com.google.common.util.concurrent.Futures.immediateFuture(cached)
        }

        return executor.submit(Callable {
            cache.get(cacheKey)?.takeIf { !it.isRecycled }?.let { return@Callable it }

            var bitmap: Bitmap? = null
            if (artworkData != null && artworkData.isNotEmpty()) {
                bitmap = decodeDownsampledBytes(artworkData, TARGET_ART_PX)
            }
            if (bitmap == null && artworkUri != null) {
                bitmap = loadFromUri(context.contentResolver, artworkUri, TARGET_ART_PX)
            }
            if (bitmap == null && contentUriRaw != null) {
                bitmap = runCatching { Uri.parse(contentUriRaw) }.getOrNull()?.let { uri ->
                    loadEmbeddedPicture(context, uri, TARGET_ART_PX)
                }
            }
            if (bitmap != null) {
                cache.put(cacheKey, bitmap)
                return@Callable bitmap
            }
            throw IllegalStateException("No artwork available for metadata key=$cacheKey")
        })
    }

    fun release() {
        executor.shutdownNow()
        cache.evictAll()
    }

    private fun loadFromUri(
        resolver: ContentResolver,
        uri: Uri,
        targetPx: Int,
    ): Bitmap? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && uri.scheme == ContentResolver.SCHEME_CONTENT) {
            val thumb = runCatching {
                resolver.loadThumbnail(uri, Size(targetPx, targetPx), null)
            }.getOrNull()
            if (thumb != null) return thumb
        }

        return runCatching {
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, boundsOpts)
            }
            if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) return@runCatching null
            val sampleSize = computeInSampleSize(boundsOpts.outWidth, boundsOpts.outHeight, targetPx)
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            resolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, decodeOpts)
            }
        }.getOrNull()
    }

    private fun loadEmbeddedPicture(
        context: Context,
        contentUri: Uri,
        targetPx: Int,
    ): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, contentUri)
            val bytes = retriever.embeddedPicture ?: return null
            decodeDownsampledBytes(bytes, targetPx)
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun decodeDownsampledBytes(data: ByteArray, targetPx: Int): Bitmap? {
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
