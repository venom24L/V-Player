package com.example

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.media3.common.Player
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.test.core.app.ApplicationProvider
import com.vplayer.core.data.logging.AppErrorLog
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.data.model.PlaybackSource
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

        fun waitUntil(timeoutMs: Long = 10_000L, predicate: () -> Boolean) {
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
}
