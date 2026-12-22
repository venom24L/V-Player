package com.vplayer.core.player.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackRepeatControllerTest {

    @Test
    fun `default count is 1 and does not repeat current track`() {
        val controller = TrackRepeatController()
        assertEquals(1, controller.count)
        assertFalse(controller.isInfinite)
        assertFalse(controller.shouldRepeatCurrentTrack)
        assertEquals("1", TrackRepeatController.formatDisplay(controller.count))
    }

    @Test
    fun `values less than 1 normalize to infinite repeat`() {
        val zeroController = TrackRepeatController(initialCount = 0)
        assertEquals(TrackRepeatController.INFINITE_COUNT, zeroController.count)
        assertTrue(zeroController.isInfinite)
        assertTrue(zeroController.shouldRepeatCurrentTrack)
        assertEquals("∞", TrackRepeatController.formatDisplay(zeroController.count))

        val negativeController = TrackRepeatController(initialCount = -5)
        assertEquals(TrackRepeatController.INFINITE_COUNT, negativeController.count)
        assertTrue(negativeController.isInfinite)
        assertTrue(negativeController.shouldRepeatCurrentTrack)
        assertEquals("∞", TrackRepeatController.formatDisplay(-5))

        val setNegative = TrackRepeatController(initialCount = 3)
        assertEquals(TrackRepeatController.INFINITE_COUNT, setNegative.setCount(-1))
        assertTrue(setNegative.isInfinite)
    }

    @Test
    fun `decrement transitions 3 to 2 to 1 to infinite and stays infinite`() {
        val controller = TrackRepeatController(initialCount = 3)
        assertEquals(2, controller.decrement())
        assertTrue(controller.shouldRepeatCurrentTrack)

        assertEquals(1, controller.decrement())
        assertFalse(controller.shouldRepeatCurrentTrack)

        assertEquals(TrackRepeatController.INFINITE_COUNT, controller.decrement())
        assertTrue(controller.isInfinite)
        assertTrue(controller.shouldRepeatCurrentTrack)

        assertEquals(TrackRepeatController.INFINITE_COUNT, controller.decrement())
        assertTrue(controller.isInfinite)
    }

    @Test
    fun `increment transitions infinite to 1 to 2 to 3 and respects max cap`() {
        val controller = TrackRepeatController(initialCount = TrackRepeatController.INFINITE_COUNT)
        assertEquals(1, controller.increment())
        assertFalse(controller.shouldRepeatCurrentTrack)

        assertEquals(2, controller.increment())
        assertTrue(controller.shouldRepeatCurrentTrack)

        assertEquals(3, controller.increment())
        assertTrue(controller.shouldRepeatCurrentTrack)

        controller.setCount(TrackRepeatController.MAX_COUNT)
        assertEquals(TrackRepeatController.MAX_COUNT, controller.increment())
    }

    @Test
    fun `count of 3 plays 3 times counting down 3 then 2 then 1 before advancing`() {
        val controller = TrackRepeatController(initialCount = 3)
        // Play #1 is currently running with count = 3 (REPEAT_MODE_ONE)
        assertEquals(3, controller.count)
        assertTrue(controller.shouldRepeatCurrentTrack)

        // End of play #1 -> decrement to 2, still repeats for play #2
        assertEquals(2, controller.onTrackCompletedNaturally())
        assertTrue(controller.shouldRepeatCurrentTrack)

        // End of play #2 -> decrement to 1, switch to REPEAT_MODE_ALL so after play #3 it advances once
        assertEquals(1, controller.onTrackCompletedNaturally())
        assertFalse(controller.shouldRepeatCurrentTrack)

        // End of play #3 (natural transition to next track) -> remains 1 so next track plays once
        assertEquals(1, controller.onTrackCompletedNaturally())
        assertFalse(controller.shouldRepeatCurrentTrack)
    }

    @Test
    fun `infinite repeat never decrements on natural completion`() {
        val controller = TrackRepeatController(initialCount = TrackRepeatController.INFINITE_COUNT)
        repeat(10) {
            assertEquals(TrackRepeatController.INFINITE_COUNT, controller.onTrackCompletedNaturally())
            assertTrue(controller.isInfinite)
            assertTrue(controller.shouldRepeatCurrentTrack)
        }
    }

    @Test
    fun `manual track selection cancels finite and infinite repeat back to 1`() {
        val finiteController = TrackRepeatController(initialCount = 3)
        assertEquals(1, finiteController.onManualTrackSelected())
        assertFalse(finiteController.shouldRepeatCurrentTrack)

        val infiniteController = TrackRepeatController(initialCount = TrackRepeatController.INFINITE_COUNT)
        assertEquals(1, infiniteController.onManualTrackSelected())
        assertFalse(infiniteController.isInfinite)
        assertFalse(infiniteController.shouldRepeatCurrentTrack)
    }

    @Test
    fun `pause and seek never modify finite or infinite counter`() {
        val finiteController = TrackRepeatController(initialCount = 4)
        assertEquals(4, finiteController.onPause())
        assertEquals(4, finiteController.onSeek())
        assertEquals(4, finiteController.count)

        val infiniteController = TrackRepeatController(initialCount = TrackRepeatController.INFINITE_COUNT)
        assertEquals(TrackRepeatController.INFINITE_COUNT, infiniteController.onPause())
        assertEquals(TrackRepeatController.INFINITE_COUNT, infiniteController.onSeek())
        assertTrue(infiniteController.isInfinite)
    }

    @Test
    fun `notification repeat button cycles 1 to 2 to 3 to infinite to 1`() {
        val controller = TrackRepeatController(initialCount = 1)
        assertEquals(2, controller.cycleNotificationRepeat())
        assertTrue(controller.shouldRepeatCurrentTrack)

        assertEquals(3, controller.cycleNotificationRepeat())
        assertTrue(controller.shouldRepeatCurrentTrack)

        assertEquals(TrackRepeatController.INFINITE_COUNT, controller.cycleNotificationRepeat())
        assertTrue(controller.isInfinite)
        assertTrue(controller.shouldRepeatCurrentTrack)

        assertEquals(1, controller.cycleNotificationRepeat())
        assertFalse(controller.isInfinite)
        assertFalse(controller.shouldRepeatCurrentTrack)

        // Values above 3 set from inside the app cycle cleanly to infinite then 1
        controller.setCount(5)
        assertEquals(TrackRepeatController.INFINITE_COUNT, controller.cycleNotificationRepeat())
        assertEquals(1, controller.cycleNotificationRepeat())
    }
}
