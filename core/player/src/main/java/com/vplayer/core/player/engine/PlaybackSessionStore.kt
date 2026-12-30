package com.vplayer.core.player.engine

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.vplayer.core.data.di.IoDispatcher
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.data.model.MediaType
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

private val Context.playbackSessionDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "vplayer_playback_session",
)

/**
 * Snapshot of the most recent active audio playback session, persisted independently of track length
 * so process death or swiping the app away restores the exact track, queue, and timestamp in the Mini Player.
 */
data class PlaybackSessionSnapshot(
    val trackId: Long? = null,
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val contentUri: String = "",
    val albumArtUri: String? = null,
    val durationMs: Long = 0L,
    val dateModifiedSec: Long = 0L,
    val mediaType: MediaType = MediaType.AUDIO,
    val positionMs: Long = 0L,
    val queueTrackIds: List<Long> = emptyList(),
    val shuffleOrder: List<Int> = emptyList(),
    val playNextIndices: Set<Int> = emptySet(),
    val updatedAtMs: Long = 0L,
) {
    val hasRestorableTrack: Boolean
        get() = trackId != null && contentUri.isNotBlank()

    fun resolveRestoredPositionMs(): Long {
        val safePos = positionMs.coerceAtLeast(0L)
        return if (durationMs > 1_000L) {
            safePos.coerceAtMost(durationMs - 1_000L)
        } else {
            safePos
        }
    }

    fun toFallbackMediaTrack(): MediaTrack? {
        val id = trackId ?: return null
        if (contentUri.isBlank()) return null
        return MediaTrack(
            id = id,
            title = title,
            artist = artist,
            album = album,
            folderName = "",
            folderPath = "",
            durationMs = durationMs.coerceAtLeast(0L),
            sizeBytes = 0L,
            mimeType = "",
            dateAddedSec = 0L,
            dateModifiedSec = dateModifiedSec,
            contentUri = contentUri,
            albumArtUri = albumArtUri,
            mediaType = mediaType,
        )
    }
}

