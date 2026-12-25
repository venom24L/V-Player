package com.vplayer.core.player.engine

import com.vplayer.core.data.model.PlaybackSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ManualPlayCountTrackerTest {

    @Test
    fun `manual click from library search or playlist increments exactly once after start`() {
        listOf(
            PlaybackSource.LIBRARY,
            PlaybackSource.SEARCH,
            PlaybackSource.PLAYLIST,
        ).forEach { source ->
            val tracker = ManualPlayCountTracker()
            tracker.onPlayRequested(trackId = 10L, source = source)

            val startEvent = tracker.onPlaybackStarted(trackId = 10L)
            assertNotNull("Expected start event for $source", startEvent)
            assertEquals(10L, startEvent?.trackId)
            assertEquals(ManualPlayCountEvent.Reason.MANUAL_START, startEvent?.reason)

            // Pause/resume or duplicate onIsPlayingChanged(true) must NOT increment again.
            assertNull(tracker.onPlaybackStarted(trackId = 10L))
        }
    }

    @Test
    fun `shuffle auto-next repeat-all next previous notification headset widget queue and play-all do not increment`() {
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
            PlaybackSource.QUEUE,
            PlaybackSource.RESTORE,
            PlaybackSource.UNKNOWN,
        )

        val tracker = ManualPlayCountTracker()
        for (source in nonEligible) {
            tracker.onPlayRequested(trackId = 20L, source = source)
            assertNull("Expected no count for $source", tracker.onPlaybackStarted(trackId = 20L))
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
    fun `manual play plus three completed user repeats gives total count of 4`() {
        val tracker = ManualPlayCountTracker()
        val repeatController = TrackRepeatController()
        var count = 0

        // Initial manual click -> playback starts (+1)
        tracker.onPlayRequested(trackId = 42L, source = PlaybackSource.LIBRARY)
        if (tracker.onPlaybackStarted(trackId = 42L) != null) count++
        assertEquals(1, count)

        // User chooses 3 repeats in addition to the initial play (4 total plays).
        val totalPlays = repeatController.setCount(4)
        tracker.onUserRepeatCountChanged(trackId = 42L, count = totalPlays, fromUserUi = true)

        // Play #1 ends -> enters Repeat #1 (Play #1 already counted).
        val remAfterPlay1 = repeatController.onTrackCompletedNaturally()
        assertEquals(3, remAfterPlay1)
        if (tracker.onNaturalTransition(42L, 42L, true, remAfterPlay1, false) != null) count++
        assertEquals(1, count)

        // Repeat #1 ends -> (+1 = 2), enters Repeat #2.
        val remAfterRep1 = repeatController.onTrackCompletedNaturally()
        assertEquals(2, remAfterRep1)
        if (tracker.onNaturalTransition(42L, 42L, true, remAfterRep1, false) != null) count++
        assertEquals(2, count)

        // Repeat #2 ends -> (+1 = 3), enters final Repeat #3.
        val remAfterRep2 = repeatController.onTrackCompletedNaturally()
        assertEquals(1, remAfterRep2)
        if (tracker.onNaturalTransition(42L, 42L, true, remAfterRep2, false) != null) count++
        assertEquals(3, count)

        // Repeat #3 ends naturally and auto-advances to track 43 -> (+1 = 4).
        val remAfterRep3 = repeatController.onTrackCompletedNaturally()
        assertEquals(1, remAfterRep3)
        if (tracker.onNaturalTransition(42L, 43L, false, remAfterRep3, false) != null) count++
        assertEquals(4, count)

        // Auto-next track 43 begins playing -> must NOT increment.
        assertNull(tracker.onPlaybackStarted(trackId = 43L))
        assertEquals(4, count)
    }

    @Test
    fun `cancelled or skipped repeats are not counted`() {
        val tracker = ManualPlayCountTracker()
        val repeatController = TrackRepeatController()
        var count = 0

        tracker.onPlayRequested(trackId = 55L, source = PlaybackSource.SEARCH)
        if (tracker.onPlaybackStarted(trackId = 55L) != null) count++

        repeatController.setCount(4)
        tracker.onUserRepeatCountChanged(trackId = 55L, count = 4, fromUserUi = true)

        // Play #1 ends -> enters Repeat #1
        var rem = repeatController.onTrackCompletedNaturally()
        if (tracker.onNaturalTransition(55L, 55L, true, rem, false) != null) count++
        assertEquals(1, count)

        // Repeat #1 ends -> (+1 = 2), enters Repeat #2
        rem = repeatController.onTrackCompletedNaturally()
        if (tracker.onNaturalTransition(55L, 55L, true, rem, false) != null) count++
        assertEquals(2, count)

        // User skips to Next during Repeat #2 -> uncompleted Repeat #2 and unplayed Repeat #3 not counted.
        tracker.onCancelledOrSkipped()
        assertNull(tracker.onNaturalTransition(55L, 56L, false, 1, false))
        assertNull(tracker.onPlaybackStarted(trackId = 56L))
        assertEquals(2, count)
    }

    @Test
    fun `single track queue ending on STATE_ENDED counts final completed repeat`() {
        val tracker = ManualPlayCountTracker()
        val repeatController = TrackRepeatController()
        var count = 0

        tracker.onPlayRequested(trackId = 7L, source = PlaybackSource.PLAYLIST)
        if (tracker.onPlaybackStarted(trackId = 7L) != null) count++

        repeatController.setCount(4)
        tracker.onUserRepeatCountChanged(7L, 4, fromUserUi = true)

        repeat(3) {
            val rem = repeatController.onTrackCompletedNaturally()
            if (tracker.onNaturalTransition(7L, 7L, true, rem, false) != null) count++
        }
        assertEquals(3, count)

        if (tracker.onTrackEnded(7L) != null) count++
        assertEquals(4, count)
    }

    @Test
    fun `failed start before playback never increments`() {
        val tracker = ManualPlayCountTracker()
        tracker.onPlayRequested(trackId = 99L, source = PlaybackSource.LIBRARY)
        tracker.onCancelledOrSkipped()
        assertNull(tracker.onPlaybackStarted(trackId = 99L))
    }

    @Test
    fun `notification repeat change does not arm manual repeat counting`() {
        val tracker = ManualPlayCountTracker()
        tracker.onPlayRequested(trackId = 11L, source = PlaybackSource.LIBRARY)
        assertNotNull(tracker.onPlaybackStarted(trackId = 11L))

        tracker.onUserRepeatCountChanged(trackId = 11L, count = 4, fromUserUi = false)
        assertNull(tracker.onNaturalTransition(11L, 11L, true, 3, false))
        assertNull(tracker.onNaturalTransition(11L, 11L, true, 2, false))
    }
}
