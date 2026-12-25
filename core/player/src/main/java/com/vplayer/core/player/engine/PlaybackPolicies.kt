package com.vplayer.core.player.engine

import com.vplayer.core.player.model.RepeatModeState

/**
 * Pure resume policy shared between [Media3PlayerController] and [com.vplayer.core.player.service.PlaybackService].
 * - Audio tracks no longer auto-save or auto-resume from `lastPlayedPosition`.
 * - Audio tracks resume ONLY from an explicitly saved manual bookmark when opened manually.
 * - Video resume policy remains separate via [resolveVideoStartPosition].
 */
object PlaybackResumePolicy {
    const val LONG_TRACK_THRESHOLD_MS: Long = 5L * 60L * 1000L // 5 minutes
    const val END_GUARD_THRESHOLD_MS: Long = 30L * 1000L       // last 30 seconds

    /**
     * Automatic audio resume is disabled in favor of manual bookmarks.
     */
    @Suppress("UNUSED_PARAMETER")
    fun resolveStartPosition(durationMs: Long, lastPlayedPositionMs: Long): Long = 0L

    /**
     * Resolves the start position for a manually opened audio track from its saved bookmark.
     * Preserves the exact saved timestamp (including near the end) and never alters it automatically.
     */
    fun resolveManualBookmarkStartPosition(
        durationMs: Long,
        savedBookmarkPositionMs: Long?,
    ): Long {
        if (savedBookmarkPositionMs == null || savedBookmarkPositionMs <= 0L) return 0L
        if (durationMs > 0L && savedBookmarkPositionMs >= durationMs) return 0L
        return savedBookmarkPositionMs
    }

    /**
     * Video resume rule: resumes any video from its saved second unless it stopped inside
     * the final 30 seconds or has no valid saved position.
     */
    fun resolveVideoStartPosition(durationMs: Long, lastPlayedPositionMs: Long): Long {
        if (lastPlayedPositionMs <= 0L) return 0L
        if (durationMs > 0L) {
            if (lastPlayedPositionMs >= durationMs) return 0L
            val remainingMs = durationMs - lastPlayedPositionMs
            if (remainingMs <= END_GUARD_THRESHOLD_MS) return 0L
        }
        return lastPlayedPositionMs
    }

    /**
     * Resolves the position value to persist into Room.
     * Resets to 0 when the track reaches its final 30 seconds or completes naturally.
     */
    fun resolvePositionToPersist(durationMs: Long, currentPositionMs: Long): Long {
        val safePos = currentPositionMs.coerceAtLeast(0L)
        if (durationMs <= 0L) return safePos
        if (safePos >= durationMs) return 0L
        val remainingMs = durationMs - safePos
        return if (remainingMs <= END_GUARD_THRESHOLD_MS) 0L else safePos
    }
}

/**
 * Pure queue navigation & repeat rules for OFF / ALL / ONE, especially at queue boundaries.
 */
object RepeatModeLogic {
    const val PREVIOUS_RESTART_THRESHOLD_MS: Long = 3_000L

    fun nextRepeatMode(current: RepeatModeState): RepeatModeState = when (current) {
        RepeatModeState.OFF -> RepeatModeState.ALL
        RepeatModeState.ALL -> RepeatModeState.ONE
        RepeatModeState.ONE -> RepeatModeState.OFF
    }

    /**
     * Target index when a track finishes naturally (returns null when playback should stop).
     */
    fun resolveIndexOnTrackEnded(
        currentIndex: Int,
        queueSize: Int,
        repeatMode: RepeatModeState,
    ): Int? {
        if (queueSize <= 0 || currentIndex !in 0 until queueSize) return null
        return when (repeatMode) {
            RepeatModeState.ONE -> currentIndex
            RepeatModeState.ALL -> (currentIndex + 1) % queueSize
            RepeatModeState.OFF -> if (currentIndex < queueSize - 1) currentIndex + 1 else null
        }
    }

