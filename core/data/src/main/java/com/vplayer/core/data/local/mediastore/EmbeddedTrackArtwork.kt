package com.vplayer.core.data.local.mediastore

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.LruCache
import java.io.File
import java.io.FileOutputStream
import java.lang.ref.WeakReference
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Per-track embedded album art resolver & bounded disk cache.
 *
 * Never uses MediaStore's shared `albumId` artwork URI (which causes unrelated songs inside the
 * same folder to display another song's cover). Instead, extracts the embedded picture directly
 * from the audio file's own `contentUri` via [MediaMetadataRetriever] and caches both hits and
 * misses keyed by `(trackId, dateModifiedSec, sizeBytes)`.
 *
 * Tuned for 4GB RAM devices (e.g. Galaxy A06): downsamples before decode and enforces a bounded
 * disk cache directory so storage and memory stay small.
 */
object EmbeddedTrackArtwork {

    const val SCHEME: String = "vplayer-art"
    const val SHARED_ALBUM_ART_PREFIX: String = "content://media/external/audio/albumart"
    private const val QUERY_VERSION: String = "v"
    private const val QUERY_SIZE: String = "s"
    private const val QUERY_SOURCE_URI: String = "src"

    private const val CACHE_DIR_NAME: String = "embedded_art_v2"
    private const val MAX_DISK_CACHE_BYTES: Long = 24L * 1024L * 1024L // 24 MB cap
    private const val TRIM_TARGET_BYTES: Long = 16L * 1024L * 1024L
    private const val JPEG_QUALITY: Int = 88
    private const val MAX_CACHE_ENCODE_PX: Int = 512

    // Fast in-memory negative cache so rows without embedded art avoid repeated file probes.
    private val negativeCache = LruCache<String, Boolean>(1024)
    private val invalidationRevisions = ConcurrentHashMap<Long, Int>()
    private val invalidationListeners = CopyOnWriteArrayList<WeakReference<(Long) -> Unit>>()
    private val diskLock = Any()

    data class ArtRequest(
        val trackId: Long,
        val dateModifiedSec: Long,
        val contentUri: String,
        val sizeBytes: Long = 0L,
    ) {
        val cacheKey: String
            get() = cacheKeyFor(trackId, dateModifiedSec, sizeBytes)
    }

    fun cacheKeyFor(trackId: Long, dateModifiedSec: Long, sizeBytes: Long = 0L): String {
        val rev = invalidationRevisions[trackId] ?: 0
        val base = "${trackId}_${dateModifiedSec}_$sizeBytes"
        return if (rev > 0) "${base}_r$rev" else base
    }

    fun registerInvalidationListener(listener: (Long) -> Unit) {
        if (invalidationListeners.any { it.get() === listener }) return
        invalidationListeners.add(WeakReference(listener))
    }

    fun unregisterInvalidationListener(listener: (Long) -> Unit) {
        invalidationListeners.removeAll { ref ->
            val target = ref.get()
            target == null || target === listener
        }
    }

    fun buildUri(
        trackId: Long,
        dateModifiedSec: Long,
        contentUri: String,
        sizeBytes: Long = 0L,
    ): String? {
        if (trackId <= 0L || contentUri.isBlank()) return null
        val encodedSrc = runCatching {
            URLEncoder.encode(contentUri, StandardCharsets.UTF_8.name())
        }.getOrNull() ?: return null
        return "$SCHEME://$trackId?$QUERY_VERSION=$dateModifiedSec&$QUERY_SIZE=$sizeBytes&$QUERY_SOURCE_URI=$encodedSrc"
    }

    fun isEmbeddedArtUri(uriString: String?): Boolean =
        !uriString.isNullOrBlank() && uriString.startsWith("$SCHEME://")

    /**
     * Resolves the effective artwork URI for a track without ever returning MediaStore's shared
     * `albumart` URI (which causes unrelated tracks in the same folder to show the wrong cover).
     */
    fun resolveArtUri(
        trackId: Long,
        dateModifiedSec: Long,
        contentUri: String,
        albumArtUri: String?,
        coverPath: String? = null,
        isAudio: Boolean = true,
        sizeBytes: Long = 0L,
    ): String? {
        val trimmedCover = coverPath?.trim()?.takeIf { it.isNotEmpty() }
        if (trimmedCover != null) {
            return if (trimmedCover.startsWith("file://") || trimmedCover.startsWith("content://")) {
                trimmedCover
            } else {
                Uri.fromFile(File(trimmedCover)).toString()
            }
        }
        return if (isAudio) {
            if (albumArtUri.isNullOrBlank() || albumArtUri.startsWith(SHARED_ALBUM_ART_PREFIX)) {
                buildUri(
                    trackId = trackId,
                    dateModifiedSec = dateModifiedSec,
                    contentUri = contentUri,
                    sizeBytes = sizeBytes,
                )
            } else {
                albumArtUri
            }
        } else {
            albumArtUri
        }
    }

