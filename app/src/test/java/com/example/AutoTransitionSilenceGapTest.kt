package com.example

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.os.Looper
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.test.core.app.ApplicationProvider
import com.vplayer.core.data.logging.AppErrorLog
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.player.engine.AppPreferencesStore
import com.vplayer.core.player.engine.AudioEffectsPreferencesStore
import com.vplayer.core.player.engine.AutoTransitionGapCoordinator
import com.vplayer.core.player.engine.Media3PlayerController
import com.vplayer.core.player.service.PlaybackService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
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

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AutoTransitionSilenceGapTest {

    private fun createSampleWavFile(name: String, durationMs: Int = 500): String {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val file = java.io.File(app.cacheDir, name)
        val sampleRate = 8000
        val numSamples = (sampleRate * durationMs) / 1000
        val dataSize = numSamples * 2
        val totalSize = 36 + dataSize
        java.io.FileOutputStream(file).use { out ->
            val header = byteArrayOf(
                'R'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 'F'.code.toByte(),
                (totalSize and 0xff).toByte(),
                ((totalSize shr 8) and 0xff).toByte(),
                ((totalSize shr 16) and 0xff).toByte(),
                ((totalSize shr 24) and 0xff).toByte(),
                'W'.code.toByte(), 'A'.code.toByte(), 'V'.code.toByte(), 'E'.code.toByte(),
                'f'.code.toByte(), 'm'.code.toByte(), 't'.code.toByte(), ' '.code.toByte(),
                16, 0, 0, 0, // PCM subchunk size
                1, 0,       // AudioFormat = PCM
                1, 0,       // NumChannels = 1
                (sampleRate and 0xff).toByte(),
                ((sampleRate shr 8) and 0xff).toByte(),
                0, 0,
                ((sampleRate * 2) and 0xff).toByte(),
                (((sampleRate * 2) shr 8) and 0xff).toByte(),
                0, 0,
                2, 0,       // BlockAlign
                16, 0,      // BitsPerSample
                'd'.code.toByte(), 'a'.code.toByte(), 't'.code.toByte(), 'a'.code.toByte(),
                (dataSize and 0xff).toByte(),
                ((dataSize shr 8) and 0xff).toByte(),
                ((dataSize shr 16) and 0xff).toByte(),
                ((dataSize shr 24) and 0xff).toByte(),
            )
            out.write(header)
            out.write(ByteArray(dataSize))
        }
        return android.net.Uri.fromFile(file).toString()
    }

    private fun sampleTracks(): List<MediaTrack> = listOf(
        MediaTrack(
            id = 101L,
            title = "Track One",
            artist = "Artist A",
            album = "Album A",
            folderName = "Music",
            folderPath = "/Music",
            durationMs = 500L,
            sizeBytes = 8_044L,
            mimeType = "audio/wav",
            dateAddedSec = 100L,
            contentUri = createSampleWavFile("gap_test_1.wav"),
            albumArtUri = null,
        ),
        MediaTrack(
            id = 102L,
            title = "Track Two",
            artist = "Artist B",
            album = "Album B",
            folderName = "Music",
            folderPath = "/Music",
            durationMs = 500L,
            sizeBytes = 8_044L,
            mimeType = "audio/wav",
            dateAddedSec = 200L,
            contentUri = createSampleWavFile("gap_test_2.wav"),
            albumArtUri = null,
        ),
        MediaTrack(
            id = 103L,
            title = "Track Three",
            artist = "Artist C",
            album = "Album C",
            folderName = "Music",
            folderPath = "/Music",
            durationMs = 500L,
            sizeBytes = 8_044L,
            mimeType = "audio/wav",
            dateAddedSec = 300L,
            contentUri = createSampleWavFile("gap_test_3.wav"),
            albumArtUri = null,
        ),
    )

    @Test
    fun `gap coordinator waits exact 400ms before advancing once`() = runTest {
        val coordinator = AutoTransitionGapCoordinator(
            gapMs = AutoTransitionGapCoordinator.AUTO_TRANSITION_GAP_MS,
            delayFn = { ms -> delay(ms) },
        )
        val states = mutableListOf<Boolean>()
        var completedCount = 0

        coordinator.scheduleGap(
            scope = this,
            fromTrackId = 101L,
            onStateChanged = { states.add(it) },
            onComplete = { completedCount++ },
        )
        runCurrent()

        assertTrue(coordinator.isGapPending)
        assertTrue(coordinator.isPausedAtMediaItemEnd)
        assertEquals(listOf(true), states)
        assertEquals(0, completedCount)

        // At 399ms audio must still stay completely silent; Track 2 has NOT started yet.
        advanceTimeBy(399L)
        runCurrent()
        assertTrue(coordinator.isGapPending)
        assertEquals(0, completedCount)

        // At 400ms Track 2 advances ONCE cleanly.
        advanceTimeBy(1L)
        runCurrent()
        assertFalse(coordinator.isGapPending)
        assertFalse(coordinator.isPausedAtMediaItemEnd)
        assertEquals(listOf(true, false), states)
        assertEquals(1, completedCount)
    }

    @Test
    fun `pausing or skipping mid-gap cancels 400ms timer and prevents delayed start`() = runTest {
        val coordinator = AutoTransitionGapCoordinator(
            gapMs = AutoTransitionGapCoordinator.AUTO_TRANSITION_GAP_MS,
            delayFn = { ms -> delay(ms) },
        )
        val states = mutableListOf<Boolean>()
        var completedCount = 0

        coordinator.scheduleGap(
            scope = this,
            fromTrackId = 101L,
            onStateChanged = { states.add(it) },
            onComplete = { completedCount++ },
        )
        runCurrent()
        advanceTimeBy(200L)
        runCurrent()
        assertTrue(coordinator.isGapPending)

        // User taps Pause mid-gap: cancels timer, preserves boundary for future resume.
        coordinator.cancelGap(clearBoundary = false, onStateChanged = { states.add(it) })
        advanceTimeBy(1_000L)
        runCurrent()

        assertFalse(coordinator.isGapPending)
        assertTrue(coordinator.isPausedAtMediaItemEnd)
        assertEquals(0, completedCount)
        assertEquals(listOf(true, false), states)

        // Later user taps Play: consumeBoundaryOnResume returns true once, then false.
        assertTrue(coordinator.consumeBoundaryOnResume())
        assertFalse(coordinator.isPausedAtMediaItemEnd)
        assertFalse(coordinator.consumeBoundaryOnResume())
    }

    @Test
    fun `resolveNextWindowIndex covers sequential wrap single-item and repeat off`() {
        val sequential = fakeTimelinePlayer(
            count = 3,
            currentIndex = 2,
            repeatMode = Player.REPEAT_MODE_ALL,
            shuffleEnabled = false,
            nextFromTimeline = 0,
        )
        assertEquals(0, AutoTransitionGapCoordinator.resolveNextWindowIndex(sequential))

        val singleTrack = fakeTimelinePlayer(
            count = 1,
            currentIndex = 0,
            repeatMode = Player.REPEAT_MODE_ALL,
            shuffleEnabled = false,
            nextFromTimeline = 0,
        )
        assertEquals(0, AutoTransitionGapCoordinator.resolveNextWindowIndex(singleTrack))

        val repeatOffEnd = fakeTimelinePlayer(
            count = 3,
            currentIndex = 2,
            repeatMode = Player.REPEAT_MODE_OFF,
            shuffleEnabled = false,
            nextFromTimeline = androidx.media3.common.C.INDEX_UNSET,
        )
        assertNull(AutoTransitionGapCoordinator.resolveNextWindowIndex(repeatOffEnd))
    }

    @Test
    fun `PlaybackService sets pauseAtEndOfMediaItems true by default and toggles with track repeat`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        AppErrorLog.init(app)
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
            val tracks = sampleTracks()
            controller.playTrack(tracks[0], tracks)

            val deadlineMs = System.currentTimeMillis() + 15_000L
            var session: MediaSession? = service.sessions.firstOrNull()
            while (System.currentTimeMillis() < deadlineMs &&
                (session == null || session.player.mediaItemCount == 0)
            ) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(15L)
                session = service.sessions.firstOrNull()
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            assertNotNull(session)
            val player = session!!.player
            val rawExo = (player as? ForwardingPlayer)?.wrappedPlayer ?: player
            assertTrue(
                "pauseAtEndOfMediaItems must be enabled when advancing between songs",
                readPauseAtEndOfMediaItems(rawExo),
            )
            assertEquals(Player.REPEAT_MODE_ALL, player.repeatMode)

            // Setting per-track repeat to 2 enables REPEAT_MODE_ONE and disables pauseAtEndOfMediaItems
            controller.setTrackRepeatCount(2)
            val repeatDeadline = System.currentTimeMillis() + 10_000L
            while (System.currentTimeMillis() < repeatDeadline &&
                player.repeatMode != Player.REPEAT_MODE_ONE
            ) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(15L)
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals(Player.REPEAT_MODE_ONE, player.repeatMode)
            assertFalse(readPauseAtEndOfMediaItems(rawExo))

            // Returning per-track repeat to 1 restores REPEAT_MODE_ALL and pauseAtEndOfMediaItems = true
            controller.setTrackRepeatCount(1)
            val restoreDeadline = System.currentTimeMillis() + 10_000L
            while (System.currentTimeMillis() < restoreDeadline &&
                player.repeatMode != Player.REPEAT_MODE_ALL
            ) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(15L)
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals(Player.REPEAT_MODE_ALL, player.repeatMode)
            assertTrue(readPauseAtEndOfMediaItems(rawExo))
        } finally {
            controller.release()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            serviceController.destroy()
        }
    }

    @Test
    fun `PlaybackService waits 400ms on END_OF_MEDIA_ITEM before advancing to track 2 cleanly`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        AppErrorLog.init(app)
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
            val tracks = sampleTracks()
            controller.playTrack(tracks[0], tracks)

            val deadlineMs = System.currentTimeMillis() + 15_000L
            var session: MediaSession? = service.sessions.firstOrNull()
            while (System.currentTimeMillis() < deadlineMs &&
                (session == null || session.player.mediaItemCount == 0)
            ) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(15L)
                session = service.sessions.firstOrNull()
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertNotNull(session)
            val player = session!!.player
            assertEquals(0, player.currentMediaItemIndex)

            // Invoke PlaybackService's Player.Listener.onPlayWhenReadyChanged(false, END_OF_MEDIA_ITEM)
            // directly on the Main thread to simulate ExoPlayer finishing Track 1 cleanly.
            val listenerField = PlaybackService::class.java.getDeclaredField("playbackListener")
            listenerField.isAccessible = true
            val listener = listenerField.get(service) as Player.Listener
            val gapCoordinatorField = PlaybackService::class.java.getDeclaredField("autoTransitionGapCoordinator")
            gapCoordinatorField.isAccessible = true
            val gapCoordinator = gapCoordinatorField.get(service) as AutoTransitionGapCoordinator

            listener.onPlayWhenReadyChanged(
                false,
                Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM,
            )
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            // Immediately after Track 1 finishes: audio stopped, gap is pending, Track 2 has NOT started!
            assertTrue(gapCoordinator.isGapPending)
            assertEquals(0, player.currentMediaItemIndex)
            assertTrue(
                session.sessionExtras.getBoolean(PlaybackService.EXTRA_AUTO_TRANSITION_GAP_PENDING, false),
            )

            // Before 400ms elapses (350ms): Track 2 MUST NOT have started yet!
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(350L))
            assertTrue(gapCoordinator.isGapPending)
            assertEquals(0, player.currentMediaItemIndex)

            // After >= 400ms total: advances ONCE to Track 2 at index 1, position 0ms.
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100L))
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            assertEquals(1, player.currentMediaItemIndex)
            assertEquals(0L, player.currentPosition)
            assertTrue(player.playWhenReady)
            assertFalse(gapCoordinator.isGapPending)
            assertFalse(
                session.sessionExtras.getBoolean(PlaybackService.EXTRA_AUTO_TRANSITION_GAP_PENDING, true),
            )
        } finally {
            controller.release()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            serviceController.destroy()
        }
    }

    @Test
    fun `PlaybackService and Media3PlayerController cancel 400ms gap cleanly when user pauses mid-gap`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        AppErrorLog.init(app)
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
            val tracks = sampleTracks()
            controller.playTrack(tracks[0], tracks)

            val deadlineMs = System.currentTimeMillis() + 15_000L
            var session: MediaSession? = service.sessions.firstOrNull()
            while (System.currentTimeMillis() < deadlineMs &&
                (session == null || session.player.mediaItemCount == 0)
            ) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(15L)
                session = service.sessions.firstOrNull()
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertNotNull(session)
            val player = session!!.player

            val listenerField = PlaybackService::class.java.getDeclaredField("playbackListener")
            listenerField.isAccessible = true
            val listener = listenerField.get(service) as Player.Listener
            val gapCoordinatorField = PlaybackService::class.java.getDeclaredField("autoTransitionGapCoordinator")
            gapCoordinatorField.isAccessible = true
            val gapCoordinator = gapCoordinatorField.get(service) as AutoTransitionGapCoordinator

            listener.onPlayWhenReadyChanged(
                false,
                Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM,
            )
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(150L))
            assertTrue(gapCoordinator.isGapPending)

            // User taps togglePlayPause mid-gap expecting to PAUSE (not restart Track 1).
            controller.togglePlayPause()
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(500L))
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            assertFalse(gapCoordinator.isGapPending)
            assertFalse(player.playWhenReady)
            assertFalse(controller.uiState.value.isPlaying)
            assertEquals(0, player.currentMediaItemIndex)
        } finally {
            controller.release()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            serviceController.destroy()
        }
    }

    private fun readPauseAtEndOfMediaItems(player: Any): Boolean {
        val exoClass = Class.forName("androidx.media3.exoplayer.ExoPlayer")
        val method = exoClass.getMethod("getPauseAtEndOfMediaItems")
        return method.invoke(player) as Boolean
    }

    private fun fakeTimelinePlayer(
        count: Int,
        currentIndex: Int,
        repeatMode: Int,
        shuffleEnabled: Boolean,
        nextFromTimeline: Int,
    ): Player {
        val timeline = object : Timeline() {
            override fun getWindowCount(): Int = count
            override fun getWindow(windowIndex: Int, window: Window, defaultPositionProjectionMs: Long): Window =
                window.set(
                    windowIndex,
                    MediaItem.Builder().setMediaId(windowIndex.toString()).build(),
                    null,
                    0L,
                    0L,
                    0L,
                    true,
                    false,
                    null,
                    0L,
                    120_000_000L,
                    windowIndex,
                    windowIndex,
                    0L,
                )

            override fun getPeriodCount(): Int = count
            override fun getPeriod(periodIndex: Int, period: Period, setIds: Boolean): Period =
                period.set(periodIndex, periodIndex, periodIndex, 120_000_000L, 0L)

            override fun getIndexOfPeriod(uid: Any): Int = uid as? Int ?: androidx.media3.common.C.INDEX_UNSET
            override fun getUidOfPeriod(periodIndex: Int): Any = periodIndex
            override fun getNextWindowIndex(windowIndex: Int, repeatModeArg: Int, shuffleModeEnabledArg: Boolean): Int =
                nextFromTimeline
        }
        val handler = java.lang.reflect.Proxy.newProxyInstance(
            Player::class.java.classLoader,
            arrayOf(Player::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "getMediaItemCount" -> count
                "getCurrentMediaItemIndex" -> currentIndex
                "getCurrentTimeline" -> timeline
                "getRepeatMode" -> repeatMode
                "getShuffleModeEnabled" -> shuffleEnabled
                else -> when (method.returnType) {
                    Boolean::class.javaPrimitiveType -> false
                    Int::class.javaPrimitiveType -> 0
                    Long::class.javaPrimitiveType -> 0L
                    Float::class.javaPrimitiveType -> 0f
                    else -> null
                }
            }
        }
        return handler as Player
    }
}
