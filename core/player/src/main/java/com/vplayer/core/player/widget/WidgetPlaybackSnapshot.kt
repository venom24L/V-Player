package com.vplayer.core.player.widget

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.vplayer.core.data.di.IoDispatcher
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.player.engine.AppPreferences
import com.vplayer.core.player.engine.PlaybackResumePolicy
import com.vplayer.core.player.engine.RepeatModeLogic
import com.vplayer.core.player.model.RepeatModeState
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

private val Context.widgetPlaybackDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "vplayer_widget_state",
)

/**
 * Persisted minimal playback state rendered by the Home Screen Glance widget.
 * Updated ONLY when the active track or playing state changes — never every second.
 */
data class WidgetPlaybackSnapshot(
    val trackId: Long? = null,
    val title: String = "",
    val artist: String = "",
    val contentUri: String = "",
    val albumArtUri: String? = null,
    val durationMs: Long = 0L,
    val mimeType: String = "",
    val isPlaying: Boolean = false,
    val seekIntervalSeconds: Int = AppPreferences.DEFAULT_SEEK_INTERVAL_SECONDS,
    val dateModifiedSec: Long = 0L,
    val sizeBytes: Long = 0L,
)

/**
 * Hook implemented by the `:app` module to push event-driven Glance updates without coupling
 * `:core:player` to AppWidget/Glance dependencies.
 */
interface PlaybackWidgetUpdater {
    suspend fun onPlaybackSnapshotChanged(snapshot: WidgetPlaybackSnapshot)
}

/**
 * DataStore-backed store persisting the last active track so the widget survives process death
 * and device reboots cleanly.
 */
@Singleton
class WidgetPlaybackStore @Inject constructor(
    @param:ApplicationContext private val context: Context,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) {
    private val keyTrackId = longPreferencesKey("track_id")
    private val keyTitle = stringPreferencesKey("title")
    private val keyArtist = stringPreferencesKey("artist")
    private val keyContentUri = stringPreferencesKey("content_uri")
    private val keyAlbumArtUri = stringPreferencesKey("album_art_uri")
    private val keyDurationMs = longPreferencesKey("duration_ms")
    private val keyMimeType = stringPreferencesKey("mime_type")
    private val keyIsPlaying = booleanPreferencesKey("is_playing")
    private val keySeekIntervalSeconds = intPreferencesKey("seek_interval_seconds")
    private val keyDateModifiedSec = longPreferencesKey("date_modified_sec")
    private val keySizeBytes = longPreferencesKey("size_bytes")

    val snapshotFlow: Flow<WidgetPlaybackSnapshot> = context.widgetPlaybackDataStore.data.map { prefs ->
        prefs.toSnapshot()
    }

    suspend fun getSnapshot(): WidgetPlaybackSnapshot = withContext(ioDispatcher) {
        context.widgetPlaybackDataStore.data.first().toSnapshot()
    }

    suspend fun saveSnapshot(snapshot: WidgetPlaybackSnapshot) = withContext(ioDispatcher) {
        context.widgetPlaybackDataStore.edit { prefs ->
            if (snapshot.trackId != null) {
                prefs[keyTrackId] = snapshot.trackId
            } else {
                prefs.remove(keyTrackId)
            }
            prefs[keyTitle] = snapshot.title
            prefs[keyArtist] = snapshot.artist
            prefs[keyContentUri] = snapshot.contentUri
            if (!snapshot.albumArtUri.isNullOrBlank()) {
                prefs[keyAlbumArtUri] = snapshot.albumArtUri
            } else {
                prefs.remove(keyAlbumArtUri)
            }
            prefs[keyDurationMs] = snapshot.durationMs.coerceAtLeast(0L)
            prefs[keyMimeType] = snapshot.mimeType
            prefs[keyIsPlaying] = snapshot.isPlaying
            prefs[keySeekIntervalSeconds] = AppPreferences.clampSeekIntervalSeconds(snapshot.seekIntervalSeconds)
            prefs[keyDateModifiedSec] = snapshot.dateModifiedSec
            prefs[keySizeBytes] = snapshot.sizeBytes
        }
    }

    suspend fun saveSeekIntervalSeconds(seconds: Int): WidgetPlaybackSnapshot = withContext(ioDispatcher) {
        val clamped = AppPreferences.clampSeekIntervalSeconds(seconds)
        var updated = WidgetPlaybackSnapshot(seekIntervalSeconds = clamped)
        context.widgetPlaybackDataStore.edit { prefs ->
            prefs[keySeekIntervalSeconds] = clamped
            updated = prefs.toSnapshot()
        }
        updated
    }

    suspend fun markPausedAfterReboot(): WidgetPlaybackSnapshot = withContext(ioDispatcher) {
        var updated = WidgetPlaybackSnapshot()
        context.widgetPlaybackDataStore.edit { prefs ->
            prefs[keyIsPlaying] = false
            updated = prefs.toSnapshot()
        }
        updated
    }

    private fun Preferences.toSnapshot(): WidgetPlaybackSnapshot = WidgetPlaybackSnapshot(
        trackId = this[keyTrackId],
        title = this[keyTitle].orEmpty(),
        artist = this[keyArtist].orEmpty(),
        contentUri = this[keyContentUri].orEmpty(),
        albumArtUri = this[keyAlbumArtUri],
        durationMs = this[keyDurationMs] ?: 0L,
        mimeType = this[keyMimeType].orEmpty(),
        isPlaying = this[keyIsPlaying] ?: false,
        seekIntervalSeconds = AppPreferences.clampSeekIntervalSeconds(
            this[keySeekIntervalSeconds] ?: AppPreferences.DEFAULT_SEEK_INTERVAL_SECONDS,
        ),
        dateModifiedSec = this[keyDateModifiedSec] ?: 0L,
        sizeBytes = this[keySizeBytes] ?: 0L,
    )
}

