package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.vplayer.core.data.local.db.TrackEntity
import com.vplayer.core.data.local.db.TrackStatsEntity
import com.vplayer.core.data.local.db.VPlayerDatabase
import com.vplayer.core.data.local.db.TrackFingerprint
import com.vplayer.core.data.model.MediaType
import com.vplayer.core.player.engine.PlaybackSessionStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PlayNextPlayCountTest {

    @Test
    fun `session store persists restores preserves and clears playNextIndices`(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = PlaybackSessionStore(context = context, ioDispatcher = Dispatchers.IO)
        store.clear()

        // Duplicate track IDs in queue: index 1 (id=20) and index 4 (id=20) flagged differently.
        val queueIds = listOf(10L, 20L, 30L, 40L, 20L)
        store.saveSession(
            trackId = 10L,
            title = "Song A",
            artist = "Artist",
            album = "Album",
            contentUri = "content://media/external/audio/media/10",
            albumArtUri = null,
            durationMs = 180_000L,
            dateModifiedSec = 100L,
            mediaType = MediaType.AUDIO,
            positionMs = 5_000L,
            queueTrackIds = queueIds,
            playNextIndices = setOf(1, 3),
        )

        val snap1 = store.getSnapshot()
        assertEquals(queueIds, snap1.queueTrackIds)
        assertEquals(setOf(1, 3), snap1.playNextIndices)

        // Passing playNextIndices = null preserves existing flags.
        store.saveSession(
            trackId = 10L,
            title = "Song A",
            artist = "Artist",
            album = "Album",
            contentUri = "content://media/external/audio/media/10",
            albumArtUri = null,
            durationMs = 180_000L,
            dateModifiedSec = 100L,
            mediaType = MediaType.AUDIO,
            positionMs = 12_000L,
            queueTrackIds = queueIds,
            playNextIndices = null,
        )
        assertEquals(setOf(1, 3), store.getSnapshot().playNextIndices)

        // Updating queue after one item counted removes only that index.
        store.updateQueue(
            queueTrackIds = queueIds,
            activeTrackId = 20L,
            playNextIndices = setOf(3),
        )
        assertEquals(setOf(3), store.getSnapshot().playNextIndices)

        // Starting a fresh queue with emptySet clears all Play Next flags.
        store.saveSession(
            trackId = 99L,
            title = "Fresh",
            artist = "Artist",
            album = "Album",
            contentUri = "content://media/external/audio/media/99",
            albumArtUri = null,
            durationMs = 120_000L,
            dateModifiedSec = 200L,
            mediaType = MediaType.AUDIO,
            positionMs = 0L,
            queueTrackIds = listOf(99L, 100L),
            playNextIndices = emptySet(),
        )
        assertTrue(store.getSnapshot().playNextIndices.isEmpty())

        store.clear()
    }

    @Test
    fun `session store shifts playNextIndices accurately when slicing queues over max limit`(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = PlaybackSessionStore(context = context, ioDispatcher = Dispatchers.IO)
        store.clear()

        val total = PlaybackSessionStore.MAX_STORED_QUEUE_IDS + 200 // 700 items
        val queueIds = (1L..total.toLong()).toList()
        val activeIndex = 400
        val activeId = queueIds[activeIndex]
        val expectedFrom = activeIndex - PlaybackSessionStore.MAX_STORED_QUEUE_IDS / 2 // 150
        val insideIdx1 = expectedFrom + 10 // 160 -> shifted 10
        val insideIdx2 = expectedFrom + 255 // 405 -> shifted 255
        val outsideBefore = 5
        val outsideAfter = total - 1

        store.saveSession(
            trackId = activeId,
            title = "Active",
            artist = "Artist",
            album = "Album",
            contentUri = "content://media/external/audio/media/$activeId",
            albumArtUri = null,
            durationMs = 180_000L,
            dateModifiedSec = 100L,
            mediaType = MediaType.AUDIO,
            positionMs = 0L,
            queueTrackIds = queueIds,
            playNextIndices = setOf(outsideBefore, insideIdx1, insideIdx2, outsideAfter),
        )

        val snap = store.getSnapshot()
        assertEquals(PlaybackSessionStore.MAX_STORED_QUEUE_IDS, snap.queueTrackIds.size)
        assertEquals(setOf(10, 255), snap.playNextIndices)
        assertEquals(queueIds[insideIdx1], snap.queueTrackIds[10])
        assertEquals(queueIds[insideIdx2], snap.queueTrackIds[255])

        store.clear()
    }

    @Test
    fun `counted play updates both Recently Played and Most Played without resetting existing stats`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, VPlayerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val trackDao = db.trackDao()
            val statsDao = db.trackStatsDao()

            val t1 = TrackEntity(
                id = 1L,
                title = "Alpha",
                artist = "Artist",
                album = "Album",
                folderName = "Music",
                folderPath = "/Music",
                duration = 180_000L,
                size = 1024L,
                mimeType = "audio/mpeg",
                dateAdded = 100L,
                uri = "content://media/external/audio/media/1",
                albumArtUri = null,
                mediaType = MediaType.AUDIO.name,
            )
            val t2 = t1.copy(
                id = 2L,
                title = "Beta",
                uri = "content://media/external/audio/media/2",
            )
            trackDao.insertNewTracks(listOf(t1, t2))

            // Seed existing statistics that must NOT be reset.
            statsDao.upsert(
                TrackStatsEntity(
                    trackId = 1L,
                    fingerprint = TrackFingerprint.fromTrack(t1),
                    manualPlayCount = 5,
                    lastManualPlayedAt = 2_000L,
                ),
            )
            statsDao.upsert(
                TrackStatsEntity(
                    trackId = 2L,
                    fingerprint = TrackFingerprint.fromTrack(t2),
                    manualPlayCount = 4,
                    lastManualPlayedAt = 1_000L,
                ),
            )

            // Record one counted play (e.g., from Play Next threshold) on Track 2.
            statsDao.recordManualPlay(
                trackId = 2L,
                fingerprint = TrackFingerprint.fromTrack(t2),
                playedAtMs = 9_999L,
            )

            // Track 2 must move to the TOP of Recently Played.
            val recent = statsDao.observeRecentlyPlayedRows(MediaType.AUDIO.name, limit = 100).first()
            assertEquals(listOf(2L, 1L), recent.map { it.track.id })

            // Track 2's Most Played count increments by +1 (4 -> 5), and Track 1 keeps its 5.
            val mostPlayed = statsDao.observeTopMostPlayedRows(MediaType.AUDIO.name, limit = 100).first()
            assertEquals(5, mostPlayed.first { it.track.id == 1L }.manualPlayCount)
            assertEquals(5, mostPlayed.first { it.track.id == 2L }.manualPlayCount)
            // Tie-break puts more recently played Track 2 first.
            assertEquals(listOf(2L, 1L), mostPlayed.map { it.track.id })
        } finally {
            db.close()
        }
    }
}
