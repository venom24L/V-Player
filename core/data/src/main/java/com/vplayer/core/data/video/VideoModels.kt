package com.vplayer.core.data.video

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlin.math.roundToLong

/**
 * Lightweight video item loaded directly from MediaStore without touching the Room audio tables.
 * Keeping video items out of `tracks` guarantees videos never enter song stats, Most Played,
 * Recently Played, or music playlists.
 */
data class VideoItem(
    val id: Long,
    val title: String,
    val displayName: String,
    val contentUri: String,
    val folderName: String,
    val folderPath: String,
    val durationMs: Long,
    val sizeBytes: Long,
    val mimeType: String,
    val dateAddedSec: Long,
    val dateModifiedSec: Long,
    val width: Int = 0,
    val height: Int = 0,
    val generationModified: Long = 0L,
) {
    val stableKey: String
        get() = contentUri.ifBlank { "media_video_$id" }
}

/**
 * Videos grouped by their parent folder for the Videos -> Folders sub-tab.
 */
data class VideoFolder(
    val path: String,
    val name: String,
    val videos: List<VideoItem>,
) {
    val videoCount: Int get() = videos.size
    val totalDurationMs: Long get() = videos.sumOf { it.durationMs.coerceAtLeast(0L) }
    val latestVideo: VideoItem? get() = videos.firstOrNull()
}

/**
 * Pure resume-position logic for local video playback:
 * - Ignores positions near the start (< 2s) so fresh plays start from 0 cleanly.
 * - Clears resume when the user is essentially finished (>= 95% or < 3s remaining).
 */
object VideoResumePolicy {
    const val MIN_RESUME_THRESHOLD_MS: Long = 2_000L
    const val END_REMAINING_THRESHOLD_MS: Long = 3_000L
    const val END_PROGRESS_FRACTION: Double = 0.95

    fun resolveResumePositionMs(savedPositionMs: Long, durationMs: Long): Long {
        if (savedPositionMs < MIN_RESUME_THRESHOLD_MS) return 0L
        if (durationMs <= 0L) return savedPositionMs
        if (savedPositionMs >= durationMs - END_REMAINING_THRESHOLD_MS) return 0L
        if (savedPositionMs.toDouble() / durationMs.toDouble() >= END_PROGRESS_FRACTION) return 0L
        return savedPositionMs
    }

    fun shouldPersistPosition(positionMs: Long, durationMs: Long): Boolean =
        resolveResumePositionMs(positionMs, durationMs) > 0L

    fun progressFraction(savedPositionMs: Long, durationMs: Long): Float {
        if (durationMs <= 0L) return 0f
        val effective = resolveResumePositionMs(savedPositionMs, durationMs)
        return (effective.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    }
}

/**
 * Isolated SharedPreferences-backed store for video resume positions and standalone watch time.
 * Synchronous-safe (`commit = false` / `apply()`) so `ON_PAUSE`/`ON_STOP`/`onDispose` persist
 * reliably without blocking the UI or modifying the Room audio database.
 */
class VideoPlaybackStore(
    private val prefs: SharedPreferences,
) {
    private val _positions = MutableStateFlow(loadAllPositions())
    val positions: StateFlow<Map<String, Long>> = _positions.asStateFlow()

    private val _totalWatchTimeMs = MutableStateFlow(
        prefs.getLong(KEY_TOTAL_WATCH_TIME_MS, 0L).coerceAtLeast(0L),
    )
    val totalWatchTimeMs: StateFlow<Long> = _totalWatchTimeMs.asStateFlow()

    fun getPositionMs(key: String, durationMs: Long = 0L): Long {
        val raw = _positions.value[key] ?: prefs.getLong(posKey(key), 0L)
        return VideoResumePolicy.resolveResumePositionMs(raw, durationMs)
    }

    fun savePositionMs(key: String, positionMs: Long, durationMs: Long) {
        if (key.isBlank()) return
        val effective = VideoResumePolicy.resolveResumePositionMs(
            savedPositionMs = positionMs.coerceAtLeast(0L),
            durationMs = durationMs.coerceAtLeast(0L),
        )
        val editor = prefs.edit()
        if (effective <= 0L) {
            editor.remove(posKey(key))
            _positions.update { it - key }
        } else {
            editor.putLong(posKey(key), effective)
            _positions.update { it + (key to effective) }
        }
        editor.apply()
    }

    fun addWatchTimeMs(deltaMs: Long): Long {
        val safeDelta = deltaMs.coerceAtLeast(0L)
        if (safeDelta == 0L) return _totalWatchTimeMs.value
        val updated = (_totalWatchTimeMs.value + safeDelta).coerceAtLeast(0L)
        _totalWatchTimeMs.value = updated
        prefs.edit().putLong(KEY_TOTAL_WATCH_TIME_MS, updated).apply()
        return updated
    }

    fun clearPosition(key: String) {
        if (key.isBlank()) return
        prefs.edit().remove(posKey(key)).apply()
        _positions.update { it - key }
    }

    private fun loadAllPositions(): Map<String, Long> {
        val result = LinkedHashMap<String, Long>()
        prefs.all.forEach { (k, v) ->
            if (k.startsWith(POS_PREFIX) && v is Long && v > 0L) {
                result[k.removePrefix(POS_PREFIX)] = v
            }
        }
        return result
    }

    companion object {
        const val PREFS_NAME = "vplayer_video_state"
        private const val POS_PREFIX = "pos:"
        private const val KEY_TOTAL_WATCH_TIME_MS = "total_video_watch_time_ms"

        private fun posKey(key: String): String = "$POS_PREFIX$key"

        @Volatile
        private var instance: VideoPlaybackStore? = null

        fun getInstance(context: Context): VideoPlaybackStore {
            return instance ?: synchronized(this) {
                instance ?: VideoPlaybackStore(
                    context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
                ).also { instance = it }
            }
        }
    }
}

/**
 * Formats byte sizes cleanly using ASCII digits (e.g. `14.2 MB`, `820 KB`).
 */
fun formatVideoFileSize(bytes: Long): String {
    if (bytes <= 0L) return "0 KB"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return "${kb.roundToLong().coerceAtLeast(1L)} KB"
    val mb = kb / 1024.0
    if (mb < 1024.0) return String.format(java.util.Locale.US, "%.1f MB", mb)
    val gb = mb / 1024.0
    return String.format(java.util.Locale.US, "%.2f GB", gb)
}
