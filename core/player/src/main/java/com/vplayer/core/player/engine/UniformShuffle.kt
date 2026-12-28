package com.vplayer.core.player.engine

import androidx.media3.common.MediaItem
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.data.logging.AppErrorLog
import java.security.SecureRandom
import kotlin.random.Random
import kotlin.random.asKotlinRandom

/**
 * Single source of truth for shuffle ordering.
 *
 * Uses pure Fisher-Yates over the entire list with a fresh unseeded [Random] instance on every
 * call (no fixed seed, no weights, no artist/recency/skip/favorite bias, no saved-order reuse).
 */
object UniformShuffle {

    const val LOG_TAG: String = "Shuffle"
    const val DEFAULT_LOG_TOP_COUNT: Int = 10

    /**
     * Returns a brand-new unseeded [Random] instance (backed by [SecureRandom]).
     */
    fun freshUnseededRandom(): Random = SecureRandom().asKotlinRandom()

    /**
     * Returns a new list containing every element of [items] shuffled uniformly via Fisher-Yates.
     */
    fun <T> shuffleFisherYates(
        items: List<T>,
        random: Random = freshUnseededRandom(),
    ): List<T> {
        if (items.size <= 1) return ArrayList(items)
        val result = ArrayList(items)
        for (i in result.lastIndex downTo 1) {
            val j = random.nextInt(i + 1)
            if (i != j) {
                val tmp = result[i]
                result[i] = result[j]
                result[j] = tmp
            }
        }
        return result
    }

    /**
     * Formats the first [limit] tracks as `pos:id:title` entries for diagnostics.
     */
    fun formatTopTracks(
        tracks: List<MediaTrack>,
        limit: Int = DEFAULT_LOG_TOP_COUNT,
    ): String {
        val end = limit.coerceIn(0, tracks.size)
        if (end == 0) return ""
        return buildString {
            for (i in 0 until end) {
                if (i > 0) append(" | ")
                val track = tracks[i]
                append(i + 1)
                append(':')
                append(track.id)
                append(':')
                append(track.title)
            }
        }
    }

    /**
     * Formats the first [limit] [MediaItem]s as `pos:id:title` entries for diagnostics.
     */
    fun formatTopMediaItems(
        items: List<MediaItem>,
        limit: Int = DEFAULT_LOG_TOP_COUNT,
    ): String {
        val end = limit.coerceIn(0, items.size)
        if (end == 0) return ""
        return buildString {
            for (i in 0 until end) {
                if (i > 0) append(" | ")
                val item = items[i]
                append(i + 1)
                append(':')
                append(item.mediaId)
                append(':')
                append(item.mediaMetadata.title?.toString().orEmpty())
            }
        }
    }

    /**
     * Records the first [limit] tracks after a shuffle press into [AppErrorLog].
     */
    fun logShuffleResult(
        action: String,
        tracks: List<MediaTrack>,
        limit: Int = DEFAULT_LOG_TOP_COUNT,
    ) {
        val top = formatTopTracks(tracks, limit)
        AppErrorLog.info(
            tag = LOG_TAG,
            message = "action=$action total=${tracks.size} top${limit.coerceAtMost(tracks.size)}=[$top]",
        )
    }

    /**
     * Records the first [limit] media items after a shuffle press into [AppErrorLog].
     */
    fun logMediaItemShuffleResult(
        action: String,
        items: List<MediaItem>,
        limit: Int = DEFAULT_LOG_TOP_COUNT,
    ) {
        val top = formatTopMediaItems(items, limit)
        AppErrorLog.info(
            tag = LOG_TAG,
            message = "action=$action total=${items.size} top${limit.coerceAtMost(items.size)}=[$top]",
        )
    }
}
