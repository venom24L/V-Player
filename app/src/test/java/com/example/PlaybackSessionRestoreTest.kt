package com.example

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.LayoutDirection
import androidx.media3.common.Player
import androidx.media3.session.MediaSessionService
import androidx.test.core.app.ApplicationProvider
import com.vplayer.core.data.logging.AppErrorLog
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.designsystem.theme.VPlayerTheme
import com.vplayer.core.player.engine.AppPreferencesStore
import com.vplayer.core.player.engine.AudioEffectsPreferencesStore
import com.vplayer.core.player.engine.Media3PlayerController
import com.vplayer.core.player.engine.PlaybackSessionStore
import com.vplayer.core.player.service.PlaybackService
import com.vplayer.feature.library.MiniPlayerBar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w360dp-h800dp-xhdpi")
class PlaybackSessionRestoreTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun createSilentWavFile(dir: File, name: String, durationSeconds: Int): File {
        val sampleRate = 8000
        val dataSize = sampleRate * durationSeconds * 2
        val totalSize = 36 + dataSize
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(totalSize)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1) // PCM
            putShort(1) // Mono
            putInt(sampleRate)
            putInt(sampleRate * 2) // ByteRate
            putShort(2) // BlockAlign
            putShort(16) // BitsPerSample
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataSize)
        }.array()
        val file = File(dir, name)
        FileOutputStream(file).use { out ->
            out.write(header)
            val zeroChunk = ByteArray(64 * 1024)
            var remaining = dataSize
            while (remaining > 0) {
                val chunk = minOf(remaining, zeroChunk.size)
                out.write(zeroChunk, 0, chunk)
                remaining -= chunk
            }
        }
        return file
    }

    private fun shortTracks(wavDir: File): List<MediaTrack> {
        val track501File = createSilentWavFile(wavDir, "restore_501.wav", durationSeconds = 180)
        val track502File = createSilentWavFile(wavDir, "restore_502.wav", durationSeconds = 200)
        return listOf(
            MediaTrack(
                id = 501L,
                title = "Desert Breeze",
                artist = "Fairuz",
                album = "Classics",
                folderName = "Music",
                folderPath = "/Music",
                durationMs = 180_000L, // < 5 min so regular auto-resume policy would NOT apply
                sizeBytes = track501File.length(),
                mimeType = "audio/wav",
                dateAddedSec = 100L,
                dateModifiedSec = 500L,
                contentUri = Uri.fromFile(track501File).toString(),
                albumArtUri = null,
            ),
            MediaTrack(
                id = 502L,
                title = "Night Express",
                artist = "Omar",
                album = "Classics",
                folderName = "Music",
                folderPath = "/Music",
                durationMs = 200_000L,
                sizeBytes = track502File.length(),
                mimeType = "audio/wav",
                dateAddedSec = 200L,
                dateModifiedSec = 600L,
                contentUri = Uri.fromFile(track502File).toString(),
                albumArtUri = null,
            ),
        )
    }

    @Test
    fun `killing service and controller persists exact song and timestamp and cold start restores it in Mini Player`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        AppErrorLog.init(app)
        AppErrorLog.clear()

        val effectsStore = AudioEffectsPreferencesStore(app, Dispatchers.IO)
        val prefsStore = AppPreferencesStore(app, Dispatchers.IO)
        val sessionStore = PlaybackSessionStore(app, Dispatchers.IO)
        runBlocking {
            sessionStore.clear()
            prefsStore.setShuffleEnabled(false)
            effectsStore.savePlaybackSpeed(1.0f)
        }

        val wavDir = File(app.cacheDir, "session_restore_wavs").apply { mkdirs() }
        val tracks = shortTracks(wavDir)

        // Session 1: User starts playback and seeks to 01:23 (83,000ms), then swipes the app away
        val serviceController1 = Robolectric.buildService(PlaybackService::class.java).create()
        val service1 = serviceController1.get()
        val binder1 = service1.onBind(Intent(MediaSessionService.SERVICE_INTERFACE))!!
        Shadows.shadowOf(app).setComponentNameAndServiceForBindService(
            ComponentName(app, PlaybackService::class.java),
            binder1,
        )
        val controller1 = Media3PlayerController(
            context = app,
            preferencesStore = effectsStore,
            appPreferencesStore = prefsStore,
            ioDispatcher = Dispatchers.IO,
            playbackSessionStore = sessionStore,
        )

        try {
            controller1.playTrack(tracks[0], tracks)
            val connectDeadline = System.currentTimeMillis() + 25_000L
            while (System.currentTimeMillis() < connectDeadline &&
                (service1.sessions.firstOrNull()?.player?.mediaItemCount ?: 0) == 0
            ) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(15L)
            }
            controller1.seekTo(83_000L)
            val seekDeadline = System.currentTimeMillis() + 25_000L
            while (System.currentTimeMillis() < seekDeadline &&
                (controller1.uiState.value.positionMs < 83_000L ||
                    (service1.sessions.firstOrNull()?.player?.currentPosition ?: 0L) < 83_000L)
            ) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(15L)
            }
            assertTrue(
                "Expected service player to seek to >= 83_000ms before swipe-away, was ${service1.sessions.firstOrNull()?.player?.currentPosition}",
                (service1.sessions.firstOrNull()?.player?.currentPosition ?: 0L) >= 83_000L,
            )
            // Simulate user swiping the app out of recents and await async DataStore flush
            service1.onTaskRemoved(null)
            service1.awaitShutdownPersistenceForTesting()
            val flushDeadline = System.currentTimeMillis() + 25_000L
            while (System.currentTimeMillis() < flushDeadline) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                val snap = runBlocking { sessionStore.getSnapshot() }
                if (snap.hasRestorableTrack && snap.trackId == 501L && snap.positionMs >= 83_000L) {
                    break
                }
                Thread.sleep(15L)
            }
        } finally {
            controller1.release()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            serviceController1.destroy()
            service1.awaitShutdownPersistenceForTesting()
        }

        // Verify persisted snapshot in DataStore (works even for < 5 min tracks)
        val savedSnapshot = runBlocking { sessionStore.getSnapshot() }
        assertTrue("Expected restorable track snapshot", savedSnapshot.hasRestorableTrack)
        assertEquals(501L, savedSnapshot.trackId)
        assertEquals("Desert Breeze", savedSnapshot.title)
        assertTrue(
            "Expected persisted position in 83_000..85_000ms but was ${savedSnapshot.positionMs}",
            savedSnapshot.positionMs in 83_000L..85_000L,
        )
        assertEquals(listOf(501L, 502L), savedSnapshot.queueTrackIds)

        // Session 2: Brand-new cold-started PlaybackService (IDLE, 0 media items) + new Media3PlayerController
        val serviceController2 = Robolectric.buildService(PlaybackService::class.java).create()
        val service2 = serviceController2.get()
        val binder2 = service2.onBind(Intent(MediaSessionService.SERVICE_INTERFACE))!!
        Shadows.shadowOf(app).setComponentNameAndServiceForBindService(
            ComponentName(app, PlaybackService::class.java),
            binder2,
        )
        val controller2 = Media3PlayerController(
            context = app,
            preferencesStore = effectsStore,
            appPreferencesStore = prefsStore,
            ioDispatcher = Dispatchers.IO,
            playbackSessionStore = sessionStore,
        )

        try {
            val restoreDeadline = System.currentTimeMillis() + 15_000L
            while (System.currentTimeMillis() < restoreDeadline &&
                controller2.uiState.value.currentTrack == null
            ) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(15L)
            }
            val restoredState = controller2.uiState.value
            assertNotNull("Expected restored track on cold start", restoredState.currentTrack)
            assertEquals(501L, restoredState.currentTrack?.id)
            assertEquals("Desert Breeze", restoredState.currentTrack?.title)
            assertFalse("Restored track should start paused until user hits Play", restoredState.isPlaying)
            assertEquals(savedSnapshot.positionMs, restoredState.positionMs)

            // Seeking while restored in IDLE updates state without wiping the track
            controller2.seekTo(95_000L)
            val syncDeadline = System.currentTimeMillis() + 15_000L
            while (System.currentTimeMillis() < syncDeadline &&
                (service2.sessions.firstOrNull()?.player?.mediaItemCount ?: 0) == 0
            ) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(15L)
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            val service2Player = service2.sessions.first().player
            assertTrue("Expected service player to restore item from seek", service2Player.mediaItemCount > 0)
            assertEquals(501L, controller2.uiState.value.currentTrack?.id)
            assertEquals(95_000L, controller2.uiState.value.positionMs)
            assertFalse(service2Player.playWhenReady)

            // Render MiniPlayerBar with the restored paused state & verify it shows title and restored time
            composeRule.setContent {
                VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Ltr, languageTag = "en") {
                    MiniPlayerBar(
                        playerState = controller2.uiState.value,
                        onTogglePlayPause = {},
                        onSkipNext = {},
                        onOpenFullPlayer = {},
                    )
                }
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("mini_player_bar").assertIsDisplayed()
            composeRule.onNodeWithText("Desert Breeze").assertIsDisplayed()
            composeRule.onNodeWithTag("mini_player_time").assertIsDisplayed()

            // Tapping Play resumes from the restored session cleanly
            controller2.togglePlayPause()
            val playDeadline = System.currentTimeMillis() + 15_000L
            while (System.currentTimeMillis() < playDeadline &&
                !service2Player.playWhenReady
            ) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(15L)
            }
            assertTrue("Expected playWhenReady to become true after resuming", service2Player.playWhenReady)
        } finally {
            controller2.release()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            serviceController2.destroy()
            runBlocking { sessionStore.clear() }
            wavDir.deleteRecursively()
        }
    }

    @Test
    fun `seeking immediately after playTrack while player is preparing defers seek until seekable and reaches target position`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        AppErrorLog.init(app)
        AppErrorLog.clear()

        val effectsStore = AudioEffectsPreferencesStore(app, Dispatchers.IO)
        val prefsStore = AppPreferencesStore(app, Dispatchers.IO)
        val sessionStore = PlaybackSessionStore(app, Dispatchers.IO)
        runBlocking {
            sessionStore.clear()
            prefsStore.setShuffleEnabled(false)
            effectsStore.savePlaybackSpeed(1.0f)
        }

        val wavDir = File(app.cacheDir, "immediate_seek_wavs").apply { mkdirs() }
        val tracks = shortTracks(wavDir)

        val serviceController = Robolectric.buildService(PlaybackService::class.java).create()
        val service = serviceController.get()
        val binder = service.onBind(Intent(MediaSessionService.SERVICE_INTERFACE))!!
        Shadows.shadowOf(app).setComponentNameAndServiceForBindService(
            ComponentName(app, PlaybackService::class.java),
            binder,
        )
        val controller = Media3PlayerController(
            context = app,
            preferencesStore = effectsStore,
            appPreferencesStore = prefsStore,
            ioDispatcher = Dispatchers.IO,
            playbackSessionStore = sessionStore,
        )

        try {
            // Fire playTrack and seekTo immediately before connect/prepare finishes (while PlaceholderTimeline is active)
            controller.playTrack(tracks[0], tracks)
            controller.seekTo(83_000L)

            val deadline = System.currentTimeMillis() + 25_000L
            while (System.currentTimeMillis() < deadline &&
                (controller.uiState.value.positionMs < 83_000L ||
                    (service.sessions.firstOrNull()?.player?.currentPosition ?: 0L) < 83_000L)
            ) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(15L)
            }
            val actualPos = service.sessions.firstOrNull()?.player?.currentPosition ?: 0L
            assertTrue(
                "Expected service player to reach >= 83_000ms after immediate seek during prepare, was $actualPos",
                actualPos >= 83_000L,
            )
            assertTrue(
                "Expected UI state positionMs >= 83_000ms, was ${controller.uiState.value.positionMs}",
                controller.uiState.value.positionMs >= 83_000L,
            )
        } finally {
            controller.release()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            serviceController.destroy()
            service.awaitShutdownPersistenceForTesting()
            runBlocking { sessionStore.clear() }
            wavDir.deleteRecursively()
        }
    }
}
