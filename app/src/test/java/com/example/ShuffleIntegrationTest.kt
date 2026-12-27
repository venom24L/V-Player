package com.example

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.media3.common.Player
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
import com.vplayer.core.player.service.PlaybackService
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        buffer.putInt(16) // PCM chunk size
        buffer.putShort(1) // AudioFormat PCM
        buffer.putShort(1) // NumChannels mono
        buffer.putInt(sampleRate)
        buffer.putInt(sampleRate * 2) // ByteRate
        buffer.putShort(2) // BlockAlign
        buffer.putShort(16) // BitsPerSample
        buffer.put("data".toByteArray(Charsets.US_ASCII))
        buffer.putInt(dataSize)
        // Remaining bytes are zero (silence).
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

    @Test
    fun `enableOrReshuffle skipToNext skipToPrevious sameQueue and sequential toggle work`() {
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

        fun waitUntil(timeoutMs: Long = 15_000L, predicate: () -> Boolean) {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline && !predicate()) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(15L)
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }

        try {
            val tracks = sampleTracks(app, 10)
            controller.playTrack(tracks[0], tracks, source = PlaybackSource.LIBRARY)

            waitUntil {
                val s = service.sessions.firstOrNull()
                s != null && s.player.mediaItemCount == tracks.size
            }
            val session: MediaSession = service.sessions.first()
            val player = session.player

            // 1. Enable shuffle via Now Playing button path (enableOrReshuffle)
            controller.enableOrReshuffle()
            waitUntil {
                player.shuffleModeEnabled &&
                    session.sessionExtras.getIntArray(PlaybackService.EXTRA_SHUFFLE_ORDER)?.size == tracks.size
            }
            val order1 = session.sessionExtras.getIntArray(PlaybackService.EXTRA_SHUFFLE_ORDER)
            assertTrue("shuffleModeEnabled must be true", player.shuffleModeEnabled)
            assertNotNull("EXTRA_SHUFFLE_ORDER must be published, logs=${AppErrorLog.logText.value}", order1)
            assertEquals("order1 size", tracks.size, order1!!.size)
            assertEquals("Current track index 0 must start shuffle order", 0, order1[0])

            val tl = player.currentTimeline
            val nextFromTimeline = tl.getNextWindowIndex(0, Player.REPEAT_MODE_OFF, true)
            assertEquals("Timeline next window must equal order1[1]", order1[1], nextFromTimeline)

            // 2. Skip next twice and skip previous once via controller
            controller.skipToNext()
            waitUntil { player.currentMediaItemIndex == order1[1] }
            assertEquals(
                "skipToNext #1 must land on order1[1] (order1=${order1.toList()}, logs=${AppErrorLog.logText.value})",
                order1[1],
                player.currentMediaItemIndex,
            )

            controller.skipToNext()
            waitUntil { player.currentMediaItemIndex == order1[2] }
            assertEquals(
                "skipToNext #2 must land on order1[2] (order1=${order1.toList()}, logs=${AppErrorLog.logText.value})",
                order1[2],
                player.currentMediaItemIndex,
            )

            controller.skipToPrevious()
            waitUntil { player.currentMediaItemIndex == order1[1] }
            assertEquals(
                "skipToPrevious must return to order1[1] (order1=${order1.toList()}, logs=${AppErrorLog.logText.value})",
                order1[1],
                player.currentMediaItemIndex,
            )

            // 3. Replaying same queue with shuffle ON must stay synced with ExoPlayer's shuffle order
            controller.playTrack(tracks[2], tracks, source = PlaybackSource.LIBRARY)
            waitUntil {
                player.currentMediaItemIndex == 2 &&
                    session.sessionExtras.getIntArray(PlaybackService.EXTRA_SHUFFLE_ORDER)?.firstOrNull() == 2
            }
            val orderAfterSameQueue = session.sessionExtras.getIntArray(PlaybackService.EXTRA_SHUFFLE_ORDER)
            assertNotNull(orderAfterSameQueue)
            assertEquals(
                "When replaying same queue with shuffle ON, order must start at newly selected index 2",
                2,
                orderAfterSameQueue!![0],
            )
            assertEquals(
                "Timeline next must match published order[1]",
                orderAfterSameQueue[1],
                player.currentTimeline.getNextWindowIndex(2, Player.REPEAT_MODE_OFF, true),
            )

            // 4. Switching back to Sequential clears shuffle order and skips linearly
            controller.setShuffleEnabled(false)
            waitUntil {
                !player.shuffleModeEnabled &&
                    session.sessionExtras.getIntArray(PlaybackService.EXTRA_SHUFFLE_ORDER) == null
            }
            assertFalse("shuffleModeEnabled must be false", player.shuffleModeEnabled)
            assertNull(session.sessionExtras.getIntArray(PlaybackService.EXTRA_SHUFFLE_ORDER))
            controller.skipToNext()
            waitUntil { player.currentMediaItemIndex == 3 }
            assertEquals("Sequential skipToNext from 2 must land on 3", 3, player.currentMediaItemIndex)

            // 5. Library Shuffle Play flow (setShuffleEnabled(true) + playTrack)
            controller.setShuffleEnabled(true)
            controller.playTrack(tracks[4], tracks, source = PlaybackSource.SHUFFLE)
            waitUntil {
                player.shuffleModeEnabled &&
                    player.currentMediaItemIndex == 4 &&
                    session.sessionExtras.getIntArray(PlaybackService.EXTRA_SHUFFLE_ORDER)?.firstOrNull() == 4
            }
            val orderAfterShufflePlay = session.sessionExtras.getIntArray(PlaybackService.EXTRA_SHUFFLE_ORDER)
            assertNotNull(orderAfterShufflePlay)
            assertEquals(4, orderAfterShufflePlay!![0])
            controller.skipToNext()
            waitUntil { player.currentMediaItemIndex == orderAfterShufflePlay[1] }
            assertEquals(
                "Shuffle play skipToNext must land on published order[1]",
                orderAfterShufflePlay[1],
                player.currentMediaItemIndex,
            )
        } finally {
            controller.release()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            serviceController.destroy()
        }
    }

    @Test
    fun `shuffle order remains unchanged across 5 songs via next previous queue tap and wrap`() {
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

        fun waitUntil(timeoutMs: Long = 15_000L, predicate: () -> Boolean) {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline && !predicate()) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(15L)
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }

        try {
            val tracks = sampleTracks(app, 5)
            controller.playTrack(tracks[0], tracks, source = PlaybackSource.LIBRARY)
            waitUntil {
                val s = service.sessions.firstOrNull()
                s != null && s.player.mediaItemCount == tracks.size
            }
            val session: MediaSession = service.sessions.first()
            val player = session.player

            controller.enableOrReshuffle()
            waitUntil {
                player.shuffleModeEnabled &&
                    session.sessionExtras.getIntArray(PlaybackService.EXTRA_SHUFFLE_ORDER)?.size == tracks.size
            }
            val initialOrder = session.sessionExtras.getIntArray(PlaybackService.EXTRA_SHUFFLE_ORDER)!!.copyOf()
            assertEquals("Initial shuffle order starts at track 0", 0, initialOrder[0])

            // Advance through 5 songs using next, queue tap, previous, next, next (including cycle wrap)
            controller.skipToNext()
            waitUntil { player.currentMediaItemIndex == initialOrder[1] }
            assertTrue(
                "Order must not change after skipToNext #1",
                initialOrder.contentEquals(session.sessionExtras.getIntArray(PlaybackService.EXTRA_SHUFFLE_ORDER)),
            )

            controller.skipToNext()
            waitUntil { player.currentMediaItemIndex == initialOrder[2] }
            assertTrue(
                "Order must not change after skipToNext #2",
                initialOrder.contentEquals(session.sessionExtras.getIntArray(PlaybackService.EXTRA_SHUFFLE_ORDER)),
            )

            // Tap a track inside the queue directly — must NOT reorder
            controller.playQueueIndex(initialOrder[4])
            waitUntil { player.currentMediaItemIndex == initialOrder[4] }
            assertEquals(
                "playQueueIndex must land on initialOrder[4] (order=${initialOrder.toList()}, logs=${AppErrorLog.logText.value})",
                initialOrder[4],
                player.currentMediaItemIndex,
            )
            Thread.sleep(120L)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertTrue(
                "Order must not change after selecting a track from inside the queue",
                initialOrder.contentEquals(session.sessionExtras.getIntArray(PlaybackService.EXTRA_SHUFFLE_ORDER)),
            )

            // Wrap past the end of the 5-track cycle via skipToNext — must NOT auto-reshuffle
            controller.skipToNext()
            waitUntil { player.currentMediaItemIndex == initialOrder[0] }
            assertEquals(
                "skipToNext wrap must land on initialOrder[0] (order=${initialOrder.toList()}, repeat=${player.repeatMode})",
                initialOrder[0],
                player.currentMediaItemIndex,
            )
            Thread.sleep(120L)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertTrue(
                "Order must not change after wrapping cycle back to index 0",
                initialOrder.contentEquals(session.sessionExtras.getIntArray(PlaybackService.EXTRA_SHUFFLE_ORDER)),
            )

            // Move back with skipToPrevious — must stay on initialOrder[4] without reordering
            controller.skipToPrevious()
            waitUntil { player.currentMediaItemIndex == initialOrder[4] }
            assertEquals(
                "skipToPrevious wrap must land on initialOrder[4] (order=${initialOrder.toList()}, repeat=${player.repeatMode})",
                initialOrder[4],
                player.currentMediaItemIndex,
            )
            Thread.sleep(120L)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertTrue(
                "Order must not change after skipToPrevious",
                initialOrder.contentEquals(session.sessionExtras.getIntArray(PlaybackService.EXTRA_SHUFFLE_ORDER)),
            )

            // Explicit shuffle button DOES reorder around current track (initialOrder[4])
            controller.enableOrReshuffle()
            waitUntil {
                session.sessionExtras.getIntArray(PlaybackService.EXTRA_SHUFFLE_ORDER)?.firstOrNull() == initialOrder[4]
            }
            val afterShuffleBtn = session.sessionExtras.getIntArray(PlaybackService.EXTRA_SHUFFLE_ORDER)
            assertNotNull(afterShuffleBtn)
            assertEquals(
                "enableOrReshuffle must start at current=${initialOrder[4]} (curIdx=${player.currentMediaItemIndex}, after=${afterShuffleBtn?.toList()}, initial=${initialOrder.toList()})",
                initialOrder[4],
                afterShuffleBtn!![0],
            )

            // Selecting a track from the library DOES reorder around the newly selected track
            val libraryPickedIdx = initialOrder[2]
            controller.playTrack(tracks[libraryPickedIdx], tracks, source = PlaybackSource.LIBRARY)
            waitUntil {
                player.currentMediaItemIndex == libraryPickedIdx &&
                    session.sessionExtras.getIntArray(PlaybackService.EXTRA_SHUFFLE_ORDER)?.firstOrNull() == libraryPickedIdx
            }
            val afterLibraryPick = session.sessionExtras.getIntArray(PlaybackService.EXTRA_SHUFFLE_ORDER)
            assertNotNull(afterLibraryPick)
            assertEquals(libraryPickedIdx, afterLibraryPick!![0])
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
        val sessionStore = com.vplayer.core.player.engine.PlaybackSessionStore(app, Dispatchers.IO)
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

        fun waitUntil(timeoutMs: Long = 15_000L, predicate: () -> Boolean) {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline && !predicate()) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(15L)
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }

        try {
            val tracks = sampleTracks(app, 6)
            controller.playTrack(tracks[0], tracks, source = PlaybackSource.LIBRARY)
            waitUntil {
                val s = service.sessions.firstOrNull()
                s != null && s.player.mediaItemCount == tracks.size
            }
            val session: MediaSession = service.sessions.first()
            val player = session.player

            controller.enableOrReshuffle()
            waitUntil {
                player.shuffleModeEnabled &&
                    session.sessionExtras.getIntArray(PlaybackService.EXTRA_SHUFFLE_ORDER)?.size == tracks.size &&
                    controller.uiState.value.shuffleOrder.size == tracks.size
            }
            val beforeOrder = session.sessionExtras.getIntArray(PlaybackService.EXTRA_SHUFFLE_ORDER)!!.copyOf()
            val activeRawIdx = player.currentMediaItemIndex
            val activeDisplayPos = beforeOrder.indexOf(activeRawIdx)
            val movedFromPos = beforeOrder.lastIndex
            val movedToPos = activeDisplayPos + 1
            val expectedNextRawIdx = beforeOrder[movedFromPos]
            val wasPlayWhenReady = player.playWhenReady

            // Move the last item in the visible shuffled queue to immediately follow the active track
            controller.moveQueueItemInEffectiveOrder(
                fromDisplayPos = movedFromPos,
                toDisplayPos = movedToPos,
                rotateFromCurrent = false,
            )

            waitUntil {
                session.sessionExtras.getIntArray(PlaybackService.EXTRA_SHUFFLE_ORDER)?.getOrNull(movedToPos) == expectedNextRawIdx
            }

            // Playback must NOT be interrupted
            assertEquals("Active media item must remain unchanged", activeRawIdx, player.currentMediaItemIndex)
            assertEquals("playWhenReady must remain unchanged", wasPlayWhenReady, player.playWhenReady)

            // Media3 timeline next window MUST match the new visible order
            val updatedOrder = session.sessionExtras.getIntArray(PlaybackService.EXTRA_SHUFFLE_ORDER)!!
            assertEquals(expectedNextRawIdx, updatedOrder[movedToPos])
            assertEquals(
                "Media3 timeline next window must match reordered visible next track",
                expectedNextRawIdx,
                player.currentTimeline.getNextWindowIndex(activeRawIdx, Player.REPEAT_MODE_OFF, true),
            )

            // Persisted session snapshot MUST contain the updated shuffleOrder
            waitUntil {
                runBlocking { sessionStore.getSnapshot().shuffleOrder } == updatedOrder.toList()
            }
            val persisted = runBlocking { sessionStore.getSnapshot() }
            assertEquals(updatedOrder.toList(), persisted.shuffleOrder)

            // Skipping next MUST play the exact track moved to right after current
            controller.skipToNext()
            waitUntil { player.currentMediaItemIndex == expectedNextRawIdx }
            assertEquals(expectedNextRawIdx, player.currentMediaItemIndex)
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
        val sessionStore = com.vplayer.core.player.engine.PlaybackSessionStore(app, Dispatchers.IO)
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

        fun waitUntil(timeoutMs: Long = 15_000L, predicate: () -> Boolean) {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline && !predicate()) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(15L)
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }

        try {
            val tracks = sampleTracks(app, 5)
            controller.playTrack(tracks[0], tracks, source = PlaybackSource.LIBRARY)
            waitUntil {
                val s = service.sessions.firstOrNull()
                s != null && s.player.mediaItemCount == tracks.size
            }
            val session: MediaSession = service.sessions.first()
            val player = session.player
            val activeId = tracks[0].id
            val movedTrackId = tracks[3].id
            val wasPlayWhenReady = player.playWhenReady

            // Move track index 3 directly after track index 0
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
    fun `removing active track under shuffle advances to next in shuffleOrder and undo restores exact order`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        AppErrorLog.init(app)
        AppErrorLog.clear()

        val effectsStore = AudioEffectsPreferencesStore(app, Dispatchers.IO)
        val prefsStore = AppPreferencesStore(app, Dispatchers.IO)
        val sessionStore = com.vplayer.core.player.engine.PlaybackSessionStore(app, Dispatchers.IO)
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

        fun waitUntil(timeoutMs: Long = 15_000L, predicate: () -> Boolean) {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline && !predicate()) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(15L)
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }

        try {
            val tracks = sampleTracks(app, 5)
            controller.playTrack(tracks[0], tracks, source = PlaybackSource.LIBRARY)
            waitUntil {
                val s = service.sessions.firstOrNull()
                s != null && s.player.mediaItemCount == tracks.size
            }
            val session: MediaSession = service.sessions.first()
            val player = session.player

            controller.enableOrReshuffle()
            waitUntil {
                player.shuffleModeEnabled &&
                    session.sessionExtras.getIntArray(PlaybackService.EXTRA_SHUFFLE_ORDER)?.size == tracks.size
            }
            val initialOrder = session.sessionExtras.getIntArray(PlaybackService.EXTRA_SHUFFLE_ORDER)!!.copyOf()
            val initialIds = tracks.map { it.id }
            val activeRawIdx = player.currentMediaItemIndex
            val activeDisplayPos = initialOrder.indexOf(activeRawIdx)
            val removedTrack = tracks[activeRawIdx]
            val expectedNextTrackId = tracks[initialOrder[(activeDisplayPos + 1) % tracks.size]].id
            val wasPlayWhenReady = player.playWhenReady

            // 1. Remove the currently playing track
            controller.removeQueueItem(activeRawIdx)
            waitUntil {
                player.mediaItemCount == tracks.size - 1 &&
                    player.currentMediaItem?.mediaId?.toLongOrNull() == expectedNextTrackId
            }
            assertEquals(tracks.size - 1, player.mediaItemCount)
            assertEquals(
                "Removing active track must advance to exact next track in shuffleOrder",
                expectedNextTrackId,
                player.currentMediaItem?.mediaId?.toLongOrNull(),
            )
            assertEquals(wasPlayWhenReady, player.playWhenReady)

            // 2. Undo: restore track to exact same raw index and shuffle position
            controller.restoreQueueItem(
                track = removedTrack,
                rawIndex = activeRawIdx,
                shuffleDisplayPos = activeDisplayPos,
            )
            waitUntil {
                player.mediaItemCount == tracks.size &&
                    initialOrder.contentEquals(session.sessionExtras.getIntArray(PlaybackService.EXTRA_SHUFFLE_ORDER))
            }
            val restoredIds = (0 until player.mediaItemCount).mapNotNull {
                player.getMediaItemAt(it).mediaId.toLongOrNull()
            }
            assertEquals(initialIds, restoredIds)
            assertTrue(
                "Shuffle order must match bit-for-bit after undo",
                initialOrder.contentEquals(session.sessionExtras.getIntArray(PlaybackService.EXTRA_SHUFFLE_ORDER)),
            )
            assertEquals(
                "Next track playback must remain active and uninterrupted after undo",
                expectedNextTrackId,
                player.currentMediaItem?.mediaId?.toLongOrNull(),
            )

            // Persisted snapshot reflects restored queue and shuffleOrder
            waitUntil {
                val snap = runBlocking { sessionStore.getSnapshot() }
                snap.queueTrackIds == initialIds && snap.shuffleOrder == initialOrder.toList()
            }
            val snap = runBlocking { sessionStore.getSnapshot() }
            assertEquals(initialIds, snap.queueTrackIds)
            assertEquals(initialOrder.toList(), snap.shuffleOrder)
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
        val sessionStore = com.vplayer.core.player.engine.PlaybackSessionStore(app, Dispatchers.IO)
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

        fun waitUntil(timeoutMs: Long = 15_000L, predicate: () -> Boolean) {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline && !predicate()) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(15L)
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }

        try {
            val tracks = sampleTracks(app, 4)
            val initialIds = tracks.map { it.id }
            controller.playTrack(tracks[0], tracks, source = PlaybackSource.LIBRARY)
            waitUntil {
                val s = service.sessions.firstOrNull()
                s != null && s.player.mediaItemCount == tracks.size
            }
            val session: MediaSession = service.sessions.first()
            val player = session.player

            // Remove index 2 (Track 3)
            controller.removeQueueItem(2)
            waitUntil { player.mediaItemCount == 3 }
            assertEquals(listOf(tracks[0].id, tracks[1].id, tracks[3].id), (0 until 3).map { player.getMediaItemAt(it).mediaId.toLong() })

            // Undo restoring index 2 (Track 3)
            controller.restoreQueueItem(track = tracks[2], rawIndex = 2, shuffleDisplayPos = -1)
            waitUntil {
                player.mediaItemCount == 4 &&
                    player.getMediaItemAt(2).mediaId.toLongOrNull() == tracks[2].id
            }
            val restoredIds = (0 until player.mediaItemCount).mapNotNull {
                player.getMediaItemAt(it).mediaId.toLongOrNull()
            }
            assertEquals(initialIds, restoredIds)

            waitUntil { runBlocking { sessionStore.getSnapshot().queueTrackIds } == initialIds }
            assertEquals(initialIds, runBlocking { sessionStore.getSnapshot().queueTrackIds })
        } finally {
            controller.release()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            serviceController.destroy()
        }
    }

    @Test
    fun `cold start with saved shuffle ON applies shuffleModeEnabled after MediaController connects and queue restores and matches UI state`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        AppErrorLog.init(app)
        AppErrorLog.clear()

        val effectsStore = AudioEffectsPreferencesStore(app, Dispatchers.IO)
        val prefsStore = AppPreferencesStore(app, Dispatchers.IO)
        val sessionStore = com.vplayer.core.player.engine.PlaybackSessionStore(app, Dispatchers.IO)
        val tracks = sampleTracks(app, 6)
        val savedOrder = listOf(0, 3, 1, 5, 2, 4)

        runBlocking {
            prefsStore.setShuffleEnabled(true)
            effectsStore.savePlaybackSpeed(1.0f)
            sessionStore.saveSession(
                track = tracks[0],
                positionMs = 12_000L,
                queue = tracks,
                shuffleOrder = savedOrder,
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

        fun waitUntil(timeoutMs: Long = 15_000L, predicate: () -> Boolean) {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline && !predicate()) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(15L)
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }

        try {
            waitUntil {
                controller.uiState.value.currentTrack?.id == tracks[0].id &&
                    controller.uiState.value.queue.size == tracks.size &&
                    controller.uiState.value.isShuffleEnabled
            }
            assertEquals("Expected full queue restored before seek", tracks.size, controller.uiState.value.queue.size)
            assertTrue("Expected UI shuffle state to load as true", controller.uiState.value.isShuffleEnabled)

            // Trigger controller connection & queue restore via seekTo while paused in cold-start IDLE.
            controller.seekTo(15_000L)
            waitUntil {
                val s = service.sessions.firstOrNull()
                s != null &&
                    s.player.mediaItemCount == tracks.size &&
                    s.player.shuffleModeEnabled &&
                    s.sessionExtras.getIntArray(PlaybackService.EXTRA_SHUFFLE_ORDER)?.size == tracks.size
            }

            val session = service.sessions.first()
            val player = session.player
            assertEquals(tracks.size, player.mediaItemCount)
            assertTrue("ExoPlayer shuffleModeEnabled must be true after cold start connect & queue restore", player.shuffleModeEnabled)
            assertEquals(
                "UI shuffle button state must match actual player state",
                player.shuffleModeEnabled,
                controller.uiState.value.isShuffleEnabled,
            )
            val publishedOrder = session.sessionExtras.getIntArray(PlaybackService.EXTRA_SHUFFLE_ORDER)
            assertNotNull("Expected EXTRA_SHUFFLE_ORDER after cold start restore", publishedOrder)
            assertEquals(tracks.size, publishedOrder!!.size)
            assertEquals(0, publishedOrder[0])

            // Disabling shuffle updates both player and UI button state in lockstep.
            controller.setShuffleEnabled(false)
            waitUntil {
                !player.shuffleModeEnabled && !controller.uiState.value.isShuffleEnabled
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
}
