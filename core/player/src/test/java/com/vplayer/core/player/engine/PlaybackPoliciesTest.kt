package com.vplayer.core.player.engine

import com.vplayer.core.player.model.RepeatModeState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaybackPoliciesTest {

    @Test
    fun `audio auto resume is disabled for both short and long tracks`() {
        assertEquals(0L, PlaybackResumePolicy.resolveStartPosition(durationMs = 210_000L, lastPlayedPositionMs = 60_000L))
        assertEquals(0L, PlaybackResumePolicy.resolveStartPosition(durationMs = 300_000L, lastPlayedPositionMs = 120_000L))
        assertEquals(0L, PlaybackResumePolicy.resolveStartPosition(durationMs = 600_000L, lastPlayedPositionMs = 125_000L))
    }

    @Test
    fun `manual bookmark resumes exact saved timestamp including inside final 30 seconds`() {
        val tenMinutes = 600_000L
        assertEquals(125_000L, PlaybackResumePolicy.resolveManualBookmarkStartPosition(tenMinutes, 125_000L))
        assertEquals(585_000L, PlaybackResumePolicy.resolveManualBookmarkStartPosition(tenMinutes, 585_000L))
        assertEquals(0L, PlaybackResumePolicy.resolveManualBookmarkStartPosition(tenMinutes, null))
        assertEquals(0L, PlaybackResumePolicy.resolveManualBookmarkStartPosition(tenMinutes, 0L))
        assertEquals(0L, PlaybackResumePolicy.resolveManualBookmarkStartPosition(tenMinutes, 600_000L))
    }

    @Test
    fun `video resume policy remains active and guards final 30 seconds`() {
        val tenMinutes = 600_000L
        assertEquals(125_000L, PlaybackResumePolicy.resolveVideoStartPosition(durationMs = tenMinutes, lastPlayedPositionMs = 125_000L))
        assertEquals(0L, PlaybackResumePolicy.resolveVideoStartPosition(durationMs = tenMinutes, lastPlayedPositionMs = 570_000L))
        assertEquals(569_000L, PlaybackResumePolicy.resolveVideoStartPosition(durationMs = tenMinutes, lastPlayedPositionMs = 569_000L))
    }

    @Test
    fun `persist position resets to zero inside final 30 seconds`() {
        assertEquals(0L, PlaybackResumePolicy.resolvePositionToPersist(durationMs = 200_000L, currentPositionMs = 175_000L))
        assertEquals(100_000L, PlaybackResumePolicy.resolvePositionToPersist(durationMs = 200_000L, currentPositionMs = 100_000L))
    }

    @Test
    fun `repeat mode OFF stops at last track and does not wrap`() {
        assertEquals(1, RepeatModeLogic.resolveIndexOnTrackEnded(0, queueSize = 3, RepeatModeState.OFF))
        assertNull(RepeatModeLogic.resolveIndexOnTrackEnded(2, queueSize = 3, RepeatModeState.OFF))
        assertNull(RepeatModeLogic.resolveIndexOnSkipNext(2, queueSize = 3, RepeatModeState.OFF))
    }

    @Test
    fun `repeat mode ALL wraps cleanly at queue boundaries`() {
        assertEquals(0, RepeatModeLogic.resolveIndexOnTrackEnded(2, queueSize = 3, RepeatModeState.ALL))
        assertEquals(0, RepeatModeLogic.resolveIndexOnSkipNext(2, queueSize = 3, RepeatModeState.ALL))
        assertEquals(2, RepeatModeLogic.resolveIndexOnSkipPrevious(0, queueSize = 3, positionMs = 1_000L, RepeatModeState.ALL))
    }

    @Test
    fun `repeat mode ONE repeats same track on end and moves normally on explicit skip`() {
        assertEquals(2, RepeatModeLogic.resolveIndexOnTrackEnded(2, queueSize = 3, RepeatModeState.ONE))
        assertEquals(1, RepeatModeLogic.resolveIndexOnSkipNext(0, queueSize = 3, RepeatModeState.ONE))
        assertNull(RepeatModeLogic.resolveIndexOnSkipNext(2, queueSize = 3, RepeatModeState.ONE))
    }

    @Test
    fun `skip previous after 3 seconds restarts current track`() {
        assertNull(RepeatModeLogic.resolveIndexOnSkipPrevious(2, queueSize = 3, positionMs = 4_500L, RepeatModeState.ALL))
        assertEquals(1, RepeatModeLogic.resolveIndexOnSkipPrevious(2, queueSize = 3, positionMs = 2_000L, RepeatModeState.OFF))
    }

    @Test
    fun `repeat mode cycles OFF to ALL to ONE to OFF`() {
        assertEquals(RepeatModeState.ALL, RepeatModeLogic.nextRepeatMode(RepeatModeState.OFF))
        assertEquals(RepeatModeState.ONE, RepeatModeLogic.nextRepeatMode(RepeatModeState.ALL))
        assertEquals(RepeatModeState.OFF, RepeatModeLogic.nextRepeatMode(RepeatModeState.ONE))
    }
}
