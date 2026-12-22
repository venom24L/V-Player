package com.vplayer.core.player.engine

import com.vplayer.core.data.model.MediaType

/**
 * Unflushed delta emitted by [PlayTimeTracker].
 * Total play time is always derived as [musicDeltaMs] + [videoDeltaMs].
 */
data class PlayTimeDelta(
    val musicDeltaMs: Long = 0L,
    val videoDeltaMs: Long = 0L,
) {
    val totalDeltaMs: Long
        get() = musicDeltaMs + videoDeltaMs

    val isEmpty: Boolean
        get() = musicDeltaMs <= 0L && videoDeltaMs <= 0L
}

/**
 * Pure monotonic wall-clock playback duration accumulator.
 *
 * Guarantees:
 * - Accumulates time ONLY while `isPlaying == true` (pause, buffering, ended contribute 0ms).
 * - Uses [clockMs] (monotonic `SystemClock.elapsedRealtime()` on Android), NOT media position,
 *   so seeks never inflate the total and 2x playback speed counts real wall-clock time (1h = 1h).
 * - [flushDeltas] atomically advances the active segment start timestamp so no millisecond is
 *   ever double-counted across periodic saves and shutdown flushes.
 */
class PlayTimeTracker(
    private val clockMs: () -> Long,
) {
    private val lock = Any()

    private var activeMediaType: MediaType? = null
    private var isPlaying: Boolean = false
    private var segmentStartMs: Long? = null
    private var pendingMusicMs: Long = 0L
    private var pendingVideoMs: Long = 0L

    fun onPlaybackStateChanged(mediaType: MediaType?, isPlaying: Boolean) {
        synchronized(lock) {
            val now = clockMs()
            commitActiveSegmentLocked(now)
            activeMediaType = mediaType
            this.isPlaying = isPlaying
            segmentStartMs = if (isPlaying && mediaType != null) now else null
        }
    }

    /**
     * Handles seeks or timeline discontinuities without counting jumped media positions.
     */
    fun onSeekOrDiscontinuity(mediaType: MediaType?) {
        synchronized(lock) {
            val now = clockMs()
            commitActiveSegmentLocked(now)
            activeMediaType = mediaType
            segmentStartMs = if (isPlaying && mediaType != null) now else null
        }
    }

    /**
     * Atomically extracts all accumulated music & video deltas since the previous flush.
     * Calling [flushDeltas] repeatedly with no elapsed time returns [PlayTimeDelta.isEmpty].
     */
    fun flushDeltas(): PlayTimeDelta {
        synchronized(lock) {
            val now = clockMs()
            commitActiveSegmentLocked(now)
            // Keep tracking smoothly if still actively playing by resetting the segment anchor to `now`.
            if (isPlaying && activeMediaType != null) {
                segmentStartMs = now
            }
            val result = PlayTimeDelta(
                musicDeltaMs = pendingMusicMs,
                videoDeltaMs = pendingVideoMs,
            )
            pendingMusicMs = 0L
            pendingVideoMs = 0L
            return result
        }
    }

    private fun commitActiveSegmentLocked(nowMs: Long) {
        val start = segmentStartMs ?: return
        val type = activeMediaType ?: run {
            segmentStartMs = null
            return
        }
        val elapsed = (nowMs - start).coerceAtLeast(0L)
        if (elapsed > 0L) {
            when (type) {
                MediaType.AUDIO -> pendingMusicMs += elapsed
                MediaType.VIDEO -> pendingVideoMs += elapsed
            }
        }
        segmentStartMs = null
    }
}
