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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Memory-bounded, latest-request-wins [BitmapLoader] producing crisp per-track embedded
 * album art for the MediaStyle notification, lock screen, and Samsung One UI Now Bar.
 *
 * Strictly ignores MediaStore's shared `albumId` artwork URI so unrelated songs never display
 * another song's cover art. Coalesces duplicate requests for the same active track (e.g. when both
 * `DefaultMediaNotificationProvider` and `MediaSessionLegacyStub` request art simultaneously),
 * cancels/skips superseded requests during rapid song switches, and supports non-canceling
 * background [prefetch] for adjacent tracks so Next/Previous notification switches hit memory
 * immediately.
 */
@OptIn(UnstableApi::class)
class NotificationArtworkBitmapLoader internal constructor(
    private val context: Context?,
    private val accentArgbProvider: () -> Int,
    private val executor: Executor,
    private val managedExecutor: ExecutorService?,
    private val prefetchExecutor: Executor,
    private val managedPrefetchExecutor: ExecutorService?,
    private val artworkLoader: (EmbeddedTrackArtwork.ArtRequest, Int) -> Bitmap?,
    private val bytesDecoder: (ByteArray, Int) -> Bitmap?,
    private val fileDecoder: (String, Int) -> Bitmap?,
    private val fallbackBitmapProvider: () -> Bitmap,
    private val removeQueuedTask: (Runnable) -> Unit = {},
    private val removeQueuedPrefetchTask: (Runnable) -> Unit = {},
) : BitmapLoader {

    constructor(
        context: Context,
        accentArgbProvider: () -> Int = { DefaultVinylArtwork.DEFAULT_ACCENT_ARGB },
    ) : this(
        context = context,
        accentArgbProvider = accentArgbProvider,
        managedExecutor = createDefaultExecutor(),
        managedPrefetchExecutor = createPrefetchExecutor(),
    )

    private constructor(
        context: Context,
        accentArgbProvider: () -> Int,
        managedExecutor: ExecutorService,
        managedPrefetchExecutor: ExecutorService,
    ) : this(
        context = context,
        accentArgbProvider = accentArgbProvider,
        executor = managedExecutor,
        managedExecutor = managedExecutor,
        prefetchExecutor = managedPrefetchExecutor,
        managedPrefetchExecutor = managedPrefetchExecutor,
        artworkLoader = { request, targetPx ->
            EmbeddedTrackArtwork.loadBitmap(context, request, targetPx)
        },
        bytesDecoder = ::decodeDownsampledBytes,
        fileDecoder = ::decodeDownsampledFile,
        fallbackBitmapProvider = {
            // Keep bundled dark vinyl at its pre-cached DEFAULT_NOTIFICATION_PX (zero decode cost).
            DefaultVinylArtwork.getOrCreateNotificationBitmap(
                context = context,
                sizePx = DefaultVinylArtwork.DEFAULT_NOTIFICATION_PX,
            )
        },
        removeQueuedTask = { runnable ->
            (managedExecutor as? ThreadPoolExecutor)?.queue?.remove(runnable)
        },
        removeQueuedPrefetchTask = { runnable ->
            (managedPrefetchExecutor as? ThreadPoolExecutor)?.queue?.remove(runnable)
        },
    )

    private data class PendingRequest(
        val key: String,
        val generation: Long,
        val future: SettableFuture<Bitmap>,
        val runnable: Runnable,
    )

    private data class ResolvedRequest(
        val cacheKey: String,
        val resolve: () -> Bitmap?,
    )

    private val requestLock = Any()
    private val latestGeneration = AtomicLong(0L)
    private var activeRequest: PendingRequest? = null

    private val prefetchLock = Any()
    private val latestPrefetchGeneration = AtomicLong(0L)
    private val queuedPrefetchTasks = LinkedHashMap<String, Runnable>()
    private val inFlightPrefetchKeys = ConcurrentHashMap.newKeySet<String>()

    private val cache = object : LruCache<String, Bitmap>(MAX_CACHE_KB) {
        override fun sizeOf(key: String, value: Bitmap): Int =
            (value.allocationByteCount / 1024).coerceAtLeast(1)
    }

    private val knownMissingArtKeys = LruCache<String, Boolean>(MAX_MISSING_CACHE_ENTRIES)

    private val invalidationListener: (Long) -> Unit = { trackId ->
        invalidateTrack(trackId)
    }

    init {
        EmbeddedTrackArtwork.registerInvalidationListener(invalidationListener)
    }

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
        val resolved = resolveMetadataRequest(metadata)
        if (resolved == null) {
            cancelActiveRequest()
            return Futures.immediateFuture(fallbackBitmapProvider())
        }
        return loadLatest(
            cacheKey = resolved.cacheKey,
            resolve = resolved.resolve,
        )
    }

    /**
     * Warms the in-memory artwork cache for upcoming/previous tracks on a separate low-priority
     * executor without ever cancelling or competing with the active track's [loadBitmapFromMetadata].
     * Replaces any stale queued prefetch batch so rapid skipping stays crisp.
     */
    fun prefetch(metadataList: List<MediaMetadata>) {
        if (metadataList.isEmpty()) return
        val generation: Long
        val runnablesToSubmit = ArrayList<Pair<String, Runnable>>(metadataList.size)

        synchronized(prefetchLock) {
            generation = latestPrefetchGeneration.incrementAndGet()
            for ((staleKey, oldTask) in queuedPrefetchTasks) {
                removeQueuedPrefetchTask(oldTask)
                inFlightPrefetchKeys.remove(staleKey)
            }
            queuedPrefetchTasks.clear()

            val seenKeys = HashSet<String>(metadataList.size)
            for (metadata in metadataList) {
                val resolved = resolveMetadataRequest(metadata) ?: continue
                val key = resolved.cacheKey
                if (!seenKeys.add(key)) continue
                if (getCachedBitmap(key) != null) continue
                if (knownMissingArtKeys.get(key) == true) continue
                if (!inFlightPrefetchKeys.add(key)) continue

                lateinit var task: Runnable
                task = Runnable {
                    synchronized(prefetchLock) {
                        if (queuedPrefetchTasks[key] === task) {
                            queuedPrefetchTasks.remove(key)
                        }
                    }
                    try {
                        if (generation != latestPrefetchGeneration.get()) return@Runnable
                        if (getCachedBitmap(key) != null || knownMissingArtKeys.get(key) == true) {
                            return@Runnable
                        }
                        val decoded = runCatching { resolved.resolve() }.getOrNull()
                        if (decoded != null && !decoded.isRecycled) {
                            putCachedBitmap(key, decoded)
                        } else if (decoded == null) {
                            knownMissingArtKeys.put(key, true)
                        }
                    } finally {
                        inFlightPrefetchKeys.remove(key)
                    }
                }
                queuedPrefetchTasks[key] = task
                runnablesToSubmit.add(key to task)
            }
        }

        for ((key, task) in runnablesToSubmit) {
            try {
                prefetchExecutor.execute(task)
            } catch (_: Throwable) {
                inFlightPrefetchKeys.remove(key)
                synchronized(prefetchLock) {
                    if (queuedPrefetchTasks[key] === task) {
                        queuedPrefetchTasks.remove(key)
                    }
                }
            }
        }
    }

    private fun resolveMetadataRequest(metadata: MediaMetadata): ResolvedRequest? {
        val customFile = parseCustomCoverFile(metadata.artworkUri)
        val artworkData = metadata.artworkData?.takeIf { it.isNotEmpty() }
        val extras = metadata.extras
        val trackId = extras?.getLong(PlaybackService.EXTRA_TRACK_ID, -1L) ?: -1L
        val dateModifiedSec = extras?.getLong(PlaybackService.EXTRA_DATE_MODIFIED_SEC, 0L) ?: 0L
        val sizeBytes = extras?.getLong(PlaybackService.EXTRA_SIZE_BYTES, 0L) ?: 0L
        val contentUriRaw = extras?.getString(PlaybackService.EXTRA_CONTENT_URI)?.takeIf { it.isNotBlank() }
        val embeddedRequest = metadata.artworkUri?.toString()?.let { EmbeddedTrackArtwork.parseUri(it) }
            ?: if (trackId > 0L && contentUriRaw != null) {
                EmbeddedTrackArtwork.ArtRequest(
                    trackId = trackId,
                    dateModifiedSec = dateModifiedSec,
                    contentUri = contentUriRaw,
                    sizeBytes = sizeBytes,
                )
            } else {
                null
            }

        if (customFile == null && artworkData == null && embeddedRequest == null) {
            return null
        }

        val cacheKey = when {
            customFile != null -> "file:${customFile.absolutePath}:${customFile.lastModified()}"
            embeddedRequest != null -> embeddedRequest.cacheKey
            else -> "bytes:${artworkData.contentHashCode()}:${artworkData?.size ?: 0}"
        }

        return ResolvedRequest(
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
                } catch (_: Throwable) {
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

    private fun cancelPrefetchQueue() {
        synchronized(prefetchLock) {
            latestPrefetchGeneration.incrementAndGet()
            for (task in queuedPrefetchTasks.values) {
                removeQueuedPrefetchTask(task)
            }
            queuedPrefetchTasks.clear()
            inFlightPrefetchKeys.clear()
        }
    }

    private fun getCachedBitmap(key: String): Bitmap? =
        cache.get(key)?.takeIf { !it.isRecycled }

    private fun putCachedBitmap(key: String, bitmap: Bitmap) {
        if (!bitmap.isRecycled) {
            cache.put(key, bitmap)
        }
    }

    fun invalidateTrack(trackId: Long) {
        if (trackId <= 0L) return
        val prefix = "${trackId}_"
        runCatching {
            cache.snapshot().keys
                .filter { it.startsWith(prefix) }
                .forEach { cache.remove(it) }
        }
        runCatching {
            knownMissingArtKeys.snapshot().keys
                .filter { it.startsWith(prefix) }
                .forEach { knownMissingArtKeys.remove(it) }
        }
        synchronized(prefetchLock) {
            inFlightPrefetchKeys.removeAll { it.startsWith(prefix) }
        }
    }

    fun clearCache() {
        runCatching { cache.evictAll() }
        runCatching { knownMissingArtKeys.evictAll() }
    }

    fun release() {
        EmbeddedTrackArtwork.unregisterInvalidationListener(invalidationListener)
        cancelActiveRequest()
        cancelPrefetchQueue()
        managedExecutor?.shutdownNow()
        managedPrefetchExecutor?.shutdownNow()
        clearCache()
    }

    companion object {
        // 384px stays sharp on notification/Now Bar thumbnails while cutting pixels by ~44% vs 512px.
        const val TARGET_ART_PX = 384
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
            prefetchExecutor: Executor = executor,
            removeQueuedPrefetchTask: (Runnable) -> Unit = removeQueuedTask,
            managedPrefetchExecutor: ExecutorService? = null,
        ): NotificationArtworkBitmapLoader = NotificationArtworkBitmapLoader(
            context = null,
            accentArgbProvider = { DefaultVinylArtwork.DEFAULT_ACCENT_ARGB },
            executor = executor,
            managedExecutor = managedExecutor,
            prefetchExecutor = prefetchExecutor,
            managedPrefetchExecutor = managedPrefetchExecutor,
            artworkLoader = artworkLoader,
            bytesDecoder = bytesDecoder,
            fileDecoder = fileDecoder,
            fallbackBitmapProvider = fallbackBitmapProvider,
            removeQueuedTask = removeQueuedTask,
            removeQueuedPrefetchTask = removeQueuedPrefetchTask,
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

        private fun createPrefetchExecutor(): ThreadPoolExecutor = ThreadPoolExecutor(
            /* corePoolSize = */ 1,
            /* maximumPoolSize = */ 1,
            /* keepAliveTime = */ 20L,
            TimeUnit.SECONDS,
            LinkedBlockingQueue(),
            { runnable ->
                Thread(runnable, "vplayer-notif-prefetch").apply {
                    isDaemon = true
                    priority = Thread.NORM_PRIORITY - 1
                }
            },
        ).apply {
            allowCoreThreadTimeOut(true)
        }

        private fun parseCustomCoverFile(uri: Uri?): File? {
            if (uri == null || uri.scheme != "file") return null
            val path = uri.path?.takeIf { it.isNotBlank() } ?: return null
            return File(path).takeIf { it.isFile && it.canRead() }
        }

        private fun isJpegBytes(data: ByteArray): Boolean =
            data.size >= 3 &&
                (data[0].toInt() and 0xFF) == 0xFF &&
                (data[1].toInt() and 0xFF) == 0xD8 &&
                (data[2].toInt() and 0xFF) == 0xFF

        private fun isJpegPath(path: String): Boolean {
            val lower = path.lowercase()
            return lower.endsWith(".jpg") || lower.endsWith(".jpeg")
        }

        /**
         * Decodes a sharp custom cover file for the system notification at <= [targetPx].
         * Uses [Bitmap.Config.RGB_565] for opaque JPEGs to cut memory and Binder IPC payload in half.
         * Never applies edge softness or alpha feathering — notification layout stays crisp.
         */
        fun decodeDownsampledFile(path: String, targetPx: Int): Bitmap? {
            val file = File(path)
            if (!file.isFile || !file.canRead()) return null
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, boundsOpts)
            if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) return null
            val useRgb565 = boundsOpts.outMimeType == "image/jpeg" || isJpegPath(file.name)
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = computeInSampleSize(boundsOpts.outWidth, boundsOpts.outHeight, targetPx)
                inPreferredConfig = if (useRgb565) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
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
            val useRgb565 = boundsOpts.outMimeType == "image/jpeg" || isJpegBytes(data)
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = computeInSampleSize(boundsOpts.outWidth, boundsOpts.outHeight, targetPx)
                inPreferredConfig = if (useRgb565) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
            }
            val decoded = runCatching {
                BitmapFactory.decodeByteArray(data, 0, data.size, decodeOpts)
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