/**
 * Pure cold-start resolution result used when the widget triggers playback after app kill or reboot.
 */
data class ColdStartPlaybackPlan(
    val queue: List<MediaTrack>,
    val targetIndex: Int,
    val startPositionMs: Long,
)

/**
 * Pure Kotlin helper resolving the exact track queue, index, and resume position for cold-start
 * widget commands (`PLAY_PAUSE`, `NEXT`, `PREVIOUS`). Easily unit-tested on JVM.
 */
object WidgetColdStartResolver {

    const val ACTION_PLAY_PAUSE = "com.vplayer.action.PLAY_PAUSE"
    const val ACTION_NEXT = "com.vplayer.action.NEXT"
    const val ACTION_PREVIOUS = "com.vplayer.action.PREVIOUS"
    const val ACTION_SEEK_BACK = "com.vplayer.action.SEEK_BACK"
    const val ACTION_SEEK_FORWARD = "com.vplayer.action.SEEK_FORWARD"

    fun resolvePlan(
        action: String,
        snapshot: WidgetPlaybackSnapshot,
        dbQueue: List<MediaTrack>,
        savedPositionForCurrentMs: Long,
    ): ColdStartPlaybackPlan? {
        val effectiveQueue = when {
            dbQueue.isNotEmpty() -> dbQueue
            snapshot.trackId != null && snapshot.contentUri.isNotBlank() -> listOf(
                MediaTrack(
                    id = snapshot.trackId,
                    title = snapshot.title,
                    artist = snapshot.artist,
                    album = "",
                    folderName = "",
                    folderPath = "",
                    durationMs = snapshot.durationMs,
                    sizeBytes = snapshot.sizeBytes,
                    mimeType = snapshot.mimeType,
                    dateAddedSec = 0L,
                    contentUri = snapshot.contentUri,
                    albumArtUri = snapshot.albumArtUri,
                ),
            )
            else -> return null
        }

        val currentIndex = snapshot.trackId?.let { id ->
            effectiveQueue.indexOfFirst { it.id == id }
        }?.takeIf { it >= 0 } ?: 0

        val targetIndex = when (action) {
            ACTION_NEXT -> RepeatModeLogic.resolveIndexOnSkipNext(
                currentIndex = currentIndex,
                queueSize = effectiveQueue.size,
                repeatMode = RepeatModeState.ALL,
            ) ?: 0

            ACTION_PREVIOUS -> RepeatModeLogic.resolveIndexOnSkipPrevious(
                currentIndex = currentIndex,
                queueSize = effectiveQueue.size,
                positionMs = 0L,
                repeatMode = RepeatModeState.ALL,
            ) ?: 0

            else -> currentIndex
        }

        val targetTrack = effectiveQueue[targetIndex]
        val seekDeltaMs = AppPreferences.clampSeekIntervalSeconds(snapshot.seekIntervalSeconds) * 1_000L
        val startPos = when {
            (action == ACTION_SEEK_BACK || action == ACTION_SEEK_FORWARD) && targetTrack.id == snapshot.trackId -> {
                val basePos = savedPositionForCurrentMs.coerceAtLeast(0L)
                val rawTarget = if (action == ACTION_SEEK_FORWARD) {
                    basePos + seekDeltaMs
                } else {
                    basePos - seekDeltaMs
                }
                if (targetTrack.durationMs > 0L) {
                    rawTarget.coerceIn(0L, targetTrack.durationMs)
                } else {
                    rawTarget.coerceAtLeast(0L)
                }
            }

            action == ACTION_PLAY_PAUSE && targetTrack.id == snapshot.trackId -> {
                PlaybackResumePolicy.resolveStartPosition(
                    durationMs = targetTrack.durationMs,
                    lastPlayedPositionMs = savedPositionForCurrentMs,
                )
            }

            else -> 0L
        }

        return ColdStartPlaybackPlan(
            queue = effectiveQueue,
            targetIndex = targetIndex,
            startPositionMs = startPos,
        )
    }
}
