package com.vplayer.feature.library

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import com.vplayer.core.designsystem.theme.ThemeBackgroundCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Copies user-selected background images into app-internal storage (`filesDir/theme_bg/`)
 * while downscaling them to the device screen size (capped to keep RAM usage tiny on 4GB devices).
 * Works with zero storage permissions via the Android Photo Picker.
 */
object BackgroundImageStorage {

    private const val DIR_NAME = "theme_bg"
    private const val FILE_PREFIX = "bg_"
    private const val FILE_EXT = ".jpg"
    private const val MAX_EDGE_PX = 1600
    private const val JPEG_QUALITY = 85

    /**
     * Computes scaled target dimensions preserving aspect ratio so the largest edge does not
     * exceed [maxEdgePx] (derived from device screen size, capped at [MAX_EDGE_PX]).
     */
    fun computeTargetSize(
        sourceWidth: Int,
        sourceHeight: Int,
        maxEdgePx: Int,
    ): Pair<Int, Int> {
        val safeW = sourceWidth.coerceAtLeast(1)
        val safeH = sourceHeight.coerceAtLeast(1)
        val safeMax = maxEdgePx.coerceIn(320, MAX_EDGE_PX)
        val longest = max(safeW, safeH)
        if (longest <= safeMax) return safeW to safeH
        val ratio = safeMax.toFloat() / longest.toFloat()
        return (safeW * ratio).roundToInt().coerceAtLeast(1) to
            (safeH * ratio).roundToInt().coerceAtLeast(1)
    }

    /**
     * Computes a power-of-two [BitmapFactory.Options.inSampleSize] so legacy decoding stays light.
     */
    fun computeInSampleSize(
        sourceWidth: Int,
        sourceHeight: Int,
        maxEdgePx: Int,
    ): Int {
        var inSampleSize = 1
        val longest = max(sourceWidth, sourceHeight)
        val safeMax = maxEdgePx.coerceIn(320, MAX_EDGE_PX)
        while ((longest / (inSampleSize * 2)) >= safeMax) {
            inSampleSize *= 2
        }
        return inSampleSize
    }

    /**
     * Copies and downscales [sourceUri] into internal app storage, deletes older copies
     * belonging to [templateKey], and returns the new absolute file path (or null on failure).
     */
    suspend fun copyAndDownscale(
        context: Context,
        sourceUri: Uri,
        templateKey: String = "nothing",
    ): String? = withContext(Dispatchers.IO) {
        val metrics = context.resources.displayMetrics
        val targetMaxEdge = max(metrics.widthPixels, metrics.heightPixels).coerceIn(720, MAX_EDGE_PX)
        val bitmap = decodeDownscaled(context, sourceUri, targetMaxEdge) ?: return@withContext null

        val dir = File(context.filesDir, DIR_NAME).apply { mkdirs() }
        val scopedPrefix = "${FILE_PREFIX}${sanitizeTemplateKey(templateKey)}_"
        // Remove previous copies for this template only so the other template's wallpaper stays intact.
        dir.listFiles()?.forEach { existing ->
            val matchesTemplate = existing.name.startsWith(scopedPrefix) ||
                (templateKey == "nothing" && isLegacyUnscopedFile(existing.name))
            if (matchesTemplate) {
                runCatching { existing.delete() }
            }
        }

        val outFile = File(dir, "$scopedPrefix${System.currentTimeMillis()}$FILE_EXT")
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

        ThemeBackgroundCache.clear()
        outFile.absolutePath
    }

    /**
     * Removes copied background image(s) for [templateKey] (or all templates when `null`)
     * from app storage and evicts the in-memory cache.
     */
    suspend fun deleteStoredBackground(
        context: Context,
        templateKey: String? = null,
    ): Unit = withContext(Dispatchers.IO) {
        val dir = File(context.filesDir, DIR_NAME)
        val scopedPrefix = templateKey?.let { "${FILE_PREFIX}${sanitizeTemplateKey(it)}_" }
        dir.listFiles()?.forEach { file ->
            val shouldDelete = if (scopedPrefix == null) {
                file.name.startsWith(FILE_PREFIX)
            } else {
                file.name.startsWith(scopedPrefix) ||
                    (templateKey == "nothing" && isLegacyUnscopedFile(file.name))
            }
            if (shouldDelete) {
                runCatching { file.delete() }
            }
        }
        ThemeBackgroundCache.clear()
    }

    private fun sanitizeTemplateKey(templateKey: String): String =
        templateKey.lowercase().replace(Regex("[^a-z0-9]"), "").ifEmpty { "nothing" }

    private fun isLegacyUnscopedFile(fileName: String): Boolean {
        if (!fileName.startsWith(FILE_PREFIX)) return false
        val afterPrefix = fileName.removePrefix(FILE_PREFIX)
        return afterPrefix.firstOrNull()?.isDigit() == true
    }

    private fun decodeDownscaled(
        context: Context,
        sourceUri: Uri,
        maxEdgePx: Int,
    ): Bitmap? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            return runCatching {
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
        }

        // Legacy API 24–27 two-pass BitmapFactory decoding
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching {
            context.contentResolver.openInputStream(sourceUri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, boundsOpts)
            }
        }
        if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) return null

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = computeInSampleSize(boundsOpts.outWidth, boundsOpts.outHeight, maxEdgePx)
            inPreferredConfig = Bitmap.Config.RGB_565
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
