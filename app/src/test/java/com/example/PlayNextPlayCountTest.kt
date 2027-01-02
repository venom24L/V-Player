package com.example

import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.vplayer.core.data.local.db.TrackEntity
import com.vplayer.core.data.local.db.TrackFingerprint
import com.vplayer.core.data.local.db.TrackStatsEntity
import com.vplayer.core.data.local.db.VPlayerDatabase
import com.vplayer.core.data.local.mediastore.AudioScanner
import com.vplayer.core.data.local.mediastore.SafHiddenAudioScanner
import com.vplayer.core.data.model.MediaType
import com.vplayer.core.data.model.PlaybackSource
import com.vplayer.core.data.repository.LocalMediaLibraryRepository
import com.vplayer.core.player.engine.ManualPlayCountEvent
import com.vplayer.core.player.engine.ManualPlayCountTracker
import com.vplayer.core.player.engine.PlaybackSessionStore
import com.vplayer.core.player.service.PlaybackService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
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

    @Test
    fun `manual A then Play next B then automatic C counts A plus 1 B plus 1 C plus 0 in Most Played Recently Played and tracks playCount`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val db = Room.inMemoryDatabaseBuilder(app, VPlayerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val serviceController = Robolectric.buildService(PlaybackService::class.java).create()
        val service = serviceController.get()
        try {
            val trackA = sampleAudioEntity(1L, "Song A", durationMs = 180_000L)
            val trackB = sampleAudioEntity(2L, "Song B", durationMs = 180_000L)
            val trackC = sampleAudioEntity(3L, "Song C", durationMs = 180_000L)
            db.trackDao().insertNewTracks(listOf(trackA, trackB, trackC))

            val repo = createRepository(app, db)
            injectField(service, "mediaLibraryRepository", repo)
            injectField(service, "ioDispatcher", Dispatchers.Unconfined)

            var fakeNowMs = 1_000L
            val tracker = ManualPlayCountTracker(clockMs = { fakeNowMs })
            injectField(service, "manualPlayCountTracker", tracker)

            val listener = getField<Player.Listener>(service, "playbackListener")
            val exo = getField<Player>(service, "exoPlayerInstance")

            // Bind initial queue [B, A, C] with A at index 1 so Play Next must deduplicate B from index 0
            // (shifting A's window index) and insert B at index 1 without calling setMediaItems.
            val itemBInitial = serviceMediaItem(trackB)
            val itemA = serviceMediaItem(trackA)
            val itemC = serviceMediaItem(trackC)
            exo.setMediaItems(listOf(itemBInitial, itemA, itemC), /* startIndex = */ 1, /* startPositionMs = */ 0L)
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            // 1. User plays Song A manually from Library.
            tracker.onPlayRequested(trackA.id, PlaybackSource.LIBRARY)
            injectField(service, "lastRequestedPlaybackSource", PlaybackSource.LIBRARY)
            listener.onMediaItemTransition(itemA, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
            tracker.onPlayingStateChanged(trackA.id, isPlaying = true, durationMs = trackA.duration)
            fakeNowMs += 30_000L
            val eventA = tracker.onAdvanceClock(durationMs = trackA.duration)
            assertEquals(trackA.id, eventA?.trackId)
            invokeHandleManualPlayCountEvent(service, eventA!!, exo)
            awaitCondition {
                db.trackStatsDao().getByTrackId(trackA.id)?.manualPlayCount == 1 &&
                    db.trackDao().getTrackById(trackA.id)?.playCount == 1
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            // 2. While Song A is playing, user adds Song B with "Play next".
            val playNextArgs = Bundle().apply {
                putParcelableArrayList(
                    PlaybackService.EXTRA_PLAY_NEXT_ITEMS,
                    arrayListOf(
                        Bundle().apply {
                            putLong(PlaybackService.EXTRA_TRACK_ID, trackB.id)
                            putString(PlaybackService.EXTRA_TRACK_TITLE, trackB.title)
                            putString(PlaybackService.EXTRA_TRACK_ARTIST, trackB.artist)
                            putString(PlaybackService.EXTRA_TRACK_ALBUM, trackB.album)
                            putString(PlaybackService.EXTRA_CONTENT_URI, trackB.uri)
                            putLong(PlaybackService.EXTRA_DURATION_MS, trackB.duration)
                            putString(PlaybackService.EXTRA_MEDIA_TYPE, MediaType.AUDIO.name)
                        },
                    ),
                )
            }
            invokeApplyPlayNextCommand(service, exo, playNextArgs)
            // Simulate ExoPlayer emitting a same-track PLAYLIST_CHANGED transition after in-place mutation.
            listener.onMediaItemTransition(exo.currentMediaItem, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            // Queue must be [A, B, C] with A still current and only B flagged as Play Next.
            assertEquals(listOf("1", "2", "3"), (0 until exo.mediaItemCount).map { exo.getMediaItemAt(it).mediaId })
            assertEquals("1", exo.currentMediaItem?.mediaId)
            assertFalse(invokeIsPlayNextFlagged(service, exo.getMediaItemAt(0)))
            assertTrue(invokeIsPlayNextFlagged(service, exo.getMediaItemAt(1)))
            assertFalse(invokeIsPlayNextFlagged(service, exo.getMediaItemAt(2)))

            // Song A must STILL have count == 1 (no duplicate +1 when adding B with Play next).
            assertEquals(1, db.trackStatsDao().getByTrackId(trackA.id)?.manualPlayCount)
            assertEquals(1, db.trackDao().getTrackById(trackA.id)?.playCount)

            // 3. Real transition from A -> B (already delivered by ExoPlayer's attached listener);
            //    B plays for 30s and counts +1.
            exo.seekToDefaultPosition(1)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            tracker.onPlayingStateChanged(trackB.id, isPlaying = true, durationMs = trackB.duration)
            fakeNowMs += 30_000L
            val eventB = tracker.onAdvanceClock(durationMs = trackB.duration)
            assertEquals(trackB.id, eventB?.trackId)
            assertEquals(ManualPlayCountEvent.Reason.PLAY_NEXT, eventB?.reason)
            invokeHandleManualPlayCountEvent(service, eventB!!, exo)
            awaitCondition {
                db.trackStatsDao().getByTrackId(trackB.id)?.manualPlayCount == 1 &&
                    db.trackDao().getTrackById(trackB.id)?.playCount == 1
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            // B's Play Next flag must be consumed once.
            assertFalse(invokeIsPlayNextFlagged(service, exo.getMediaItemAt(1)))

            // 4. Real transition from B -> C; C plays for 60s and must NOT be counted.
            exo.seekToDefaultPosition(2)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            tracker.onPlayingStateChanged(trackC.id, isPlaying = true, durationMs = trackC.duration)
            fakeNowMs += 60_000L
            assertEquals(null, tracker.onAdvanceClock(durationMs = trackC.duration))
            listener.onIsPlayingChanged(true)
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            // Verify exact counts in Most Played, Recently Played, and legacy tracks.playCount:
            // A +1, B +1, C +0.
            val mostPlayed = db.trackStatsDao().observeTopMostPlayedRows(MediaType.AUDIO.name, limit = 100).first()
            assertEquals(mapOf(1L to 1, 2L to 1), mostPlayed.associate { it.track.id to it.manualPlayCount })
            val recentlyPlayed = db.trackStatsDao().observeRecentlyPlayedRows(MediaType.AUDIO.name, limit = 100).first()
            assertEquals(listOf(2L, 1L), recentlyPlayed.map { it.track.id })

            assertEquals(1, db.trackDao().getTrackById(trackA.id)?.playCount)
            assertEquals(1, db.trackDao().getTrackById(trackB.id)?.playCount)
            assertEquals(0, db.trackDao().getTrackById(trackC.id)?.playCount)
        } finally {
            serviceController.destroy()
            db.close()
        }
    }

    @Test
    fun `clearing Play Next event clears the counted items own token even after currentMediaItem advances to C`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val db = Room.inMemoryDatabaseBuilder(app, VPlayerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val serviceController = Robolectric.buildService(PlaybackService::class.java).create()
        val service = serviceController.get()
        try {
            val trackB = sampleAudioEntity(2L, "Song B", durationMs = 20_000L)
            val trackC = sampleAudioEntity(3L, "Song C", durationMs = 180_000L)
            db.trackDao().insertNewTracks(listOf(trackB, trackC))
            injectField(service, "mediaLibraryRepository", createRepository(app, db))
            injectField(service, "ioDispatcher", Dispatchers.Unconfined)

            val exo = getField<Player>(service, "exoPlayerInstance")
            val itemB = serviceMediaItem(trackB, addedByPlayNext = true, token = "tok_B_exact")
            val itemC = serviceMediaItem(trackC, addedByPlayNext = true, token = "tok_C_exact")
            // currentMediaItem is already C (as happens during onMediaItemTransition(C, REASON_AUTO)).
            exo.setMediaItems(listOf(itemB, itemC), /* startIndex = */ 1, /* startPositionMs = */ 0L)
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            assertTrue(invokeIsPlayNextFlagged(service, itemB))
            assertTrue(invokeIsPlayNextFlagged(service, itemC))

            invokeHandleManualPlayCountEvent(
                service,
                ManualPlayCountEvent(
                    trackId = trackB.id,
                    reason = ManualPlayCountEvent.Reason.PLAY_NEXT,
                    playNextToken = "tok_B_exact",
                ),
                exo,
            )
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            assertFalse("B's exact token must be cleared", invokeIsPlayNextFlagged(service, itemB))
            assertTrue("C's token must remain intact", invokeIsPlayNextFlagged(service, itemC))

            // A tokenless item must never be stuck permanently flagged.
            val tokenless = serviceMediaItem(trackC, addedByPlayNext = true, token = null)
            assertFalse(invokeIsPlayNextFlagged(service, tokenless))
        } finally {
            serviceController.destroy()
            db.close()
        }
    }

    @Test
    fun `registerUserPlayed counts queue tap once ignores already playing and clears Play Next token when picked early`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val db = Room.inMemoryDatabaseBuilder(app, VPlayerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val serviceController = Robolectric.buildService(PlaybackService::class.java).create()
        val service = serviceController.get()
        try {
            val trackA = sampleAudioEntity(10L, "Song A", durationMs = 180_000L)
            val trackB = sampleAudioEntity(20L, "Song B", durationMs = 180_000L)
            val trackC = sampleAudioEntity(30L, "Song C", durationMs = 180_000L)
            db.trackDao().insertNewTracks(listOf(trackA, trackB, trackC))

            val repo = createRepository(app, db)
            injectField(service, "mediaLibraryRepository", repo)
            injectField(service, "ioDispatcher", Dispatchers.Unconfined)

            var fakeNowMs = 1_000L
            val tracker = ManualPlayCountTracker(clockMs = { fakeNowMs })
            injectField(service, "manualPlayCountTracker", tracker)

            val exo = getField<Player>(service, "exoPlayerInstance")
            val itemA = serviceMediaItem(trackA)
            val itemB = serviceMediaItem(trackB, addedByPlayNext = true, token = "tok_B_early")
            val itemC = serviceMediaItem(trackC)
            exo.setMediaItems(listOf(itemA, itemB, itemC), /* startIndex = */ 0, /* startPositionMs = */ 0L)
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            // 1. User taps Song A in the queue -> counts +1 after 30s.
            invokeRegisterUserPlayed(service, trackA.id, PlaybackSource.QUEUE, exo)
            exo.seekToDefaultPosition(0)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            tracker.onActiveItemChanged(trackA.id, trackA.duration, isPlayNextItem = false, isPlaying = true)
            fakeNowMs += 30_000L
            val eventA = tracker.onAdvanceClock(durationMs = trackA.duration)
            assertEquals(trackA.id, eventA?.trackId)
            invokeHandleManualPlayCountEvent(service, eventA!!, exo)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            awaitCondition { db.trackStatsDao().getByTrackId(trackA.id)?.manualPlayCount == 1 }

            // 2. Tapping Song A while it is already playing (and already counted) adds nothing.
            invokeRegisterUserPlayed(service, trackA.id, PlaybackSource.QUEUE, exo)
            invokeRegisterUserPlayed(service, trackA.id, PlaybackSource.LIBRARY, exo)
            fakeNowMs += 60_000L
            assertEquals(null, tracker.onAdvanceClock(durationMs = trackA.duration))
            assertEquals(1, db.trackStatsDao().getByTrackId(trackA.id)?.manualPlayCount)

            // 3. User manually taps Song B (which carries Play Next flag "tok_B_early") before its turn.
            assertTrue(invokeIsPlayNextFlagged(service, exo.getMediaItemAt(1)))
            invokeRegisterUserPlayed(service, trackB.id, PlaybackSource.QUEUE, exo)
            exo.seekToDefaultPosition(1)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            tracker.onPlayingStateChanged(
                trackId = trackB.id,
                isPlaying = true,
                durationMs = trackB.duration,
                isPlayNextItem = true,
                playNextToken = "tok_B_early",
            )
            fakeNowMs += 30_000L
            val eventB = tracker.onAdvanceClock(durationMs = trackB.duration)
            assertEquals(trackB.id, eventB?.trackId)
            assertEquals(ManualPlayCountEvent.Reason.MANUAL_START, eventB?.reason)
            assertEquals("tok_B_early", eventB?.playNextToken)
            invokeHandleManualPlayCountEvent(service, eventB!!, exo)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            awaitCondition { db.trackStatsDao().getByTrackId(trackB.id)?.manualPlayCount == 1 }

            // B's Play Next token must be cleared so looping back never counts B a second time.
            assertFalse(invokeIsPlayNextFlagged(service, exo.getMediaItemAt(1)))

            // 4. Song C follows automatically -> must NOT count.
            exo.seekToDefaultPosition(2)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            tracker.onPlayingStateChanged(trackC.id, isPlaying = true, durationMs = trackC.duration)
            fakeNowMs += 60_000L
            assertEquals(null, tracker.onAdvanceClock(durationMs = trackC.duration))

            val mostPlayed = db.trackStatsDao().observeTopMostPlayedRows(MediaType.AUDIO.name, limit = 100).first()
            assertEquals(mapOf(10L to 1, 20L to 1), mostPlayed.associate { it.track.id to it.manualPlayCount })
            val recentlyPlayed = db.trackStatsDao().observeRecentlyPlayedRows(MediaType.AUDIO.name, limit = 100).first()
            assertEquals(listOf(20L, 10L), recentlyPlayed.map { it.track.id })
            awaitCondition { db.trackDao().getTrackById(trackA.id)?.playCount == 1 && db.trackDao().getTrackById(trackB.id)?.playCount == 1 }
            assertEquals(1, db.trackDao().getTrackById(trackA.id)?.playCount)
            assertEquals(1, db.trackDao().getTrackById(trackB.id)?.playCount)
            assertEquals(0, db.trackDao().getTrackById(trackC.id)?.playCount)
        } finally {
            serviceController.destroy()
            db.close()
        }
    }

    private suspend fun awaitCondition(timeoutMs: Long = 2_000L, predicate: suspend () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!predicate()) {
            if (System.currentTimeMillis() >= deadline) return
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            kotlinx.coroutines.delay(10L)
        }
    }

    private fun sampleAudioEntity(id: Long, title: String, durationMs: Long): TrackEntity = TrackEntity(
        id = id,
        title = title,
        artist = "Artist $id",
        album = "Album $id",
        folderName = "Music",
        folderPath = "/Music",
        duration = durationMs,
        size = 1_000_000L + id,
        mimeType = "audio/mpeg",
        dateAdded = 100L + id,
        uri = "content://media/external/audio/media/$id",
        albumArtUri = null,
        mediaType = MediaType.AUDIO.name,
    )

    private fun serviceMediaItem(
        track: TrackEntity,
        addedByPlayNext: Boolean = false,
        token: String? = null,
    ): MediaItem {
        val extras = Bundle().apply {
            putLong(PlaybackService.EXTRA_TRACK_ID, track.id)
            putString(PlaybackService.EXTRA_CONTENT_URI, track.uri)
            putLong(PlaybackService.EXTRA_DURATION_MS, track.duration)
            putString(PlaybackService.EXTRA_MEDIA_TYPE, track.mediaType)
            if (addedByPlayNext) {
                putBoolean(PlaybackService.EXTRA_ADDED_BY_PLAY_NEXT, true)
                if (token != null) {
                    putString(PlaybackService.EXTRA_PLAY_NEXT_TOKEN, token)
                }
            }
        }
        return MediaItem.Builder()
            .setMediaId(track.id.toString())
            .setUri(track.uri)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(track.title)
                    .setArtist(track.artist)
                    .setAlbumTitle(track.album)
                    .setExtras(extras)
                    .build(),
            )
            .build()
    }

    private fun createRepository(app: Application, db: VPlayerDatabase): LocalMediaLibraryRepository =
        LocalMediaLibraryRepository(
            context = app,
            trackDao = db.trackDao(),
            playlistDao = db.playlistDao(),
            trackLyricsDao = db.trackLyricsDao(),
            trackStatsDao = db.trackStatsDao(),
            trackOverrideDao = db.trackOverrideDao(),
            bookmarkDao = db.bookmarkDao(),
            audioScanner = AudioScanner(app, app.contentResolver, Dispatchers.Unconfined),
            safHiddenAudioScanner = SafHiddenAudioScanner(app, app.contentResolver, Dispatchers.Unconfined),
            contentResolver = app.contentResolver,
            ioDispatcher = Dispatchers.Unconfined,
        )

    private fun injectField(target: Any, name: String, value: Any?) {
        val field = target.javaClass.getDeclaredField(name)
        field.isAccessible = true
        field.set(target, value)
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> getField(target: Any, name: String): T {
        val field = target.javaClass.getDeclaredField(name)
        field.isAccessible = true
        return field.get(target) as T
    }

    private fun invokeApplyPlayNextCommand(service: PlaybackService, exo: Player, args: Bundle) {
        val method = PlaybackService::class.java.declaredMethods.first { it.name == "applyPlayNextCommand" }
        method.isAccessible = true
        method.invoke(service, exo, args)
    }

    private fun invokeHandleManualPlayCountEvent(
        service: PlaybackService,
        event: ManualPlayCountEvent,
        player: Player?,
    ) {
        val method = PlaybackService::class.java.getDeclaredMethod(
            "handleManualPlayCountEvent",
            ManualPlayCountEvent::class.java,
            Player::class.java,
        )
        method.isAccessible = true
        method.invoke(service, event, player)
    }

    private fun invokeIsPlayNextFlagged(service: PlaybackService, item: MediaItem?): Boolean {
        val method = PlaybackService::class.java.getDeclaredMethod("isPlayNextFlagged", MediaItem::class.java)
        method.isAccessible = true
        return method.invoke(service, item) as Boolean
    }

    private fun invokeRegisterUserPlayed(
        service: PlaybackService,
        trackId: Long,
        source: PlaybackSource,
        player: Player,
    ) {
        val method = PlaybackService::class.java.getDeclaredMethod(
            "registerUserPlayed",
            Long::class.javaPrimitiveType,
            PlaybackSource::class.java,
            Player::class.java,
        )
        method.isAccessible = true
        method.invoke(service, trackId, source, player)
    }
}
