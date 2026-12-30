package com.example

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.test.core.app.ApplicationProvider
import com.vplayer.core.data.logging.AppErrorLog
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.data.model.PlaybackSource
import com.vplayer.core.player.engine.AppPreferencesStore
import com.vplayer.core.player.engine.AudioEffectsPreferencesStore
import com.vplayer.core.player.engine.Media3PlayerController
import com.vplayer.core.player.engine.PlaybackSessionStore
import com.vplayer.core.player.service.PlaybackService
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ShuffleManualSelectionTest {

    private fun createSilentWavFile(dir: File, name: String): File {
        val sampleRate = 8000
        val numSamples = 800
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

    private fun sampleTracks(app: Application, count: Int = 20): List<MediaTrack> {
        val wavDir = File(app.cacheDir, "manual_shuffle_wavs").apply { mkdirs() }
        val sharedWav = createSilentWavFile(wavDir, "silent.wav")
        val uriString = Uri.fromFile(sharedWav).toString()
        return (1..count).map { idx ->
            MediaTrack(
                id = 1000L + idx,
                title = "Song $idx",
                artist = "Artist $idx",
                album = "Album ${(idx % 4) + 1}",
                folderName = "Music",
                folderPath = "/Music",
                durationMs = 180_000L,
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

    private fun createBoundSession(
        app: Application,
        effectsStore: AudioEffectsPreferencesStore,
        prefsStore: AppPreferencesStore,
    ): Triple<org.robolectric.android.controller.ServiceController<PlaybackService>, PlaybackService, Media3PlayerController> {
        val serviceController = Robolectric.buildService(PlaybackService::class.java).create()
        val service = serviceController.get()
        val binder = service.onBind(Intent(MediaSessionService.SERVICE_INTERFACE))
        assertNotNull(binder)
        Shadows.shadowOf(app).setComponentNameAndServiceForBindService(
            ComponentName(app, PlaybackService::class.java),
            binder!!,
        )
        val controller = Media3PlayerController(
            context = app,
            preferencesStore = effectsStore,
            appPreferencesStore = prefsStore,
            ioDispatcher = Dispatchers.IO,
        )
        return Triple(serviceController, service, controller)
    }

    @Test
    fun `manual selection from library search and playlist with shuffle ON places chosen first and shuffles the rest`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        AppErrorLog.init(app)
        AppErrorLog.clear()
        val effectsStore = AudioEffectsPreferencesStore(app, Dispatchers.IO)
        val prefsStore = AppPreferencesStore(app, Dispatchers.IO)
        runBlocking {
            prefsStore.setShuffleEnabled(true)
            prefsStore.setIncludeLongTracksInShuffle(true)
            prefsStore.setExcludedShuffleTrackIds(emptySet())
            effectsStore.savePlaybackSpeed(1.0f)
        }

        val (serviceController, service, controller) = createBoundSession(app, effectsStore, prefsStore)
        try {
            val tracks = sampleTracks(app, 20)
            val allIds = tracks.map { it.id }

            // Wait for saved shuffle=true to load into controller UI state.
            waitUntil { controller.uiState.value.isShuffleEnabled }

            val sources = listOf(
                PlaybackSource.LIBRARY to 5,
                PlaybackSource.SEARCH to 10,
                PlaybackSource.PLAYLIST to 14,
            )
            for ((source, pickIndex) in sources) {
                val chosen = tracks[pickIndex]
                val expectedRestIds = allIds.filter { it != chosen.id }
                controller.playTrack(chosen, tracks, source = source)
                waitUntil {
                    val s = service.sessions.firstOrNull()
                    s != null &&
                        s.player.mediaItemCount == tracks.size &&
                        s.player.currentMediaItemIndex == 0 &&
                        s.player.currentMediaItem?.mediaId?.toLong() == chosen.id &&
                        controller.uiState.value.queue.size == tracks.size &&
                        controller.uiState.value.queue.firstOrNull()?.id == chosen.id
                }
                val session = service.sessions.first()
                val actualOrder = mediaIds(session)
                val uiOrder = controller.uiState.value.queue.map { it.id }

                assertEquals("source=$source chosen must appear as #1 (index 0)", 0, session.player.currentMediaItemIndex)
                assertEquals("source=$source chosen track ID must be first", chosen.id, actualOrder.first())
                assertEquals("source=$source rest must include all other tracks", expectedRestIds.toSet(), actualOrder.drop(1).toSet())
                assertNotEquals("source=$source remaining tracks must be shuffled", expectedRestIds, actualOrder.drop(1))
                assertEquals("source=$source UI queue must match ExoPlayer queue", actualOrder, uiOrder)
                assertTrue("source=$source shuffle button must stay enabled", controller.uiState.value.isShuffleEnabled)
                assertFalse("source=$source ExoPlayer shuffleModeEnabled must stay false", session.player.shuffleModeEnabled)
            }

            // Turning shuffle OFF restores the original library order while keeping the chosen track current.
            val activeBeforeOff = controller.uiState.value.currentTrack!!
            controller.setShuffleEnabled(false)
            waitUntil {
                val s = service.sessions.firstOrNull()
                !controller.uiState.value.isShuffleEnabled &&
                    s != null &&
                    mediaIds(s) == allIds
            }
            val session = service.sessions.first()
            assertEquals(activeBeforeOff.id, session.player.currentMediaItem?.mediaId?.toLong())
            assertEquals(allIds.indexOf(activeBeforeOff.id), session.player.currentMediaItemIndex)

            // Re-enable shuffle so we verify playQueueIndex inside Queue still does NOT reshuffle.
            controller.enableOrReshuffle()
            waitUntil { controller.uiState.value.isShuffleEnabled }
            val queueBeforeTap = mediaIds(session)
            val targetQueueIndex = 7
            val expectedTrackId = queueBeforeTap[targetQueueIndex]
            controller.playQueueIndex(targetQueueIndex)
            waitUntil {
                session.player.currentMediaItemIndex == targetQueueIndex &&
                    session.player.currentMediaItem?.mediaId?.toLong() == expectedTrackId
            }
            assertEquals("playQueueIndex must NOT reshuffle ExoPlayer queue", queueBeforeTap, mediaIds(session))
            assertEquals("playQueueIndex must NOT reshuffle UI queue", queueBeforeTap, controller.uiState.value.queue.map { it.id })
            assertTrue("Shuffle button must remain enabled after playQueueIndex", controller.uiState.value.isShuffleEnabled)

            // Pressing Next must follow the exact shuffled queue order.
            val expectedNextId = queueBeforeTap[targetQueueIndex + 1]
            controller.skipToNext()
            waitUntil { session.player.currentMediaItemIndex == targetQueueIndex + 1 }
            assertEquals(expectedNextId, session.player.currentMediaItem?.mediaId?.toLong())
        } finally {
            controller.release()
            serviceController.destroy()
        }
    }

    @Test
    fun `manual selection with shuffle OFF plays in sequential order`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        AppErrorLog.init(app)
        val effectsStore = AudioEffectsPreferencesStore(app, Dispatchers.IO)
        val prefsStore = AppPreferencesStore(app, Dispatchers.IO)
        runBlocking {
            prefsStore.setShuffleEnabled(false)
            effectsStore.savePlaybackSpeed(1.0f)
        }

        val (serviceController, service, controller) = createBoundSession(app, effectsStore, prefsStore)
        try {
            val tracks = sampleTracks(app, 12)
            val expectedIds = tracks.map { it.id }
            controller.playTrack(tracks[4], tracks, source = PlaybackSource.LIBRARY)
            waitUntil {
                val s = service.sessions.firstOrNull()
                s != null && s.player.mediaItemCount == tracks.size
            }
            val session = service.sessions.first()
            assertEquals("Sequential order preserved when shuffle OFF", expectedIds, mediaIds(session))
            assertEquals(4, session.player.currentMediaItemIndex)
            assertFalse(controller.uiState.value.isShuffleEnabled)
        } finally {
            controller.release()
            serviceController.destroy()
        }
    }

    @Test
    fun `after app close and reopen with shuffle ON immediate library tap places chosen first and shuffles the rest`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        AppErrorLog.init(app)
        val effectsStore = AudioEffectsPreferencesStore(app, Dispatchers.IO)
        val prefsStore = AppPreferencesStore(app, Dispatchers.IO)
        val tracks = sampleTracks(app, 20)
        val allIds = tracks.map { it.id }

        // Session 1: enable shuffle, play a track, then simulate closing the app.
        runBlocking {
            prefsStore.setShuffleEnabled(true)
            prefsStore.setIncludeLongTracksInShuffle(true)
            prefsStore.setExcludedShuffleTrackIds(emptySet())
            effectsStore.savePlaybackSpeed(1.0f)
        }
        val (sc1, s1, c1) = createBoundSession(app, effectsStore, prefsStore)
        try {
            waitUntil { c1.uiState.value.isShuffleEnabled }
            c1.playTrack(tracks[2], tracks, source = PlaybackSource.LIBRARY)
            waitUntil {
                val s = s1.sessions.firstOrNull()
                s != null && s.player.mediaItemCount == tracks.size
            }
            assertTrue(c1.uiState.value.isShuffleEnabled)
        } finally {
            c1.release()
            sc1.destroy()
        }

        // Session 2: fresh service + fresh controller (reopened app). Immediately tap a track from LIBRARY!
        val (sc2, s2, c2) = createBoundSession(app, effectsStore, prefsStore)
        try {
            val pickIndex = 9
            val chosen = tracks[pickIndex]
            val expectedRestIds = allIds.filter { it != chosen.id }

            // Deliberately do NOT wait for init coroutine before tapping!
            c2.playTrack(chosen, tracks, source = PlaybackSource.LIBRARY)
            waitUntil {
                val s = s2.sessions.firstOrNull()
                s != null &&
                    s.player.mediaItemCount == tracks.size &&
                    s.player.currentMediaItemIndex == 0 &&
                    s.player.currentMediaItem?.mediaId?.toLong() == chosen.id &&
                    c2.uiState.value.queue.size == tracks.size &&
                    c2.uiState.value.queue.firstOrNull()?.id == chosen.id
            }
            val session = s2.sessions.first()
            val actualOrder = mediaIds(session)
            val uiOrder = c2.uiState.value.queue.map { it.id }
            assertEquals("After reopen chosen track must be #1 (index 0)", 0, session.player.currentMediaItemIndex)
            assertEquals(chosen.id, actualOrder.first())
            assertEquals("After reopen all other tracks must follow", expectedRestIds.toSet(), actualOrder.drop(1).toSet())
            assertNotEquals("After reopen remaining tracks must be shuffled", expectedRestIds, actualOrder.drop(1))
            assertEquals(actualOrder, uiOrder)
            assertTrue("After reopen shuffle button must stay ON", c2.uiState.value.isShuffleEnabled)
            assertFalse("ExoPlayer shuffleModeEnabled must stay false", session.player.shuffleModeEnabled)

            // Tapping inside Queue after reopen must NOT reshuffle.
            c2.playQueueIndex(5)
            waitUntil { session.player.currentMediaItemIndex == 5 }
            assertEquals(actualOrder, mediaIds(session))
            assertEquals(actualOrder, c2.uiState.value.queue.map { it.id })
        } finally {
            c2.release()
            sc2.destroy()
        }
    }

    @Test
    fun `cold uncached store with pre-connected controller and saved shuffle ON shuffles immediately on library tap`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        AppErrorLog.init(app)
        AppErrorLog.clear()
        val tracks = sampleTracks(app, 20)
        val allIds = tracks.map { it.id }

        // Persist shuffle=true and a previous session queue, simulating prior app run.
        val writerPrefs = AppPreferencesStore(app, Dispatchers.IO)
        val writerEffects = AudioEffectsPreferencesStore(app, Dispatchers.IO)
        val writerSession = PlaybackSessionStore(app, Dispatchers.IO)
        runBlocking {
            writerPrefs.setShuffleEnabled(true)
            writerPrefs.setIncludeLongTracksInShuffle(true)
            writerPrefs.setExcludedShuffleTrackIds(emptySet())
            writerEffects.savePlaybackSpeed(1.0f)
            writerSession.saveSession(
                track = tracks[0],
                positionMs = 15_000L,
                queue = tracks,
                shuffleOrder = emptyList(),
            )
        }

        // Brand-new AppPreferencesStore instance -> in-memory cache is completely cold (null).
        val coldPrefs = AppPreferencesStore(app, Dispatchers.IO)
        val coldEffects = AudioEffectsPreferencesStore(app, Dispatchers.IO)
        val (serviceController, service, controller) = createBoundSession(app, coldEffects, coldPrefs)
        try {
            // Force MediaController connection immediately before savedShuffle finishes loading.
            controller.seekTo(16_000L)
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            val chosen = tracks[11]
            val expectedRestIds = allIds.filter { it != chosen.id }
            controller.playTrack(chosen, tracks, source = PlaybackSource.LIBRARY)

            waitUntil {
                val s = service.sessions.firstOrNull()
                s != null &&
                    s.player.mediaItemCount == tracks.size &&
                    s.player.currentMediaItemIndex == 0 &&
                    s.player.currentMediaItem?.mediaId?.toLong() == chosen.id &&
                    s.sessionExtras.getBoolean(PlaybackService.EXTRA_SHUFFLE_ENABLED, false) &&
                    controller.uiState.value.queue.size == tracks.size &&
                    controller.uiState.value.queue.firstOrNull()?.id == chosen.id
            }

            val session = service.sessions.first()
            val actualOrder = mediaIds(session)
            assertEquals("Chosen song must start at #1 (index 0)", chosen.id, actualOrder.first())
            assertEquals("All remaining songs must be present", expectedRestIds.toSet(), actualOrder.drop(1).toSet())
            assertNotEquals("Remaining songs must be shuffled, NOT sequential", expectedRestIds, actualOrder.drop(1))
            assertTrue("UI shuffle flag must remain true", controller.uiState.value.isShuffleEnabled)
            assertTrue(
                "Session EXTRA_SHUFFLE_ENABLED must remain true",
                session.sessionExtras.getBoolean(PlaybackService.EXTRA_SHUFFLE_ENABLED, false),
            )
            assertTrue(
                "Persisted shuffle preference must not be overwritten to false",
                runBlocking { coldPrefs.preferencesFlow.first().isShuffleEnabled },
            )
        } finally {
            controller.release()
            serviceController.destroy()
            runBlocking { writerSession.clear() }
        }
    }
}
