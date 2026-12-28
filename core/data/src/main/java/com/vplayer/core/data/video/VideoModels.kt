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
 * Persisted override for a video renamed inside V-Player so MediaStore re-scanning a stale
 * embedded `TITLE` tag cannot revert the user's new name while `DISPLAY_NAME` still matches.
 */
data class VideoTitleOverride(
    val videoId: Long,
    val contentUri: String,
    val displayName: String,
    val title: String,
    val originalDateAddedSec: Long,
    val updatedAtMs: Long,
)

/**
 * Isolated SharedPreferences-backed store for video resume positions, standalone watch time,
 * app-only hidden videos, trashed video metadata mirrors (paired with MediaStore Trash),
 * persisted rename overrides, and original `dateAddedSec` timestamps.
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

    private val _titleOverrides = MutableStateFlow(loadTitleOverrides())
    val titleOverrides: StateFlow<Map<String, VideoTitleOverride>> = _titleOverrides.asStateFlow()

    private val _originalDateAdded = MutableStateFlow(loadOriginalDateAdded())
    val originalDateAdded: StateFlow<Map<String, Long>> = _originalDateAdded.asStateFlow()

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

    /**
     * Records a user-initiated video rename/metadata edit so:
     * 1. Original `dateAddedSec` is permanently preserved (never bumped by edit or MediaStore `_ID` change).
     * 2. Resume position and hidden entries migrate to the new key if MediaStore changed `_ID`.
     * 3. Future syncs/restarts keep the new title even if MediaProvider re-extracts a stale `TITLE` tag.
     */
    fun recordVideoMetadataEdit(
        oldVideo: VideoItem,
        updatedVideo: VideoItem,
        nowMs: Long = System.currentTimeMillis(),
    ): VideoItem {
        val oldKey = oldVideo.stableKey
        val newKey = updatedVideo.stableKey

        val existingOriginal = listOfNotNull(
            _originalDateAdded.value[oldKey],
            _originalDateAdded.value[newKey],
            _titleOverrides.value[oldKey]?.originalDateAddedSec,
            _titleOverrides.value[newKey]?.originalDateAddedSec,
            oldVideo.dateAddedSec,
            updatedVideo.dateAddedSec,
        ).filter { it > 0L }.minOrNull() ?: 0L

        val finalVideo = updatedVideo.copy(
            dateAddedSec = if (existingOriginal > 0L) existingOriginal else updatedVideo.dateAddedSec,
        )

        updateRenamedVideoReferences(oldKey, finalVideo)

        if (existingOriginal > 0L) {
            val nextDates = LinkedHashMap(_originalDateAdded.value)
            if (oldKey != newKey) nextDates.remove(oldKey)
            nextDates[newKey] = existingOriginal
            _originalDateAdded.value = nextDates
            persistOriginalDateAdded(nextDates)
        }

        val cleanTitle = finalVideo.title.trim()
        if (cleanTitle.isNotEmpty()) {
            val nextOverrides = LinkedHashMap(_titleOverrides.value)
            if (oldKey != newKey) nextOverrides.remove(oldKey)
            nextOverrides[newKey] = VideoTitleOverride(
                videoId = finalVideo.id,
                contentUri = finalVideo.contentUri,
                displayName = finalVideo.displayName,
                title = cleanTitle,
                originalDateAddedSec = existingOriginal,
                updatedAtMs = nowMs,
            )
            _titleOverrides.value = nextOverrides
            persistTitleOverrides(nextOverrides)
        }

        return finalVideo
    }

    /** Returns the persisted earliest positive `dateAddedSec` for a video, or `0L` if none is stored. */
    fun getOriginalDateAddedSec(key: String, videoId: Long = 0L): Long {
        val map = _originalDateAdded.value
        val byKey = map[key]?.takeIf { it > 0L }
        if (byKey != null) return byKey
        val ovByKey = _titleOverrides.value[key]?.originalDateAddedSec?.takeIf { it > 0L }
        if (ovByKey != null) return ovByKey
        if (videoId > 0L) {
            val ovById = _titleOverrides.value.values.firstOrNull { it.videoId == videoId && it.originalDateAddedSec > 0L }
            if (ovById != null) return ovById.originalDateAddedSec
        }
        return 0L
    }

    /**
     * Applies persisted rename overrides and original `dateAddedSec` to a scanned MediaStore video.
     * - Drops a rename override ONLY when MediaStore's `DISPLAY_NAME` changed externally to a
     *   different filename (so external renames from Files/Gallery still win cleanly).
     * - Never lets a stale embedded MediaStore `TITLE` revert a name renamed in V-Player.
     * - Always preserves the earliest positive `dateAddedSec` so edited videos never jump to top.
     */
    fun reconcileScannedVideo(scanned: VideoItem): VideoItem {
        val key = scanned.stableKey
        val existingOverride = _titleOverrides.value[key]
            ?: _titleOverrides.value.values.firstOrNull { it.videoId > 0L && it.videoId == scanned.id }

        val effectiveOverride = if (existingOverride != null) {
            val displayMatches = existingOverride.displayName.isBlank() ||
                scanned.displayName.isBlank() ||
                scanned.displayName.equals(existingOverride.displayName, ignoreCase = true)
            if (displayMatches) {
                existingOverride
            } else {
                // External rename changed DISPLAY_NAME -> drop stale title override.
                null
            }
        } else {
            null
        }

        val resolvedDateAdded = listOfNotNull(
            _originalDateAdded.value[key],
            effectiveOverride?.originalDateAddedSec,
            existingOverride?.originalDateAddedSec,
            scanned.dateAddedSec,
        ).filter { it > 0L }.minOrNull() ?: scanned.dateAddedSec

        return scanned.copy(
            title = effectiveOverride?.title?.takeIf { it.isNotBlank() } ?: scanned.title,
            dateAddedSec = resolvedDateAdded,
        )
    }

    /**
     * Reconciles a batch of scanned videos, persisting newly observed positive `dateAddedSec`
     * values and pruning any rename overrides invalidated by external `DISPLAY_NAME` changes.
     */
    fun reconcileScannedVideos(scannedList: List<VideoItem>): List<VideoItem> {
        if (scannedList.isEmpty()) return scannedList

        val nextDates = LinkedHashMap(_originalDateAdded.value)
        var datesChanged = false
        val nextOverrides = LinkedHashMap(_titleOverrides.value)
        var overridesChanged = false

        val reconciled = scannedList.map { scanned ->
            val key = scanned.stableKey
            val overrideEntry = nextOverrides.entries.firstOrNull { (k, ov) ->
                k == key || (scanned.id > 0L && ov.videoId == scanned.id)
            }
            val ov = overrideEntry?.value
            val keepOverride = if (ov != null) {
                val displayMatches = ov.displayName.isBlank() ||
                    scanned.displayName.isBlank() ||
                    scanned.displayName.equals(ov.displayName, ignoreCase = true)
                if (!displayMatches) {
                    nextOverrides.remove(overrideEntry.key)
                    overridesChanged = true
                }
                displayMatches
            } else {
                false
            }

            val resolvedDateAdded = listOfNotNull(
                nextDates[key],
                ov?.originalDateAddedSec,
                scanned.dateAddedSec,
            ).filter { it > 0L }.minOrNull() ?: scanned.dateAddedSec

            if (resolvedDateAdded > 0L && nextDates[key] != resolvedDateAdded) {
                nextDates[key] = resolvedDateAdded
                datesChanged = true
            }

            if (keepOverride && ov != null) {
                val migratedKey = key
                if (overrideEntry.key != migratedKey) {
                    nextOverrides.remove(overrideEntry.key)
                    nextOverrides[migratedKey] = ov.copy(
                        videoId = scanned.id,
                        contentUri = scanned.contentUri,
                        originalDateAddedSec = resolvedDateAdded,
                    )
                    overridesChanged = true
                } else if (ov.originalDateAddedSec != resolvedDateAdded && resolvedDateAdded > 0L) {
                    nextOverrides[migratedKey] = ov.copy(originalDateAddedSec = resolvedDateAdded)
                    overridesChanged = true
                }
            }

            scanned.copy(
                title = if (keepOverride && ov != null && ov.title.isNotBlank()) ov.title else scanned.title,
                dateAddedSec = resolvedDateAdded,
            )
        }

        if (datesChanged) {
            _originalDateAdded.value = nextDates
            persistOriginalDateAdded(nextDates)
        }
        if (overridesChanged) {
            _titleOverrides.value = nextOverrides
            persistTitleOverrides(nextOverrides)
        }

        return reconciled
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

    private fun loadOriginalDateAdded(): Map<String, Long> {
        val raw = prefs.getString(KEY_ORIGINAL_DATE_ADDED, null).orEmpty()
        if (raw.isBlank()) return emptyMap()
        return runCatching {
            val obj = JSONObject(raw)
            val result = LinkedHashMap<String, Long>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val value = obj.optLong(key, 0L)
                if (key.isNotBlank() && value > 0L) {
                    result[key] = value
                }
            }
            result
        }.getOrDefault(emptyMap())
    }

    private fun persistOriginalDateAdded(map: Map<String, Long>) {
        val obj = JSONObject()
        map.forEach { (k, v) ->
            if (k.isNotBlank() && v > 0L) {
                obj.put(k, v)
            }
        }
        prefs.edit().putString(KEY_ORIGINAL_DATE_ADDED, obj.toString()).apply()
    }

    private fun loadTitleOverrides(): Map<String, VideoTitleOverride> {
        val raw = prefs.getString(KEY_TITLE_OVERRIDES, null).orEmpty()
        if (raw.isBlank()) return emptyMap()
        return runCatching {
            val obj = JSONObject(raw)
            val result = LinkedHashMap<String, VideoTitleOverride>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val item = obj.optJSONObject(key) ?: continue
                val title = item.optString("title", "").trim()
                if (key.isBlank() || title.isEmpty()) continue
                result[key] = VideoTitleOverride(
                    videoId = item.optLong("videoId", 0L),
                    contentUri = item.optString("contentUri", key),
                    displayName = item.optString("displayName", ""),
                    title = title,
                    originalDateAddedSec = item.optLong("originalDateAddedSec", 0L),
                    updatedAtMs = item.optLong("updatedAtMs", 0L),
                )
            }
            result
        }.getOrDefault(emptyMap())
    }

    private fun persistTitleOverrides(map: Map<String, VideoTitleOverride>) {
        val obj = JSONObject()
        map.forEach { (k, v) ->
            if (k.isNotBlank() && v.title.isNotBlank()) {
                obj.put(
                    k,
                    JSONObject().apply {
                        put("videoId", v.videoId)
                        put("contentUri", v.contentUri)
                        put("displayName", v.displayName)
                        put("title", v.title)
                        put("originalDateAddedSec", v.originalDateAddedSec)
                        put("updatedAtMs", v.updatedAtMs)
                    },
                )
            }
        }
        prefs.edit().putString(KEY_TITLE_OVERRIDES, obj.toString()).apply()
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
        private const val KEY_ORIGINAL_DATE_ADDED = "original_date_added_json"
        private const val KEY_TITLE_OVERRIDES = "title_overrides_json"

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
