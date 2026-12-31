package com.vplayer.core.player.engine

import com.vplayer.core.data.model.PlaybackSource

/**
 * Result emitted by [ManualPlayCountTracker] when a manual or "Play next" play reaches the
 * real-playback threshold, or when a user-defined repeat completes naturally.
 */
data class ManualPlayCountEvent(
    val trackId: Long,
    val reason: Reason,
    val playNextToken: String? = null,
) {
    enum class Reason {
        MANUAL_START,
        PLAY_NEXT,
        COMPLETED_USER_REPEAT,
    }
}

/**
 * Pure state machine governing `track_stats.manualPlayCount` and `track_stats.lastManualPlayedAt`
 * (which drive both "Most Played" and "Recently Played" smart playlists).
 *
 * Rules:
 * - A play is eligible if:
 *   1. The user started it manually from [PlaybackSource.LIBRARY], [PlaybackSource.SEARCH],
 *      [PlaybackSource.PLAYLIST], or [PlaybackSource.QUEUE], OR
 *   2. The queue item carries the "added by user via Play next" flag (`isPlayNextItem = true`).
 * - Eligibility never triggers a count at add-to-queue or play-start time. It counts ONCE only
 *   after **real active playback time** reaches `min(30s, duration / 2)`.
 * - Pauses, buffering, and seeking forward never count toward the threshold (callers supply
 *   monotonic active-playing state transitions and seek discontinuities).
 * - Each manual start and each "Play next" action counts at most once. Automatic followers,
 *   shuffle, repeat-all, Next/Previous buttons, notification, headset, and widget starts do not
 *   count.
 * - Skipping or removing an eligible track before it reaches the threshold discards its progress
 *   without counting.
 * - User-defined repeat count (manual plays only): each repeat play that actually completes
 *   naturally after the initial play was counted increments the counter by 1.
 */
