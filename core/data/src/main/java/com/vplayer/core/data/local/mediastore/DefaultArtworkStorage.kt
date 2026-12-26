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
 * Copies the user-selected default cover image into app-internal storage
 * (`filesDir/default_artwork/`) after downscaling off the main thread so the longest edge is at
 * most [MAX_EDGE_PX] (1024px). Removes prior copies so storage never grows unbounded.
 *
 * Works with zero storage permissions via the Android Photo Picker (`PickVisualMedia`).
 */
object DefaultArtworkStorage {

    const val DIR_NAME = "default_artwork"
    const val FILE_PREFIX = "default_cover_"
    const val FILE_EXT = ".jpg"
    const val MAX_EDGE_PX = 1024
    private const val JPEG_QUALITY = 88

    fun storageDirectory(context: Context): File = File(context.filesDir, DIR_NAME)

    /**
     * Computes scaled target dimensions preserving aspect ratio so the longest edge never exceeds
     * [maxEdgePx] (default [MAX_EDGE_PX]). Never upscales smaller images.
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
     * Copies and downscales [sourceUri] on [Dispatchers.IO] into internal app storage, deletes
     * older copies, and returns the saved absolute file path (or `null` on failure).
     */
    suspend fun copyAndDownscale(
        context: Context,
        sourceUri: Uri,
        timestampMs: Long = System.currentTimeMillis(),
    ): String? = withContext(Dispatchers.IO) {
        val bitmap = decodeDownscaled(context, sourceUri, MAX_EDGE_PX) ?: return@withContext null

        val dir = storageDirectory(context).apply { mkdirs() }
        // Keep only the latest default cover file.
        dir.listFiles()?.forEach { existing ->
            if (existing.name.startsWith(FILE_PREFIX)) {
                runCatching { existing.delete() }
            }
        }

        val outFile = File(dir, "$FILE_PREFIX$timestampMs$FILE_EXT")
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
     * Deletes any stored default cover copy from internal app storage on [Dispatchers.IO].
     */
    suspend fun deleteStoredDefaultArtwork(context: Context): Unit = withContext(Dispatchers.IO) {
        val dir = storageDirectory(context)
        dir.listFiles()?.forEach { file ->
            if (file.name.startsWith(FILE_PREFIX)) {
                runCatching { file.delete() }
            }
        }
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

        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching {
            context.contentResolver.openInputStream(sourceUri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, boundsOpts)
            }
        }
        if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) return null

        var inSampleSize = 1
        val longest = max(boundsOpts.outWidth, boundsOpts.outHeight)
        while ((longest / (inSampleSize * 2)) >= maxEdgePx) {
            inSampleSize *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply {
            this.inSampleSize = inSampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val sampled = runCatching {
            context.contentResolver.openInputStream(sourceUri)?.use { stream ->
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
}
