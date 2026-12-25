package com.vplayer.core.player.service

import androidx.media3.common.Player
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoTransitionGapPolicyTest {

    @Test
    fun `applies 400ms gap strictly on automatic advance and repeat while playing`() {
        assertTrue(
            PlaybackService.shouldApplyAutoTransitionGap(
                reason = Player.MEDIA_ITEM_TRANSITION_REASON_AUTO,
                blockedBySleepTimer = false,
                playWhenReady = true,
                isMutatingQueueInPlace = false,
            ),
        )
        assertTrue(
            PlaybackService.shouldApplyAutoTransitionGap(
                reason = Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT,
                blockedBySleepTimer = false,
                playWhenReady = true,
                isMutatingQueueInPlace = false,
            ),
        )
    }

    @Test
    fun `skips gap for manual seek, playlist changes, sleep timer, paused state, and queue mutations`() {
        assertFalse(
            PlaybackService.shouldApplyAutoTransitionGap(
                reason = Player.MEDIA_ITEM_TRANSITION_REASON_SEEK,
                blockedBySleepTimer = false,
                playWhenReady = true,
                isMutatingQueueInPlace = false,
            ),
        )
        assertFalse(
            PlaybackService.shouldApplyAutoTransitionGap(
                reason = Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED,
                blockedBySleepTimer = false,
                playWhenReady = true,
                isMutatingQueueInPlace = false,
            ),
        )
        assertFalse(
            PlaybackService.shouldApplyAutoTransitionGap(
                reason = Player.MEDIA_ITEM_TRANSITION_REASON_AUTO,
                blockedBySleepTimer = true,
                playWhenReady = true,
                isMutatingQueueInPlace = false,
            ),
        )
        assertFalse(
            PlaybackService.shouldApplyAutoTransitionGap(
                reason = Player.MEDIA_ITEM_TRANSITION_REASON_AUTO,
                blockedBySleepTimer = false,
                playWhenReady = false,
                isMutatingQueueInPlace = false,
            ),
        )
        assertFalse(
            PlaybackService.shouldApplyAutoTransitionGap(
                reason = Player.MEDIA_ITEM_TRANSITION_REASON_AUTO,
                blockedBySleepTimer = false,
                playWhenReady = true,
                isMutatingQueueInPlace = true,
            ),
        )
        assertFalse(
            PlaybackService.shouldApplyAutoTransitionGap(
                reason = Player.MEDIA_ITEM_TRANSITION_REASON_AUTO,
                blockedBySleepTimer = false,
                playWhenReady = true,
                isMutatingQueueInPlace = false,
                gapMs = 0L,
            ),
        )
    }

    @Test
    fun `gap constant is exactly 400ms`() {
        assertTrue(PlaybackService.AUTO_TRANSITION_GAP_MS == 400L)
    }

    @Test
    fun `queued self-pause and self-seek callbacks do not cancel auto-play resume`() {
        val coordinator = AutoTransitionGapCoordinator()
        coordinator.beginGap(willPause = true, willSeek = true)

        // ExoPlayer dispatches its own pause & seek callbacks asynchronously after onMediaItemTransition.
        assertFalse(
            coordinator.onPlayWhenReadyChanged(
                playWhenReady = false,
                reason = Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST,
            ),
        )
        assertFalse(coordinator.onSeekDiscontinuity())
        assertTrue(coordinator.isActive)

        // Auto-resume on a long track registers its programmatic seek before calling seekTo.
        coordinator.registerExpectedSeek()
        assertFalse(coordinator.onSeekDiscontinuity())
        assertTrue(coordinator.isActive)

        // After 400ms delay completes, playback must resume cleanly.
        assertTrue(coordinator.completeGap())
        assertFalse(coordinator.isActive)
    }

    @Test
    fun `external pause, audio focus loss, user play, and user seek cancel the gap`() {
        val focusLoss = AutoTransitionGapCoordinator()
        focusLoss.beginGap(willPause = true, willSeek = false)
        assertTrue(
            focusLoss.onPlayWhenReadyChanged(
                playWhenReady = false,
                reason = Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS,
            ),
        )
        assertFalse(focusLoss.completeGap())

        val userResume = AutoTransitionGapCoordinator()
        userResume.beginGap(willPause = true, willSeek = false)
        assertFalse(
            userResume.onPlayWhenReadyChanged(
                playWhenReady = false,
                reason = Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST,
            ),
        )
        assertTrue(
            userResume.onPlayWhenReadyChanged(
                playWhenReady = true,
                reason = Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST,
            ),
        )
        assertFalse(userResume.completeGap())

        val userSeek = AutoTransitionGapCoordinator()
        userSeek.beginGap(willPause = true, willSeek = false)
        assertTrue(userSeek.onSeekDiscontinuity())
        assertFalse(userSeek.completeGap())

        val secondUserPause = AutoTransitionGapCoordinator()
        secondUserPause.beginGap(willPause = true, willSeek = false)
        assertFalse(
            secondUserPause.onPlayWhenReadyChanged(
                playWhenReady = false,
                reason = Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST,
            ),
        )
        assertTrue(
            secondUserPause.onPlayWhenReadyChanged(
                playWhenReady = false,
                reason = Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST,
            ),
        )
        assertFalse(secondUserPause.completeGap())
    }
}