    /**
     * Target index on explicit "Skip Next" action (returns null if no next track is allowed).
     */
    fun resolveIndexOnSkipNext(
        currentIndex: Int,
        queueSize: Int,
        repeatMode: RepeatModeState,
    ): Int? {
        if (queueSize <= 0 || currentIndex !in 0 until queueSize) return null
        return when (repeatMode) {
            RepeatModeState.ALL -> (currentIndex + 1) % queueSize
            RepeatModeState.OFF,
            RepeatModeState.ONE,
            -> if (currentIndex < queueSize - 1) currentIndex + 1 else null
        }
    }

    /**
     * Target index on explicit "Skip Previous" action (null indicates restart current track at 0).
     */
    fun resolveIndexOnSkipPrevious(
        currentIndex: Int,
        queueSize: Int,
        positionMs: Long,
        repeatMode: RepeatModeState,
    ): Int? {
        if (queueSize <= 0 || currentIndex !in 0 until queueSize) return null
        if (positionMs > PREVIOUS_RESTART_THRESHOLD_MS) return null
        return when (repeatMode) {
            RepeatModeState.ALL -> if (currentIndex == 0) queueSize - 1 else currentIndex - 1
            RepeatModeState.OFF,
            RepeatModeState.ONE,
            -> if (currentIndex > 0) currentIndex - 1 else null
        }
    }
}

/**
 * Concrete navigation decision for Next/Previous transport controls.
 */
sealed interface TransportNavigationAction {
    data object None : TransportNavigationAction
    data object RestartCurrent : TransportNavigationAction
    data class SeekToIndex(val index: Int) : TransportNavigationAction
}

/**
 * Pure navigation resolver that respects `shuffleModeEnabled` while preserving
 * exact `OFF` / `ALL` / `ONE` repeat mode rules.
 *
 * Callers pass order-aware indices computed from Media3's `Timeline` using
 * `Player.REPEAT_MODE_OFF` so `REPEAT_MODE_ONE` still advances properly on explicit skips.
 */
object TransportNavigationResolver {
    fun resolveSkipNext(
        currentIndex: Int,
        queueSize: Int,
        repeatMode: RepeatModeState,
        nextIndexInOrder: Int?,
        firstIndexInOrder: Int?,
    ): TransportNavigationAction {
        if (queueSize <= 0 || currentIndex !in 0 until queueSize) {
            return TransportNavigationAction.None
        }
        val validNext = nextIndexInOrder?.takeIf { it in 0 until queueSize }
        val validFirst = firstIndexInOrder?.takeIf { it in 0 until queueSize }
        return when {
            validNext != null -> TransportNavigationAction.SeekToIndex(validNext)
            repeatMode == RepeatModeState.ALL && validFirst != null ->
                TransportNavigationAction.SeekToIndex(validFirst)
            else -> TransportNavigationAction.None
        }
    }

    fun resolveSkipPrevious(
        currentIndex: Int,
        queueSize: Int,
        positionMs: Long,
        repeatMode: RepeatModeState,
        previousIndexInOrder: Int?,
        lastIndexInOrder: Int?,
    ): TransportNavigationAction {
        if (queueSize <= 0 || currentIndex !in 0 until queueSize) {
            return TransportNavigationAction.None
        }
        if (positionMs > RepeatModeLogic.PREVIOUS_RESTART_THRESHOLD_MS) {
            return TransportNavigationAction.RestartCurrent
        }
        val validPrev = previousIndexInOrder?.takeIf { it in 0 until queueSize }
        val validLast = lastIndexInOrder?.takeIf { it in 0 until queueSize }
        return when {
            validPrev != null -> TransportNavigationAction.SeekToIndex(validPrev)
            repeatMode == RepeatModeState.ALL && validLast != null ->
                TransportNavigationAction.SeekToIndex(validLast)
            else -> TransportNavigationAction.RestartCurrent
        }
    }
}

