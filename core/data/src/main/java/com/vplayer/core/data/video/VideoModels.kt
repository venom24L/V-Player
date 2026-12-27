package com.vplayer.core.data.video

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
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

    val isMp4: Boolean
        get() = displayName.trim().endsWith(".mp4", ignoreCase = true) ||
            mimeType.lowercase(java.util.Locale.ROOT).substringBefore(';').trim() == "video/mp4"
}

/**
 * Metadata wrapper for a video item sitting in the Android MediaStore Trash (Recently Deleted).
 */
data class TrashedVideoItem(
    val video: VideoItem,
    val trashedAtMs: Long,
    val expiresAtMs: Long? = null,
)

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
 * Isolated SharedPreferences-backed store for video resume positions, standalone watch time,
 * app-only hidden videos, and trashed video metadata mirrors (paired with MediaStore Trash).
 * Synchronous-safe (`apply()`) so lifecycle exits persist reliably without touching audio Room DB.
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

    private val _hiddenVideos = MutableStateFlow(loadHiddenVideos())
    val hiddenVideos: StateFlow<List<VideoItem>> = _hiddenVideos.asStateFlow()

    private val _trashedVideos = MutableStateFlow(loadTrashedVideos())
    val trashedVideos: StateFlow<List<TrashedVideoItem>> = _trashedVideos.asStateFlow()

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

    /** Hides videos strictly inside the app without deleting or modifying any file on device. */
    fun hideVideos(videos: List<VideoItem>) {
        if (videos.isEmpty()) return
        val byKey = LinkedHashMap<String, VideoItem>()
        _hiddenVideos.value.forEach { byKey[it.stableKey] = it }
        videos.forEach { byKey[it.stableKey] = it }
        val updated = byKey.values.toList()
        _hiddenVideos.value = updated
        persistHiddenVideos(updated)
    }

    fun unhideVideo(key: String) {
        unhideVideos(listOf(key))
    }

    fun unhideVideos(keys: Collection<String>) {
        if (keys.isEmpty()) return
        val keySet = keys.toSet()
        val updated = _hiddenVideos.value.filterNot { it.stableKey in keySet }
        if (updated.size != _hiddenVideos.value.size) {
            _hiddenVideos.value = updated
            persistHiddenVideos(updated)
        }
    }

    fun isHidden(video: VideoItem): Boolean =
        _hiddenVideos.value.any { it.stableKey == video.stableKey || (video.id > 0L && it.id == video.id) }

    fun hiddenVideoKeys(): Set<String> =
        _hiddenVideos.value.mapTo(HashSet()) { it.stableKey }

    fun markVideosTrashed(
        videos: List<VideoItem>,
        trashedAtMs: Long = System.currentTimeMillis(),
        defaultRetentionMs: Long = 30L * 24L * 60L * 60L * 1_000L,
    ) {
        if (videos.isEmpty()) return
        val byKey = LinkedHashMap<String, TrashedVideoItem>()
        videos.forEach { video ->
            byKey[video.stableKey] = TrashedVideoItem(
                video = video,
                trashedAtMs = trashedAtMs,
                expiresAtMs = trashedAtMs + defaultRetentionMs,
            )
        }
        _trashedVideos.value.forEach { existing ->
            byKey.putIfAbsent(existing.video.stableKey, existing)
        }
        val updated = byKey.values.sortedByDescending { it.trashedAtMs }
        _trashedVideos.value = updated
        persistTrashedVideos(updated)
    }

    fun removeTrashedVideosByKeys(keys: Collection<String>) {
        if (keys.isEmpty()) return
        val keySet = keys.toSet()
        val updated = _trashedVideos.value.filterNot { it.video.stableKey in keySet }
        if (updated.size != _trashedVideos.value.size) {
            _trashedVideos.value = updated
            persistTrashedVideos(updated)
        }
    }

    fun reconcileTrashedVideos(systemTrashed: List<TrashedVideoItem>) {
        val updated = systemTrashed.sortedByDescending { it.trashedAtMs }
        _trashedVideos.value = updated
        persistTrashedVideos(updated)
    }

    fun updateRenamedVideoReferences(oldKey: String, updatedVideo: VideoItem) {
        val savedPos = _positions.value[oldKey]
        if (savedPos != null && oldKey != updatedVideo.stableKey) {
            prefs.edit()
                .remove(posKey(oldKey))
                .putLong(posKey(updatedVideo.stableKey), savedPos)
                .apply()
            _positions.update { (it - oldKey) + (updatedVideo.stableKey to savedPos) }
        }
        val currentHidden = _hiddenVideos.value
        if (currentHidden.any { it.stableKey == oldKey }) {
            val nextHidden = currentHidden.map { if (it.stableKey == oldKey) updatedVideo else it }
            _hiddenVideos.value = nextHidden
            persistHiddenVideos(nextHidden)
        }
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

    private fun loadHiddenVideos(): List<VideoItem> {
        val raw = prefs.getString(KEY_HIDDEN_VIDEOS, null).orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { obj ->
                        add(videoFromJson(obj))
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun persistHiddenVideos(videos: List<VideoItem>) {
        val arr = JSONArray()
        videos.forEach { arr.put(videoToJson(it)) }
        prefs.edit().putString(KEY_HIDDEN_VIDEOS, arr.toString()).apply()
    }

    private fun loadTrashedVideos(): List<TrashedVideoItem> {
        val raw = prefs.getString(KEY_TRASHED_VIDEOS, null).orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val videoObj = obj.optJSONObject("video") ?: continue
                    val expiresRaw = obj.optLong("expiresAtMs", -1L)
                    add(
                        TrashedVideoItem(
                            video = videoFromJson(videoObj),
                            trashedAtMs = obj.optLong("trashedAtMs", 0L),
                            expiresAtMs = expiresRaw.takeIf { it > 0L },
                        ),
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun persistTrashedVideos(items: List<TrashedVideoItem>) {
        val arr = JSONArray()
        items.forEach { item ->
            arr.put(
                JSONObject().apply {
                    put("video", videoToJson(item.video))
                    put("trashedAtMs", item.trashedAtMs)
                    if (item.expiresAtMs != null && item.expiresAtMs > 0L) {
                        put("expiresAtMs", item.expiresAtMs)
                    }
                },
            )
        }
        prefs.edit().putString(KEY_TRASHED_VIDEOS, arr.toString()).apply()
    }

    private fun videoToJson(video: VideoItem): JSONObject = JSONObject().apply {
        put("id", video.id)
        put("title", video.title)
        put("displayName", video.displayName)
        put("contentUri", video.contentUri)
        put("folderName", video.folderName)
        put("folderPath", video.folderPath)
        put("durationMs", video.durationMs)
        put("sizeBytes", video.sizeBytes)
        put("mimeType", video.mimeType)
        put("dateAddedSec", video.dateAddedSec)
        put("dateModifiedSec", video.dateModifiedSec)
        put("width", video.width)
        put("height", video.height)
        put("generationModified", video.generationModified)
    }

    private fun videoFromJson(obj: JSONObject): VideoItem = VideoItem(
        id = obj.optLong("id", 0L),
        title = obj.optString("title", "Video"),
        displayName = obj.optString("displayName", ""),
        contentUri = obj.optString("contentUri", ""),
        folderName = obj.optString("folderName", ""),
        folderPath = obj.optString("folderPath", ""),
        durationMs = obj.optLong("durationMs", 0L),
        sizeBytes = obj.optLong("sizeBytes", 0L),
        mimeType = obj.optString("mimeType", "video/*"),
        dateAddedSec = obj.optLong("dateAddedSec", 0L),
        dateModifiedSec = obj.optLong("dateModifiedSec", 0L),
        width = obj.optInt("width", 0),
        height = obj.optInt("height", 0),
        generationModified = obj.optLong("generationModified", 0L),
    )

    companion object {
        const val PREFS_NAME = "vplayer_video_state"
        private const val POS_PREFIX = "pos:"
        private const val KEY_TOTAL_WATCH_TIME_MS = "total_video_watch_time_ms"
        private const val KEY_HIDDEN_VIDEOS = "hidden_videos_json"
        private const val KEY_TRASHED_VIDEOS = "trashed_videos_json"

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
