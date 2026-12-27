package com.example

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.test.core.app.ApplicationProvider
import com.vplayer.core.data.logging.AppErrorLog
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.player.engine.AppPreferencesStore
import com.vplayer.core.player.engine.AudioEffectsPreferencesStore
import com.vplayer.core.player.engine.Media3PlayerController
import com.vplayer.core.player.service.PlaybackService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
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
class PlaybackMediaItemsIntegrationTest {

    private fun createSilentWavFile(dir: File, name: String): File {
        val sampleRate = 8000
        val numSamples = 4000 // 0.5s silence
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

    private fun playableSampleTracks(wavDir: File): List<MediaTrack> = listOf(
        MediaTrack(
            id = 101L,
            title = "Track One",
            artist = "Artist A",
            album = "Album A",
            folderName = "Music",
            folderPath = "/Music",
            durationMs = 120_000L,
            sizeBytes = 2_000_000L,
            mimeType = "audio/wav",
            dateAddedSec = 100L,
            contentUri = Uri.fromFile(createSilentWavFile(wavDir, "item_101.wav")).toString(),
            albumArtUri = null,
        ),
        MediaTrack(
            id = 102L,
            title = "Track Two",
            artist = "Artist B",
            album = "Album B",
            folderName = "Music",
            folderPath = "/Music",
            durationMs = 180_000L,
            sizeBytes = 3_000_000L,
            mimeType = "audio/wav",
            dateAddedSec = 200L,
            contentUri = Uri.fromFile(createSilentWavFile(wavDir, "item_102.wav")).toString(),
            albumArtUri = null,
        ),
        MediaTrack(
            id = 103L,
            title = "Track Three",
            artist = "Artist C",
            album = "Album C",
            folderName = "Music",
            folderPath = "/Music",
            durationMs = 200_000L,
            sizeBytes = 3_500_000L,
            mimeType = "audio/wav",
            dateAddedSec = 300L,
            contentUri = Uri.fromFile(createSilentWavFile(wavDir, "item_103.wav")).toString(),
            albumArtUri = null,
        ),
    )

    @Test
    fun `restoreMediaItemsWithUri restores stripped localConfiguration from RequestMetadata and extras`() {
        val strippedWithRequestUri = MediaItem.Builder()
            .setMediaId("101")
            .setRequestMetadata(
                MediaItem.RequestMetadata.Builder()
                    .setMediaUri(Uri.parse("content://media/external/audio/media/101"))
                    .build(),
            )
            .build()
        val strippedWithExtraOnly = MediaItem.Builder()
            .setMediaId("102")
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setExtras(
                        Bundle().apply {
                            putString(
                                PlaybackService.EXTRA_CONTENT_URI,
                                "content://media/external/audio/media/102",
                            )
                        },
                    )
                    .build(),
            )
            .build()

        assertNull(strippedWithRequestUri.localConfiguration)
        assertNull(strippedWithExtraOnly.localConfiguration)

        val restored = PlaybackService.restoreMediaItemsWithUri(
            listOf(strippedWithRequestUri, strippedWithExtraOnly),
            caller = "unitTest",
        )

        assertEquals(2, restored.size)
        assertEquals(
            Uri.parse("content://media/external/audio/media/101"),
            restored[0].localConfiguration?.uri,
        )
        assertEquals(
            Uri.parse("content://media/external/audio/media/102"),
            restored[1].localConfiguration?.uri,
        )
    }

    @Test
    fun `playTrack and pre-connect skipToNext reach PlaybackService ExoPlayer with mediaItemCount greater than 0`() {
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
        assertNotNull("PlaybackService binder must not be null", serviceBinder)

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

        val wavDir = File(app.cacheDir, "media_items_test_wavs").apply { mkdirs() }
        try {
            val tracks = playableSampleTracks(wavDir)
            // Dispatch MULTIPLE commands before MediaController finishes connecting to PlaybackService.
            controller.playTrack(tracks[1], tracks)
            controller.setPlaybackSpeed(1.5f)

            val deadlineMs = System.currentTimeMillis() + 15_000L
            var session: MediaSession? = service.sessions.firstOrNull()
            while (System.currentTimeMillis() < deadlineMs &&
                (session == null ||
                    session.player.mediaItemCount == 0 ||
                    session.player.playbackParameters.speed != 1.5f)
            ) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(15L)
                session = service.sessions.firstOrNull()
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            assertNotNull("PlaybackService session must exist", session)
            val sessionActivity = session!!.sessionActivity
            assertNotNull("MediaSession sessionActivity must be configured", sessionActivity)
            val activityIntent = Shadows.shadowOf(sessionActivity).savedIntent
            assertTrue(
                "Expected sessionActivity intent to include EXTRA_OPEN_PLAYER=true",
                activityIntent.getBooleanExtra(PlaybackService.EXTRA_OPEN_PLAYER, false),
            )
            val player = session.player

            assertTrue(
                "Expected ExoPlayer mediaItemCount > 0 after selecting a track, was ${player.mediaItemCount}, log=\n${AppErrorLog.logText.value}",
                player.mediaItemCount > 0,
            )
            assertEquals(tracks.size, player.mediaItemCount)
            for (i in tracks.indices) {
                assertEquals(
                    Uri.parse(tracks[i].contentUri),
                    player.getMediaItemAt(i).localConfiguration?.uri,
                )
            }
            assertEquals(1, player.currentMediaItemIndex)
            assertEquals(1.5f, player.playbackParameters.speed, 0.01f)
            assertTrue("Expected playWhenReady to be true after playTrack", player.playWhenReady)

            // Now verify skipToNext works against the populated ExoPlayer queue (does NOT log mediaItemCount == 0).
            controller.skipToNext()
            val skipDeadlineMs = System.currentTimeMillis() + 15_000L
            while (System.currentTimeMillis() < skipDeadlineMs &&
                player.currentMediaItemIndex != 2 &&
                !AppErrorLog.logText.value.contains("Advancing from index=1 to index=2")
            ) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(15L)
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            val advancedTo2 = player.currentMediaItemIndex == 2 ||
                AppErrorLog.logText.value.contains("Advancing from index=1 to index=2")
            assertTrue(
                "Expected skipToNext to advance index from 1 to 2, lines=${AppErrorLog.logText.value.lines().filter { it.startsWith("[") }}",
                advancedTo2,
            )
        } finally {
            controller.release()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            serviceController.destroy()
            wavDir.deleteRecursively()
        }
    }
}
