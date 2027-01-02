package com.vplayer.core.player.engine

import com.vplayer.core.data.model.PlaybackSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ManualPlayCountTrackerTest {

    private class FakeClock(var nowMs: Long = 1_000L) {
        fun advance(ms: Long) {
            nowMs += ms
        }
    }

    @Test
    fun `threshold is min of 30 seconds or half duration`() {
        assertEquals(10_000L, ManualPlayCountTracker.computeThresholdMs(20_000L))
        assertEquals(30_000L, ManualPlayCountTracker.computeThresholdMs(60_000L))
        assertEquals(30_000L, ManualPlayCountTracker.computeThresholdMs(240_000L))
        assertEquals(500L, ManualPlayCountTracker.computeThresholdMs(1_000L))
        assertEquals(30_000L, ManualPlayCountTracker.computeThresholdMs(0L))
    }

    @Test
    fun `manual click from library search playlist or queue increments exactly once after threshold`() {
        listOf(
            PlaybackSource.LIBRARY,
            PlaybackSource.SEARCH,
            PlaybackSource.PLAYLIST,
            PlaybackSource.QUEUE,
        ).forEach { source ->
            val clock = FakeClock()
            val tracker = ManualPlayCountTracker(clockMs = { clock.nowMs })
            tracker.onPlayRequested(trackId = 10L, source = source)
            tracker.onActiveItemChanged(
                trackId = 10L,
                durationMs = 180_000L,
                isPlayNextItem = false,
                isPlaying = false,
            )

            // Does NOT count immediately on start.
            assertNull(tracker.onPlaybackStarted(trackId = 10L, durationMs = 180_000L))

            clock.advance(29_999L)
            assertNull(tracker.onAdvanceClock(durationMs = 180_000L))
            assertEquals(1L, tracker.remainingThresholdMs(durationMs = 180_000L))

            clock.advance(1L)
            val event = tracker.onAdvanceClock(durationMs = 180_000L)
            assertNotNull("Expected threshold event for $source", event)
            assertEquals(10L, event?.trackId)
            assertEquals(ManualPlayCountEvent.Reason.MANUAL_START, event?.reason)

            // Pause/resume or further playing must NOT increment again.
            clock.advance(60_000L)
            assertNull(tracker.onPlayingStateChanged(trackId = 10L, isPlaying = false))
            assertNull(tracker.onPlayingStateChanged(trackId = 10L, isPlaying = true))
            clock.advance(60_000L)
            assertNull(tracker.onAdvanceClock())
        }
    }

    @Test
    fun `short track counts at half its duration`() {
        val clock = FakeClock()
        val tracker = ManualPlayCountTracker(clockMs = { clock.nowMs })
        tracker.onPlayRequested(trackId = 77L, source = PlaybackSource.LIBRARY)
        tracker.onActiveItemChanged(trackId = 77L, durationMs = 20_000L, isPlayNextItem = false, isPlaying = true)

        clock.advance(9_500L)
        assertNull(tracker.onAdvanceClock())

        clock.advance(500L)
        val event = tracker.onAdvanceClock()
        assertNotNull(event)
        assertEquals(77L, event?.trackId)
    }

    @Test
    fun `pauses buffering and seeking forward do not count toward threshold`() {
        val clock = FakeClock()
        val tracker = ManualPlayCountTracker(clockMs = { clock.nowMs })
        tracker.onPlayRequested(trackId = 12L, source = PlaybackSource.LIBRARY)
        tracker.onActiveItemChanged(trackId = 12L, durationMs = 240_000L, isPlayNextItem = false, isPlaying = true)

        // Play for 10s
        clock.advance(10_000L)
        assertNull(tracker.onAdvanceClock())

        // Pause for 40s -> must NOT count
        assertNull(tracker.onPlayingStateChanged(trackId = 12L, isPlaying = false))
        clock.advance(40_000L)
        assertNull(tracker.onAdvanceClock())

        // Resume and play 5s (total = 15s)
        assertNull(tracker.onPlayingStateChanged(trackId = 12L, isPlaying = true))
        clock.advance(5_000L)
        assertNull(tracker.onAdvanceClock())

        // Seek forward (media position jumps, wall clock barely moves)
        assertNull(tracker.onPositionDiscontinuity(durationMs = 240_000L))
        assertEquals(15_000L, tracker.remainingThresholdMs(durationMs = 240_000L))

        // Buffering for 25s (isPlaying = false) -> must NOT count
        assertNull(tracker.onPlayingStateChanged(trackId = 12L, isPlaying = false))
        clock.advance(25_000L)
        assertNull(tracker.onAdvanceClock())

        // Resume for 14s (total = 29s) -> still not enough
        assertNull(tracker.onPlayingStateChanged(trackId = 12L, isPlaying = true))
        clock.advance(14_000L)
        assertNull(tracker.onAdvanceClock())

        // Final 1s (total = 30s) -> counts!
        clock.advance(1_000L)
        val event = tracker.onAdvanceClock()
        assertNotNull(event)
        assertEquals(12L, event?.trackId)
    }

    @Test
    fun `play next item counts once after threshold and following auto track does not count`() {
        val clock = FakeClock()
        val tracker = ManualPlayCountTracker(clockMs = { clock.nowMs })

        // Track 1 is playing automatically (not eligible)
        tracker.onActiveItemChanged(trackId = 1L, durationMs = 180_000L, isPlayNextItem = false, isPlaying = true)
        clock.advance(60_000L)
        assertNull(tracker.onAdvanceClock())

        // Track 2 was added with "Play next" (has token) and starts playing
        tracker.onActiveItemChanged(
            trackId = 2L,
            durationMs = 180_000L,
            isPlayNextItem = true,
            playNextToken = "tok_2",
            isPlaying = true,
        )
        // Not counted immediately when starting (or when added)
        assertNull(tracker.onAdvanceClock())
        clock.advance(29_000L)
        assertNull(tracker.onAdvanceClock())

        // Crosses 30s threshold -> counts ONCE with PLAY_NEXT reason
        clock.advance(1_000L)
        val event = tracker.onAdvanceClock()
        assertNotNull(event)
        assertEquals(2L, event?.trackId)
        assertEquals(ManualPlayCountEvent.Reason.PLAY_NEXT, event?.reason)

        // Playing further does NOT double-count
        clock.advance(60_000L)
        assertNull(tracker.onAdvanceClock())

        // Repeat of same Play Next track must NOT count a second time (each action counts at most once)
        val repeatEvents = tracker.onNaturalTransitionEvents(
            previousTrackId = 2L,
            newTrackId = 2L,
            isRepeatTransition = true,
            remainingRepeatCountAfter = 2,
            blockedBySleepTimer = false,
        )
        assertTrue(repeatEvents.isEmpty())

        // Track 3 follows automatically (no Play Next flag) -> must NOT count
        tracker.onActiveItemChanged(trackId = 3L, durationMs = 180_000L, isPlayNextItem = false, isPlaying = true)
        clock.advance(60_000L)
        assertNull(tracker.onAdvanceClock())
    }

    @Test
    fun `skipping play next item before threshold discards progress and returns token`() {
        val clock = FakeClock()
        val tracker = ManualPlayCountTracker(clockMs = { clock.nowMs })

        tracker.onActiveItemChanged(
            trackId = 22L,
            durationMs = 180_000L,
            isPlayNextItem = true,
            playNextToken = "tok_22",
            isPlaying = true,
        )
        clock.advance(12_000L)
        assertNull(tracker.onAdvanceClock())

        // Skipped at 12s -> not counted, token returned so it can be cleared
        val clearedToken = tracker.onCancelledOrSkipped()
        assertEquals("tok_22", clearedToken)
        clock.advance(60_000L)
        assertNull(tracker.onAdvanceClock())
    }

    @Test
    fun `skipping manual track before threshold does not count`() {
        val clock = FakeClock()
        val tracker = ManualPlayCountTracker(clockMs = { clock.nowMs })
        tracker.onPlayRequested(trackId = 33L, source = PlaybackSource.SEARCH)
        tracker.onActiveItemChanged(trackId = 33L, durationMs = 180_000L, isPlayNextItem = false, isPlaying = true)

        clock.advance(15_000L)
        assertNull(tracker.onAdvanceClock())
        tracker.onCancelledOrSkipped()
        assertNull(tracker.onNaturalTransition(33L, 34L, false, 1, false))
        clock.advance(60_000L)
        assertNull(tracker.onAdvanceClock())
    }

    @Test
    fun `shuffle auto-next repeat-all next previous notification headset widget and play-all do not increment`() {
        val nonEligible = listOf(
            PlaybackSource.SHUFFLE,
            PlaybackSource.AUTO_NEXT,
            PlaybackSource.REPEAT_ALL,
            PlaybackSource.NEXT_BUTTON,
            PlaybackSource.PREVIOUS_BUTTON,
            PlaybackSource.NOTIFICATION,
            PlaybackSource.HEADSET,
            PlaybackSource.WIDGET,
            PlaybackSource.PLAY_ALL,
            PlaybackSource.RESTORE,
            PlaybackSource.UNKNOWN,
        )

        val clock = FakeClock()
        val tracker = ManualPlayCountTracker(clockMs = { clock.nowMs })
        for (source in nonEligible) {
            tracker.onPlayRequested(trackId = 20L, source = source)
            tracker.onActiveItemChanged(trackId = 20L, durationMs = 180_000L, isPlayNextItem = false, isPlaying = true)
            clock.advance(60_000L)
            assertNull("Expected no count for $source", tracker.onAdvanceClock())
            assertNull(
                "Expected no count on natural transition for $source",
                tracker.onNaturalTransition(
                    previousTrackId = 20L,
                    newTrackId = 21L,
                    isRepeatTransition = false,
                    remainingRepeatCountAfter = 1,
                    blockedBySleepTimer = false,
                ),
            )
        }
    }

    @Test
    fun `manual play plus three user repeats gives total count of 4 when repeats occur`() {
        val clock = FakeClock()
        val tracker = ManualPlayCountTracker(clockMs = { clock.nowMs })
        val repeatController = TrackRepeatController()
        var count = 0

        // Initial manual click -> reaches 30s threshold (+1)
        tracker.onPlayRequested(trackId = 42L, source = PlaybackSource.LIBRARY)
        tracker.onActiveItemChanged(trackId = 42L, durationMs = 180_000L, isPlayNextItem = false, isPlaying = true)
        clock.advance(30_000L)
        if (tracker.onAdvanceClock() != null) count++
        assertEquals(1, count)

        // User chooses 3 repeats in addition to the initial play (4 total plays).
        // Must NOT count in advance when repeat count is set!
        val totalPlays = repeatController.setCount(4)
        tracker.onUserRepeatCountChanged(trackId = 42L, count = totalPlays, fromUserUi = true)
        assertEquals(1, count)

        // Play #1 ends -> Repeat #1 occurs (+1 = 2).
        val remAfterPlay1 = repeatController.onTrackCompletedNaturally()
        assertEquals(3, remAfterPlay1)
        if (tracker.onNaturalTransition(42L, 42L, true, remAfterPlay1, false) != null) count++
        assertEquals(2, count)

        // Repeat #1 ends -> Repeat #2 occurs (+1 = 3).
        val remAfterRep1 = repeatController.onTrackCompletedNaturally()
        assertEquals(2, remAfterRep1)
        if (tracker.onNaturalTransition(42L, 42L, true, remAfterRep1, false) != null) count++
        assertEquals(3, count)

        // Repeat #2 ends -> final Repeat #3 occurs (+1 = 4).
        val remAfterRep2 = repeatController.onTrackCompletedNaturally()
        assertEquals(1, remAfterRep2)
        if (tracker.onNaturalTransition(42L, 42L, true, remAfterRep2, false) != null) count++
        assertEquals(4, count)

        // Repeat #3 ends naturally and auto-advances to track 43 -> must NOT double-count.
        val remAfterRep3 = repeatController.onTrackCompletedNaturally()
        assertEquals(1, remAfterRep3)
        assertNull(tracker.onNaturalTransition(42L, 43L, false, remAfterRep3, false))
        assertEquals(4, count)

        // Auto-next track 43 begins playing -> must NOT increment.
        tracker.onActiveItemChanged(trackId = 43L, durationMs = 180_000L, isPlayNextItem = false, isPlaying = true)
        clock.advance(60_000L)
        assertNull(tracker.onAdvanceClock())
        assertEquals(4, count)
    }

    @Test
    fun `cancelled or skipped repeats are not counted`() {
        val clock = FakeClock()
        val tracker = ManualPlayCountTracker(clockMs = { clock.nowMs })
        val repeatController = TrackRepeatController()
        var count = 0

        tracker.onPlayRequested(trackId = 55L, source = PlaybackSource.SEARCH)
        tracker.onActiveItemChanged(trackId = 55L, durationMs = 180_000L, isPlayNextItem = false, isPlaying = true)
        clock.advance(30_000L)
        if (tracker.onAdvanceClock() != null) count++

        repeatController.setCount(4)
        tracker.onUserRepeatCountChanged(trackId = 55L, count = 4, fromUserUi = true)
        assertEquals(1, count)

        // Repeat #1 actually occurs -> counted once (+1 = 2).
        val rem = repeatController.onTrackCompletedNaturally()
        if (tracker.onNaturalTransition(55L, 55L, true, rem, false) != null) count++
        assertEquals(2, count)

        // User skips before Repeat #2 and Repeat #3 occur -> remaining repeats are NOT counted.
        tracker.onCancelledOrSkipped()
        assertNull(tracker.onNaturalTransition(55L, 56L, false, 1, false))
        assertNull(tracker.onPlaybackStarted(trackId = 56L))
        assertEquals(2, count)
    }

    @Test
    fun `single track queue ending on STATE_ENDED does not double count final repeat`() {
        val clock = FakeClock()
        val tracker = ManualPlayCountTracker(clockMs = { clock.nowMs })
        val repeatController = TrackRepeatController()
        var count = 0

        tracker.onPlayRequested(trackId = 7L, source = PlaybackSource.PLAYLIST)
        tracker.onActiveItemChanged(trackId = 7L, durationMs = 180_000L, isPlayNextItem = false, isPlaying = true)
        clock.advance(30_000L)
        if (tracker.onAdvanceClock() != null) count++

        repeatController.setCount(4)
        tracker.onUserRepeatCountChanged(7L, 4, fromUserUi = true)

        repeat(3) {
            val rem = repeatController.onTrackCompletedNaturally()
            if (tracker.onNaturalTransition(7L, 7L, true, rem, false) != null) count++
        }
        assertEquals(4, count)

        assertNull(tracker.onTrackEnded(7L))
        assertEquals(4, count)
    }

    @Test
    fun `repeat count 2 increments by 2 once from play and once when repeat occurs without double count`() {
        val clock = FakeClock()
        val tracker = ManualPlayCountTracker(clockMs = { clock.nowMs })
        val repeatController = TrackRepeatController()
        var count = 0

        tracker.onPlayRequested(trackId = 101L, source = PlaybackSource.LIBRARY)
        tracker.onActiveItemChanged(trackId = 101L, durationMs = 120_000L, isPlayNextItem = false, isPlaying = true)
        clock.advance(30_000L)
        if (tracker.onAdvanceClock() != null) count++
        assertEquals(1, count)

        // Setting repeat to 2 must NOT count in advance.
        val configured = repeatController.setCount(2)
        tracker.onUserRepeatCountChanged(101L, configured, fromUserUi = true)
        assertEquals(1, count)

        // Pause/resume and manual seek to 0 must NOT count as repeat.
        assertNull(tracker.onPlayingStateChanged(101L, isPlaying = false))
        assertNull(tracker.onPlayingStateChanged(101L, isPlaying = true))
        assertNull(tracker.onPositionDiscontinuity(durationMs = 120_000L))
        assertEquals(1, count)

        // Actual repeat transition occurs -> +1 (total 2).
        val remaining = repeatController.onTrackCompletedNaturally()
        assertEquals(1, remaining)
        val repeatEvent = tracker.onNaturalTransition(101L, 101L, true, remaining, false)
        assertNotNull(repeatEvent)
        assertEquals(ManualPlayCountEvent.Reason.COMPLETED_USER_REPEAT, repeatEvent?.reason)
        count++
        assertEquals(2, count)

        // Duplicate transition callback after remaining dropped to 1 must NOT double-count.
        assertNull(tracker.onNaturalTransition(101L, 101L, true, remaining, false))
        assertNull(tracker.onNaturalTransition(101L, 102L, false, remaining, false))
        assertNull(tracker.onTrackEnded(101L))
        assertEquals(2, count)
    }

    @Test
    fun `infinite repeat counts every repeat cycle when it occurs`() {
        val clock = FakeClock()
        val tracker = ManualPlayCountTracker(clockMs = { clock.nowMs })
        val repeatController = TrackRepeatController()
        var count = 0

        tracker.onPlayRequested(trackId = 202L, source = PlaybackSource.LIBRARY)
        tracker.onActiveItemChanged(trackId = 202L, durationMs = 120_000L, isPlayNextItem = false, isPlaying = true)
        clock.advance(30_000L)
        if (tracker.onAdvanceClock() != null) count++
        assertEquals(1, count)

        val inf = repeatController.setCount(TrackRepeatController.INFINITE_COUNT)
        tracker.onUserRepeatCountChanged(202L, inf, fromUserUi = true)
        assertEquals(1, count)

        repeat(5) { cycle ->
            val rem = repeatController.onTrackCompletedNaturally()
            assertEquals(TrackRepeatController.INFINITE_COUNT, rem)
            val event = tracker.onNaturalTransition(202L, 202L, true, rem, false)
            assertNotNull("Expected repeat event for cycle ${cycle + 1}", event)
            count++
        }
        assertEquals(6, count)
    }

    @Test
    fun `user armed repeat on auto started track counts each repeat cycle once`() {
        val clock = FakeClock()
        val tracker = ManualPlayCountTracker(clockMs = { clock.nowMs })
        val repeatController = TrackRepeatController()

        tracker.onActiveItemChanged(trackId = 303L, durationMs = 120_000L, isPlayNextItem = false, isPlaying = true)
        clock.advance(30_000L)
        assertNull(tracker.onAdvanceClock())

        repeatController.setCount(2)
        tracker.onUserRepeatCountChanged(303L, 2, fromUserUi = true)

        val rem = repeatController.onTrackCompletedNaturally()
        val event = tracker.onNaturalTransition(303L, 303L, true, rem, false)
        assertNotNull(event)
        assertEquals(303L, event?.trackId)
        assertEquals(ManualPlayCountEvent.Reason.COMPLETED_USER_REPEAT, event?.reason)
        assertNull(tracker.onNaturalTransition(303L, 304L, false, rem, false))
    }

    @Test
    fun `failed start before playback never increments`() {
        val clock = FakeClock()
        val tracker = ManualPlayCountTracker(clockMs = { clock.nowMs })
        tracker.onPlayRequested(trackId = 99L, source = PlaybackSource.LIBRARY)
        tracker.onCancelledOrSkipped()
        clock.advance(60_000L)
        assertNull(tracker.onPlaybackStarted(trackId = 99L, durationMs = 180_000L))
    }

    @Test
    fun `notification repeat change does not arm manual repeat counting`() {
        val clock = FakeClock()
        val tracker = ManualPlayCountTracker(clockMs = { clock.nowMs })
        tracker.onPlayRequested(trackId = 11L, source = PlaybackSource.LIBRARY)
        tracker.onActiveItemChanged(trackId = 11L, durationMs = 180_000L, isPlayNextItem = false, isPlaying = true)
        clock.advance(30_000L)
        assertNotNull(tracker.onAdvanceClock())

        tracker.onUserRepeatCountChanged(trackId = 11L, count = 4, fromUserUi = false)
        assertNull(tracker.onNaturalTransition(11L, 11L, true, 3, false))
        assertNull(tracker.onNaturalTransition(11L, 11L, true, 2, false))
    }

    @Test
    fun `short track completed naturally without prior timer tick still counts`() {
        val clock = FakeClock()
        val tracker = ManualPlayCountTracker(clockMs = { clock.nowMs })
        tracker.onActiveItemChanged(
            trackId = 88L,
            durationMs = 4_000L,
            isPlayNextItem = true,
            playNextToken = "tok_88",
            isPlaying = true,
        )
        clock.advance(4_000L)

        val events = tracker.onTrackEndedEvents(88L)
        assertEquals(1, events.size)
        assertEquals(88L, events[0].trackId)
        assertEquals(ManualPlayCountEvent.Reason.PLAY_NEXT, events[0].reason)
    }

    @Test
    fun `duration update lowers threshold and immediately counts if already past half duration`() {
        val clock = FakeClock()
        val tracker = ManualPlayCountTracker(clockMs = { clock.nowMs })
        tracker.onActiveItemChanged(
            trackId = 66L,
            durationMs = 0L, // unknown initially -> 30s fallback
            isPlayNextItem = true,
            playNextToken = "tok_66",
            isPlaying = true,
        )
        clock.advance(10_000L)
        assertNull(tracker.onAdvanceClock())

        // Player reveals actual duration is 16s -> threshold becomes 8s (already played 10s!)
        val event = tracker.onDurationUpdated(16_000L)
        assertNotNull(event)
        assertEquals(66L, event?.trackId)
        assertEquals(ManualPlayCountEvent.Reason.PLAY_NEXT, event?.reason)
        assertEquals("tok_66", event?.playNextToken)
    }

    @Test
    fun `natural transition from Play Next B to automatic C emits B token and never counts C`() {
        val clock = FakeClock()
        val tracker = ManualPlayCountTracker(clockMs = { clock.nowMs })

        // A started manually
        tracker.onPlayRequested(trackId = 1L, source = PlaybackSource.LIBRARY)
        assertTrue(tracker.hasPendingManualRequestFor(1L))
        tracker.onActiveItemChanged(trackId = 1L, durationMs = 180_000L, isPlayNextItem = false, isPlaying = true)
        assertEquals(false, tracker.hasPendingManualRequestFor(1L))
        clock.advance(30_000L)
        val eventA = tracker.onAdvanceClock()
        assertEquals(1L, eventA?.trackId)
        assertEquals(ManualPlayCountEvent.Reason.MANUAL_START, eventA?.reason)
        assertNull(eventA?.playNextToken)

        // Transition naturally to B (Play Next with token)
        assertTrue(tracker.onNaturalTransitionEvents(1L, 2L, false, 0, false).isEmpty())
        tracker.onActiveItemChanged(
            trackId = 2L,
            durationMs = 20_000L,
            isPlayNextItem = true,
            playNextToken = "tok_B",
            isPlaying = true,
        )
        // B plays 10s (= half duration) and transitions naturally to C before timer fires.
        clock.advance(10_000L)
        val eventsB = tracker.onNaturalTransitionEvents(
            previousTrackId = 2L,
            newTrackId = 3L,
            isRepeatTransition = false,
            remainingRepeatCountAfter = 0,
            blockedBySleepTimer = false,
        )
        assertEquals(1, eventsB.size)
        assertEquals(2L, eventsB[0].trackId)
        assertEquals(ManualPlayCountEvent.Reason.PLAY_NEXT, eventsB[0].reason)
        assertEquals("tok_B", eventsB[0].playNextToken)

        // C starts automatically (not Play Next, no manual request) -> must never count.
        tracker.onActiveItemChanged(
            trackId = 3L,
            durationMs = 180_000L,
            isPlayNextItem = false,
            playNextToken = null,
            isPlaying = true,
        )
        clock.advance(60_000L)
        assertNull(tracker.onAdvanceClock())
        assertTrue(tracker.onNaturalTransitionEvents(3L, 4L, false, 0, false).isEmpty())
    }

    @Test
    fun `onUserPlayed with isAlreadyPlaying preserves active session and adds nothing`() {
        val clock = FakeClock()
        val tracker = ManualPlayCountTracker(clockMs = { clock.nowMs })

        // Start track 10 manually and advance 15s (mid-threshold).
        assertNull(tracker.onUserPlayed(trackId = 10L, source = PlaybackSource.LIBRARY, isAlreadyPlaying = false))
        tracker.onActiveItemChanged(trackId = 10L, durationMs = 180_000L, isPlayNextItem = false, isPlaying = true)
        clock.advance(15_000L)
        assertNull(tracker.onAdvanceClock())

        // Tapping the same already-playing track must preserve the 15s progress and not reset or double-count.
        assertNull(tracker.onUserPlayed(trackId = 10L, source = PlaybackSource.QUEUE, isAlreadyPlaying = true))
        assertEquals(15_000L, tracker.remainingThresholdMs(durationMs = 180_000L))
        assertEquals(false, tracker.hasPendingManualRequestFor(10L))

        // Remaining 15s triggers the single count.
        clock.advance(15_000L)
        val event = tracker.onAdvanceClock()
        assertNotNull(event)
        assertEquals(10L, event?.trackId)
        assertEquals(ManualPlayCountEvent.Reason.MANUAL_START, event?.reason)
        assertTrue(tracker.hasCountedActiveTrack(10L))

        // Tapping again after it has been counted must NOT re-arm or count again.
        assertNull(tracker.onUserPlayed(trackId = 10L, source = PlaybackSource.LIBRARY, isAlreadyPlaying = true))
        assertEquals(false, tracker.hasPendingManualRequestFor(10L))
        clock.advance(60_000L)
        assertNull(tracker.onAdvanceClock())
    }

    @Test
    fun `manually selecting a Play Next item before its turn keeps and clears its token once`() {
        val clock = FakeClock()
        val tracker = ManualPlayCountTracker(clockMs = { clock.nowMs })

        // Case 1: Reaches threshold -> emits MANUAL_START carrying tok_B so caller clears it once.
        assertNull(tracker.onUserPlayed(trackId = 2L, source = PlaybackSource.QUEUE, isAlreadyPlaying = false))
        tracker.onActiveItemChanged(
            trackId = 2L,
            durationMs = 180_000L,
            isPlayNextItem = true,
            playNextToken = "tok_B",
            isPlaying = true,
        )
        clock.advance(30_000L)
        val event = tracker.onAdvanceClock()
        assertNotNull(event)
        assertEquals(2L, event?.trackId)
        assertEquals(ManualPlayCountEvent.Reason.MANUAL_START, event?.reason)
        assertEquals("tok_B", event?.playNextToken)

        // Playing further or repeating must not count again.
        clock.advance(60_000L)
        assertNull(tracker.onAdvanceClock())

        // Case 2: Selected manually before its turn, then skipped before threshold -> returns token to clear.
        assertNull(tracker.onUserPlayed(trackId = 3L, source = PlaybackSource.LIBRARY, isAlreadyPlaying = false))
        tracker.onActiveItemChanged(
            trackId = 3L,
            durationMs = 180_000L,
            isPlayNextItem = true,
            playNextToken = "tok_C",
            isPlaying = true,
        )
        clock.advance(10_000L)
        assertNull(tracker.onAdvanceClock())
        val clearedToken = tracker.onUserPlayed(trackId = 4L, source = PlaybackSource.QUEUE, isAlreadyPlaying = false)
        assertEquals("tok_C", clearedToken)
    }

    @Test
    fun `tapping a song in queue counts only that song and not the automatic follower`() {
        val clock = FakeClock()
        val tracker = ManualPlayCountTracker(clockMs = { clock.nowMs })

        tracker.onUserPlayed(trackId = 50L, source = PlaybackSource.QUEUE, isAlreadyPlaying = false)
        tracker.onActiveItemChanged(trackId = 50L, durationMs = 180_000L, isPlayNextItem = false, isPlaying = true)
        clock.advance(30_000L)
        val event = tracker.onAdvanceClock()
        assertEquals(50L, event?.trackId)
        assertEquals(ManualPlayCountEvent.Reason.MANUAL_START, event?.reason)

        // Follower track starts automatically -> must NOT count.
        assertTrue(tracker.onNaturalTransitionEvents(50L, 51L, false, 0, false).isEmpty())
        tracker.onActiveItemChanged(trackId = 51L, durationMs = 180_000L, isPlayNextItem = false, isPlaying = true)
        clock.advance(60_000L)
        assertNull(tracker.onAdvanceClock())
    }
}
