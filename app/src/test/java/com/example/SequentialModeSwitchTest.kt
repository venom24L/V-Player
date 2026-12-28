package com.example

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import androidx.test.core.app.ApplicationProvider
import com.vplayer.core.data.logging.AppErrorLog
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.data.model.PlaybackSource
import com.vplayer.core.data.model.SortDirection
import com.vplayer.core.data.model.TrackSortBy
import com.vplayer.core.data.model.TrackSortOption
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
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SequentialModeSwitchTest {

    private fun createSilentWavFile(dir: File, name: String, durationSeconds: Int = 20): File {
        val sampleRate = 8000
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

    private fun buildLibraryTracks(app: Application): List<MediaTrack> {
        val wavDir = File(app.cacheDir, "sequential_switch_wavs").apply { mkdirs() }
        val sharedWav = createSilentWavFile(wavDir, "silent_20s.wav", durationSeconds = 20)
        val uriString = Uri.fromFile(sharedWav).toString()
        // Mixed titles, timestamps, and durations (track 11 is > 15m so shuffle excludes it when option is off)
        val specs = listOf(
            Triple(101L, "Zulu Dawn", 1_000L to 140_000L),
            Triple(102L, "Alpha Echo", 1_050L to 160_000L),
            Triple(103L, "Mike River", 1_100L to 120_000L),
            Triple(104L, "Charlie Night", 1_150L to 180_000L),
            Triple(105L, "November Sky", 1_200L to 210_000L),
            Triple(106L, "Bravo Pulse", 1_250L to 190_000L),
            Triple(107L, "Oscar Horizon", 1_300L to 130_000L),
            Triple(108L, "Delta Wave", 1_350L to 170_000L),
            Triple(109L, "Papa Drift", 1_400L to 150_000L),
            Triple(110L, "Foxtrot Sun", 1_450L to 200_000L),
            Triple(111L, "Hotel Marathon", 1_500L to 20 * 60_000L), // > 15 min
            Triple(112L, "Kilo Star", 1_550L to 110_000L),
        )
        return specs.mapIndexed { idx, (id, title, meta) ->
            MediaTrack(
                id = id,
                title = title,
                artist = "Artist $idx",
                album = "Album ${idx % 3}",
                folderName = "Music",
                folderPath = "/Music",
                durationMs = meta.second,
                sizeBytes = sharedWav.length() + idx * 1024L,
                mimeType = "audio/wav",
                dateAddedSec = meta.first,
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
        sessionStore: PlaybackSessionStore,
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
            playbackSessionStore = sessionStore,
        )
        return Triple(serviceController, service, controller)
    }

    @Test
    fun `switching to sequential while playing continues at exact position and places track at newest-first rank with working next and previous`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        AppErrorLog.init(app)
        AppErrorLog.clear()

        val effectsStore = AudioEffectsPreferencesStore(app, Dispatchers.IO)
        val prefsStore = AppPreferencesStore(app, Dispatchers.IO)
        val sessionStore = PlaybackSessionStore(app, Dispatchers.IO)
        val sortOption = TrackSortOption(TrackSortBy.DATE_ADDED, SortDirection.DESC)
        runBlocking {
            prefsStore.setShuffleEnabled(false)
            prefsStore.setIncludeLongTracksInShuffle(false)
            prefsStore.setSortOption(sortOption.sortBy.name, sortOption.direction.name)
            effectsStore.savePlaybackSpeed(1.0f)
            sessionStore.clear()
        }

        val (serviceController, service, controller) = createBoundSession(app, effectsStore, prefsStore, sessionStore)
        try {
            val libraryTracks = buildLibraryTracks(app)
            val expectedSequentialIds = sortOption.sortTracks(libraryTracks).map { it.id }

            // Start playback in Shuffle (omits track 111 > 15m, puts shuffled order at play queue).
            controller.shufflePlay(libraryTracks)
            waitUntil {
                val s = service.sessions.firstOrNull()
                s != null &&
                    s.player.mediaItemCount == libraryTracks.size - 1 &&
                    s.sessionExtras.getBoolean(PlaybackService.EXTRA_SHUFFLE_ENABLED, false) &&
                    s.player.playbackState == Player.STATE_READY
            }
            val session = service.sessions.first()
            val player = session.player

            // Advance to a track whose DATE_ADDED DESC rank sits cleanly in the middle (not top/bottom).
            val middleId = expectedSequentialIds[5] // id 107 (rank 5)
            val shuffledIndex = mediaIds(session).indexOf(middleId)
            assertTrue("Middle library track must exist in shuffled queue", shuffledIndex >= 0)
            controller.playQueueIndex(shuffledIndex)
            waitUntil {
                player.currentMediaItem?.mediaId?.toLong() == middleId &&
                    player.playbackState == Player.STATE_READY
            }

            // Seek well into the track while playing.
            controller.seekTo(8_000L)
            waitUntil { player.currentPosition >= 7_500L && player.playWhenReady }
            val posBeforeSwitch = player.currentPosition
            assertTrue("Expected track playing before Sequential switch", player.playWhenReady)

            // Record any seek discontinuities, item transitions, or IDLE reloads during the switch.
            var seekDiscontinuities = 0
            var transitions = 0
            var idleStates = 0
            val listener = object : Player.Listener {
                override fun onPositionDiscontinuity(
                    oldPosition: Player.PositionInfo,
                    newPosition: Player.PositionInfo,
                    reason: Int,
                ) {
                    if (reason == Player.DISCONTINUITY_REASON_SEEK ||
                        reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT
                    ) {
                        seekDiscontinuities++
                    }
                }

                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    transitions++
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_IDLE) {
                        idleStates++
                    }
                }
            }
            player.addListener(listener)

            // Switch to Sequential mode while playing.
            controller.setShuffleEnabled(false)
            waitUntil {
                !session.sessionExtras.getBoolean(PlaybackService.EXTRA_SHUFFLE_ENABLED, true) &&
                    !controller.uiState.value.isShuffleEnabled &&
                    mediaIds(session) == expectedSequentialIds
            }
            player.removeListener(listener)

            assertEquals("Zero seek discontinuities allowed on active track", 0, seekDiscontinuities)
            assertEquals("Active item must not transition/reload", 0, transitions)
            assertEquals("Player must never reset to STATE_IDLE", 0, idleStates)
            assertTrue("Playback must continue playing without pause", player.playWhenReady)
            assertEquals("Current track ID must remain unchanged", middleId, player.currentMediaItem?.mediaId?.toLong())
            assertTrue(
                "Current playback position must be preserved (>= 7500ms, was ${player.currentPosition}ms vs $posBeforeSwitch)",
                player.currentPosition >= 7_500L,
            )

            // Active track is placed at its true DATE_ADDED DESC rank (index 5), with earlier & >15m tracks above.
            val expectedActiveIdx = expectedSequentialIds.indexOf(middleId)
            assertEquals(5, expectedActiveIdx)
            assertEquals(expectedActiveIdx, player.currentMediaItemIndex)
            assertEquals(expectedSequentialIds, mediaIds(session))
            assertEquals(expectedSequentialIds, controller.uiState.value.queue.map { it.id })
            assertTrue("Excluded >15m track 111 must be restored into sequential queue", 111L in mediaIds(session))

            // Verify Next advances strictly along sorted upcoming tracks (6, 7, 8).
            for (step in 1..3) {
                val targetIdx = expectedActiveIdx + step
                controller.skipToNext()
                waitUntil { player.currentMediaItemIndex == targetIdx }
                assertEquals(expectedSequentialIds[targetIdx], player.currentMediaItem?.mediaId?.toLong())
            }

            // Verify Previous steps back cleanly through K+2, K+1, K, and K-1 (earlier tracks above).
            for (targetIdx in listOf(expectedActiveIdx + 2, expectedActiveIdx + 1, expectedActiveIdx, expectedActiveIdx - 1)) {
                controller.skipToPrevious()
                waitUntil { player.currentMediaItemIndex == targetIdx }
                assertEquals(expectedSequentialIds[targetIdx], player.currentMediaItem?.mediaId?.toLong())
            }
        } finally {
            controller.release()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            serviceController.destroy()
            runBlocking { sessionStore.clear() }
        }
    }

    @Test
    fun `switching to sequential while paused respects NAME ASC sort order preserves pause and supports next and previous`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        AppErrorLog.init(app)
        AppErrorLog.clear()

        val effectsStore = AudioEffectsPreferencesStore(app, Dispatchers.IO)
        val prefsStore = AppPreferencesStore(app, Dispatchers.IO)
        val sessionStore = PlaybackSessionStore(app, Dispatchers.IO)
        val sortOption = TrackSortOption(TrackSortBy.NAME, SortDirection.ASC)
        runBlocking {
            prefsStore.setShuffleEnabled(false)
            prefsStore.setIncludeLongTracksInShuffle(true)
            prefsStore.setSortOption(sortOption.sortBy.name, sortOption.direction.name)
            effectsStore.savePlaybackSpeed(1.0f)
            sessionStore.clear()
        }

        val (serviceController, service, controller) = createBoundSession(app, effectsStore, prefsStore, sessionStore)
        try {
            val libraryTracks = buildLibraryTracks(app)
            val expectedAlphaIds = sortOption.sortTracks(libraryTracks).map { it.id }

            controller.shufflePlay(libraryTracks)
            waitUntil {
                val s = service.sessions.firstOrNull()
                s != null &&
                    s.player.mediaItemCount == libraryTracks.size &&
                    s.sessionExtras.getBoolean(PlaybackService.EXTRA_SHUFFLE_ENABLED, false) &&
                    s.player.playbackState == Player.STATE_READY
            }
            val session = service.sessions.first()
            val player = session.player

            val targetTrackId = expectedAlphaIds[6] // alphabetical middle track
            val shuffledIdx = mediaIds(session).indexOf(targetTrackId)
            controller.playQueueIndex(shuffledIdx)
            waitUntil {
                player.currentMediaItem?.mediaId?.toLong() == targetTrackId &&
                    player.playbackState == Player.STATE_READY
            }

            controller.seekTo(9_000L)
            waitUntil { player.currentPosition >= 8_500L }
            controller.togglePlayPause()
            waitUntil { !player.playWhenReady && !player.isPlaying }

            var seekDiscontinuities = 0
            var transitions = 0
            var idleStates = 0
            val listener = object : Player.Listener {
                override fun onPositionDiscontinuity(
                    oldPosition: Player.PositionInfo,
                    newPosition: Player.PositionInfo,
                    reason: Int,
                ) {
                    if (reason == Player.DISCONTINUITY_REASON_SEEK ||
                        reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT
                    ) {
                        seekDiscontinuities++
                    }
                }

                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    transitions++
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_IDLE) {
                        idleStates++
                    }
                }
            }
            player.addListener(listener)

            controller.setShuffleEnabled(false)
            waitUntil {
                !session.sessionExtras.getBoolean(PlaybackService.EXTRA_SHUFFLE_ENABLED, true) &&
                    mediaIds(session) == expectedAlphaIds
            }
            player.removeListener(listener)

            assertEquals(0, seekDiscontinuities)
            assertEquals(0, transitions)
            assertEquals(0, idleStates)
            assertFalse("Paused track must remain paused after switching to Sequential", player.playWhenReady)
            assertFalse(player.isPlaying)
            assertEquals(targetTrackId, player.currentMediaItem?.mediaId?.toLong())
            assertTrue("Paused position must be preserved (>= 8500ms)", player.currentPosition >= 8_500L)
            assertEquals(6, player.currentMediaItemIndex)
            assertEquals(expectedAlphaIds, mediaIds(session))
            assertEquals(expectedAlphaIds, controller.uiState.value.queue.map { it.id })

            // Verify Next -> 7, Previous -> 6 -> 5 while starting from paused Sequential state.
            controller.skipToNext()
            waitUntil { player.currentMediaItemIndex == 7 }
            assertEquals(expectedAlphaIds[7], player.currentMediaItem?.mediaId?.toLong())

            controller.skipToPrevious()
            waitUntil { player.currentMediaItemIndex == 6 }
            assertEquals(expectedAlphaIds[6], player.currentMediaItem?.mediaId?.toLong())

            controller.skipToPrevious()
            waitUntil { player.currentMediaItemIndex == 5 }
            assertEquals(expectedAlphaIds[5], player.currentMediaItem?.mediaId?.toLong())
        } finally {
            controller.release()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            serviceController.destroy()
            runBlocking { sessionStore.clear() }
        }
    }

    @Test
    fun `notification COMMAND_TOGGLE_SHUFFLE off sorts in place without prepare or seek and restores excluded long track`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        AppErrorLog.init(app)
        AppErrorLog.clear()

        val effectsStore = AudioEffectsPreferencesStore(app, Dispatchers.IO)
        val prefsStore = AppPreferencesStore(app, Dispatchers.IO)
        val sessionStore = PlaybackSessionStore(app, Dispatchers.IO)
        val sortOption = TrackSortOption(TrackSortBy.DURATION, SortDirection.ASC)
        runBlocking {
            prefsStore.setShuffleEnabled(false)
            prefsStore.setIncludeLongTracksInShuffle(false)
            prefsStore.setSortOption(sortOption.sortBy.name, sortOption.direction.name)
            effectsStore.savePlaybackSpeed(1.0f)
            sessionStore.clear()
        }

        val serviceController = Robolectric.buildService(PlaybackService::class.java).create()
        val service = serviceController.get()
        val binder = service.onBind(Intent(MediaSessionService.SERVICE_INTERFACE))
        assertNotNull(binder)
        Shadows.shadowOf(app).setComponentNameAndServiceForBindService(
            ComponentName(app, PlaybackService::class.java),
            binder!!,
        )

        val token = SessionToken(app, ComponentName(app, PlaybackService::class.java))
        val mcFuture = MediaController.Builder(app, token).buildAsync()
        waitUntil { mcFuture.isDone }
        val mc = mcFuture.get()
        val libraryTracks = buildLibraryTracks(app)
        val expectedDurationAscIds = sortOption.sortTracks(libraryTracks).map { it.id }

        try {
            val controller = Media3PlayerController(
                context = app,
                preferencesStore = effectsStore,
                appPreferencesStore = prefsStore,
                ioDispatcher = Dispatchers.IO,
                playbackSessionStore = sessionStore,
            )
            try {
                // Start sequentially, seek to a middle track, then toggle shuffle ON directly on service,
                // then toggle shuffle OFF via notification COMMAND_TOGGLE_SHUFFLE.
                val startTrack = libraryTracks[4] // id 105 (210s)
                controller.playTrack(startTrack, libraryTracks, source = PlaybackSource.LIBRARY)
                waitUntil {
                    val s = service.sessions.firstOrNull()
                    s != null &&
                        s.player.mediaItemCount == libraryTracks.size &&
                        s.player.playbackState == Player.STATE_READY
                }
                val session = service.sessions.first()
                val player = session.player
                controller.seekTo(7_500L)
                waitUntil { player.currentPosition >= 7_000L }

                // Turn shuffle ON via notification command (excludes >15m track 111 inside service).
                val onFuture = mc.sendCustomCommand(SessionCommand(PlaybackService.COMMAND_TOGGLE_SHUFFLE, Bundle.EMPTY), Bundle.EMPTY)
                waitUntil {
                    onFuture.isDone &&
                        session.sessionExtras.getBoolean(PlaybackService.EXTRA_SHUFFLE_ENABLED, false)
                }
                assertNotEquals(expectedDurationAscIds, mediaIds(session))

                var seekDiscontinuities = 0
                var transitions = 0
                var idleStates = 0
                val listener = object : Player.Listener {
                    override fun onPositionDiscontinuity(
                        oldPosition: Player.PositionInfo,
                        newPosition: Player.PositionInfo,
                        reason: Int,
                    ) {
                        if (reason == Player.DISCONTINUITY_REASON_SEEK ||
                            reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT
                        ) {
                            seekDiscontinuities++
                        }
                    }

                    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                        transitions++
                    }

                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (playbackState == Player.STATE_IDLE) {
                            idleStates++
                        }
                    }
                }
                player.addListener(listener)

                // Now toggle shuffle OFF via notification COMMAND_TOGGLE_SHUFFLE.
                val offFuture = mc.sendCustomCommand(SessionCommand(PlaybackService.COMMAND_TOGGLE_SHUFFLE, Bundle.EMPTY), Bundle.EMPTY)
                waitUntil {
                    offFuture.isDone &&
                        !session.sessionExtras.getBoolean(PlaybackService.EXTRA_SHUFFLE_ENABLED, true) &&
                        mediaIds(session) == expectedDurationAscIds
                }
                player.removeListener(listener)

                assertEquals(0, seekDiscontinuities)
                assertEquals(0, transitions)
                assertEquals(0, idleStates)
                assertEquals(startTrack.id, player.currentMediaItem?.mediaId?.toLong())
                assertTrue(player.currentPosition >= 7_000L)
                assertEquals(expectedDurationAscIds.indexOf(startTrack.id), player.currentMediaItemIndex)
                assertEquals(expectedDurationAscIds, mediaIds(session))
                assertTrue(111L in mediaIds(session))
            } finally {
                controller.release()
            }
        } finally {
            mc.release()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            serviceController.destroy()
            runBlocking { sessionStore.clear() }
        }
    }

    @Test
    fun `enabling shuffle from deep in sequential queue shuffles entire library above and below without interruption`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        AppErrorLog.init(app)
        AppErrorLog.clear()

        val effectsStore = AudioEffectsPreferencesStore(app, Dispatchers.IO)
        val prefsStore = AppPreferencesStore(app, Dispatchers.IO)
        val sessionStore = PlaybackSessionStore(app, Dispatchers.IO)
        runBlocking {
            prefsStore.setShuffleEnabled(false)
            prefsStore.setIncludeLongTracksInShuffle(false)
            effectsStore.savePlaybackSpeed(1.0f)
            sessionStore.clear()
        }

        val (serviceController, service, controller) = createBoundSession(app, effectsStore, prefsStore, sessionStore)
        try {
            val libraryTracks = buildLibraryTracks(app) // 12 tracks; id 111 (index 10) is > 15m
            val eligibleIds = libraryTracks.filter { it.id != 111L }.map { it.id }.toSet()

            // Pick a song deep near the bottom (index 9 of 12, only 2 tracks below, 9 tracks above).
            val deepIndex = 9
            val deepTrack = libraryTracks[deepIndex]
            controller.playTrack(deepTrack, libraryTracks, source = PlaybackSource.LIBRARY)
            waitUntil {
                val s = service.sessions.firstOrNull()
                s != null &&
                    s.player.mediaItemCount == libraryTracks.size &&
                    s.player.currentMediaItemIndex == deepIndex &&
                    s.player.playbackState == Player.STATE_READY
            }
            val session = service.sessions.first()
            val player = session.player
            controller.seekTo(8_000L)
            waitUntil { player.currentPosition >= 7_500L && player.playWhenReady }

            var seekDiscontinuities = 0
            var transitions = 0
            var idleStates = 0
            val listener = object : Player.Listener {
                override fun onPositionDiscontinuity(
                    oldPosition: Player.PositionInfo,
                    newPosition: Player.PositionInfo,
                    reason: Int,
                ) {
                    if (reason == Player.DISCONTINUITY_REASON_SEEK ||
                        reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT
                    ) {
                        seekDiscontinuities++
                    }
                }

                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    transitions++
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_IDLE) {
                        idleStates++
                    }
                }
            }
            player.addListener(listener)

            // Switch from Sequential -> Shuffle while positioned deep in the queue.
            controller.enableOrReshuffle()
            waitUntil {
                session.sessionExtras.getBoolean(PlaybackService.EXTRA_SHUFFLE_ENABLED, false) &&
                    controller.uiState.value.isShuffleEnabled &&
                    player.currentMediaItemIndex == 0 &&
                    player.mediaItemCount == eligibleIds.size
            }
            player.removeListener(listener)

            val afterIds = mediaIds(session)
            assertEquals("Zero seek discontinuities allowed", 0, seekDiscontinuities)
            assertEquals("Active track must not transition/reload", 0, transitions)
            assertEquals("Player must not enter STATE_IDLE", 0, idleStates)
            assertTrue("Must keep playing", player.playWhenReady)
            assertTrue("Position must be preserved", player.currentPosition >= 7_500L)
            assertEquals(deepTrack.id, afterIds.first())
            assertEquals(0, player.currentMediaItemIndex)
            assertEquals("Entire library (minus >15m track) must be in shuffled queue", eligibleIds, afterIds.toSet())
            assertEquals("UI queue must match ExoPlayer queue", afterIds, controller.uiState.value.queue.map { it.id })
            val tracksAbove = libraryTracks.subList(0, deepIndex).map { it.id }
            assertTrue(
                "All tracks above the picked song must appear in upcoming shuffle queue",
                tracksAbove.all { it in afterIds.drop(1) },
            )
            assertFalse("Excluded >15m track must be omitted when option is off", 111L in afterIds)

            // Also verify turning shuffle OFF restores the excluded >15m track into the full sequential queue.
            controller.setShuffleEnabled(false)
            waitUntil {
                !controller.uiState.value.isShuffleEnabled &&
                    mediaIds(session).size == libraryTracks.size
            }
            assertTrue("Excluded >15m track must be restored on Sequential", 111L in mediaIds(session))
        } finally {
            controller.release()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            serviceController.destroy()
            runBlocking { sessionStore.clear() }
        }
    }

    @Test
    fun `notification COMMAND_TOGGLE_SHUFFLE from last track in sequential queue shuffles all earlier tracks without interruption`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        AppErrorLog.init(app)
        AppErrorLog.clear()

        val effectsStore = AudioEffectsPreferencesStore(app, Dispatchers.IO)
        val prefsStore = AppPreferencesStore(app, Dispatchers.IO)
        val sessionStore = PlaybackSessionStore(app, Dispatchers.IO)
        runBlocking {
            prefsStore.setShuffleEnabled(false)
            prefsStore.setIncludeLongTracksInShuffle(true)
            effectsStore.savePlaybackSpeed(1.0f)
            sessionStore.clear()
        }

        val serviceController = Robolectric.buildService(PlaybackService::class.java).create()
        val service = serviceController.get()
        val binder = service.onBind(Intent(MediaSessionService.SERVICE_INTERFACE))
        assertNotNull(binder)
        Shadows.shadowOf(app).setComponentNameAndServiceForBindService(
            ComponentName(app, PlaybackService::class.java),
            binder!!,
        )

        val token = SessionToken(app, ComponentName(app, PlaybackService::class.java))
        val mcFuture = MediaController.Builder(app, token).buildAsync()
        waitUntil { mcFuture.isDone }
        val mc = mcFuture.get()
        val libraryTracks = buildLibraryTracks(app)
        val allIds = libraryTracks.map { it.id }.toSet()

        try {
            val controller = Media3PlayerController(
                context = app,
                preferencesStore = effectsStore,
                appPreferencesStore = prefsStore,
                ioDispatcher = Dispatchers.IO,
                playbackSessionStore = sessionStore,
            )
            try {
                // Start on the VERY LAST track in Sequential mode (0 tracks below, 11 tracks above).
                val lastTrack = libraryTracks.last()
                controller.playTrack(lastTrack, libraryTracks, source = PlaybackSource.LIBRARY)
                waitUntil {
                    val s = service.sessions.firstOrNull()
                    s != null &&
                        s.player.mediaItemCount == libraryTracks.size &&
                        s.player.currentMediaItemIndex == libraryTracks.lastIndex &&
                        s.player.playbackState == Player.STATE_READY
                }
                val session = service.sessions.first()
                val player = session.player
                controller.seekTo(6_000L)
                waitUntil { player.currentPosition >= 5_500L && player.playWhenReady }

                var seekDiscontinuities = 0
                var transitions = 0
                var idleStates = 0
                val listener = object : Player.Listener {
                    override fun onPositionDiscontinuity(
                        oldPosition: Player.PositionInfo,
                        newPosition: Player.PositionInfo,
                        reason: Int,
                    ) {
                        if (reason == Player.DISCONTINUITY_REASON_SEEK ||
                            reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT
                        ) {
                            seekDiscontinuities++
                        }
                    }

                    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                        transitions++
                    }

                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (playbackState == Player.STATE_IDLE) {
                            idleStates++
                        }
                    }
                }
                player.addListener(listener)

                val onFuture = mc.sendCustomCommand(SessionCommand(PlaybackService.COMMAND_TOGGLE_SHUFFLE, Bundle.EMPTY), Bundle.EMPTY)
                waitUntil {
                    onFuture.isDone &&
                        session.sessionExtras.getBoolean(PlaybackService.EXTRA_SHUFFLE_ENABLED, false) &&
                        player.currentMediaItemIndex == 0 &&
                        player.mediaItemCount == libraryTracks.size
                }
                player.removeListener(listener)

                val afterIds = mediaIds(session)
                assertEquals(0, seekDiscontinuities)
                assertEquals(0, transitions)
                assertEquals(0, idleStates)
                assertTrue(player.playWhenReady)
                assertTrue(player.currentPosition >= 5_500L)
                assertEquals(lastTrack.id, afterIds.first())
                assertEquals(0, player.currentMediaItemIndex)
                assertEquals("All 12 tracks must be shuffled around the last track", allIds, afterIds.toSet())
                assertEquals("All 11 earlier tracks must follow in shuffled upcoming order", 11, afterIds.drop(1).size)
                assertNotEquals(libraryTracks.dropLast(1).map { it.id }, afterIds.drop(1))
            } finally {
                controller.release()
            }
        } finally {
            mc.release()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            serviceController.destroy()
            runBlocking { sessionStore.clear() }
        }
    }
}
