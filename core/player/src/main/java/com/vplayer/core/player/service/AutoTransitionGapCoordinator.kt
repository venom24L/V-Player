package com.vplayer.core.player.service

import androidx.media3.common.Player

/**
 * Coordinates the 400ms silent gap on automatic track transitions (`AUTO` / `REPEAT`)
 * without letting ExoPlayer's own asynchronously queued `onPlayWhenReadyChanged` or
 * `onPositionDiscontinuity(SEEK)` callbacks cancel the resume timer.
 */
internal class AutoTransitionGapCoordinator(
    private val defaultGapMs: Long = PlaybackService.AUTO_TRANSITION_GAP_MS,
) {
    var isActive: Boolean = false
        private set

    private var pendingSelfPauses: Int = 0
    private var pendingSelfSeeks: Int = 0

    fun shouldApply(
        reason: Int,
        blockedBySleepTimer: Boolean,
        playWhenReady: Boolean,
        isMutatingQueueInPlace: Boolean,
        gapMs: Long = defaultGapMs,
    ): Boolean {
        if (gapMs <= 0L || blockedBySleepTimer || !playWhenReady || isMutatingQueueInPlace) {
            return false
        }
        return reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO ||
            reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT
    }

    fun beginGap(willPause: Boolean, willSeek: Boolean) {
        isActive = true
        pendingSelfPauses = if (willPause) 1 else 0
        pendingSelfSeeks = if (willSeek) 1 else 0
    }

    /**
     * Marks an internal programmatic seek (such as auto-resume on a long track)
     * so it does not cancel an active auto-transition gap.
     */
    fun registerExpectedSeek() {
        if (isActive) {
            pendingSelfSeeks++
        }
    }

    /**
     * Returns `true` when the active gap should be cancelled by this `onPlayWhenReadyChanged` event.
     */
    fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int): Boolean {
        if (!isActive) return false
        if (!playWhenReady &&
            reason == Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST &&
            pendingSelfPauses > 0
        ) {
            pendingSelfPauses--
            return false
        }
        cancel()
        return true
    }

    /**
     * Returns `true` when the active gap should be cancelled by this seek discontinuity.
     */
    fun onSeekDiscontinuity(): Boolean {
        if (!isActive) return false
        if (pendingSelfSeeks > 0) {
            pendingSelfSeeks--
            return false
        }
        cancel()
        return true
    }

    /**
     * Marks the gap complete if it is still active and returns `true` when playback should resume.
     */
    fun completeGap(): Boolean {
        if (!isActive) return false
        isActive = false
        pendingSelfPauses = 0
        pendingSelfSeeks = 0
        return true
    }

    fun cancel() {
        isActive = false
        pendingSelfPauses = 0
        pendingSelfSeeks = 0
    }
}
