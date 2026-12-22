package com.vplayer.feature.player

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.LruCache
import com.vplayer.core.data.model.MediaTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Actual technical audio details extracted from the local file.
 * Any field unavailable from the file remains null so the UI hides it honestly.
 */
data class TrackAudioDetails(
    val bitrateKbps: Int? = null,
    val formatLabel: String? = null,
)

/**
 * IO-offloaded metadata loader with bounded in-memory caching.
 * Lyrics resolution lives in [LrcParser].
 */
object AudioTrackMetadataLoader {

    private val detailsCache = LruCache<String, TrackAudioDetails>(64)

    suspend fun loadAudioDetails(
        context: Context,
        track: MediaTrack,
    ): TrackAudioDetails = withContext(Dispatchers.IO) {
        val cacheKey = "${track.id}|${track.contentUri}"
        detailsCache.get(cacheKey)?.let { return@withContext it }

        var bitrateKbps: Int? = null
        var detectedMime: String? = track.mimeType.takeIf { it.isNotBlank() }

        val uri = runCatching { Uri.parse(track.contentUri) }.getOrNull()
        if (uri != null && track.contentUri.isNotBlank()) {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, uri)
                val rawBitrate = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)
                    ?.toLongOrNull()
                if (rawBitrate != null && rawBitrate > 0L) {
                    bitrateKbps = ((rawBitrate + 500L) / 1000L).toInt().takeIf { it > 0 }
                }
                if (detectedMime.isNullOrBlank()) {
                    detectedMime = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE)
                }
            } catch (_: Throwable) {
                // Keep unavailable metadata null rather than fabricating placeholder values.
            } finally {
                runCatching { retriever.release() }
            }
        }

        val formatLabel = resolveFormatLabel(mimeType = detectedMime, uriOrPath = track.contentUri)
        val result = TrackAudioDetails(
            bitrateKbps = bitrateKbps,
            formatLabel = formatLabel,
        )
        detailsCache.put(cacheKey, result)
        result
    }

    internal fun resolveFormatLabel(mimeType: String?, uriOrPath: String): String? {
        val mime = mimeType?.lowercase()?.trim().orEmpty()
        val fromMime = when {
            mime == "audio/mpeg" || mime == "audio/mp3" -> "MP3"
            mime == "audio/flac" || mime == "audio/x-flac" -> "FLAC"
            mime == "audio/mp4" || mime == "audio/m4a" || mime == "audio/aac" -> "M4A"
            mime == "audio/ogg" || mime == "audio/vorbis" -> "OGG"
            mime == "audio/opus" -> "OPUS"
            mime == "audio/wav" || mime == "audio/x-wav" || mime == "audio/wave" -> "WAV"
            mime == "audio/webm" -> "WEBM"
            mime == "audio/amr" -> "AMR"
            mime.startsWith("audio/") -> mime.removePrefix("audio/").removePrefix("x-").uppercase()
                .takeIf { it.isNotBlank() && it.length <= 6 }
            else -> null
        }
        if (fromMime != null) return fromMime

        return uriOrPath.substringBefore('?').substringAfterLast('.', "")
            .uppercase()
            .takeIf { it in setOf("MP3", "FLAC", "M4A", "AAC", "OGG", "OPUS", "WAV", "AMR") }
    }
}
