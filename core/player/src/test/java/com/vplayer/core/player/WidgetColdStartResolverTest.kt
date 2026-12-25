package com.vplayer.core.player

import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.player.widget.WidgetColdStartResolver
import com.vplayer.core.player.widget.WidgetPlaybackSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class WidgetColdStartResolverTest {

    private fun track(id: Long, durationMs: Long = 240_000L): MediaTrack = MediaTrack(
        id = id,
        title = "Track $id",
        artist = "Artist $id",
        album = "",
        folderName = "Music",
        folderPath = "Music",
        durationMs = durationMs,
        sizeBytes = 1_000_000L,
        mimeType = "audio/mpeg",
        dateAddedSec = id,
        contentUri = "content://media/external/audio/media/$id",
        albumArtUri = null,
    )

    @Test
    fun resolvePlan_playPauseStartsLongTrackFromZeroWhenAutoResumeDisabled() {
        val queue = listOf(track(1L, 600_000L), track(2L, 600_000L))
        val snapshot = WidgetPlaybackSnapshot(
            trackId = 2L,
            title = "Track 2",
            contentUri = queue[1].contentUri,
            durationMs = 600_000L,
            isPlaying = false,
        )

        val plan = WidgetColdStartResolver.resolvePlan(
            action = WidgetColdStartResolver.ACTION_PLAY_PAUSE,
            snapshot = snapshot,
            dbQueue = queue,
            savedPositionForCurrentMs = 120_000L,
        )

        assertNotNull(plan)
        assertEquals(1, plan!!.targetIndex)
        assertEquals(0L, plan.startPositionMs)
    }

    @Test
    fun resolvePlan_playPauseIgnoresSavedPositionInsideFinal30Seconds() {
        val queue = listOf(track(1L, 600_000L))
        val snapshot = WidgetPlaybackSnapshot(
            trackId = 1L,
            contentUri = queue[0].contentUri,
            durationMs = 600_000L,
        )

        val plan = WidgetColdStartResolver.resolvePlan(
            action = WidgetColdStartResolver.ACTION_PLAY_PAUSE,
            snapshot = snapshot,
            dbQueue = queue,
            savedPositionForCurrentMs = 580_000L,
        )

        assertNotNull(plan)
        assertEquals(0L, plan!!.startPositionMs)
    }

    @Test
    fun resolvePlan_nextAndPreviousWrapAroundAfterReboot() {
        val queue = listOf(track(1L), track(2L), track(3L))
        val lastSnapshot = WidgetPlaybackSnapshot(trackId = 3L, contentUri = queue[2].contentUri)
        val firstSnapshot = WidgetPlaybackSnapshot(trackId = 1L, contentUri = queue[0].contentUri)

        val nextPlan = WidgetColdStartResolver.resolvePlan(
            action = WidgetColdStartResolver.ACTION_NEXT,
            snapshot = lastSnapshot,
            dbQueue = queue,
            savedPositionForCurrentMs = 0L,
        )
        assertEquals(0, nextPlan!!.targetIndex)

        val prevPlan = WidgetColdStartResolver.resolvePlan(
            action = WidgetColdStartResolver.ACTION_PREVIOUS,
            snapshot = firstSnapshot,
            dbQueue = queue,
            savedPositionForCurrentMs = 0L,
        )
        assertEquals(2, prevPlan!!.targetIndex)
    }

    @Test
    fun resolvePlan_fallsBackToSnapshotWhenDbQueueIsEmpty() {
        val snapshot = WidgetPlaybackSnapshot(
            trackId = 99L,
            title = "Cached Track",
            artist = "Cached Artist",
            contentUri = "content://media/external/audio/media/99",
            durationMs = 200_000L,
        )

        val plan = WidgetColdStartResolver.resolvePlan(
            action = WidgetColdStartResolver.ACTION_PLAY_PAUSE,
            snapshot = snapshot,
            dbQueue = emptyList(),
            savedPositionForCurrentMs = 0L,
        )

        assertNotNull(plan)
        assertEquals(1, plan!!.queue.size)
        assertEquals(99L, plan.queue[0].id)
        assertEquals(0, plan.targetIndex)
    }

    @Test
    fun resolvePlan_returnsNullWhenNothingExistsToPlay() {
        val plan = WidgetColdStartResolver.resolvePlan(
            action = WidgetColdStartResolver.ACTION_PLAY_PAUSE,
            snapshot = WidgetPlaybackSnapshot(),
            dbQueue = emptyList(),
            savedPositionForCurrentMs = 0L,
        )
        assertNull(plan)
    }
}