class ManualPlayCountTracker(
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private enum class SessionOrigin {
        MANUAL,
        PLAY_NEXT,
    }

    private var pendingManualTrackId: Long? = null
    private var activeTrackId: Long? = null
    private var activeOrigin: SessionOrigin? = null
    private var activePlayNextToken: String? = null
    private var activeDurationMs: Long = 0L
    private var accumulatedPlayMs: Long = 0L
    private var playingSinceMs: Long? = null
    private var hasCountedActiveSession: Boolean = false
    private var isUserRepeatArmed: Boolean = false
    private var inUserRepeatPlay: Boolean = false
    private var isCurrentlyPlaying: Boolean = false
    private var lastSkippedOrUnconsumedPlayNextToken: String? = null

    /**
     * Single shared entry point for every playback request.
     *
     * - When [source] is manual-count-eligible and [isAlreadyPlaying] is `true`, the request is a
     *   no-op for play counting: it adds nothing and preserves any in-progress or already-counted
     *   active session for the current track.
     * - Otherwise it clears any prior active/pending session (returning its unconsumed Play Next
     *   token so callers can permanently clear that flag) and arms [pendingManualTrackId] only if
     *   [source] is manual-count-eligible.
     */
    fun onUserPlayed(
        trackId: Long,
        source: PlaybackSource,
        isAlreadyPlaying: Boolean = false,
    ): String? {
        if (source.isManualCountEligible && isAlreadyPlaying) {
            return null
        }
        captureUnconsumedActivePlayNextToken()
        clearActiveSession()
        pendingManualTrackId = if (source.isManualCountEligible) trackId else null
        return consumePendingUnconsumedPlayNextToken()
    }

    /**
     * Convenience wrapper delegating to [onUserPlayed].
     */
    fun onPlayRequested(trackId: Long, source: PlaybackSource) {
        onUserPlayed(trackId = trackId, source = source, isAlreadyPlaying = false)
    }

    /**
     * Returns true when an explicit manual play request is pending for [trackId].
     * Callers use this to distinguish an explicit restart of the current track from an unrelated
     * `REASON_PLAYLIST_CHANGED` transition emitted while mutating the queue around it.
     */
    fun hasPendingManualRequestFor(trackId: Long?): Boolean =
        trackId != null && pendingManualTrackId == trackId

    /**
     * Returns true when [trackId] is the active session track and has already been counted once.
     */
    fun hasCountedActiveTrack(trackId: Long?): Boolean =
        trackId != null && activeTrackId == trackId && hasCountedActiveSession

    /**
     * Binds the currently active queue item to this tracker.
     *
     * Must be called when ExoPlayer transitions to a different track (or restores/prepares the
     * initial track). If a pending manual request matches [trackId], it is promoted to a
     * [SessionOrigin.MANUAL] session; otherwise if [isPlayNextItem] is true, it starts a
     * [SessionOrigin.PLAY_NEXT] session. Otherwise no counting session is active.
     *
     * Returns any unconsumed Play Next token belonging to the previous track if it was replaced
     * before reaching the threshold so callers can permanently clear that flag.
     */
    fun onActiveItemChanged(
        trackId: Long?,
        durationMs: Long,
        isPlayNextItem: Boolean,
        playNextToken: String? = null,
        isPlaying: Boolean = isCurrentlyPlaying,
    ): String? {
        val prevUnconsumedToken = if (!activePlayNextToken.isNullOrBlank() && !hasCountedActiveSession) {
            activePlayNextToken
        } else {
            null
        }
        val pendingManual = pendingManualTrackId
        val origin = when {
            trackId == null -> null
            pendingManual == trackId -> SessionOrigin.MANUAL
            isPlayNextItem -> SessionOrigin.PLAY_NEXT
            else -> null
        }

        clearActiveSession()
        pendingManualTrackId = null
        isCurrentlyPlaying = isPlaying

        if (trackId != null && origin != null) {
            activeTrackId = trackId
            activeOrigin = origin
            // Keep the item's Play Next token even when selected manually before its turn, so the
            // flag is always consumed once (on count or skip) and never triggers a second count.
            activePlayNextToken = if (isPlayNextItem) playNextToken?.takeIf { it.isNotBlank() } else null
            activeDurationMs = durationMs.coerceAtLeast(0L)
            if (isPlaying) {
                playingSinceMs = clockMs()
            }
        }
        return prevUnconsumedToken
    }

    /**
     * Updates the known duration for the currently active track (e.g., when ExoPlayer reaches
     * `STATE_READY` and exposes the exact duration).
     * Returns a [ManualPlayCountEvent] immediately if accumulated real playback time now meets
     * the refined threshold.
     */
    fun onDurationUpdated(durationMs: Long): ManualPlayCountEvent? {
        if (activeTrackId == null || durationMs <= 0L) return null
        activeDurationMs = durationMs
        return evaluateThresholdLocked(nowMs = clockMs())
    }

    /**
     * Updates whether user-defined repeat is armed (manual plays only).
     * Ignored when [fromUserUi] is `false` (e.g. notification button cycles).
     */
    fun onUserRepeatCountChanged(trackId: Long?, count: Int, fromUserUi: Boolean) {
        if (!fromUserUi) return
        val normalized = TrackRepeatController.normalize(count)
        val shouldArm = normalized == TrackRepeatController.INFINITE_COUNT ||
            normalized > TrackRepeatController.DEFAULT_COUNT
        if (shouldArm) {
            val matchesActiveManual = trackId != null &&
                activeTrackId == trackId &&
                activeOrigin == SessionOrigin.MANUAL
            val matchesPendingManual = trackId != null && pendingManualTrackId == trackId
            if (matchesActiveManual || matchesPendingManual) {
                isUserRepeatArmed = true
            }
        } else {
            isUserRepeatArmed = false
            inUserRepeatPlay = false
        }
    }

    /**
     * Called when playback state changes (`isPlaying == true` or `false`, including pauses and
     * buffering). Accumulates only real active playing time between playing intervals.
     *
     * Returns a [ManualPlayCountEvent] at most ONCE when the threshold is reached.
     */
    fun onPlayingStateChanged(
        trackId: Long?,
        isPlaying: Boolean,
        durationMs: Long = activeDurationMs,
        isPlayNextItem: Boolean = false,
        playNextToken: String? = null,
    ): ManualPlayCountEvent? {
        val nowMs = clockMs()

        // If the caller hasn't notified onActiveItemChanged yet (e.g., direct start), bind cleanly.
        if (trackId != null && activeTrackId == null && (pendingManualTrackId == trackId || isPlayNextItem)) {
            onActiveItemChanged(
                trackId = trackId,
                durationMs = durationMs,
                isPlayNextItem = isPlayNextItem,
                playNextToken = playNextToken,
                isPlaying = false,
            )
        } else if (trackId != null && pendingManualTrackId != null && pendingManualTrackId != trackId) {
            pendingManualTrackId = null
        }

        if (durationMs > 0L && activeTrackId == trackId) {
            activeDurationMs = durationMs
        }

        if (isPlaying) {
            isCurrentlyPlaying = true
            if (activeTrackId != null && activeTrackId == trackId && !hasCountedActiveSession && playingSinceMs == null) {
                playingSinceMs = nowMs
            }
            return evaluateThresholdLocked(nowMs)
        } else {
            val event = evaluateThresholdLocked(nowMs)
            playingSinceMs = null
            isCurrentlyPlaying = false
            return event
        }
    }

    /**
     * Convenience wrapper for callers that only track the current track's play state.
     */
    fun onPlaybackStarted(
        trackId: Long,
        durationMs: Long = 0L,
        isPlayNextItem: Boolean = false,
        playNextToken: String? = null,
    ): ManualPlayCountEvent? = onPlayingStateChanged(
        trackId = trackId,
        isPlaying = true,
        durationMs = durationMs,
        isPlayNextItem = isPlayNextItem,
        playNextToken = playNextToken,
    )

    /**
     * Called on seeks or position discontinuities. Flushes any real playing time elapsed *before*
     * the seek and resets the clock anchor so seeking forward never counts toward the threshold.
     */
    fun onPositionDiscontinuity(durationMs: Long = activeDurationMs): ManualPlayCountEvent? {
        val nowMs = clockMs()
        if (durationMs > 0L && activeTrackId != null) {
            activeDurationMs = durationMs
        }
        val event = evaluateThresholdLocked(nowMs)
        if (isCurrentlyPlaying && activeTrackId != null && !hasCountedActiveSession) {
            playingSinceMs = nowMs
        } else {
            playingSinceMs = null
        }
        return event
    }

    /**
     * Advances the active playing clock and emits a [ManualPlayCountEvent] if the real playback
     * threshold has been reached. Returns `null` if not yet eligible or already counted.
     */
    fun onAdvanceClock(durationMs: Long = activeDurationMs): ManualPlayCountEvent? {
        if (durationMs > 0L && activeTrackId != null) {
            activeDurationMs = durationMs
        }
        return evaluateThresholdLocked(clockMs())
    }

    /**
     * Returns the remaining milliseconds of real active playback required to reach the threshold,
     * or `null` when there is no uncounted eligible active session.
     */
    fun remainingThresholdMs(durationMs: Long = activeDurationMs): Long? {
        if (activeTrackId == null || hasCountedActiveSession) return null
        val effectiveDuration = if (durationMs > 0L) durationMs else activeDurationMs
        val thresholdMs = computeThresholdMs(effectiveDuration)
        val inFlightMs = playingSinceMs?.let { (clockMs() - it).coerceAtLeast(0L) } ?: 0L
        return (thresholdMs - (accumulatedPlayMs + inFlightMs)).coerceAtLeast(0L)
    }

    /**
     * Returns the unique Play Next token consumed when the previous active "Play next" item was
     * skipped/cancelled before counting (and clears the stored slot).
     */
    fun consumePendingUnconsumedPlayNextToken(): String? {
        val token = lastSkippedOrUnconsumedPlayNextToken
        lastSkippedOrUnconsumedPlayNextToken = null
        return token
    }

    /**
     * Called when playback transitions naturally (`REASON_REPEAT` or `REASON_AUTO`).
     *
     * First flushes any elapsed real playback time on [previousTrackId] so a track that genuinely
     * crossed its threshold right before ending is never missed. Returns a list of 0..2 events
     * (normally 0 or 1; could emit an uncounted initial play if duration was tiny and the timer
     * hadn't ticked yet).
     */
    fun onNaturalTransitionEvents(
        previousTrackId: Long?,
        newTrackId: Long?,
        isRepeatTransition: Boolean,
        remainingRepeatCountAfter: Int,
        blockedBySleepTimer: Boolean,
    ): List<ManualPlayCountEvent> {
        val activeId = activeTrackId
        if (previousTrackId == null || activeId == null || previousTrackId != activeId) {
            if (!isRepeatTransition || newTrackId != pendingManualTrackId) {
                captureUnconsumedActivePlayNextToken()
                clearActiveSession()
            }
            return emptyList()
        }

        val events = ArrayList<ManualPlayCountEvent>(2)
        // Flush any final active play duration before closing/repeating this track.
        evaluateThresholdLocked(clockMs())?.let { events.add(it) }
        playingSinceMs = null

        val isManualSession = activeOrigin == SessionOrigin.MANUAL
        if (isManualSession && inUserRepeatPlay && hasCountedActiveSession) {
            events.add(
                ManualPlayCountEvent(
                    trackId = activeId,
                    reason = ManualPlayCountEvent.Reason.COMPLETED_USER_REPEAT,
                ),
            )
        }

        if (blockedBySleepTimer) {
            captureUnconsumedActivePlayNextToken()
            clearActiveSession()
            return events
        }

        val normalizedRemaining = TrackRepeatController.normalize(remainingRepeatCountAfter)
        val willRepeatAgain = isManualSession &&
            hasCountedActiveSession &&
            isRepeatTransition &&
            newTrackId == activeId &&
            (isUserRepeatArmed || inUserRepeatPlay)

        if (willRepeatAgain) {
            inUserRepeatPlay = true
            if (normalizedRemaining == TrackRepeatController.DEFAULT_COUNT) {
                isUserRepeatArmed = false
            }
        } else {
            captureUnconsumedActivePlayNextToken()
            clearActiveSession()
        }
        return events
    }

    /**
     * Legacy single-event wrapper returning the first emitted event if any.
     */
    fun onNaturalTransition(
        previousTrackId: Long?,
        newTrackId: Long?,
        isRepeatTransition: Boolean,
        remainingRepeatCountAfter: Int,
        blockedBySleepTimer: Boolean,
    ): ManualPlayCountEvent? = onNaturalTransitionEvents(
        previousTrackId = previousTrackId,
        newTrackId = newTrackId,
        isRepeatTransition = isRepeatTransition,
        remainingRepeatCountAfter = remainingRepeatCountAfter,
        blockedBySleepTimer = blockedBySleepTimer,
    ).firstOrNull()

    /**
     * Called when playback reaches `STATE_ENDED` on the final track (no auto-next item).
     * Flushes any real playback time up to the end and counts a final user repeat if one was in
     * progress and actually finished.
     */
    fun onTrackEndedEvents(trackId: Long?): List<ManualPlayCountEvent> {
        val activeId = activeTrackId
        val events = ArrayList<ManualPlayCountEvent>(2)
        if (trackId != null && activeId == trackId) {
            evaluateThresholdLocked(clockMs())?.let { events.add(it) }
            if (activeOrigin == SessionOrigin.MANUAL && inUserRepeatPlay && hasCountedActiveSession) {
                events.add(
                    ManualPlayCountEvent(
                        trackId = activeId,
                        reason = ManualPlayCountEvent.Reason.COMPLETED_USER_REPEAT,
                    ),
                )
            }
        }
        captureUnconsumedActivePlayNextToken()
        clearAll()
        return events
    }

    fun onTrackEnded(trackId: Long?): ManualPlayCountEvent? = onTrackEndedEvents(trackId).firstOrNull()

    /**
     * Called on Next/Previous buttons, notification/headset/widget skip, queue removal of the
     * active track, playback error before threshold, or any non-manual track switch.
     * Discards accumulated progress and uncompleted repeats without counting.
     */
    fun onCancelledOrSkipped(): String? {
        captureUnconsumedActivePlayNextToken()
        clearAll()
        return consumePendingUnconsumedPlayNextToken()
    }

    private fun evaluateThresholdLocked(nowMs: Long): ManualPlayCountEvent? {
        val id = activeTrackId ?: return null
        val origin = activeOrigin ?: return null
        if (hasCountedActiveSession) return null
        val startedAt = playingSinceMs
        if (startedAt != null) {
            accumulatedPlayMs += (nowMs - startedAt).coerceAtLeast(0L)
            playingSinceMs = nowMs
        }
        val thresholdMs = computeThresholdMs(activeDurationMs)
        if (accumulatedPlayMs < thresholdMs) return null

        hasCountedActiveSession = true
        playingSinceMs = null
        return ManualPlayCountEvent(
            trackId = id,
            reason = when (origin) {
                SessionOrigin.MANUAL -> ManualPlayCountEvent.Reason.MANUAL_START
                SessionOrigin.PLAY_NEXT -> ManualPlayCountEvent.Reason.PLAY_NEXT
            },
            playNextToken = activePlayNextToken,
        )
    }

    private fun captureUnconsumedActivePlayNextToken() {
        val token = activePlayNextToken
        if (!hasCountedActiveSession && !token.isNullOrBlank()) {
            lastSkippedOrUnconsumedPlayNextToken = token
        }
    }

    private fun clearActiveSession() {
        activeTrackId = null
        activeOrigin = null
        activePlayNextToken = null
        activeDurationMs = 0L
        accumulatedPlayMs = 0L
        playingSinceMs = null
        hasCountedActiveSession = false
        isUserRepeatArmed = false
        inUserRepeatPlay = false
    }

    private fun clearAll() {
        pendingManualTrackId = null
        isCurrentlyPlaying = false
        clearActiveSession()
    }

    companion object {
        const val PLAY_COUNT_THRESHOLD_MS: Long = 30_000L

        /**
         * Returns `min(30s, duration / 2)` when [durationMs] is known and positive; otherwise
         * falls back to [PLAY_COUNT_THRESHOLD_MS] until duration is exposed by the player.
         */
        fun computeThresholdMs(durationMs: Long): Long = if (durationMs > 0L) {
            minOf(PLAY_COUNT_THRESHOLD_MS, durationMs / 2L).coerceAtLeast(1L)
        } else {
            PLAY_COUNT_THRESHOLD_MS
        }
    }
}
