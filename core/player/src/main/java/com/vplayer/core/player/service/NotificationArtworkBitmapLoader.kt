package com.vplayer.core.player.service

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import androidx.annotation.OptIn
import androidx.annotation.VisibleForTesting
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import com.vplayer.core.data.local.mediastore.EmbeddedTrackArtwork
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Memory-bounded, latest-request-wins [BitmapLoader] producing crisp 512px per-track embedded
 * album art for the MediaStyle notification, lock screen, and Samsung One UI Now Bar.
 *
 * Strictly ignores MediaStore's shared `albumId` artwork URI so unrelated songs never display
 * another song's cover art. Coalesces duplicate requests for the same active track (e.g. when both
 * `DefaultMediaNotificationProvider` and `MediaSessionLegacyStub` request art simultaneously) and
 * immediately cancels/skips superseded requests during rapid song switches so old tracks never
 * block or overwrite the currently playing song's notification.
 */
@OptIn(UnstableApi::class)
class NotificationArtworkBitmapLoader internal constructor(
    private val context: Context?,
    private val accentArgbProvider: () -> Int,
    private val executor: Executor,
    private val managedExecutor: ExecutorService?,
    private val artworkLoader: (EmbeddedTrackArtwork.ArtRequest, Int) -> Bitmap?,
    private val bytesDecoder: (ByteArray, Int) -> Bitmap?,
    private val fileDecoder: (String, Int) -> Bitmap?,
    private val fallbackBitmapProvider: () -> Bitmap,
    private val removeQueuedTask: (Runnable) -> Unit = {},
) : BitmapLoader {

    constructor(
        context: Context,
        accentArgbProvider: () -> Int = { DefaultVinylArtwork.DEFAULT_ACCENT_ARGB },
    ) : this(
        context = context,
        accentArgbProvider = accentArgbProvider,
        executor = null,
        managedExecutor = createDefaultExecutor(),
    )

    private constructor(
        context: Context,
        accentArgbProvider: () -> Int,
        executor: Executor?,
        managedExecutor: ExecutorService,
    ) : this(
        context = context,
        accentArgbProvider = accentArgbProvider,
        executor = executor ?: managedExecutor,
        managedExecutor = managedExecutor,
        artworkLoader = { request, targetPx ->
            EmbeddedTrackArtwork.loadBitmap(context, request, targetPx)
        },
        bytesDecoder = ::decodeDownsampledBytes,
        fileDecoder = ::decodeDownsampledFile,
        fallbackBitmapProvider = {
            DefaultVinylArtwork.getOrCreateNotificationBitmap(
                context = context,
                sizePx = TARGET_ART_PX,
            )
        },
        removeQueuedTask = { runnable ->
            (managedExecutor as? ThreadPoolExecutor)?.queue?.remove(runnable)
        },
    )

    private data class PendingRequest(
        val key: String,
        val generation: Long,
        val future: SettableFuture<Bitmap>,
        val runnable: Runnable,
    )

    private val requestLock = Any()
    private val latestGeneration = AtomicLong(0L)
    private var activeRequest: PendingRequest? = null

    private val cache = object : LruCache<String, Bitmap>(MAX_CACHE_KB) {
        override fun sizeOf(key: String, value: Bitmap): Int =
            (value.allocationByteCount / 1024).coerceAtLeast(1)
    }

    private val knownMissingArtKeys = LruCache<String, Boolean>(MAX_MISSING_CACHE_ENTRIES)

    override fun supportsMimeType(mimeType: String): Boolean =
        mimeType.startsWith("image/")

    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> {
        if (data.isEmpty()) {
            cancelActiveRequest()
            return Futures.immediateFuture(fallbackBitmapProvider())
        }
        val key = "bytes:${data.contentHashCode()}:${data.size}"
        return loadLatest(
            cacheKey = key,
            resolve = { bytesDecoder(data, TARGET_ART_PX) },
        )
    }

    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> {
        val customFile = parseCustomCoverFile(uri)
        if (customFile != null) {
            val cacheKey = "file:${customFile.absolutePath}:${customFile.lastModified()}"
            return loadLatest(
                cacheKey = cacheKey,
                resolve = { fileDecoder(customFile.absolutePath, TARGET_ART_PX) },
            )
        }
        val raw = uri.toString()
        val embeddedRequest = EmbeddedTrackArtwork.parseUri(raw)
        if (embeddedRequest == null) {
            cancelActiveRequest()
            return Futures.immediateFuture(fallbackBitmapProvider())
        }
        return loadLatest(
            cacheKey = embeddedRequest.cacheKey,
            resolve = { artworkLoader(embeddedRequest, TARGET_ART_PX) },
        )
    }

    override fun loadBitmapFromMetadata(metadata: MediaMetadata): ListenableFuture<Bitmap> {
        val customFile = parseCustomCoverFile(metadata.artworkUri)
        val artworkData = metadata.artworkData?.takeIf { it.isNotEmpty() }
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

        if (customFile == null && artworkData == null && embeddedRequest == null) {
            cancelActiveRequest()
            return Futures.immediateFuture(fallbackBitmapProvider())
        }

        val cacheKey = when {
            customFile != null -> "file:${customFile.absolutePath}:${customFile.lastModified()}"
            embeddedRequest != null -> embeddedRequest.cacheKey
            else -> "bytes:${artworkData.contentHashCode()}:${artworkData?.size ?: 0}"
        }

        return loadLatest(
            cacheKey = cacheKey,
            resolve = {
                var bitmap: Bitmap? = null
                if (customFile != null) {
                    bitmap = fileDecoder(customFile.absolutePath, TARGET_ART_PX)
                }
                if (bitmap == null && artworkData != null) {
                    bitmap = bytesDecoder(artworkData, TARGET_ART_PX)
                }
                if (bitmap == null && embeddedRequest != null) {
                    bitmap = artworkLoader(embeddedRequest, TARGET_ART_PX)
                }
                bitmap
            },
        )
    }

    private fun loadLatest(
        cacheKey: String,
        resolve: () -> Bitmap?,
    ): ListenableFuture<Bitmap> {
        getCachedBitmap(cacheKey)?.let { cached ->
            cancelActiveRequest()
            return Futures.immediateFuture(cached)
        }
        if (knownMissingArtKeys.get(cacheKey) == true) {
            cancelActiveRequest()
            return Futures.immediateFuture(fallbackBitmapProvider())
        }

        val pendingToSubmit: PendingRequest
        synchronized(requestLock) {
            val current = activeRequest
            if (current != null && current.key == cacheKey && !current.future.isDone) {
                // Coalesce concurrent requests for the exact same active track.
                return current.future
            }

            if (current != null) {
                removeQueuedTask(current.runnable)
                current.future.cancel(false)
                activeRequest = null
            }

            val generation = latestGeneration.incrementAndGet()
            val future = SettableFuture.create<Bitmap>()
            lateinit var runnable: Runnable
            runnable = Runnable {
                if (generation != latestGeneration.get() || future.isCancelled) {
                    return@Runnable
                }

                getCachedBitmap(cacheKey)?.let { cached ->
                    completeIfCurrent(generation, future, cached)
                    return@Runnable
                }
                if (knownMissingArtKeys.get(cacheKey) == true) {
                    completeIfCurrent(generation, future, fallbackBitmapProvider())
                    return@Runnable
                }

                val decoded = try {
                    resolve()
                } catch (t: Throwable) {
                    if (generation != latestGeneration.get() || future.isCancelled) {
                        return@Runnable
                    }
                    null
                }

                if (decoded != null && !decoded.isRecycled) {
                    putCachedBitmap(cacheKey, decoded)
                } else if (decoded == null) {
                    knownMissingArtKeys.put(cacheKey, true)
                }

                if (generation != latestGeneration.get() || future.isCancelled) {
                    return@Runnable
                }

                val result = decoded?.takeIf { !it.isRecycled } ?: fallbackBitmapProvider()
                completeIfCurrent(generation, future, result)
            }

            pendingToSubmit = PendingRequest(
                key = cacheKey,
                generation = generation,
                future = future,
                runnable = runnable,
            )
            activeRequest = pendingToSubmit
        }

        try {
            executor.execute(pendingToSubmit.runnable)
        } catch (t: Throwable) {
            synchronized(requestLock) {
                if (activeRequest?.generation == pendingToSubmit.generation) {
                    activeRequest = null
                }
            }
            pendingToSubmit.future.setException(t)
        }
        return pendingToSubmit.future
    }

    private fun completeIfCurrent(
        generation: Long,
        future: SettableFuture<Bitmap>,
        bitmap: Bitmap,
    ) {
        synchronized(requestLock) {
            if (generation != latestGeneration.get() || future.isCancelled) {
                return
            }
            if (activeRequest?.generation == generation) {
                activeRequest = null
            }
            future.set(bitmap)
        }
    }

    private fun cancelActiveRequest() {
        synchronized(requestLock) {
            latestGeneration.incrementAndGet()
            val current = activeRequest ?: return
            activeRequest = null
            removeQueuedTask(current.runnable)
            current.future.cancel(false)
        }
    }

    private fun getCachedBitmap(key: String): Bitmap? =
        cache.get(key)?.takeIf { !it.isRecycled }

    private fun putCachedBitmap(key: String, bitmap: Bitmap) {
        if (!bitmap.isRecycled) {
            cache.put(key, bitmap)
        }
    }

    fun release() {
        cancelActiveRequest()
        managedExecutor?.shutdownNow()
        cache.evictAll()
        knownMissingArtKeys.evictAll()
    }

    companion object {
        const val TARGET_ART_PX = 512
        const val MAX_CACHE_KB = 6 * 1024 // ~6 MB cap for low-RAM devices
        const val MAX_MISSING_CACHE_ENTRIES = 128

        @VisibleForTesting
        fun createForTest(
            executor: Executor,
            artworkLoader: (EmbeddedTrackArtwork.ArtRequest, Int) -> Bitmap?,
            bytesDecoder: (ByteArray, Int) -> Bitmap? = ::decodeDownsampledBytes,
            fileDecoder: (String, Int) -> Bitmap? = ::decodeDownsampledFile,
            fallbackBitmapProvider: () -> Bitmap,
            removeQueuedTask: (Runnable) -> Unit = {},
            managedExecutor: ExecutorService? = null,
        ): NotificationArtworkBitmapLoader = NotificationArtworkBitmapLoader(
            context = null,
            accentArgbProvider = { DefaultVinylArtwork.DEFAULT_ACCENT_ARGB },
            executor = executor,
            managedExecutor = managedExecutor,
            artworkLoader = artworkLoader,
            bytesDecoder = bytesDecoder,
            fileDecoder = fileDecoder,
            fallbackBitmapProvider = fallbackBitmapProvider,
            removeQueuedTask = removeQueuedTask,
        )

        private fun createDefaultExecutor(): ThreadPoolExecutor {
            val threadCounter = AtomicInteger(1)
            return ThreadPoolExecutor(
                /* corePoolSize = */ 2,
                /* maximumPoolSize = */ 2,
                /* keepAliveTime = */ 30L,
                TimeUnit.SECONDS,
                LinkedBlockingQueue(),
                { runnable ->
                    Thread(runnable, "vplayer-notif-art-${threadCounter.getAndIncrement()}").apply {
                        isDaemon = true
                    }
                },
            ).apply {
                allowCoreThreadTimeOut(true)
            }
        }

        private fun parseCustomCoverFile(uri: Uri?): File? {
            if (uri == null || uri.scheme != "file") return null
            val path = uri.path?.takeIf { it.isNotBlank() } ?: return null
            return File(path).takeIf { it.isFile && it.canRead() }
        }

        /**
         * Decodes a sharp custom cover file for the system notification at <= [targetPx].
         * Never applies edge softness or alpha feathering — notification layout stays crisp.
         */
        fun decodeDownsampledFile(path: String, targetPx: Int): Bitmap? {
            val file = File(path)
            if (!file.isFile || !file.canRead()) return null
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, boundsOpts)
            if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) return null
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = computeInSampleSize(boundsOpts.outWidth, boundsOpts.outHeight, targetPx)
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = runCatching {
                BitmapFactory.decodeFile(file.absolutePath, decodeOpts)
            }.getOrNull() ?: return null
            val maxDim = maxOf(decoded.width, decoded.height)
            if (maxDim <= targetPx) return decoded
            val ratio = targetPx.toFloat() / maxDim.toFloat()
            val targetW = (decoded.width * ratio).toInt().coerceAtLeast(1)
            val targetH = (decoded.height * ratio).toInt().coerceAtLeast(1)
            val scaled = Bitmap.createScaledBitmap(decoded, targetW, targetH, true)
            if (scaled !== decoded) decoded.recycle()
            return scaled
        }

        fun decodeDownsampledBytes(data: ByteArray, targetPx: Int): Bitmap? {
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

        fun computeInSampleSize(rawWidth: Int, rawHeight: Int, targetPx: Int): Int {
            var inSampleSize = 1
            var maxDim = maxOf(rawWidth, rawHeight)
            while (maxDim / 2 >= targetPx) {
                inSampleSize *= 2
                maxDim /= 2
            }
            return inSampleSize.coerceAtLeast(1)
        }
    }
}