@Singleton
class PlaybackSessionStore @Inject constructor(
    @param:ApplicationContext private val context: Context,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) {
    @OptIn(ExperimentalCoroutinesApi::class)
    private val serializedIoDispatcher = ioDispatcher.limitedParallelism(1)
    private val storeMutex = Mutex()

    private object Keys {
        val TRACK_ID = longPreferencesKey("session_track_id")
        val TITLE = stringPreferencesKey("session_title")
        val ARTIST = stringPreferencesKey("session_artist")
        val ALBUM = stringPreferencesKey("session_album")
        val CONTENT_URI = stringPreferencesKey("session_content_uri")
        val ALBUM_ART_URI = stringPreferencesKey("session_album_art_uri")
        val DURATION_MS = longPreferencesKey("session_duration_ms")
        val DATE_MODIFIED_SEC = longPreferencesKey("session_date_modified_sec")
        val MEDIA_TYPE = stringPreferencesKey("session_media_type")
        val POSITION_MS = longPreferencesKey("session_position_ms")
        val QUEUE_IDS_CSV = stringPreferencesKey("session_queue_ids_csv")
        val SHUFFLE_ORDER_CSV = stringPreferencesKey("session_shuffle_order_csv")
        val PLAY_NEXT_INDICES_CSV = stringPreferencesKey("session_play_next_indices_csv")
        val UPDATED_AT_MS = longPreferencesKey("session_updated_at_ms")
    }

    suspend fun getSnapshot(): PlaybackSessionSnapshot = withContext(serializedIoDispatcher) {
        storeMutex.withLock {
            val prefs = context.playbackSessionDataStore.data
                .catch { exception ->
                    if (exception is IOException) emit(emptyPreferences()) else throw exception
                }
                .first()
            prefs.toSnapshot()
        }
    }

    suspend fun saveSession(
        track: MediaTrack,
        positionMs: Long,
        queue: List<MediaTrack>,
        shuffleOrder: List<Int> = emptyList(),
        playNextIndices: Set<Int>? = null,
    ) {
        saveSession(
            trackId = track.id,
            title = track.title,
            artist = track.artist,
            album = track.album,
            contentUri = track.contentUri,
            albumArtUri = track.albumArtUri,
            durationMs = track.durationMs,
            dateModifiedSec = track.dateModifiedSec,
            mediaType = track.mediaType,
            positionMs = positionMs,
            queueTrackIds = queue.map { it.id },
            shuffleOrder = shuffleOrder,
            playNextIndices = playNextIndices,
        )
    }

    suspend fun saveSession(
        trackId: Long,
        title: String,
        artist: String,
        album: String,
        contentUri: String,
        albumArtUri: String?,
        durationMs: Long,
        dateModifiedSec: Long,
        mediaType: MediaType,
        positionMs: Long,
        queueTrackIds: List<Long>,
        shuffleOrder: List<Int> = emptyList(),
        playNextIndices: Set<Int>? = null,
        shouldSkipWrite: (() -> Boolean)? = null,
    ) = withContext(serializedIoDispatcher + NonCancellable) {
        if (contentUri.isBlank()) return@withContext
        val positiveIds = queueTrackIds.filter { it >= 0L }
        val (boundedQueueCsv, playNextCsv) = encodeBoundedQueueAndPlayNext(
            positiveIds = positiveIds,
            activeTrackId = trackId,
            playNextIndices = playNextIndices,
        )
        val shuffleOrderCsv = encodeShuffleOrder(positiveIds.size, shuffleOrder)
        val safePositionMs = positionMs.coerceAtLeast(0L)
        val safeDurationMs = durationMs.coerceAtLeast(0L)
        val safeArtUri = albumArtUri
            ?.takeIf { it.isNotBlank() && !it.startsWith("content://media/external/audio/albumart") }

        storeMutex.withLock {
            if (shouldSkipWrite?.invoke() == true) return@withLock
            context.playbackSessionDataStore.edit { prefs ->
                prefs[Keys.TRACK_ID] = trackId
                prefs[Keys.TITLE] = title
                prefs[Keys.ARTIST] = artist
                prefs[Keys.ALBUM] = album
                prefs[Keys.CONTENT_URI] = contentUri
                if (safeArtUri != null) {
                    prefs[Keys.ALBUM_ART_URI] = safeArtUri
                } else {
                    prefs.remove(Keys.ALBUM_ART_URI)
                }
                prefs[Keys.DURATION_MS] = safeDurationMs
                prefs[Keys.DATE_MODIFIED_SEC] = dateModifiedSec
                prefs[Keys.MEDIA_TYPE] = mediaType.name
                prefs[Keys.POSITION_MS] = safePositionMs
                if (boundedQueueCsv.isNotEmpty()) {
                    prefs[Keys.QUEUE_IDS_CSV] = boundedQueueCsv
                } else {
                    prefs.remove(Keys.QUEUE_IDS_CSV)
                }
                if (shuffleOrderCsv.isNotEmpty()) {
                    prefs[Keys.SHUFFLE_ORDER_CSV] = shuffleOrderCsv
                } else {
                    prefs.remove(Keys.SHUFFLE_ORDER_CSV)
                }
                if (playNextIndices != null) {
                    if (playNextCsv.isNotEmpty()) {
                        prefs[Keys.PLAY_NEXT_INDICES_CSV] = playNextCsv
                    } else {
                        prefs.remove(Keys.PLAY_NEXT_INDICES_CSV)
                    }
                }
                prefs[Keys.UPDATED_AT_MS] = System.currentTimeMillis()
            }
        }
    }

    suspend fun updatePosition(
        trackId: Long,
        positionMs: Long,
        durationMs: Long = 0L,
    ) = withContext(serializedIoDispatcher + NonCancellable) {
        val safePositionMs = positionMs.coerceAtLeast(0L)
        storeMutex.withLock {
            context.playbackSessionDataStore.edit { prefs ->
                if (prefs[Keys.TRACK_ID] != trackId) return@edit
                prefs[Keys.POSITION_MS] = safePositionMs
                if (durationMs > 0L) {
                    prefs[Keys.DURATION_MS] = durationMs
                }
                prefs[Keys.UPDATED_AT_MS] = System.currentTimeMillis()
            }
        }
    }

    suspend fun updateQueue(
        queueTrackIds: List<Long>,
        activeTrackId: Long?,
        shuffleOrder: List<Int> = emptyList(),
        playNextIndices: Set<Int>? = null,
    ) = withContext(serializedIoDispatcher + NonCancellable) {
        val positiveIds = queueTrackIds.filter { it >= 0L }
        val (csv, playNextCsv) = encodeBoundedQueueAndPlayNext(
            positiveIds = positiveIds,
            activeTrackId = activeTrackId,
            playNextIndices = playNextIndices,
        )
        val shuffleOrderCsv = encodeShuffleOrder(positiveIds.size, shuffleOrder)
        storeMutex.withLock {
            context.playbackSessionDataStore.edit { prefs ->
                if (csv.isNotEmpty()) {
                    prefs[Keys.QUEUE_IDS_CSV] = csv
                } else {
                    prefs.remove(Keys.QUEUE_IDS_CSV)
                }
                if (shuffleOrderCsv.isNotEmpty()) {
                    prefs[Keys.SHUFFLE_ORDER_CSV] = shuffleOrderCsv
                } else {
                    prefs.remove(Keys.SHUFFLE_ORDER_CSV)
                }
                if (playNextIndices != null) {
                    if (playNextCsv.isNotEmpty()) {
                        prefs[Keys.PLAY_NEXT_INDICES_CSV] = playNextCsv
                    } else {
                        prefs.remove(Keys.PLAY_NEXT_INDICES_CSV)
                    }
                }
                prefs[Keys.UPDATED_AT_MS] = System.currentTimeMillis()
            }
        }
    }

    suspend fun clear() = withContext(serializedIoDispatcher + NonCancellable) {
        storeMutex.withLock {
            context.playbackSessionDataStore.edit { it.clear() }
        }
    }

    private fun Preferences.toSnapshot(): PlaybackSessionSnapshot {
        val trackId = this[Keys.TRACK_ID]
        val contentUri = this[Keys.CONTENT_URI].orEmpty()
        val mediaType = runCatching {
            MediaType.valueOf(this[Keys.MEDIA_TYPE] ?: MediaType.AUDIO.name)
        }.getOrDefault(MediaType.AUDIO)
        val queueIds = this[Keys.QUEUE_IDS_CSV]
            ?.split(',')
            ?.mapNotNull { it.toLongOrNull() }
            .orEmpty()
        val rawShuffleOrder = this[Keys.SHUFFLE_ORDER_CSV]
            ?.split(',')
            ?.mapNotNull { it.toIntOrNull() }
            .orEmpty()
        val validatedShuffleOrder = if (
            queueIds.isNotEmpty() &&
            rawShuffleOrder.size == queueIds.size &&
            QueueOrderOperations.isPermutation(rawShuffleOrder.toIntArray(), queueIds.size)
        ) {
            rawShuffleOrder
        } else {
            emptyList()
        }
        val playNextIndices = this[Keys.PLAY_NEXT_INDICES_CSV]
            ?.split(',')
            ?.mapNotNull { it.toIntOrNull() }
            ?.filter { it in queueIds.indices }
            ?.toSet()
            .orEmpty()
        return PlaybackSessionSnapshot(
            trackId = trackId,
            title = this[Keys.TITLE].orEmpty(),
            artist = this[Keys.ARTIST].orEmpty(),
            album = this[Keys.ALBUM].orEmpty(),
            contentUri = contentUri,
            albumArtUri = this[Keys.ALBUM_ART_URI],
            durationMs = (this[Keys.DURATION_MS] ?: 0L).coerceAtLeast(0L),
            dateModifiedSec = this[Keys.DATE_MODIFIED_SEC] ?: 0L,
            mediaType = mediaType,
            positionMs = (this[Keys.POSITION_MS] ?: 0L).coerceAtLeast(0L),
            queueTrackIds = queueIds,
            shuffleOrder = validatedShuffleOrder,
            playNextIndices = playNextIndices,
            updatedAtMs = this[Keys.UPDATED_AT_MS] ?: 0L,
        )
    }

    private fun encodeShuffleOrder(
        queueSize: Int,
        shuffleOrder: List<Int>,
    ): String {
        if (queueSize <= 0 || queueSize > MAX_STORED_QUEUE_IDS) return ""
        if (shuffleOrder.size != queueSize) return ""
        if (!QueueOrderOperations.isPermutation(shuffleOrder.toIntArray(), queueSize)) return ""
        return shuffleOrder.joinToString(",")
    }

    private fun encodeBoundedQueueAndPlayNext(
        positiveIds: List<Long>,
        activeTrackId: Long?,
        playNextIndices: Set<Int>?,
    ): Pair<String, String> {
        if (positiveIds.isEmpty()) return "" to ""
        val (adjustedFrom, sliced) = if (positiveIds.size <= MAX_STORED_QUEUE_IDS) {
            0 to positiveIds
        } else {
            val activeIdx = activeTrackId?.let { id -> positiveIds.indexOf(id) }?.takeIf { it >= 0 } ?: 0
            val half = MAX_STORED_QUEUE_IDS / 2
            val from = (activeIdx - half).coerceAtLeast(0)
            val to = (from + MAX_STORED_QUEUE_IDS).coerceAtMost(positiveIds.size)
            val safeFrom = (to - MAX_STORED_QUEUE_IDS).coerceAtLeast(0)
            safeFrom to positiveIds.subList(safeFrom, to)
        }
        val queueCsv = sliced.joinToString(",")
        val playNextCsv = if (playNextIndices.isNullOrEmpty()) {
            ""
        } else {
            val sliceEnd = adjustedFrom + sliced.size
            playNextIndices
                .asSequence()
                .filter { it in adjustedFrom until sliceEnd }
                .map { it - adjustedFrom }
                .sorted()
                .joinToString(",")
        }
        return queueCsv to playNextCsv
    }

    companion object {
        const val MAX_STORED_QUEUE_IDS: Int = 500
    }
}