    fun parseUri(uriString: String?): ArtRequest? {
        if (!isEmbeddedArtUri(uriString)) return null
        val raw = uriString ?: return null
        return runCatching {
            val withoutScheme = raw.removePrefix("$SCHEME://")
            val qIdx = withoutScheme.indexOf('?')
            val idPart = if (qIdx >= 0) withoutScheme.substring(0, qIdx) else withoutScheme
            val trackId = idPart.toLongOrNull()?.takeIf { it > 0L } ?: return null
            var version = 0L
            var sizeBytes = 0L
            var sourceUri = ""
            if (qIdx >= 0 && qIdx + 1 < withoutScheme.length) {
                val query = withoutScheme.substring(qIdx + 1)
                for (pair in query.split('&')) {
                    val eqIdx = pair.indexOf('=')
                    if (eqIdx <= 0) continue
                    val key = pair.substring(0, eqIdx)
                    val value = pair.substring(eqIdx + 1)
                    when (key) {
                        QUERY_VERSION -> version = value.toLongOrNull() ?: 0L
                        QUERY_SIZE -> sizeBytes = value.toLongOrNull() ?: 0L
                        QUERY_SOURCE_URI -> sourceUri = URLDecoder.decode(value, StandardCharsets.UTF_8.name())
                    }
                }
            }
            if (sourceUri.isBlank()) return null
            ArtRequest(
                trackId = trackId,
                dateModifiedSec = version,
                contentUri = sourceUri,
                sizeBytes = sizeBytes,
            )
        }.getOrNull()
    }

    /**
     * Loads the downsampled embedded picture for a track URI string (either a `vplayer-art://`
     * URI or explicit `(trackId, dateModifiedSec, contentUri, sizeBytes)`), returning `null` if the
     * file has no embedded artwork. Safe to call on background IO threads only.
     */
    fun loadBitmap(
        context: Context,
        trackId: Long,
        dateModifiedSec: Long,
        contentUri: String?,
        targetPx: Int,
        sizeBytes: Long = 0L,
    ): Bitmap? {
        if (trackId <= 0L || contentUri.isNullOrBlank()) return null
        return loadBitmap(
            context = context,
            request = ArtRequest(
                trackId = trackId,
                dateModifiedSec = dateModifiedSec,
                contentUri = contentUri,
                sizeBytes = sizeBytes,
            ),
            targetPx = targetPx,
        )
    }

    fun loadBitmap(
        context: Context,
        request: ArtRequest,
        targetPx: Int,
    ): Bitmap? {
        val safeTargetPx = targetPx.coerceIn(64, MAX_CACHE_ENCODE_PX)
        val key = request.cacheKey
        if (negativeCache.get(key) == true) return null

        val dir = cacheDir(context)
        val imageFile = File(dir, "art_$key.jpg")
        val noneFile = File(dir, "none_$key.flag")

        if (noneFile.exists()) {
            negativeCache.put(key, true)
            return null
        }

        if (imageFile.exists() && imageFile.length() > 0L) {
            val cached = decodeDownsampledFile(imageFile, safeTargetPx)
            if (cached != null) return cached
            // Corrupted cache entry — drop and re-extract.
            runCatching { imageFile.delete() }
        }

        val embeddedBytes = extractEmbeddedPictureBytes(context, request.contentUri)
        if (embeddedBytes == null || embeddedBytes.isEmpty()) {
            negativeCache.put(key, true)
            runCatching {
                synchronized(diskLock) {
                    if (!dir.exists()) dir.mkdirs()
                    removeStaleEntriesForTrack(dir, request.trackId, keepKey = key)
                    noneFile.createNewFile()
                }
            }
            return null
        }

        val decodedForCache = decodeDownsampledBytes(embeddedBytes, MAX_CACHE_ENCODE_PX) ?: run {
            negativeCache.put(key, true)
            return null
        }

        // Write compact JPEG cache file keyed by trackId + dateModifiedSec.
        runCatching {
            synchronized(diskLock) {
                if (!dir.exists()) dir.mkdirs()
                removeStaleEntriesForTrack(dir, request.trackId, keepKey = key)
                val tempFile = File(dir, "tmp_$key.jpg")
                FileOutputStream(tempFile).use { out ->
                    decodedForCache.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
                }
                if (imageFile.exists()) imageFile.delete()
                tempFile.renameTo(imageFile)
                trimCacheIfNeeded(dir)
            }
        }

        return if (safeTargetPx < maxOf(decodedForCache.width, decodedForCache.height)) {
            val scaled = scaleDownKeepingAspect(decodedForCache, safeTargetPx)
            if (scaled !== decodedForCache) decodedForCache.recycle()
            scaled
        } else {
            decodedForCache
        }
    }

