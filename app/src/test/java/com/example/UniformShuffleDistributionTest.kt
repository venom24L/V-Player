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

    private fun createSilentWavFile(
        dir: File,
        name: String,
        durationSeconds: Int = 20,
        sampleRate: Int = 4000,
    ): File {
        val numSamples = sampleRate * durationSeconds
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

    private fun buildWeightedLibrary363(nowMs: Long): List<MediaTrack> {
        val twoDaysAgo = nowMs - 2L * 24L * 60L * 60L * 1_000L
        val fortyFiveDaysAgo = nowMs - 45L * 24L * 60L * 60L * 1_000L
        val oneMinute = 60_000L
        return (1..363).map { idx ->
            val isRecent50 = idx in 1..50
            val isSkipped20 = idx in 51..70
            val isFavorite25 = idx in 71..95
            val isLongUnheard30 = idx in 96..125
            val isLongTrack10 = idx in 126..135
            val lastPlayedAtMs = when {
                isRecent50 -> nowMs - (idx * oneMinute)
                isLongUnheard30 -> fortyFiveDaysAgo
                else -> twoDaysAgo
            }
            val durationMs = if (isLongTrack10) 20L * oneMinute else 3L * oneMinute
            MediaTrack(
                id = idx.toLong(),
                title = "Song $idx",
                artist = if (idx <= 45) "Dominant Artist" else "Artist ${(idx % 45) + 1}",
                album = "Album ${(idx % 30) + 1}",
                folderName = "Music",
                folderPath = "/Music",
                durationMs = durationMs,
                sizeBytes = 1024L,
                mimeType = "audio/wav",
                dateAddedSec = idx.toLong(),
                contentUri = "content://media/external/audio/media/$idx",
                albumArtUri = null,
                isFavorite = isFavorite25,
                skipCount = if (isSkipped20) 8 else 0,
                lastPlayedAtMs = lastPlayedAtMs,
            )
        }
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

        println(
            "UNIFORM_SHUFFLE_1000_RESULTS: trials=$trials tracks=${library.size} " +
                "maxTop5=$maxCount (${String.format("%.2f", maxPct)}%) " +
                "meanTop5=${String.format("%.2f", meanCount)} (${String.format("%.2f", meanPct)}%)",
        )

        assertTrue("Max top-5 rate exceeded 3.5%: $maxPct%", maxPct <= 3.5)
    }

    @Test
    fun `1000 weighted shuffles delay recent-50 and skipped gently boost favorites and unheard avoid consecutive artists and filter over 15min`() {
        val nowMs = 1_760_000_000_000L
        val library = buildWeightedLibrary363(nowMs)
        val longIds = (126L..135L).toSet()
        val eligibleIds = library.map { it.id }.filterNot { it in longIds }.toSet()
        val trials = 1_000

        var recentPosSum = 0.0; var recentCount = 0L
        var skippedPosSum = 0.0; var skippedCount = 0L
        var favoritePosSum = 0.0; var favoriteCount = 0L
        var unheardPosSum = 0.0; var unheardCount = 0L
        var normalPosSum = 0.0; var normalCount = 0L
        var consecutiveSameArtistViolations = 0
        val top5Counts = IntArray(library.size + 1)

        repeat(trials) {
            val shuffled = UniformShuffle.weightedShuffleTracks(
                tracks = library,
                includeLongTracks = false,
                nowMs = nowMs,
            )
            assertEquals("Tracks >15m must be excluded by default", 353, shuffled.size)
            val idSet = shuffled.map { it.id }.toSet()
            assertEquals("Weighted shuffle must produce zero duplicates and exclude >15m", eligibleIds, idSet)
            assertTrue("No >15m track may appear when excluded", shuffled.none { it.id in longIds })

            for (pos in shuffled.indices) {
                val track = shuffled[pos]
                if (pos > 0 && shuffled[pos - 1].artist == track.artist) {
                    consecutiveSameArtistViolations++
                }
                if (pos < 5) {
                    top5Counts[track.id.toInt()]++
                }
                val id = track.id.toInt()
                when (id) {
                    in 1..50 -> { recentPosSum += pos; recentCount++ }
                    in 51..70 -> { skippedPosSum += pos; skippedCount++ }
                    in 71..95 -> { favoritePosSum += pos; favoriteCount++ }
                    in 96..125 -> { unheardPosSum += pos; unheardCount++ }
                    else -> { normalPosSum += pos; normalCount++ }
                }
            }
        }

        val recentMean = recentPosSum / recentCount
        val skippedMean = skippedPosSum / skippedCount
        val favoriteMean = favoritePosSum / favoriteCount
        val unheardMean = unheardPosSum / unheardCount
        val normalMean = normalPosSum / normalCount
        val maxTop5 = (1..library.size).maxOf { top5Counts[it] }
        val maxTop5Pct = maxTop5.toDouble() / trials * 100.0

        println(
            "WEIGHTED_SHUFFLE_1000_RESULTS: trials=$trials eligible=${eligibleIds.size} " +
                "avgPos(recent50=${String.format("%.1f", recentMean)}, skipped=${String.format("%.1f", skippedMean)}, " +
                "normal=${String.format("%.1f", normalMean)}, favorite=${String.format("%.1f", favoriteMean)}, " +
                "unheard=${String.format("%.1f", unheardMean)}) " +
                "sameArtistViolations=$consecutiveSameArtistViolations " +
                "maxTop5=$maxTop5 (${String.format("%.2f", maxTop5Pct)}%)",
        )

        assertEquals("Zero consecutive same-artist tracks allowed when avoidable", 0, consecutiveSameArtistViolations)
        assertTrue("Recent-50 must be delayed significantly vs normal (recent=$recentMean, normal=$normalMean)", recentMean > normalMean + 40.0)
        assertTrue("Skipped tracks must be delayed significantly vs normal (skipped=$skippedMean, normal=$normalMean)", skippedMean > normalMean + 60.0)
        assertTrue("Favorites must receive a gentle earlier boost vs normal (favorite=$favoriteMean, normal=$normalMean)", favoriteMean < normalMean - 8.0)
        assertTrue("Long-unheard tracks must receive a gentle earlier boost vs normal (unheard=$unheardMean, normal=$normalMean)", unheardMean < normalMean - 8.0)
        assertTrue("Boost must remain gentle so no track monopolizes top 5 (maxTop5Pct=$maxTop5Pct%)", maxTop5Pct <= 5.0)

        // When user enables includeLongTracks = true, all 363 tracks must appear with zero duplicates.
        val withLong = UniformShuffle.weightedShuffleTracks(
            tracks = library,
            includeLongTracks = true,
            nowMs = nowMs,
        )
        assertEquals(363, withLong.size)
        assertEquals(library.map { it.id }.toSet(), withLong.map { it.id }.toSet())
        assertTrue(withLong.any { it.id in longIds })
    }

    @Test
    fun `shuffle while playing and paused never interrupts playback preserves history and matches next 10 times`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        AppErrorLog.init(app)
        AppErrorLog.clear()

        val effectsStore = AudioEffectsPreferencesStore(app, Dispatchers.IO)
        val prefsStore = AppPreferencesStore(app, Dispatchers.IO)
        runBlocking {
            prefsStore.setShuffleEnabled(false)
            prefsStore.setIncludeLongTracksInShuffle(false)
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
            val wavDir = File(app.cacheDir, "shuffle_continuity_wavs").apply { mkdirs() }
            val wav = createSilentWavFile(wavDir, "silent20s.wav", durationSeconds = 20, sampleRate = 4000)
            val uri = Uri.fromFile(wav).toString()

            val tracks = (1..25).map { idx ->
                MediaTrack(
                    id = idx.toLong(),
                    title = "Track $idx",
                    artist = "Artist ${(idx % 8) + 1}",
                    album = "Album 1",
                    folderName = "Music",
                    folderPath = "/Music",
                    durationMs = if (idx == 15) 20L * 60_000L else 180_000L,
                    sizeBytes = wav.length(),
                    mimeType = "audio/wav",
                    dateAddedSec = idx.toLong(),
                    contentUri = uri,
                    albumArtUri = null,
                )
            }

            // Start playing track at index 3 in Sequential mode (above=[1,2,3], current=4, below=[5..25]).
            controller.playTrack(tracks[3], tracks, source = PlaybackSource.LIBRARY)
            waitUntil {
                val s = service.sessions.firstOrNull()
                s != null && s.player.mediaItemCount == tracks.size && s.player.currentMediaItemIndex == 3
            }
            val session = service.sessions.first()
            val player = session.player
            val activeTrackId = tracks[3].id
            val activeArtist = tracks[3].artist
            val expectedEligibleIds = tracks.filter { it.id != 15L }.map { it.id }.toSet()

            // Seek into middle of track and ensure playing state.
            controller.seekTo(8_000L)
            waitUntil { player.currentPosition >= 7_500L && player.playWhenReady }
            val posBeforePlayingShuffle = player.currentPosition
            val upcomingBeforeShuffle = (4 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId.toLong() }

            // === CASE 1: SEQUENTIAL -> SHUFFLE WHILE PLAYING ===
            // Must shuffle ALL eligible tracks (including 1, 2, 3 from above), keeping current track (4) at index 0.
            controller.enableOrReshuffle()
            waitUntil {
                session.sessionExtras.getBoolean(PlaybackService.EXTRA_SHUFFLE_ENABLED, false) &&
                    player.currentMediaItemIndex == 0 &&
                    player.mediaItemCount == expectedEligibleIds.size
            }
            assertFalse("ExoPlayer shuffleModeEnabled must stay false", player.shuffleModeEnabled)
            assertTrue("Must remain playing (playWhenReady=true)", player.playWhenReady)
            assertEquals("Active track ID must NOT change", activeTrackId, player.currentMediaItem?.mediaId?.toLong())
            assertEquals("Active track must shift cleanly to index 0", 0, player.currentMediaItemIndex)
            assertTrue(
                "Position must NOT reset to 0 (before=$posBeforePlayingShuffle after=${player.currentPosition})",
                player.currentPosition >= posBeforePlayingShuffle - 500L,
            )

            val afterPlayingIds = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId.toLong() }
            assertEquals("Active track must be at index 0", activeTrackId, afterPlayingIds.first())
            assertEquals("Shuffled queue must include tracks from above and below (minus >15m id=15)", expectedEligibleIds, afterPlayingIds.toSet())
            assertTrue("Tracks from above (1, 2, 3) must be present in shuffled upcoming queue", listOf(1L, 2L, 3L).all { it in afterPlayingIds.drop(1) })
            assertNotEquals("Upcoming order must differ from sequential order", upcomingBeforeShuffle, afterPlayingIds.drop(1).take(upcomingBeforeShuffle.size))
            assertFalse("Long track (>15 min, id=15) must be excluded by default", afterPlayingIds.contains(15L))
            val firstUpcomingArtist = controller.uiState.value.queue[1].artist
            assertNotEquals("First upcoming track must avoid current track's artist", activeArtist, firstUpcomingArtist)
            assertEquals("UI queue must match ExoPlayer queue identically", afterPlayingIds, controller.uiState.value.queue.map { it.id })

            // Press Next 10 times and verify every played track matches the queue order exactly.
            val expectedNext10Playing = afterPlayingIds.subList(1, 11)
            val actualNext10Playing = mutableListOf<Long>()
            repeat(10) { step ->
                controller.skipToNext()
                val targetIndex = 1 + step
                waitUntil { player.currentMediaItemIndex == targetIndex }
                actualNext10Playing.add(player.currentMediaItem!!.mediaId.toLong())
            }
            assertEquals("10x skipToNext must match queue exactly (playing)", expectedNext10Playing, actualNext10Playing)

            // === CASE 2: RESHUFFLE WHILE ALREADY IN SHUFFLE (PAUSED) ===
            // Navigate inside the active shuffled queue to index 3 so 0..2 are already played above it.
            controller.playQueueIndex(3)
            waitUntil { player.currentMediaItemIndex == 3 }
            val activeTrackIdInShuffle = player.currentMediaItem!!.mediaId.toLong()
            val playedAboveIds = (0 until 3).map { player.getMediaItemAt(it).mediaId.toLong() }
            controller.seekTo(9_000L)
            waitUntil { player.currentPosition >= 8_500L }
            controller.togglePlayPause()
            waitUntil { !player.playWhenReady && !player.isPlaying }
            val posBeforePausedShuffle = player.currentPosition
            val upcomingBeforePausedShuffle = (4 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId.toLong() }

            controller.enableOrReshuffle()
            waitUntil {
                player.currentMediaItemIndex == 0 &&
                    player.currentMediaItem?.mediaId?.toLong() == activeTrackIdInShuffle &&
                    (1 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId.toLong() } != upcomingBeforePausedShuffle
            }
            assertFalse("Paused track must stay PAUSED after shuffle", player.playWhenReady)
            assertFalse("Paused track must stay !isPlaying after shuffle", player.isPlaying)
            assertEquals("Active track ID must stay unchanged while paused", activeTrackIdInShuffle, player.currentMediaItem?.mediaId?.toLong())
            assertEquals("Active index must move to 0 while paused", 0, player.currentMediaItemIndex)
            assertTrue(
                "Position must NOT reset while paused (before=$posBeforePausedShuffle after=${player.currentPosition})",
                player.currentPosition >= posBeforePausedShuffle - 500L,
            )
            val afterPausedIds = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId.toLong() }
            assertEquals("Active track must be at index 0", activeTrackIdInShuffle, afterPausedIds.first())
            assertTrue("Already played tracks above must be shuffled after current", playedAboveIds.all { it in afterPausedIds.drop(1) })
            assertEquals("All eligible tracks must be present", expectedEligibleIds, afterPausedIds.toSet())
            assertFalse("Long track (id=15) must remain excluded when setting is off", afterPausedIds.contains(15L))

            // Verify 10x Next from paused shuffled queue matches queue order exactly.
            val expectedNext10Paused = afterPausedIds.subList(1, 11)
            val actualNext10Paused = mutableListOf<Long>()
            repeat(10) { step ->
                controller.skipToNext()
                val targetIndex = 1 + step
                waitUntil { player.currentMediaItemIndex == targetIndex }
                actualNext10Paused.add(player.currentMediaItem!!.mediaId.toLong())
            }
            assertEquals("10x skipToNext must match queue exactly (paused)", expectedNext10Paused, actualNext10Paused)

            // === CASE 3: ENABLE INCLUDE LONG TRACKS SETTING & VERIFY id=15 RETURNS ===
            runBlocking { prefsStore.setIncludeLongTracksInShuffle(true) }
            controller.playQueueIndex(3)
            waitUntil { player.currentMediaItemIndex == 3 }
            Thread.sleep(100L)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            controller.enableOrReshuffle()
            waitUntil {
                (0 until player.mediaItemCount).any { player.getMediaItemAt(it).mediaId.toLong() == 15L }
            }
            val afterIncludeLongIds = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId.toLong() }
            assertTrue("Long track (id=15) must be restored when setting is enabled", afterIncludeLongIds.contains(15L))
            assertEquals("All 25 tracks must be present when long tracks are included", 25, afterIncludeLongIds.size)
        } finally {
            controller.release()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            serviceController.destroy()
        }
    }

    @Test
    fun `shufflePlay and enableOrReshuffle keep ExoPlayer shuffleModeEnabled false log top 10 and restore upcoming order on off`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        AppErrorLog.init(app)
        AppErrorLog.clear()

        val effectsStore = AudioEffectsPreferencesStore(app, Dispatchers.IO)
        val prefsStore = AppPreferencesStore(app, Dispatchers.IO)
        runBlocking {
            prefsStore.setShuffleEnabled(false)
            prefsStore.setIncludeLongTracksInShuffle(false)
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
            val wav = createSilentWavFile(wavDir, "silent.wav", durationSeconds = 5, sampleRate = 4000)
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

            assertFalse("ExoPlayer shuffleModeEnabled MUST stay false", player.shuffleModeEnabled)
            assertTrue("App shuffle state MUST be true", controller.uiState.value.isShuffleEnabled)
            assertTrue("sessionExtras EXTRA_SHUFFLE_ENABLED MUST be true", session.sessionExtras.getBoolean(PlaybackService.EXTRA_SHUFFLE_ENABLED, false))
            assertTrue("EXTRA_SHUFFLE_ORDER must be removed in manual linear mode", session.sessionExtras.getIntArray(PlaybackService.EXTRA_SHUFFLE_ORDER) == null)
            assertTrue("UI shuffleOrder must stay empty", controller.uiState.value.shuffleOrder.isEmpty())

            val exoIds1 = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId.toLong() }
            val uiIds1 = controller.uiState.value.queue.map { it.id }
            assertEquals("UI queue and ExoPlayer queue MUST match identically", exoIds1, uiIds1)
            assertEquals("Shuffled queue must contain all 363 unique tracks", originalIds.toSet(), exoIds1.toSet())
            assertNotEquals("Shuffled queue must differ from original order", originalIds, exoIds1)

            val logAfterFirst = AppErrorLog.logText.value
            assertTrue("Log must record action=shufflePlay with top10", logAfterFirst.contains("action=shufflePlay total=363 top10=["))

            // 2. Reshuffle keeps index 0 untouched and shuffles upcoming 362 items
            val firstId = exoIds1.first()
            controller.enableOrReshuffle()
            waitUntil {
                (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId.toLong() } != exoIds1
            }
            assertFalse("ExoPlayer shuffleModeEnabled MUST remain false after reshuffle", player.shuffleModeEnabled)
            val exoIds2 = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId.toLong() }
            assertEquals("Current track index 0 must stay untouched", firstId, exoIds2.first())
            assertEquals("UI queue and ExoPlayer queue MUST match after reshuffle", exoIds2, controller.uiState.value.queue.map { it.id })
            assertTrue("Log must record action=reshuffle with upcoming top10", AppErrorLog.logText.value.contains("action=reshuffle total=362 top10=["))

            // 3. Intercept if an external controller tries to turn ExoPlayer shuffleModeEnabled ON
            player.shuffleModeEnabled = true
            waitUntil {
                !player.shuffleModeEnabled &&
                    (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId.toLong() } != exoIds2
            }
            assertFalse("External shuffleModeEnabled=true must be forced back to false", player.shuffleModeEnabled)
            assertTrue("Log must record action=externalToggle with top10", AppErrorLog.logText.value.contains("action=externalToggle total=362 top10=["))

            // 4. Turn shuffle OFF -> keeps current track playing untouched and restores original order
            val expectedAfterOff = originalIds
            val expectedIdxAfterOff = expectedAfterOff.indexOf(firstId)
            controller.setShuffleEnabled(false)
            waitUntil {
                !session.sessionExtras.getBoolean(PlaybackService.EXTRA_SHUFFLE_ENABLED, true) &&
                    (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId.toLong() } == expectedAfterOff
            }
            assertFalse("ExoPlayer shuffleModeEnabled must be false", player.shuffleModeEnabled)
            assertFalse("App shuffle state must be false", controller.uiState.value.isShuffleEnabled)
            assertEquals("Active track must land at its original queue index", expectedIdxAfterOff, player.currentMediaItemIndex)
            assertEquals("Active track ID must remain untouched", firstId, player.currentMediaItem?.mediaId?.toLong())
            assertEquals("Full queue must match original order", expectedAfterOff, controller.uiState.value.queue.map { it.id })
        } finally {
            controller.release()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            serviceController.destroy()
        }
    }
}
