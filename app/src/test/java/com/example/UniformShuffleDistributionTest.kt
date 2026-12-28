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
import com.vplayer.core.player.engine.AppPreferencesStore
import com.vplayer.core.player.engine.AudioEffectsPreferencesStore
import com.vplayer.core.player.engine.Media3PlayerController
import com.vplayer.core.player.engine.UniformShuffle
import com.vplayer.core.player.service.PlaybackService
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class UniformShuffleDistributionTest {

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

    private fun buildLibrary363(uriString: String = "content://media/external/audio/media/1"): List<MediaTrack> =
        (1..363).map { idx ->
            MediaTrack(
                id = idx.toLong(),
                title = "Song $idx",
                artist = if (idx <= 80) "Dominant Artist" else "Artist ${(idx % 60) + 1}",
                album = "Album ${(idx % 30) + 1}",
                folderName = "Music",
                folderPath = "/Music",
                durationMs = 180_000L,
                sizeBytes = 1024L,
                mimeType = "audio/wav",
                dateAddedSec = idx.toLong(),
                contentUri = uriString,
                albumArtUri = null,
                isFavorite = idx <= 20,
                playCount = if (idx in 21..60) 15 else 0,
            )
        }

    @Test
    fun `1000 Fisher-Yates shuffles of 363 tracks keep every track in top 5 at most 3_5 percent and mean near 1_38 percent`() {
        val library = buildLibrary363()
        val expectedIds = library.map { it.id }.toSet()
        val trials = 1_000
        val top5Counts = IntArray(library.size + 1)

        repeat(trials) {
            val shuffled = UniformShuffle.shuffleFisherYates(library)
            assertEquals("Permutation must keep all 363 tracks", 363, shuffled.size)
            assertEquals("Permutation must contain zero duplicates or missing tracks", expectedIds, shuffled.map { it.id }.toSet())
            for (pos in 0 until 5) {
                top5Counts[shuffled[pos].id.toInt()]++
            }
        }

        val maxCount = (1..library.size).maxOf { top5Counts[it] }
        val maxPct = (maxCount.toDouble() / trials.toDouble()) * 100.0
        val meanCount = (1..library.size).sumOf { top5Counts[it] }.toDouble() / library.size.toDouble()
        val meanPct = (meanCount / trials.toDouble()) * 100.0
        val favoritesMeanPct = (1..20).sumOf { top5Counts[it] }.toDouble() / (20.0 * trials) * 100.0
        val dominantMeanPct = (1..80).sumOf { top5Counts[it] }.toDouble() / (80.0 * trials) * 100.0
        val zeroPlaysMeanPct = (61..363).sumOf { top5Counts[it] }.toDouble() / (303.0 * trials) * 100.0

        println(
            "UNIFORM_SHUFFLE_1000_RESULTS: trials=$trials tracks=${library.size} " +
                "maxTop5=$maxCount (${String.format("%.2f", maxPct)}%) " +
                "meanTop5=${String.format("%.2f", meanCount)} (${String.format("%.2f", meanPct)}%) " +
                "favoritesMean=${String.format("%.2f", favoritesMeanPct)}% " +
                "dominantArtistMean=${String.format("%.2f", dominantMeanPct)}% " +
                "unplayedMean=${String.format("%.2f", zeroPlaysMeanPct)}%",
        )

        // Expected mean for uniform Fisher-Yates = 5/363 = 1.377% (~13.77 / 1000).
        // With 1000 trials, std dev ≈ 3.69, so 3.5% (35) is +5.7σ (essentially impossible for uniform,
        // while any favorite/recency/bucketing bias explodes far above this).
        assertTrue(
            "Max top-5 appearance rate ${String.format("%.2f", maxPct)}% ($maxCount/$trials) exceeded 3.5%",
            maxPct <= 3.5,
        )
        assertTrue(
            "Favorites mean ${String.format("%.2f", favoritesMeanPct)}% must stay near uniform ~1.38%",
            favoritesMeanPct in 0.7..2.3,
        )
        assertTrue(
            "Dominant artist mean ${String.format("%.2f", dominantMeanPct)}% must stay near uniform ~1.38%",
            dominantMeanPct in 0.8..2.1,
        )
    }

    @Test
    fun `shufflePlay and enableOrReshuffle keep ExoPlayer shuffleModeEnabled false log top 10 and restore original order on off`() {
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
            val wavDir = File(app.cacheDir, "uniform_shuffle_wavs").apply { mkdirs() }
            val wav = createSilentWavFile(wavDir, "silent.wav")
            val library = buildLibrary363(Uri.fromFile(wav).toString())
            val originalIds = library.map { it.id }

            // 1. Trigger library shufflePlay with unshuffled 363-song list
            controller.shufflePlay(library)
            waitUntil {
                val s = service.sessions.firstOrNull()
                s != null &&
                    s.player.mediaItemCount == library.size &&
                    s.sessionExtras.getBoolean(PlaybackService.EXTRA_SHUFFLE_ENABLED, false)
            }
            val session: MediaSession = service.sessions.first()
            val player = session.player

            assertFalse("ExoPlayer shuffleModeEnabled MUST stay false during manual Fisher-Yates shuffle", player.shuffleModeEnabled)
            assertTrue("App shuffle state MUST be true", controller.uiState.value.isShuffleEnabled)
            assertTrue("sessionExtras EXTRA_SHUFFLE_ENABLED MUST be true", session.sessionExtras.getBoolean(PlaybackService.EXTRA_SHUFFLE_ENABLED, false))
            assertTrue("EXTRA_SHUFFLE_ORDER must be removed in manual linear mode", session.sessionExtras.getIntArray(PlaybackService.EXTRA_SHUFFLE_ORDER) == null)
            assertTrue("UI shuffleOrder must stay empty (single source of truth)", controller.uiState.value.shuffleOrder.isEmpty())

            val exoIds1 = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId.toLong() }
            val uiIds1 = controller.uiState.value.queue.map { it.id }
            assertEquals("UI queue and ExoPlayer queue MUST match identically", exoIds1, uiIds1)
            assertEquals("Shuffled queue must contain all 363 unique tracks", originalIds.toSet(), exoIds1.toSet())
            assertNotEquals("Shuffled queue must differ from original order", originalIds, exoIds1)

            // Verify top-10 songs were logged for shufflePlay
            val logAfterFirst = AppErrorLog.logText.value
            assertTrue("Log must record action=shufflePlay with top10", logAfterFirst.contains("action=shufflePlay total=363 top10=["))
            for (pos in 0 until 10) {
                val expectedToken = "${pos + 1}:${exoIds1[pos]}:Song ${exoIds1[pos]}"
                assertTrue("Log missing top-10 entry '$expectedToken'", logAfterFirst.contains(expectedToken))
            }

            // 2. Reshuffle twice via enableOrReshuffle and verify top-10 logging & fresh permutation
            controller.enableOrReshuffle()
            waitUntil {
                (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId.toLong() } != exoIds1
            }
            assertFalse("ExoPlayer shuffleModeEnabled MUST remain false after reshuffle", player.shuffleModeEnabled)
            val exoIds2 = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId.toLong() }
            val uiIds2 = controller.uiState.value.queue.map { it.id }
            assertEquals("UI queue and ExoPlayer queue MUST match identically after reshuffle", exoIds2, uiIds2)
            assertNotEquals("Reshuffle must produce a different order", exoIds1, exoIds2)
            assertTrue("Log must record action=reshuffle with top10", AppErrorLog.logText.value.contains("action=reshuffle total=363 top10=["))

            // 3. Intercept if an external controller tries to turn ExoPlayer shuffleModeEnabled ON
            player.shuffleModeEnabled = true
            waitUntil { !player.shuffleModeEnabled }
            assertFalse("External shuffleModeEnabled=true must be forced back to false", player.shuffleModeEnabled)
            assertTrue("Log must record action=externalToggle with top10", AppErrorLog.logText.value.contains("action=externalToggle total=363 top10=["))

            // 4. Turn shuffle OFF -> restores exact original unshuffled 363-song order linearly
            controller.setShuffleEnabled(false)
            waitUntil {
                !session.sessionExtras.getBoolean(PlaybackService.EXTRA_SHUFFLE_ENABLED, true) &&
                    (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId.toLong() } == originalIds
            }
            assertFalse("ExoPlayer shuffleModeEnabled must be false", player.shuffleModeEnabled)
            assertFalse("App shuffle state must be false", controller.uiState.value.isShuffleEnabled)
            assertEquals("Original unshuffled library order must be restored", originalIds, controller.uiState.value.queue.map { it.id })
        } finally {
            controller.release()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            serviceController.destroy()
        }
    }
}
