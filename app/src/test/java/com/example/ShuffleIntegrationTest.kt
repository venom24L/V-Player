package com.example

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.vplayer.core.data.local.db.TrackEntity
import com.vplayer.core.data.local.db.VPlayerDatabase
import com.vplayer.core.data.local.mediastore.AudioScanner
import com.vplayer.core.data.local.mediastore.SafHiddenAudioScanner
import com.vplayer.core.data.logging.AppErrorLog
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.data.model.PlaybackSource
import com.vplayer.core.data.repository.LocalMediaLibraryRepository
import com.vplayer.core.player.engine.AppPreferencesStore
import com.vplayer.core.player.engine.AudioEffectsPreferencesStore
import com.vplayer.core.player.engine.Media3PlayerController
import com.vplayer.core.player.engine.PlaybackSessionStore
import com.vplayer.core.player.service.PlaybackService
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ShuffleIntegrationTest {

    private fun createSilentWavFile(dir: File, name: String): File {
        val sampleRate = 8000
        val numSamples = 800 // 0.1s silence
        val dataSize = numSamples * 2
        val buffer = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put("RIFF".toByteArray(Charsets.US_ASCII))
        buffer.putInt(36 + dataSize)
        buffer.put("WAVE".toByteArray(Charsets.US_ASCII))
        buffer.put("fmt ".toByteArray(Charsets.US_ASCII))
        buffer.putInt(16)
        buffer.putShort(1)
        buffer.putShort(1)
        buffer.putInt(sampleRate)
        buffer.putInt(sampleRate * 2)
        buffer.putShort(2)
        buffer.putShort(16)
        buffer.put("data".toByteArray(Charsets.US_ASCII))
        buffer.putInt(dataSize)
        return File(dir, name).apply { writeBytes(buffer.array()) }
    }

    private fun sampleTracks(app: Application, count: Int = 10): List<MediaTrack> {
        val wavDir = File(app.cacheDir, "shuffle_test_wavs").apply { mkdirs() }
        val sharedWav = createSilentWavFile(wavDir, "silent.wav")
        val uriString = Uri.fromFile(sharedWav).toString()
        return (1..count).map { idx ->
            MediaTrack(
                id = 100L + idx,
                title = "Track $idx",
                artist = "Artist ${(idx % 5) + 1}",
                album = "Album ${(idx % 4) + 1}",
                folderName = "Music",
                folderPath = "/Music",
                durationMs = 120_000L,
                sizeBytes = sharedWav.length(),
                mimeType = "audio/wav",
                dateAddedSec = 100L + idx,
                contentUri = uriString,
                albumArtUri = null,
            )
        }
    }

    private fun mediaIds(session: MediaSession): List<Long> =
        (0 until session.player.mediaItemCount).map { session.player.getMediaItemAt(it).mediaId.toLong() }

    private fun waitUntil(timeoutMs: Long = 15_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline && !predicate()) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(15L)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun `enableOrReshuffle skipToNext skipToPrevious and sequential toggle use single linear queue`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        AppErrorLog.init(app)
        AppErrorLog.clear()

        val effectsStore = AudioEffectsPreferencesStore(app, Dispatchers.IO)
        val prefsStore = AppPreferencesStore(app, Dispatchers.IO)
        runBlocking {
            prefsStore.setShuffleEnabled(false)
            effectsStore.savePlaybackSpeed(1.0f)
        }

        val serviceController = Robolectric.buildService(PlaybackService::class.java).create()
        val service = serviceController.get()
        val serviceBinder = service.onBind(Intent(MediaSessionService.SERVICE_INTERFACE))
        assertNotNull(serviceBinder)
        Shadows.shadowOf(app).setComponentNameAndServiceForBindService(
            ComponentName(app, PlaybackService::class.java),
            serviceBinder!!,
        )

        val controller = Media3PlayerController(
            context = app,
            preferencesStore = effectsStore,
            appPreferencesStore = prefsStore,
            ioDispatcher = Dispatchers.IO,
        )

        try {
            val tracks = sampleTracks(app, 10)
            val originalIds = tracks.map { it.id }
            controller.playTrack(tracks[0], tracks, source = PlaybackSource.LIBRARY)
            waitUntil {
                val s = service.sessions.firstOrNull()
                s != null && s.player.mediaItemCount == tracks.size
            }
            val session = service.sessions.first()
            val player = session.player

            // 1. Enable shuffle while at index 0: keeps current track untouched, shuffles upcoming only
            controller.enableOrReshuffle()
            waitUntil {
                session.sessionExtras.getBoolean(PlaybackService.EXTRA_SHUFFLE_ENABLED, false) &&
                    mediaIds(session) != originalIds
            }
            val order1 = mediaIds(session)
            assertFalse("ExoPlayer shuffleModeEnabled must stay false", player.shuffleModeEnabled)
            assertTrue("App shuffle extra must be true", session.sessionExtras.getBoolean(PlaybackService.EXTRA_SHUFFLE_ENABLED, false))
            assertNull("EXTRA_SHUFFLE_ORDER must be null in manual linear mode", session.sessionExtras.getIntArray(PlaybackService.EXTRA_SHUFFLE_ORDER))
            assertEquals("Shuffled queue must be a full permutation", originalIds.toSet(), order1.toSet())
            assertEquals("UI queue must match ExoPlayer queue identically", order1, controller.uiState.value.queue.map { it.id })
            assertEquals("Current track index must stay untouched", 0, player.currentMediaItemIndex)
            assertEquals("Current track ID must stay untouched", originalIds[0], player.currentMediaItem?.mediaId?.toLong())

            // 2. Skip next twice and skip previous once linearly through the shuffled queue
            controller.skipToNext()
            waitUntil { player.currentMediaItemIndex == 1 }
            assertEquals(order1[1], player.currentMediaItem?.mediaId?.toLong())

            controller.skipToNext()
            waitUntil { player.currentMediaItemIndex == 2 }
            assertEquals(order1[2], player.currentMediaItem?.mediaId?.toLong())

            controller.skipToPrevious()
            waitUntil { player.currentMediaItemIndex == 1 }
            assertEquals(order1[1], player.currentMediaItem?.mediaId?.toLong())

            // 3. Turning shuffle OFF restores the original order and keeps the current track current.
            val activeIdBeforeOff = order1[1]
            val activeTrackBeforeOff = tracks.first { it.id == activeIdBeforeOff }
            val expectedActiveIdxAfterOff = originalIds.indexOf(activeIdBeforeOff)
            assertTrue(expectedActiveIdxAfterOff >= 0)
            controller.setShuffleEnabled(false)
            waitUntil {
                !session.sessionExtras.getBoolean(PlaybackService.EXTRA_SHUFFLE_ENABLED, true) &&
                    mediaIds(session) == originalIds
            }
            assertFalse("ExoPlayer shuffleModeEnabled must stay false", player.shuffleModeEnabled)
            assertFalse("UI shuffle state must be false", controller.uiState.value.isShuffleEnabled)
            assertEquals(expectedActiveIdxAfterOff, player.currentMediaItemIndex)
            assertEquals(activeTrackBeforeOff.id, player.currentMediaItem?.mediaId?.toLong())
            assertEquals(originalIds, mediaIds(session))

            // 4. Library shufflePlay uses one weighted pass with ExoPlayer shuffle disabled
            controller.shufflePlay(tracks)
            waitUntil {
                session.sessionExtras.getBoolean(PlaybackService.EXTRA_SHUFFLE_ENABLED, false) &&
                    mediaIds(session) != originalIds
            }
            val orderAfterShufflePlay = mediaIds(session)
            assertFalse("ExoPlayer shuffleModeEnabled must stay false", player.shuffleModeEnabled)
            assertEquals(originalIds.toSet(), orderAfterShufflePlay.toSet())
            assertEquals(0, player.currentMediaItemIndex)
            controller.skipToNext()
            waitUntil { player.currentMediaItemIndex == 1 }
            assertEquals(orderAfterShufflePlay[1], player.currentMediaItem?.mediaId?.toLong())
        } finally {
            controller.release()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            serviceController.destroy()
        }
    }

    @Test
    fun `manual shuffled queue order remains unchanged across next previous queue tap and wrap`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        AppErrorLog.init(app)
        AppErrorLog.clear()

        val effectsStore = AudioEffectsPreferencesStore(app, Dispatchers.IO)
        val prefsStore = AppPreferencesStore(app, Dispatchers.IO)
        runBlocking {
            prefsStore.setShuffleEnabled(false)
            effectsStore.savePlaybackSpeed(1.0f)
        }

        val serviceController = Robolectric.buildService(PlaybackService::class.java).create()
        val service = serviceController.get()
        val serviceBinder = service.onBind(Intent(MediaSessionService.SERVICE_INTERFACE))
        assertNotNull(serviceBinder)
        Shadows.shadowOf(app).setComponentNameAndServiceForBindService(
            ComponentName(app, PlaybackService::class.java),
            serviceBinder!!,
        )

        val controller = Media3PlayerController(
            context = app,
            preferencesStore = effectsStore,
            appPreferencesStore = prefsStore,
            ioDispatcher = Dispatchers.IO,
        )

        try {
            val tracks = sampleTracks(app, 6)
            val originalIds = tracks.map { it.id }
            controller.playTrack(tracks[0], tracks, source = PlaybackSource.LIBRARY)
            waitUntil {
                val s = service.sessions.firstOrNull()
                s != null && s.player.mediaItemCount == tracks.size
            }
            val session = service.sessions.first()
            val player = session.player

            controller.enableOrReshuffle()
            waitUntil {
                session.sessionExtras.getBoolean(PlaybackService.EXTRA_SHUFFLE_ENABLED, false) &&
                    mediaIds(session) != originalIds
            }
            val initialOrder = mediaIds(session)
            assertFalse(player.shuffleModeEnabled)

            controller.skipToNext()
            waitUntil { player.currentMediaItemIndex == 1 }
            assertEquals(initialOrder, mediaIds(session))

            controller.skipToNext()
            waitUntil { player.currentMediaItemIndex == 2 }
            assertEquals(initialOrder, mediaIds(session))

            // Queue tap does not reorder
            controller.playQueueIndex(5)
            waitUntil { player.currentMediaItemIndex == 5 }
            assertEquals(initialOrder, mediaIds(session))

            // Wrap past end via skipToNext lands on index 0 without reshuffling
            controller.skipToNext()
            waitUntil { player.currentMediaItemIndex == 0 }
            assertEquals(initialOrder, mediaIds(session))

            // skipToPrevious wraps back to index 5 without reshuffling
            controller.skipToPrevious()
            waitUntil { player.currentMediaItemIndex == 5 }
            assertEquals(initialOrder, mediaIds(session))

            // Explicit reshuffle while at index 5 moves current track to index 0 and shuffles all other tracks after it.
            val activeIdAtEnd = initialOrder[5]
            controller.enableOrReshuffle()
            waitUntil {
                !player.shuffleModeEnabled &&
                    controller.uiState.value.isShuffleEnabled &&
                    player.currentMediaItemIndex == 0 &&
                    player.currentMediaItem?.mediaId?.toLong() == activeIdAtEnd
            }
            val afterReshuffle = mediaIds(session)
            assertEquals(0, player.currentMediaItemIndex)
            assertEquals(activeIdAtEnd, afterReshuffle.first())
            assertEquals(initialOrder.toSet(), afterReshuffle.toSet())
            assertNotEquals("Reshuffle must produce a new order across all other songs", initialOrder.drop(1), afterReshuffle.drop(1))
            assertEquals(activeIdAtEnd, player.currentMediaItem?.mediaId?.toLong())
            assertFalse(player.shuffleModeEnabled)
        } finally {
            controller.release()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            serviceController.destroy()
        }
    }

    @Test
    fun `reordering queue under shuffle updates Media3 next track without interrupting playback and persists order`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        AppErrorLog.init(app)
        AppErrorLog.clear()

        val effectsStore = AudioEffectsPreferencesStore(app, Dispatchers.IO)
        val prefsStore = AppPreferencesStore(app, Dispatchers.IO)
        val sessionStore = PlaybackSessionStore(app, Dispatchers.IO)
        runBlocking {
            prefsStore.setShuffleEnabled(false)
            effectsStore.savePlaybackSpeed(1.0f)
            sessionStore.clear()
        }

        val serviceController = Robolectric.buildService(PlaybackService::class.java).create()
        val service = serviceController.get()
        val serviceBinder = service.onBind(Intent(MediaSessionService.SERVICE_INTERFACE))
        assertNotNull(serviceBinder)
        Shadows.shadowOf(app).setComponentNameAndServiceForBindService(
            ComponentName(app, PlaybackService::class.java),
            serviceBinder!!,
        )

        val controller = Media3PlayerController(
            context = app,
            preferencesStore = effectsStore,
            appPreferencesStore = prefsStore,
            ioDispatcher = Dispatchers.IO,
            playbackSessionStore = sessionStore,
        )

        try {
            val tracks = sampleTracks(app, 6)
            controller.shufflePlay(tracks)
            waitUntil {
                val s = service.sessions.firstOrNull()
                s != null &&
                    s.player.mediaItemCount == tracks.size &&
                    s.sessionExtras.getBoolean(PlaybackService.EXTRA_SHUFFLE_ENABLED, false)
            }
            val session = service.sessions.first()
            val player = session.player
            val beforeOrder = mediaIds(session)
            val activeId = beforeOrder[0]
            val movedTrackId = beforeOrder.last()
            val wasPlayWhenReady = player.playWhenReady

            controller.moveQueueItemInEffectiveOrder(
                fromDisplayPos = beforeOrder.lastIndex,
                toDisplayPos = 1,
                rotateFromCurrent = false,
            )

            waitUntil {
                player.getMediaItemAt(1).mediaId.toLongOrNull() == movedTrackId
            }

            assertFalse(player.shuffleModeEnabled)
            assertEquals("Active track must remain unchanged", activeId, player.currentMediaItem?.mediaId?.toLongOrNull())
            assertEquals("playWhenReady must remain unchanged", wasPlayWhenReady, player.playWhenReady)

            val expectedAfterMove = beforeOrder.toMutableList().apply {
                val item = removeAt(lastIndex)
                add(1, item)
            }
            assertEquals(expectedAfterMove, mediaIds(session))

            waitUntil {
                runBlocking { sessionStore.getSnapshot().queueTrackIds } == expectedAfterMove
            }
            assertEquals(expectedAfterMove, runBlocking { sessionStore.getSnapshot().queueTrackIds })
            assertTrue(runBlocking { sessionStore.getSnapshot().shuffleOrder }.isEmpty())

            controller.skipToNext()
            waitUntil { player.currentMediaItem?.mediaId?.toLongOrNull() == movedTrackId }
            assertEquals(movedTrackId, player.currentMediaItem?.mediaId?.toLongOrNull())
        } finally {
            controller.release()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            serviceController.destroy()
        }
    }

    @Test
    fun `reordering queue in sequential mode updates Media3 next track without interrupting playback and persists order`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        AppErrorLog.init(app)
        AppErrorLog.clear()

        val effectsStore = AudioEffectsPreferencesStore(app, Dispatchers.IO)
        val prefsStore = AppPreferencesStore(app, Dispatchers.IO)
        val sessionStore = PlaybackSessionStore(app, Dispatchers.IO)
        runBlocking {
            prefsStore.setShuffleEnabled(false)
            effectsStore.savePlaybackSpeed(1.0f)
            sessionStore.clear()
        }

        val serviceController = Robolectric.buildService(PlaybackService::class.java).create()
        val service = serviceController.get()
        val serviceBinder = service.onBind(Intent(MediaSessionService.SERVICE_INTERFACE))
        assertNotNull(serviceBinder)
        Shadows.shadowOf(app).setComponentNameAndServiceForBindService(
            ComponentName(app, PlaybackService::class.java),
            serviceBinder!!,
        )

        val controller = Media3PlayerController(
            context = app,
            preferencesStore = effectsStore,
            appPreferencesStore = prefsStore,
            ioDispatcher = Dispatchers.IO,
            playbackSessionStore = sessionStore,
        )

        try {
            val tracks = sampleTracks(app, 5)
            controller.playTrack(tracks[0], tracks, source = PlaybackSource.LIBRARY)
            waitUntil {
                val s = service.sessions.firstOrNull()
                s != null && s.player.mediaItemCount == tracks.size
            }
            val session = service.sessions.first()
            val player = session.player
            val activeId = tracks[0].id
            val movedTrackId = tracks[3].id
            val wasPlayWhenReady = player.playWhenReady

            controller.moveQueueItemInEffectiveOrder(
                fromDisplayPos = 3,
                toDisplayPos = 1,
                rotateFromCurrent = false,
            )

            waitUntil {
                player.mediaItemCount == 5 &&
                    player.getMediaItemAt(1).mediaId.toLongOrNull() == movedTrackId
            }

            assertEquals("Active track must keep playing uninterrupted", activeId, player.currentMediaItem?.mediaId?.toLongOrNull())
            assertEquals(wasPlayWhenReady, player.playWhenReady)

            val expectedIds = listOf(tracks[0].id, tracks[3].id, tracks[1].id, tracks[2].id, tracks[4].id)
            waitUntil {
                runBlocking { sessionStore.getSnapshot().queueTrackIds } == expectedIds
            }
            assertEquals(expectedIds, runBlocking { sessionStore.getSnapshot().queueTrackIds })

            controller.skipToNext()
            waitUntil { player.currentMediaItem?.mediaId?.toLongOrNull() == movedTrackId }
            assertEquals(movedTrackId, player.currentMediaItem?.mediaId?.toLongOrNull())
        } finally {
            controller.release()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            serviceController.destroy()
        }
    }

    @Test
    fun `removing active track under shuffle advances to next in linear queue and undo restores exact order`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        AppErrorLog.init(app)
        AppErrorLog.clear()

        val effectsStore = AudioEffectsPreferencesStore(app, Dispatchers.IO)
        val prefsStore = AppPreferencesStore(app, Dispatchers.IO)
        val sessionStore = PlaybackSessionStore(app, Dispatchers.IO)
        runBlocking {
            prefsStore.setShuffleEnabled(false)
            effectsStore.savePlaybackSpeed(1.0f)
            sessionStore.clear()
        }

        val serviceController = Robolectric.buildService(PlaybackService::class.java).create()
        val service = serviceController.get()
        val serviceBinder = service.onBind(Intent(MediaSessionService.SERVICE_INTERFACE))
        assertNotNull(serviceBinder)
        Shadows.shadowOf(app).setComponentNameAndServiceForBindService(
            ComponentName(app, PlaybackService::class.java),
            serviceBinder!!,
        )

        val controller = Media3PlayerController(
            context = app,
            preferencesStore = effectsStore,
            appPreferencesStore = prefsStore,
            ioDispatcher = Dispatchers.IO,
            playbackSessionStore = sessionStore,
        )

        try {
            val tracks = sampleTracks(app, 5)
            controller.shufflePlay(tracks)
            waitUntil {
                val s = service.sessions.firstOrNull()
                s != null &&
                    s.player.mediaItemCount == tracks.size &&
                    s.sessionExtras.getBoolean(PlaybackService.EXTRA_SHUFFLE_ENABLED, false)
            }
            val session = service.sessions.first()
            val player = session.player

            val initialIds = mediaIds(session)
            val removedTrack = controller.uiState.value.queue[0]
            val expectedNextTrackId = initialIds[1]
            val wasPlayWhenReady = player.playWhenReady

            controller.removeQueueItem(0)
            waitUntil {
                player.mediaItemCount == tracks.size - 1 &&
                    player.currentMediaItem?.mediaId?.toLongOrNull() == expectedNextTrackId
            }
            assertEquals(tracks.size - 1, player.mediaItemCount)
            assertEquals(expectedNextTrackId, player.currentMediaItem?.mediaId?.toLongOrNull())
            assertEquals(wasPlayWhenReady, player.playWhenReady)

            controller.restoreQueueItem(track = removedTrack, rawIndex = 0, shuffleDisplayPos = -1)
            waitUntil {
                player.mediaItemCount == tracks.size && mediaIds(session) == initialIds
            }
            assertEquals(initialIds, mediaIds(session))
            assertEquals(expectedNextTrackId, player.currentMediaItem?.mediaId?.toLongOrNull())
            waitUntil { runBlocking { sessionStore.getSnapshot().queueTrackIds } == initialIds }
            assertEquals(initialIds, runBlocking { sessionStore.getSnapshot().queueTrackIds })
        } finally {
            controller.release()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            serviceController.destroy()
        }
    }

    @Test
    fun `removing and restoring track in sequential mode restores exact queue order and persists`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        AppErrorLog.init(app)
        AppErrorLog.clear()

        val effectsStore = AudioEffectsPreferencesStore(app, Dispatchers.IO)
        val prefsStore = AppPreferencesStore(app, Dispatchers.IO)
        val sessionStore = PlaybackSessionStore(app, Dispatchers.IO)
        runBlocking {
            prefsStore.setShuffleEnabled(false)
            effectsStore.savePlaybackSpeed(1.0f)
            sessionStore.clear()
        }

        val serviceController = Robolectric.buildService(PlaybackService::class.java).create()
        val service = serviceController.get()
        val serviceBinder = service.onBind(Intent(MediaSessionService.SERVICE_INTERFACE))
        assertNotNull(serviceBinder)
        Shadows.shadowOf(app).setComponentNameAndServiceForBindService(
            ComponentName(app, PlaybackService::class.java),
            serviceBinder!!,
        )

        val controller = Media3PlayerController(
            context = app,
            preferencesStore = effectsStore,
            appPreferencesStore = prefsStore,
            ioDispatcher = Dispatchers.IO,
            playbackSessionStore = sessionStore,
        )

        try {
            val tracks = sampleTracks(app, 4)
            val initialIds = tracks.map { it.id }
            controller.playTrack(tracks[0], tracks, source = PlaybackSource.LIBRARY)
            waitUntil {
                val s = service.sessions.firstOrNull()
                s != null && s.player.mediaItemCount == tracks.size
            }
            val session = service.sessions.first()
            val player = session.player

            controller.removeQueueItem(2)
            waitUntil { player.mediaItemCount == 3 }
            assertEquals(listOf(tracks[0].id, tracks[1].id, tracks[3].id), mediaIds(session))

            controller.restoreQueueItem(track = tracks[2], rawIndex = 2, shuffleDisplayPos = -1)
            waitUntil {
                player.mediaItemCount == 4 &&
                    player.getMediaItemAt(2).mediaId.toLongOrNull() == tracks[2].id
            }
            assertEquals(initialIds, mediaIds(session))

            waitUntil { runBlocking { sessionStore.getSnapshot().queueTrackIds } == initialIds }
            assertEquals(initialIds, runBlocking { sessionStore.getSnapshot().queueTrackIds })
        } finally {
            controller.release()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            serviceController.destroy()
        }
    }

    @Test
    fun `cold start with saved shuffle ON keeps ExoPlayer shuffleModeEnabled false and preserves queue order`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        AppErrorLog.init(app)
        AppErrorLog.clear()

        val effectsStore = AudioEffectsPreferencesStore(app, Dispatchers.IO)
        val prefsStore = AppPreferencesStore(app, Dispatchers.IO)
        val sessionStore = PlaybackSessionStore(app, Dispatchers.IO)
        val tracks = sampleTracks(app, 6)
        val savedQueueIds = tracks.map { it.id }

        runBlocking {
            prefsStore.setShuffleEnabled(true)
            effectsStore.savePlaybackSpeed(1.0f)
            sessionStore.saveSession(
                track = tracks[0],
                positionMs = 12_000L,
                queue = tracks,
                shuffleOrder = emptyList(),
            )
        }

        val serviceController = Robolectric.buildService(PlaybackService::class.java).create()
        val service = serviceController.get()
        val serviceBinder = service.onBind(Intent(MediaSessionService.SERVICE_INTERFACE))
        assertNotNull(serviceBinder)
        Shadows.shadowOf(app).setComponentNameAndServiceForBindService(
            ComponentName(app, PlaybackService::class.java),
            serviceBinder!!,
        )

        val db = Room.inMemoryDatabaseBuilder(app, VPlayerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        runBlocking {
            db.trackDao().insertNewTracks(
                tracks.map { t ->
                    TrackEntity(
                        id = t.id,
                        title = t.title,
                        artist = t.artist,
                        album = t.album,
                        folderName = t.folderName,
                        folderPath = t.folderPath,
                        duration = t.durationMs,
                        size = t.sizeBytes,
                        mimeType = t.mimeType,
                        dateAdded = t.dateAddedSec,
                        dateModified = t.dateModifiedSec,
                        uri = t.contentUri,
                        albumArtUri = t.albumArtUri,
                    )
                },
            )
        }
        val repo = LocalMediaLibraryRepository(
            context = app,
            trackDao = db.trackDao(),
            playlistDao = db.playlistDao(),
            trackLyricsDao = db.trackLyricsDao(),
            trackStatsDao = db.trackStatsDao(),
            trackOverrideDao = db.trackOverrideDao(),
            bookmarkDao = db.bookmarkDao(),
            audioScanner = AudioScanner(app, app.contentResolver, Dispatchers.IO),
            safHiddenAudioScanner = SafHiddenAudioScanner(app, app.contentResolver, Dispatchers.IO),
            contentResolver = app.contentResolver,
            ioDispatcher = Dispatchers.IO,
            audioFileTitleUpdater = null,
        )

        val controller = Media3PlayerController(
            context = app,
            preferencesStore = effectsStore,
            appPreferencesStore = prefsStore,
            ioDispatcher = Dispatchers.IO,
            playbackSessionStore = sessionStore,
            mediaLibraryRepository = repo,
        )

        try {
            waitUntil {
                controller.uiState.value.currentTrack?.id == tracks[0].id &&
                    controller.uiState.value.queue.size == tracks.size &&
                    controller.uiState.value.isShuffleEnabled
            }
            assertEquals("Expected full queue restored before seek", tracks.size, controller.uiState.value.queue.size)
            assertTrue("Expected UI shuffle state to load as true", controller.uiState.value.isShuffleEnabled)

            controller.seekTo(15_000L)
            waitUntil {
                val s = service.sessions.firstOrNull()
                s != null &&
                    s.player.mediaItemCount == tracks.size &&
                    s.sessionExtras.getBoolean(PlaybackService.EXTRA_SHUFFLE_ENABLED, false)
            }

            val session = service.sessions.first()
            val player = session.player
            assertEquals(tracks.size, player.mediaItemCount)
            assertFalse("ExoPlayer shuffleModeEnabled must stay false on cold start restore", player.shuffleModeEnabled)
            assertTrue("App shuffle state must remain true", controller.uiState.value.isShuffleEnabled)
            assertTrue("sessionExtras EXTRA_SHUFFLE_ENABLED must be true", session.sessionExtras.getBoolean(PlaybackService.EXTRA_SHUFFLE_ENABLED, false))
            assertNull("EXTRA_SHUFFLE_ORDER must be null", session.sessionExtras.getIntArray(PlaybackService.EXTRA_SHUFFLE_ORDER))
            assertEquals("Saved linear queue order must be preserved on restore", savedQueueIds, mediaIds(session))

            controller.setShuffleEnabled(false)
            waitUntil {
                !session.sessionExtras.getBoolean(PlaybackService.EXTRA_SHUFFLE_ENABLED, true) &&
                    !controller.uiState.value.isShuffleEnabled
            }
            assertFalse(player.shuffleModeEnabled)
            assertFalse(controller.uiState.value.isShuffleEnabled)
        } finally {
            controller.release()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            serviceController.destroy()
            db.close()
            runBlocking { sessionStore.clear() }
        }
    }

    @Test
    fun `10 songs pick song 5 press shuffle puts 5 first shuffles all 9 others reshuffles anew and restores original on off`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        AppErrorLog.init(app)
        AppErrorLog.clear()

        val effectsStore = AudioEffectsPreferencesStore(app, Dispatchers.IO)
        val prefsStore = AppPreferencesStore(app, Dispatchers.IO)
        runBlocking {
            prefsStore.setShuffleEnabled(false)
            prefsStore.setIncludeLongTracksInShuffle(true)
            effectsStore.savePlaybackSpeed(1.0f)
        }

        val serviceController = Robolectric.buildService(PlaybackService::class.java).create()
        val service = serviceController.get()
        val serviceBinder = service.onBind(Intent(MediaSessionService.SERVICE_INTERFACE))
        assertNotNull(serviceBinder)
        Shadows.shadowOf(app).setComponentNameAndServiceForBindService(
            ComponentName(app, PlaybackService::class.java),
            serviceBinder!!,
        )

        val controller = Media3PlayerController(
            context = app,
            preferencesStore = effectsStore,
            appPreferencesStore = prefsStore,
            ioDispatcher = Dispatchers.IO,
        )

        try {
            // 10 songs: IDs 101..110; song #5 is index 4 (ID 105)
            // Use a 20s silent WAV so seeking to 5000ms stays genuinely mid-track.
            val wavDir = File(app.cacheDir, "shuffle10_test_wavs").apply { mkdirs() }
            val wav20s = run {
                val sampleRate = 4000
                val numSamples = sampleRate * 20
                val dataSize = numSamples * 2
                val buffer = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN)
                buffer.put("RIFF".toByteArray(Charsets.US_ASCII))
                buffer.putInt(36 + dataSize)
                buffer.put("WAVE".toByteArray(Charsets.US_ASCII))
                buffer.put("fmt ".toByteArray(Charsets.US_ASCII))
                buffer.putInt(16)
                buffer.putShort(1)
                buffer.putShort(1)
                buffer.putInt(sampleRate)
                buffer.putInt(sampleRate * 2)
                buffer.putShort(2)
                buffer.putShort(16)
                buffer.put("data".toByteArray(Charsets.US_ASCII))
                buffer.putInt(dataSize)
                File(wavDir, "silent_20s.wav").apply { writeBytes(buffer.array()) }
            }
            val uriString = Uri.fromFile(wav20s).toString()
            val tracks = sampleTracks(app, 10).map { it.copy(contentUri = uriString, sizeBytes = wav20s.length()) }
            val originalIds = tracks.map { it.id }
            val song5 = tracks[4]
            val other9Ids = originalIds.filter { it != song5.id }.toSet()

            controller.playTrack(song5, tracks, source = PlaybackSource.LIBRARY)
            waitUntil {
                val s = service.sessions.firstOrNull()
                s != null &&
                    s.player.mediaItemCount == 10 &&
                    s.player.currentMediaItemIndex == 4 &&
                    s.player.playbackState == androidx.media3.common.Player.STATE_READY
            }
            val session = service.sessions.first()
            val player = session.player

            controller.seekTo(5_000L)
            waitUntil { player.currentPosition >= 4_500L && player.playWhenReady }

            var seekDiscontinuities = 0
            var transitions = 0
            var idleStates = 0
            val continuityListener = object : androidx.media3.common.Player.Listener {
                override fun onPositionDiscontinuity(
                    oldPosition: androidx.media3.common.Player.PositionInfo,
                    newPosition: androidx.media3.common.Player.PositionInfo,
                    reason: Int,
                ) {
                    if (reason == androidx.media3.common.Player.DISCONTINUITY_REASON_SEEK ||
                        reason == androidx.media3.common.Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT
                    ) {
                        seekDiscontinuities++
                    }
                }

                override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
                    transitions++
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == androidx.media3.common.Player.STATE_IDLE) {
                        idleStates++
                    }
                }
            }
            player.addListener(continuityListener)

            // 1. Press shuffle: #5 must be first, all other 9 (1..4 and 6..10) follow in random order, no restart or gap.
            controller.enableOrReshuffle()
            waitUntil {
                session.sessionExtras.getBoolean(PlaybackService.EXTRA_SHUFFLE_ENABLED, false) &&
                    player.currentMediaItemIndex == 0 &&
                    controller.uiState.value.isShuffleEnabled
            }
            val order1 = mediaIds(session)
            assertEquals("Zero seek discontinuities allowed on shuffle", 0, seekDiscontinuities)
            assertEquals("Current song must not restart/transition on shuffle", 0, transitions)
            assertEquals("Player must not enter STATE_IDLE on shuffle", 0, idleStates)
            assertTrue("Current song must keep playing on shuffle", player.playWhenReady)
            assertTrue("Playback position must be preserved", player.currentPosition >= 4_500L)
            assertFalse("ExoPlayer shuffleModeEnabled must stay false", player.shuffleModeEnabled)
            assertEquals("Song #5 must be first (index 0)", song5.id, order1.first())
            assertEquals("All 9 other songs (above and below) must follow", other9Ids, order1.drop(1).toSet())
            assertEquals("Queue UI must show real playback order", order1, controller.uiState.value.queue.map { it.id })
            val naturalRemaining = originalIds.filter { it != song5.id }
            assertNotEquals("Remaining 9 songs must be shuffled", naturalRemaining, order1.drop(1))

            // 2. Press shuffle again while ON -> new order with same rule (#5 at index 0, all 9 others shuffled)
            controller.enableOrReshuffle()
            waitUntil {
                mediaIds(session) != order1 &&
                    player.currentMediaItemIndex == 0 &&
                    player.currentMediaItem?.mediaId?.toLong() == song5.id
            }
            val order2 = mediaIds(session)
            assertEquals("Zero seek discontinuities on reshuffle", 0, seekDiscontinuities)
            assertEquals("Zero transitions on reshuffle", 0, transitions)
            assertEquals("Song #5 must stay first on reshuffle", song5.id, order2.first())
            assertEquals("All 9 other songs must still follow", other9Ids, order2.drop(1).toSet())
            assertNotEquals("Pressing shuffle again must produce a new order", order1.drop(1), order2.drop(1))
            assertEquals(order2, controller.uiState.value.queue.map { it.id })

            // 3. Next / Previous / Notification next follow real playback order
            controller.skipToNext()
            waitUntil { player.currentMediaItemIndex == 1 }
            assertEquals(order2[1], player.currentMediaItem?.mediaId?.toLong())

            controller.skipToNext()
            waitUntil { player.currentMediaItemIndex == 2 }
            assertEquals(order2[2], player.currentMediaItem?.mediaId?.toLong())

            controller.skipToPrevious()
            waitUntil { player.currentMediaItemIndex == 1 }
            assertEquals(order2[1], player.currentMediaItem?.mediaId?.toLong())

            // 4. Press shuffle again while at index 1 (with 1 already-played song above it) -> moves current to index 0 and shuffles ALL 9 others including order2[0]
            val currentBeforeReshuffle = order2[1]
            controller.enableOrReshuffle()
            waitUntil {
                player.currentMediaItemIndex == 0 &&
                    player.currentMediaItem?.mediaId?.toLong() == currentBeforeReshuffle &&
                    mediaIds(session) != order2
            }
            val order3 = mediaIds(session)
            assertEquals(currentBeforeReshuffle, order3.first())
            assertTrue("Previously played song above current must be included after it", order2[0] in order3.drop(1))
            assertEquals(originalIds.toSet(), order3.toSet())
            assertEquals(order3, controller.uiState.value.queue.map { it.id })

            // 5. Turn shuffle OFF -> restores original 1..10 order and keeps current song current without restart
            seekDiscontinuities = 0
            transitions = 0
            idleStates = 0
            controller.setShuffleEnabled(false)
            waitUntil {
                !session.sessionExtras.getBoolean(PlaybackService.EXTRA_SHUFFLE_ENABLED, true) &&
                    mediaIds(session) == originalIds
            }
            player.removeListener(continuityListener)
            assertEquals("Zero seek discontinuities when turning shuffle off", 0, seekDiscontinuities)
            assertEquals("Zero transitions when turning shuffle off", 0, transitions)
            assertEquals("Zero IDLE states when turning shuffle off", 0, idleStates)
            assertEquals("Original 1..10 order must be restored", originalIds, mediaIds(session))
            assertEquals("Queue UI must match restored original order", originalIds, controller.uiState.value.queue.map { it.id })
            assertEquals("Current song must remain current", currentBeforeReshuffle, player.currentMediaItem?.mediaId?.toLong())
            assertEquals(originalIds.indexOf(currentBeforeReshuffle), player.currentMediaItemIndex)
        } finally {
            controller.release()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            serviceController.destroy()
        }
    }
}
