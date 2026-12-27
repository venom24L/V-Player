package com.vplayer.core.designsystem.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Applies a draw-time feathered alpha mask along all four edges without modifying the stored
 * cover bitmap on disk. When [edgeSoftness] <= 0.01f, returns the modifier unchanged (crisp edges).
 */
fun Modifier.softEdgeMask(edgeSoftness: Float): Modifier {
    val clamped = edgeSoftness.coerceIn(0f, 1f)
    if (clamped <= 0.01f) return this
    val featherStop = (0.46f * clamped).coerceIn(0.01f, 0.48f)
    return this
        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            drawRect(
                brush = Brush.horizontalGradient(
                    0f to Color.Transparent,
                    featherStop to Color.Black,
                    (1f - featherStop) to Color.Black,
                    1f to Color.Transparent,
                    startX = 0f,
                    endX = size.width,
                ),
                blendMode = BlendMode.DstIn,
            )
            drawRect(
                brush = Brush.verticalGradient(
                    0f to Color.Transparent,
                    featherStop to Color.Black,
                    (1f - featherStop) to Color.Black,
                    1f to Color.Transparent,
                    startY = 0f,
                    endY = size.height,
                ),
                blendMode = BlendMode.DstIn,
            )
        }
}

/**
 * Decodes a downscaled [ImageBitmap] preview off the main thread from either a newly picked
 * [coverUri] (`content://` / `file://`) or a persisted internal [coverPath].
 */
suspend fun decodeCoverPreviewBitmap(
    context: Context,
    coverUri: String?,
    coverPath: String?,
    maxEdgePx: Int = 512,
    embeddedContentUri: String? = null,
): ImageBitmap? = withContext(Dispatchers.IO) {
    val targetUri = coverUri?.trim()?.takeIf { it.isNotEmpty() }
    if (targetUri != null) {
        val uri = runCatching { Uri.parse(targetUri) }.getOrNull() ?: return@withContext null
        return@withContext decodeUriDownscaled(context, uri, maxEdgePx)?.asImageBitmap()
    }

    val targetPath = coverPath?.trim()?.takeIf { it.isNotEmpty() }
    if (targetPath != null) {
        val file = File(targetPath)
        if (file.isFile && file.canRead()) {
            return@withContext decodeUriDownscaled(context, Uri.fromFile(file), maxEdgePx)?.asImageBitmap()
        }
    }

    val targetEmbedded = embeddedContentUri?.trim()?.takeIf { it.isNotEmpty() } ?: return@withContext null
    val uri = runCatching { Uri.parse(targetEmbedded) }.getOrNull() ?: return@withContext null
    val retriever = android.media.MediaMetadataRetriever()
    val bytes = try {
        retriever.setDataSource(context, uri)
        retriever.embeddedPicture
    } catch (_: Throwable) {
        null
    } finally {
        runCatching { retriever.release() }
    }
    if (bytes == null || bytes.isEmpty()) return@withContext null
    val safeMax = maxEdgePx.coerceIn(64, 1024)
    val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, boundsOpts)
    if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) return@withContext null
    var sampleSize = 1
    val longest = max(boundsOpts.outWidth, boundsOpts.outHeight)
    while ((longest / (sampleSize * 2)) >= safeMax) {
        sampleSize *= 2
    }
    val decodeOpts = BitmapFactory.Options().apply {
        inSampleSize = sampleSize
        inPreferredConfig = Bitmap.Config.ARGB_8888
    }
    runCatching {
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)?.asImageBitmap()
    }.getOrNull()
}

private fun decodeUriDownscaled(
    context: Context,
    uri: Uri,
    maxEdgePx: Int,
): Bitmap? {
    val safeMax = maxEdgePx.coerceIn(64, 1024)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        val decoded = runCatching {
            val source = ImageDecoder.createSource(context.contentResolver, uri)
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val longest = max(info.size.width, info.size.height).coerceAtLeast(1)
                if (longest > safeMax) {
                    val ratio = safeMax.toFloat() / longest.toFloat()
                    decoder.setTargetSize(
                        (info.size.width * ratio).roundToInt().coerceAtLeast(1),
                        (info.size.height * ratio).roundToInt().coerceAtLeast(1),
                    )
                }
            }
        }.getOrNull()
        if (decoded != null) return decoded
    }

    val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    runCatching {
        openStream(context, uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, boundsOpts)
        }
    }
    if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) return null

    var sampleSize = 1
    val longest = max(boundsOpts.outWidth, boundsOpts.outHeight)
    while ((longest / (sampleSize * 2)) >= safeMax) {
        sampleSize *= 2
    }
    val decodeOpts = BitmapFactory.Options().apply {
        inSampleSize = sampleSize
        inPreferredConfig = Bitmap.Config.ARGB_8888
    }
    return runCatching {
        openStream(context, uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, decodeOpts)
        }
    }.getOrNull()
}

private fun openStream(context: Context, uri: Uri) =
    if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
        File(uri.path!!).takeIf { it.isFile && it.canRead() }?.inputStream()
    } else {
        context.contentResolver.openInputStream(uri)
    }
