package com.vplayer.core.player.engine

import com.vplayer.core.player.model.RepeatModeState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackSkipExecutorTest {

    private class FakeSkipPlayer(
        override var mediaItemCount: Int,
        override var currentMediaItemIndex: Int = 0,
        override var currentPositionMs: Long = 0L,
        override var playbackState: Int = SkipPlayerAdapter.STATE_READY,
        override var isPlaying: Boolean = false,
        var playWhenReadyState: Boolean = false,
        override var repeatMode: RepeatModeState = RepeatModeState.ALL,
        override var isShuffleEnabled: Boolean = false,
        var customOrder: List<Int>? = null,
        var simulateEmptyTimeline: Boolean = false,
    ) : SkipPlayerAdapter {
        override val playWhenReady: Boolean
            get() = playWhenReadyState
        val calls = mutableListOf<String>()

        override fun nextWindowIndex(currentIndex: Int, shuffled: Boolean): Int? {
            if (simulateEmptyTimeline || mediaItemCount <= 0) return null
            val order = customOrder
            if (order != null) {
                val pos = order.indexOf(currentIndex)
                return if (pos in 0 until order.lastIndex) order[pos + 1] else null
            }
            return if (currentIndex < mediaItemCount - 1) currentIndex + 1 else null
        }

        override fun firstWindowIndex(shuffled: Boolean): Int? {
            if (simulateEmptyTimeline || mediaItemCount <= 0) return null
            return customOrder?.firstOrNull() ?: 0
        }

        override fun previousWindowIndex(currentIndex: Int, shuffled: Boolean): Int? {
            if (simulateEmptyTimeline || mediaItemCount <= 0) return null
            val order = customOrder
            if (order != null) {
                val pos = order.indexOf(currentIndex)
                return if (pos > 0) order[pos - 1] else null
            }
            return if (currentIndex > 0) currentIndex - 1 else null
        }

        override fun lastWindowIndex(shuffled: Boolean): Int? {
            if (simulateEmptyTimeline || mediaItemCount <= 0) return null
            return customOrder?.lastOrNull() ?: (mediaItemCount - 1)
        }

        override fun seekToDefaultPosition(index: Int) {
            currentMediaItemIndex = index
            currentPositionMs = 0L
            calls.add("seekToDefaultPosition($index)")
        }

        override fun seekTo(positionMs: Long) {
            currentPositionMs = positionMs
            calls.add("seekTo($positionMs)")
        }

        override fun setPlayWhenReady(playWhenReady: Boolean) {
            this.playWhenReadyState = playWhenReady
            calls.add("setPlayWhenReady($playWhenReady)")
        }

        override fun prepare() {
            playbackState = SkipPlayerAdapter.STATE_READY
            calls.add("prepare()")
        }

        override fun play() {
            isPlaying = true
            playWhenReadyState = true
            calls.add("play()")
        }
    }

    @Test
    fun `skipNext from paused state always transitions and starts playback`() {
        val player = FakeSkipPlayer(
            mediaItemCount = 3,
            currentMediaItemIndex = 0,
            playbackState = SkipPlayerAdapter.STATE_READY,
            isPlaying = false,
            playWhenReadyState = false,
        )

        val result = PlaybackSkipExecutor.executeSkipNext(
            adapter = player,
            overrideRepeatMode = RepeatModeState.ALL,
            ensurePlay = true,
        )

        assertNotNull(result)
        assertEquals(TransportNavigationAction.SeekToIndex(1), result!!.action)
        assertEquals(1, player.currentMediaItemIndex)
        assertTrue(player.playWhenReady)
        assertTrue(player.isPlaying)
        assertTrue(result.didPlay)
        assertEquals(listOf("seekToDefaultPosition(1)", "setPlayWhenReady(true)", "play()"), player.calls)
    }

    @Test
    fun `skipNext from STATE_IDLE prepares and starts playback`() {
        val player = FakeSkipPlayer(
            mediaItemCount = 3,
            currentMediaItemIndex = 2,
            playbackState = SkipPlayerAdapter.STATE_IDLE,
            isPlaying = false,
            playWhenReadyState = false,
        )

        val result = PlaybackSkipExecutor.executeSkipNext(
            adapter = player,
            overrideRepeatMode = RepeatModeState.ALL,
            ensurePlay = true,
        )

        assertNotNull(result)
        assertEquals(TransportNavigationAction.SeekToIndex(0), result!!.action)
        assertTrue(result.didPrepare)
        assertTrue(result.didPlay)
        assertTrue(player.isPlaying)
        assertEquals(listOf("seekToDefaultPosition(0)", "prepare()", "setPlayWhenReady(true)", "play()"), player.calls)
    }

    @Test
    fun `skipPrevious always moves to previous song and starts playing even past 3 seconds`() {
        val player = FakeSkipPlayer(
            mediaItemCount = 4,
            currentMediaItemIndex = 2,
            currentPositionMs = 45_000L, // way past restart threshold
            playbackState = SkipPlayerAdapter.STATE_READY,
            isPlaying = false,
            playWhenReadyState = false,
        )

        val result = PlaybackSkipExecutor.executeSkipPrevious(
            adapter = player,
            overrideRepeatMode = RepeatModeState.ALL,
            forcePreviousTrack = true,
            ensurePlay = true,
        )

        assertNotNull(result)
        assertEquals(TransportNavigationAction.SeekToIndex(1), result!!.action)
        assertEquals(1, player.currentMediaItemIndex)
        assertTrue(player.playWhenReady)
        assertTrue(player.isPlaying)
        assertTrue(result.didPlay)
    }

    @Test
    fun `skipNext and skipPrevious work via modular fallback when timeline is empty`() {
        val player = FakeSkipPlayer(
            mediaItemCount = 3,
            currentMediaItemIndex = 0,
            playbackState = SkipPlayerAdapter.STATE_ENDED,
            isPlaying = false,
            playWhenReadyState = false,
            simulateEmptyTimeline = true,
        )

        val prevResult = PlaybackSkipExecutor.executeSkipPrevious(
            adapter = player,
            overrideRepeatMode = RepeatModeState.ALL,
            forcePreviousTrack = true,
            ensurePlay = true,
        )
        assertEquals(TransportNavigationAction.SeekToIndex(2), prevResult?.action)
        assertTrue(player.isPlaying)

        player.isPlaying = false
        player.playWhenReadyState = false
        val nextResult = PlaybackSkipExecutor.executeSkipNext(
            adapter = player,
            overrideRepeatMode = RepeatModeState.ALL,
            ensurePlay = true,
        )
        assertEquals(TransportNavigationAction.SeekToIndex(0), nextResult?.action)
        assertTrue(player.isPlaying)
    }

    @Test
    fun `skipNext respects custom shuffle order and starts playing`() {
        val player = FakeSkipPlayer(
            mediaItemCount = 4,
            currentMediaItemIndex = 2,
            isShuffleEnabled = true,
            customOrder = listOf(2, 0, 3, 1),
            isPlaying = false,
            playWhenReadyState = false,
        )

        val next = PlaybackSkipExecutor.executeSkipNext(player, overrideRepeatMode = RepeatModeState.ALL, ensurePlay = true)
        assertEquals(TransportNavigationAction.SeekToIndex(0), next?.action)
        assertTrue(player.isPlaying)
    }

    @Test
    fun `skipNext and skipPrevious wrap to first and last items of active shuffle order`() {
        val player = FakeSkipPlayer(
            mediaItemCount = 5,
            currentMediaItemIndex = 3, // last item in custom order [0, 2, 4, 1, 3]
            isShuffleEnabled = true,
            customOrder = listOf(0, 2, 4, 1, 3),
            repeatMode = RepeatModeState.ALL,
        )

        val wrappedNext = PlaybackSkipExecutor.executeSkipNext(player, ensurePlay = true)
        assertEquals(TransportNavigationAction.SeekToIndex(0), wrappedNext?.action)
        assertEquals(0, player.currentMediaItemIndex)

        val wrappedPrev = PlaybackSkipExecutor.executeSkipPrevious(player, forcePreviousTrack = true, ensurePlay = true)
        assertEquals(TransportNavigationAction.SeekToIndex(3), wrappedPrev?.action)
        assertEquals(3, player.currentMediaItemIndex)
    }

    @Test
    fun `skip on empty queue returns null safely`() {
        val player = FakeSkipPlayer(mediaItemCount = 0)
        assertNull(PlaybackSkipExecutor.executeSkipNext(player))
        assertNull(PlaybackSkipExecutor.executeSkipPrevious(player))
    }
}