    /**
     * Reads embedded JPEG/PNG bytes directly from [contentUri], using disk cache when available.
     * Returns `null` when the audio file contains no embedded picture.
     */
    fun getOrExtractEncodedBytes(
        context: Context,
        request: ArtRequest,
    ): ByteArray? {
        val key = request.cacheKey
        if (negativeCache.get(key) == true) return null

        val dir = cacheDir(context)
        val imageFile = File(dir, "art_$key.jpg")
        val noneFile = File(dir, "none_$key.flag")

        if (noneFile.exists()) {
            negativeCache.put(key, true)
            return null
        }
        if (imageFile.exists() && imageFile.length() > 0L) {
            return runCatching { imageFile.readBytes() }.getOrNull()
        }

        val embeddedBytes = extractEmbeddedPictureBytes(context, request.contentUri)
        if (embeddedBytes == null || embeddedBytes.isEmpty()) {
            negativeCache.put(key, true)
            runCatching {
                synchronized(diskLock) {
                    if (!dir.exists()) dir.mkdirs()
                    removeStaleEntriesForTrack(dir, request.trackId, keepKey = key)
                    noneFile.createNewFile()
                }
            }
            return null
        }

        val decodedForCache = decodeDownsampledBytes(embeddedBytes, MAX_CACHE_ENCODE_PX) ?: return null
        return try {
            val outBytes = runCatching {
                synchronized(diskLock) {
                    if (!dir.exists()) dir.mkdirs()
                    removeStaleEntriesForTrack(dir, request.trackId, keepKey = key)
                    val tempFile = File(dir, "tmp_$key.jpg")
                    FileOutputStream(tempFile).use { out ->
                        decodedForCache.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
                    }
                    if (imageFile.exists()) imageFile.delete()
                    tempFile.renameTo(imageFile)
                    trimCacheIfNeeded(dir)
                    imageFile.readBytes()
                }
            }.getOrNull()
            outBytes ?: embeddedBytes
        } finally {
            decodedForCache.recycle()
        }
    }

    fun invalidateTrack(context: Context, trackId: Long) {
        if (trackId <= 0L) return
        invalidationRevisions.compute(trackId) { _, cur -> (cur ?: 0) + 1 }
        val keyPrefix = "${trackId}_"
        synchronized(negativeCache) {
            negativeCache.snapshot().keys
                .filter { it.startsWith(keyPrefix) }
                .forEach { negativeCache.remove(it) }
        }
        val dir = cacheDir(context)
        synchronized(diskLock) {
            removeStaleEntriesForTrack(dir, trackId, keepKey = "")
        }
        for (ref in invalidationListeners) {
            val listener = ref.get()
            if (listener == null) {
                invalidationListeners.remove(ref)
            } else {
                runCatching { listener(trackId) }
            }
        }
    }

    private fun extractEmbeddedPictureBytes(context: Context, contentUriRaw: String): ByteArray? {
        val uri = runCatching { Uri.parse(contentUriRaw) }.getOrNull() ?: return null
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            retriever.embeddedPicture
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun cacheDir(context: Context): File = File(context.cacheDir, CACHE_DIR_NAME)

    private fun removeStaleEntriesForTrack(dir: File, trackId: Long, keepKey: String) {
        val files = dir.listFiles() ?: return
        val artPrefix = "art_${trackId}_"
        val nonePrefix = "none_${trackId}_"
        val keepArt = "art_$keepKey.jpg"
        val keepNone = "none_$keepKey.flag"
        for (file in files) {
            val name = file.name
            val matchesTrack = name.startsWith(artPrefix) || name.startsWith(nonePrefix)
            if (matchesTrack && name != keepArt && name != keepNone) {
                runCatching { file.delete() }
            }
        }
    }

    private fun trimCacheIfNeeded(dir: File) {
        val files = dir.listFiles() ?: return
        var totalBytes = files.sumOf { it.length() }
        if (totalBytes <= MAX_DISK_CACHE_BYTES) return
        val sortedOldestFirst = files.sortedBy { it.lastModified() }
        for (file in sortedOldestFirst) {
            if (totalBytes <= TRIM_TARGET_BYTES) break
            val size = file.length()
            if (runCatching { file.delete() }.getOrDefault(false)) {
                totalBytes -= size
            }
        }
    }

    private fun decodeDownsampledFile(file: File, targetPx: Int): Bitmap? {
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val opts = BitmapFactory.Options().apply {
                inSampleSize = computeInSampleSize(bounds.outWidth, bounds.outHeight, targetPx)
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            BitmapFactory.decodeFile(file.absolutePath, opts)
        }.getOrNull()
    }

    private fun decodeDownsampledBytes(data: ByteArray, targetPx: Int): Bitmap? {
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val opts = BitmapFactory.Options().apply {
                inSampleSize = computeInSampleSize(bounds.outWidth, bounds.outHeight, targetPx)
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            BitmapFactory.decodeByteArray(data, 0, data.size, opts)
        }.getOrNull()
    }

    private fun scaleDownKeepingAspect(source: Bitmap, maxSidePx: Int): Bitmap {
        val maxDim = maxOf(source.width, source.height)
        if (maxDim <= maxSidePx || maxDim <= 0) return source
        val scale = maxSidePx.toFloat() / maxDim.toFloat()
        val w = (source.width * scale).toInt().coerceAtLeast(1)
        val h = (source.height * scale).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(source, w, h, true)
    }

    private fun computeInSampleSize(rawWidth: Int, rawHeight: Int, targetPx: Int): Int {
        var sample = 1
        var maxDim = maxOf(rawWidth, rawHeight)
        while (maxDim / 2 >= targetPx) {
            sample *= 2
            maxDim /= 2
        }
        return sample.coerceAtLeast(1)
    }
}
