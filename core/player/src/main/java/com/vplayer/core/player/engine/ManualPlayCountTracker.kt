package com.vplayer.core.player.engine

import com.vplayer.core.data.model.PlaybackSource

/**
 * Result emitted by [ManualPlayCountTracker] when a manual play starts or a user-defined repeat
 * completes naturally.
 */
data class ManualPlayCountEvent(
    val trackId: Long,
    val reason: Reason,
) {
    enum class Reason {
        MANUAL_START,
        COMPLETED_USER_REPEAT,
    }
}

/**
 * Pure state machine governing `track_stats.manualPlayCount`.
 *
 * Rules:
 * - A manual play is ONLY an explicit user tap from [PlaybackSource.LIBRARY],
 *   [PlaybackSource.SEARCH], or [PlaybackSource.PLAYLIST].
 * - The initial manual play is recorded ONCE after playback actually starts (`onPlaybackStarted`),
 *   never before (so failed/cancelled starts record 0).
 * - User-defined repeat count: each repeat play that **actually completes** naturally increments
 *   the counter by 1. Cancelled or unplayed repeats are never counted.
 *   Example: manual click (initial play starts -> +1) + user picks 3 repeats (`count = 4` total)
 *   -> when all 3 repeats finish playing, total recorded = 4.
 * - Shuffle, auto-next, repeat all, Next/Previous buttons, notification controls, headset buttons,
 *   and widget commands never increment the counter.
 * - Never inferred from `onMediaItemTransition`; callers must pass [PlaybackSource] explicitly.
 */
class ManualPlayCountTracker {

    private var pendingManualTrackId: Long? = null
    private var activeManualTrackId: Long? = null
    private var isUserRepeatArmed: Boolean = false
    private var inUserRepeatPlay: Boolean = false

    /**
     * Records an explicit playback request with its [source].
     * Always clears any prior repeat/pending session so switching tracks never leaks counts.
     */
    fun onPlayRequested(trackId: Long, source: PlaybackSource) {
        pendingManualTrackId = if (source.isManualCountEligible) trackId else null
        activeManualTrackId = null
        isUserRepeatArmed = false
        inUserRepeatPlay = false
    }

    /**
     * Updates whether user-defined repeat is armed.
     * Ignored when [fromUserUi] is `false` (e.g. notification button cycles).
     */
    fun onUserRepeatCountChanged(trackId: Long?, count: Int, fromUserUi: Boolean) {
        if (!fromUserUi) return
        val normalized = TrackRepeatController.normalize(count)
        val shouldArm = normalized == TrackRepeatController.INFINITE_COUNT ||
            normalized > TrackRepeatController.DEFAULT_COUNT
        if (shouldArm) {
            if (trackId != null && (activeManualTrackId == trackId || pendingManualTrackId == trackId)) {
                isUserRepeatArmed = true
            }
        } else {
            isUserRepeatArmed = false
            // If user cancelled remaining repeats before the current repeat completed, clear flag.
            inUserRepeatPlay = false
        }
    }

    /**
     * Called when playback actually starts (`isPlaying == true`) for [trackId].
     * Returns a [ManualPlayCountEvent] at most ONCE for a pending eligible manual start.
     */
    fun onPlaybackStarted(trackId: Long): ManualPlayCountEvent? {
        val pending = pendingManualTrackId ?: return null
        if (pending != trackId) {
            pendingManualTrackId = null
            return null
        }
        pendingManualTrackId = null
        activeManualTrackId = trackId
        return ManualPlayCountEvent(
            trackId = trackId,
            reason = ManualPlayCountEvent.Reason.MANUAL_START,
        )
    }

    /**
     * Called when playback transitions naturally (`REASON_REPEAT` or `REASON_AUTO`).
     *
     * @param previousTrackId track that just finished playing.
     * @param newTrackId track now loaded (same as [previousTrackId] on repeat).
     * @param isRepeatTransition true for `MEDIA_ITEM_TRANSITION_REASON_REPEAT`.
     * @param remainingRepeatCountAfter `TrackRepeatController.count` AFTER `onTrackCompletedNaturally()`.
     * @param blockedBySleepTimer true if the sleep timer stopped playback from continuing.
     */
    fun onNaturalTransition(
        previousTrackId: Long?,
        newTrackId: Long?,
        isRepeatTransition: Boolean,
        remainingRepeatCountAfter: Int,
        blockedBySleepTimer: Boolean,
    ): ManualPlayCountEvent? {
        val activeId = activeManualTrackId
        if (previousTrackId == null || activeId == null || previousTrackId != activeId) {
            // Unrelated auto-next / repeat-all transition.
            if (!isRepeatTransition || newTrackId != pendingManualTrackId) {
                activeManualTrackId = null
                isUserRepeatArmed = false
                inUserRepeatPlay = false
            }
            return null
        }

        val event = if (inUserRepeatPlay) {
            ManualPlayCountEvent(
                trackId = activeId,
                reason = ManualPlayCountEvent.Reason.COMPLETED_USER_REPEAT,
            )
        } else {
            null
        }

        if (blockedBySleepTimer) {
            clearAll()
            return event
        }

        val normalizedRemaining = TrackRepeatController.normalize(remainingRepeatCountAfter)
        val willRepeatAgain = isRepeatTransition &&
            newTrackId == activeId &&
            (isUserRepeatArmed || inUserRepeatPlay)

        when {
            willRepeatAgain -> {
                inUserRepeatPlay = true
                // When remaining reaches 1 (final repeat play now starting), disarm so after this
                // final repeat completes naturally (REASON_AUTO), it counts once and stops.
                if (normalizedRemaining == TrackRepeatController.DEFAULT_COUNT) {
                    isUserRepeatArmed = false
                }
            }

            else -> {
                activeManualTrackId = null
                isUserRepeatArmed = false
                inUserRepeatPlay = false
            }
        }
        return event
    }

    /**
     * Called when playback reaches `STATE_ENDED` on the final track (no auto-next item).
     * Counts a final user repeat if one was in progress and actually finished.
     */
    fun onTrackEnded(trackId: Long?): ManualPlayCountEvent? {
        val activeId = activeManualTrackId
        val event = if (trackId != null && activeId == trackId && inUserRepeatPlay) {
            ManualPlayCountEvent(
                trackId = activeId,
                reason = ManualPlayCountEvent.Reason.COMPLETED_USER_REPEAT,
            )
        } else {
            null
        }
        clearAll()
        return event
    }

    /**
     * Called on Next/Previous buttons, notification/headset/widget skip, playback error before
     * start, or any non-manual track switch. Discards pending starts and uncompleted repeats.
     */
    fun onCancelledOrSkipped() {
        clearAll()
    }

    private fun clearAll() {
        pendingManualTrackId = null
        activeManualTrackId = null
        isUserRepeatArmed = false
        inUserRepeatPlay = false
    }
}
