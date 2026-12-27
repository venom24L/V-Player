package com.vplayer.core.data.video

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import com.vplayer.core.data.logging.AppErrorLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Memory-bounded video thumbnail loader tuned for low-RAM devices (e.g., Galaxy A06 4GB).
 * - Uses `ContentResolver.loadThumbnail` on API 29+.
 * - Falls back to `MediaStore.Video.Thumbnails` and `MediaMetadataRetriever` on older APIs.
 * - Converts hardware bitmaps to safe software RGB_565 copies to prevent Canvas/Compose crashes.
 * - Guards against `OutOfMemoryError`, `SecurityException`, and recycled bitmaps.
 */
object VideoThumbnailLoader {
    private const val MAX_CACHE_BYTES = 8 * 1024 * 1024 // 8 MB cap

    private val cache = object : LruCache<String, Bitmap>(MAX_CACHE_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int =
            runCatching { value.allocationByteCount.coerceAtLeast(1) }.getOrDefault(1)
    }

    fun getCached(key: String): Bitmap? {
        val bmp = cache.get(key) ?: return null
        return if (!bmp.isRecycled) {
            bmp
        } else {
            cache.remove(key)
            null
        }
    }

    fun clearCache() {
        runCatching { cache.evictAll() }
    }

    suspend fun loadThumbnail(
        context: Context,
        video: VideoItem,
        widthPx: Int = 320,
        heightPx: Int = 180,
    ): Bitmap? {
        val key = video.stableKey
        getCached(key)?.let { return it }

        return withContext(Dispatchers.IO) {
            getCached(key)?.let { return@withContext it }
            val appContext = context.applicationContext ?: context
            val uri = try {
                Uri.parse(video.contentUri)
            } catch (_: Throwable) {
                return@withContext null
            }
            val rawBitmap = try {
                loadBitmapFromSystem(appContext, uri, video.id, widthPx, heightPx)
            } catch (oom: OutOfMemoryError) {
                clearCache()
                AppErrorLog.warn("VideoThumbnail", "OOM loading thumbnail for id=${video.id}", oom)
                null
            } catch (t: Throwable) {
                AppErrorLog.warn("VideoThumbnail", "Failed loading thumbnail for id=${video.id}", t)
                null
            }

            val safeBitmap = normalizeForCompose(rawBitmap)
            if (safeBitmap != null && !safeBitmap.isRecycled) {
                runCatching { cache.put(key, safeBitmap) }
            }
            safeBitmap
        }
    }

    private fun normalizeForCompose(bitmap: Bitmap?): Bitmap? {
        if (bitmap == null || bitmap.isRecycled) return null
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && bitmap.config == Bitmap.Config.HARDWARE) {
                val copy = bitmap.copy(Bitmap.Config.RGB_565, false)
                if (copy != null && copy !== bitmap) {
                    runCatching { bitmap.recycle() }
                }
                copy
            } else {
                bitmap
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun loadBitmapFromSystem(
        context: Context,
        uri: Uri,
        videoId: Long,
        widthPx: Int,
        heightPx: Int,
    ): Bitmap? {
        val safeW = widthPx.coerceIn(64, 480)
        val safeH = heightPx.coerceIn(64, 320)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val loaded = runCatching {
                context.contentResolver.loadThumbnail(uri, Size(safeW, safeH), null)
            }.getOrNull()
            if (loaded != null && !loaded.isRecycled) return loaded
        } else if (videoId > 0L) {
            @Suppress("DEPRECATION")
            val legacy = runCatching {
                MediaStore.Video.Thumbnails.getThumbnail(
                    context.contentResolver,
                    videoId,
                    MediaStore.Video.Thumbnails.MINI_KIND,
                    null,
                )
            }.getOrNull()
            if (legacy != null && !legacy.isRecycled) return legacy
        }

        // Last-resort single-frame extraction (scaled down defensively)
        return runCatching {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, uri)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                    retriever.getScaledFrameAtTime(
                        1_000_000L,
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                        safeW,
                        safeH,
                    )
                } else {
                    retriever.getFrameAtTime(
                        1_000_000L,
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    )
                }
            } finally {
                runCatching { retriever.release() }
            }
        }.getOrNull()
    }
}
