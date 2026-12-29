package com.vplayer.core.player.engine

import androidx.media3.common.Player
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.data.model.PlaybackSource
import com.vplayer.core.player.model.PlayerUiState
import com.vplayer.core.player.model.RepeatModeState
import kotlinx.coroutines.flow.StateFlow

/**
 * Clean UI-facing contract isolating feature modules from ExoPlayer and MediaController internals.
 * Designed so a future :feature:video module can share the same service via [attachVideoPlayerSink].
 */
interface PlayerController {
    val uiState: StateFlow<PlayerUiState>

    fun playTrack(
        track: MediaTrack,
        queue: List<MediaTrack> = listOf(track),
        source: PlaybackSource = PlaybackSource.UNKNOWN,
    )
    fun togglePlayPause()
    fun seekTo(positionMs: Long)
    fun seekForward() = seekForward15s()
    fun seekBackward() = seekBackward15s()
    fun seekForward15s()
    fun seekBackward15s()
    fun skipToNext()
    fun skipToPrevious()
    fun setRepeatMode(mode: RepeatModeState)
    fun setTrackRepeatCount(count: Int) {}
    fun incrementTrackRepeatCount() {}
    fun decrementTrackRepeatCount() {}
    fun cycleTrackRepeatCount() {}
    fun toggleShuffle()
    fun enableOrReshuffle() = setShuffleEnabled(true)
    fun setShuffleEnabled(enabled: Boolean) {}
    fun shufflePlay(tracks: List<MediaTrack>) {
        if (tracks.isEmpty()) return
        val shuffled = UniformShuffle.weightedShuffleTracks(tracks, fallbackToAllIfEmpty = true)
        UniformShuffle.logShuffleResult(action = "shufflePlay", tracks = shuffled)
        setShuffleEnabled(true)
        playTrack(track = shuffled.first(), queue = shuffled, source = PlaybackSource.SHUFFLE)
    }
    fun setPlaybackSpeed(speed: Float)
    fun moveQueueItem(fromIndex: Int, toIndex: Int)
    fun moveQueueItemInEffectiveOrder(
        fromDisplayPos: Int,
        toDisplayPos: Int,
        rotateFromCurrent: Boolean = true,
    ) = moveQueueItem(fromDisplayPos, toDisplayPos)
    fun playNext(tracks: List<MediaTrack>) {}
    fun playQueueIndex(index: Int)
    fun removeQueueItem(index: Int)
    fun restoreQueueItem(track: MediaTrack, rawIndex: Int, shuffleDisplayPos: Int = -1) {}
    fun removeTracksFromQueue(trackIds: Set<Long>) {}

    /**
     * Signals whether a playback-displaying UI surface is currently visible.
     * Position ticks only run while UI is visible and playback is active.
     */
    fun setUiVisible(visible: Boolean)
    fun setUiVisible(visible: Boolean, source: String) = setUiVisible(visible)

    /**
     * Future video extension hook: passes the underlying Media3 [Player] reference only when
     * rendering video frames on a PlayerView / Compose Surface.
     */
    fun attachVideoPlayerSink(onPlayerReady: (Player?) -> Unit) {}

    /**
     * Pauses audio playback cleanly when launching the standalone video player
     * WITHOUT clearing or mutating the active music queue.
     */
    fun pauseForExternalVideo() {}

    fun clearError() {}

    fun updateTrackMetadata(trackId: Long, displayTitle: String, fontKey: String?) {}

    fun updateTrackAppearance(
        trackId: Long,
        displayTitle: String,
        fontKey: String?,
        coverPath: String?,
        edgeSoftness: Float?,
        clearCover: Boolean = false,
        preserveEdgeSoftness: Boolean = false,
    ) {
        updateTrackMetadata(trackId = trackId, displayTitle = displayTitle, fontKey = fontKey)
    }

    suspend fun pauseAndPrepareForFileEdit(trackId: Long): ActiveTrackPlaybackSnapshot =
        ActiveTrackPlaybackSnapshot(isActiveTrack = false)

    suspend fun reloadTrackAfterFileEdit(
        trackId: Long,
        displayTitle: String,
        fontKey: String?,
        contentUri: String,
        dateModifiedSec: Long,
        positionMs: Long,
        wasPlaying: Boolean,
        newTrackId: Long = trackId,
        sizeBytes: Long = 0L,
    ) {}

    fun release()
}

data class ActiveTrackPlaybackSnapshot(
    val isActiveTrack: Boolean,
    val positionMs: Long = 0L,
    val wasPlaying: Boolean = false,
)
