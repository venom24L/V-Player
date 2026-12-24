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
}
