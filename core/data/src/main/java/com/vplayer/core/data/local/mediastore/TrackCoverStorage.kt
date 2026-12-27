package com.vplayer.core.data.local.mediastore

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Copies user-selected per-track cover images into app-internal storage (`filesDir/track_covers/`)
 * after downscaling off the main thread so the longest edge is at most [MAX_EDGE_PX] (1024px).
 *
 * Stored JPEGs are always written completely sharp/unmodified — edge softness is strictly a
 * Compose draw-time effect and never baked into the saved image file.
 * Works with zero storage permissions via the Android Photo Picker.
 */
object TrackCoverStorage {

    const val DIR_NAME = "track_covers"
    const val FILE_PREFIX = "cover_"
    const val FILE_EXT = ".jpg"
    const val MAX_EDGE_PX = 1024
    private const val JPEG_QUALITY = 88

    /**
     * Computes scaled target dimensions preserving aspect ratio so the longest edge does not
     * exceed [maxEdgePx] (default [MAX_EDGE_PX] = 1024). Never upscales smaller images.
     */
    fun computeTargetSize(
        sourceWidth: Int,
        sourceHeight: Int,
        maxEdgePx: Int = MAX_EDGE_PX,
    ): Pair<Int, Int> {
        val safeW = sourceWidth.coerceAtLeast(1)
        val safeH = sourceHeight.coerceAtLeast(1)
        val safeMax = maxEdgePx.coerceIn(64, MAX_EDGE_PX)
        val longest = max(safeW, safeH)
        if (longest <= safeMax) return safeW to safeH
        val ratio = safeMax.toFloat() / longest.toFloat()
        return (safeW * ratio).roundToInt().coerceAtLeast(1) to
            (safeH * ratio).roundToInt().coerceAtLeast(1)
    }

    /**
     * Computes a power-of-two [BitmapFactory.Options.inSampleSize] so legacy decoding stays light
     * on 4GB-RAM devices.
     */
    fun computeInSampleSize(
        sourceWidth: Int,
        sourceHeight: Int,
        maxEdgePx: Int = MAX_EDGE_PX,
    ): Int {
        var inSampleSize = 1
        val longest = max(sourceWidth, sourceHeight)
        val safeMax = maxEdgePx.coerceIn(64, MAX_EDGE_PX)
        while ((longest / (inSampleSize * 2)) >= safeMax) {
            inSampleSize *= 2
        }
        return inSampleSize
    }

    /**
     * Returns the internal directory storing custom track covers (`filesDir/track_covers`).
     */
    fun coverDirectory(context: Context): File = File(context.filesDir, DIR_NAME)

    /**
     * Copies and downscales [sourceUri] on [Dispatchers.IO] into `filesDir/track_covers/` with longest
     * edge <= [MAX_EDGE_PX] and returns the absolute file path, or `null` on failure.
     */
    suspend fun copyAndDownscale(
        context: Context,
        trackId: Long,
        sourceUri: Uri,
    ): String? = withContext(Dispatchers.IO) {
        val bitmap = decodeDownscaled(context, sourceUri, MAX_EDGE_PX) ?: return@withContext null

        val dir = coverDirectory(context).apply { mkdirs() }
        val fileName = "${FILE_PREFIX}${trackId}_${System.currentTimeMillis()}$FILE_EXT"
        val outFile = File(dir, fileName)
        val saved = runCatching {
            FileOutputStream(outFile).use { stream ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, stream)
            }
        }.getOrDefault(false)
        bitmap.recycle()

        if (!saved) {
            runCatching { outFile.delete() }
            return@withContext null
        }

        outFile.absolutePath
    }

    /**
     * Decodes, downscales (longest edge <= [maxEdgePx], sharp/unmodified), and encodes [sourceUri]
     * as compact JPEG bytes suitable for embedding directly inside an audio file's picture tag.
     * Runs strictly on [Dispatchers.IO]. Returns `null` if the image cannot be decoded or encoded.
     */
    suspend fun encodeCoverJpegBytes(
        context: Context,
        sourceUri: Uri,
        maxEdgePx: Int = MAX_EDGE_PX,
        jpegQuality: Int = JPEG_QUALITY,
    ): ByteArray? = withContext(Dispatchers.IO) {
        val bitmap = decodeDownscaled(context, sourceUri, maxEdgePx) ?: return@withContext null
        try {
            val out = java.io.ByteArrayOutputStream()
            val ok = runCatching {
                bitmap.compress(Bitmap.CompressFormat.JPEG, jpegQuality.coerceIn(60, 95), out)
            }.getOrDefault(false)
            if (!ok) return@withContext null
            out.toByteArray().takeIf { it.isNotEmpty() }
        } finally {
            bitmap.recycle()
        }
    }

    /**
     * Deletes any files inside `filesDir/track_covers/` whose path is NOT present in
     * [referencedPaths]. Safe to call after replacing or removing a track's custom cover.
     */
    suspend fun deleteUnusedCoverFiles(
        context: Context,
        referencedPaths: Set<String>,
    ): Int = withContext(Dispatchers.IO) {
        val dir = coverDirectory(context)
        if (!dir.exists() || !dir.isDirectory) return@withContext 0

        val normalizedRefs = referencedPaths
            .asSequence()
            .filter { it.isNotBlank() }
            .flatMap { path ->
                val file = File(path)
                sequenceOf(
                    file.absolutePath,
                    runCatching { file.canonicalPath }.getOrDefault(file.absolutePath),
                )
            }
            .toSet()

        var deletedCount = 0
        dir.listFiles()?.forEach { file ->
            if (!file.isFile) return@forEach
            val abs = file.absolutePath
            val canon = runCatching { file.canonicalPath }.getOrDefault(abs)
            if (abs !in normalizedRefs && canon !in normalizedRefs) {
                if (runCatching { file.delete() }.getOrDefault(false)) {
                    deletedCount++
                }
            }
        }
        deletedCount
    }

    private fun decodeDownscaled(
        context: Context,
        sourceUri: Uri,
        maxEdgePx: Int,
    ): Bitmap? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val decoded = runCatching {
                val source = ImageDecoder.createSource(context.contentResolver, sourceUri)
                ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val (targetW, targetH) = computeTargetSize(
                        sourceWidth = info.size.width,
                        sourceHeight = info.size.height,
                        maxEdgePx = maxEdgePx,
                    )
                    decoder.setTargetSize(targetW, targetH)
                }
            }.getOrNull()
            if (decoded != null) return decoded
        }

        // Legacy API 24-27 (and Robolectric/file fallback) two-pass BitmapFactory decoding
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching {
            openUriStream(context, sourceUri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, boundsOpts)
            }
        }
        if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) return null

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = computeInSampleSize(boundsOpts.outWidth, boundsOpts.outHeight, maxEdgePx)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val sampled = runCatching {
            openUriStream(context, sourceUri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, decodeOpts)
            }
        }.getOrNull() ?: return null

        val (targetW, targetH) = computeTargetSize(sampled.width, sampled.height, maxEdgePx)
        return if (sampled.width > targetW || sampled.height > targetH) {
            val scaled = Bitmap.createScaledBitmap(sampled, targetW, targetH, true)
            if (scaled !== sampled) sampled.recycle()
            scaled
        } else {
            sampled
        }
    }

    private fun openUriStream(context: Context, sourceUri: Uri) =
        if (sourceUri.scheme == "file" && !sourceUri.path.isNullOrBlank()) {
            File(sourceUri.path!!).takeIf { it.isFile && it.canRead() }?.inputStream()
        } else {
            context.contentResolver.openInputStream(sourceUri)
        }
}
