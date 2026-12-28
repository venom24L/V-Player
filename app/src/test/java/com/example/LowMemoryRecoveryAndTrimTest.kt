package com.example

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.ComponentName
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Looper
import android.util.LruCache
import android.view.KeyEvent
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import coil3.SingletonImageLoader
import coil3.asImage
import coil3.memory.MemoryCache
import com.vplayer.core.data.local.db.TrackEntity
import com.vplayer.core.data.local.db.VPlayerDatabase
import com.vplayer.core.data.local.mediastore.AudioScanner
import com.vplayer.core.data.local.mediastore.SafHiddenAudioScanner
import com.vplayer.core.data.logging.AppErrorLog
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.data.model.MediaType
import com.vplayer.core.data.repository.LocalMediaLibraryRepository
import com.vplayer.core.data.video.VideoThumbnailLoader
import com.vplayer.core.player.engine.AppPreferencesStore
import com.vplayer.core.player.engine.AudioEffectsPreferencesStore
import com.vplayer.core.player.engine.Media3PlayerController
import com.vplayer.core.player.engine.PlaybackSessionStore
import com.vplayer.core.player.service.DefaultVinylArtwork
import com.vplayer.core.player.service.NotificationArtworkBitmapLoader
import com.vplayer.core.player.service.PlaybackService
import com.vplayer.core.player.widget.WidgetColdStartResolver
import com.vplayer.feature.player.HalftoneArtworkHelper
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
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
class LowMemoryRecoveryAndTrimTest {

    private fun createSilentWavFile(dir: File, name: String, durationSeconds: Int = 30): File {
        val sampleRate = 8000
        val dataSize = sampleRate * durationSeconds * 2
        val buffer = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(36 + dataSize)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1)
            putShort(1)
            putInt(sampleRate)
            putInt(sampleRate * 2)
            putShort(2)
            putShort(16)
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataSize)
        }
        return File(dir, name).apply {
            FileOutputStream(this).use { out ->
                out.write(buffer.array())
            }
        }
    }

    private fun buildSavedTracks(app: Application): List<MediaTrack> {
        val wavDir = File(app.cacheDir, "low_mem_test_wavs").apply { mkdirs() }
        val wav = createSilentWavFile(wavDir, "tone_30s.wav", durationSeconds = 30)
        val uri = Uri.fromFile(wav).toString()
        // Intentionally non-sequential IDs to assert exact saved queue order is preserved.
        val ids = listOf(505L, 501L, 503L, 504L, 502L)
        return ids.mapIndexed { idx, id ->
            MediaTrack(
                id = id,
                title = "Saved Track ${idx + 1}",
                artist = "Artist ${idx + 1}",
                album = "Album",
                folderName = "Music",
                folderPath = "/Music",
                durationMs = 30_000L,
                sizeBytes = wav.length(),
                mimeType = "audio/wav",
                dateAddedSec = 100L + idx,
                contentUri = uri,
                albumArtUri = null,
                mediaType = MediaType.AUDIO,
            )
        }
    }

    private fun createInMemoryRepo(app: Application, tracks: List<MediaTrack>): Pair<VPlayerDatabase, LocalMediaLibraryRepository> {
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
        return db to repo
    }

    private fun mediaIds(session: MediaSession): List<Long> =
        (0 until session.player.mediaItemCount).map { session.player.getMediaItemAt(it).mediaId.toLong() }

    private fun waitUntil(timeoutMs: Long = 10_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline && !predicate()) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(15L)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    private fun withFreshColdService(
        savedIndex: Int = 2,
        savedPosMs: Long = 12_000L,
        block: (
            app: Application,
            service: PlaybackService,
            session: MediaSession,
            controller: Media3PlayerController,
            savedTracks: List<MediaTrack>,
        ) -> Unit,
    ) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        AppErrorLog.init(app)
        AppErrorLog.clear()

        val savedTracks = buildSavedTracks(app)
        val (db, repo) = createInMemoryRepo(app, savedTracks)
        val sessionStore = PlaybackSessionStore(app, Dispatchers.IO)
        val effectsStore = AudioEffectsPreferencesStore(app, Dispatchers.IO)
        val prefsStore = AppPreferencesStore(app, Dispatchers.IO)
        runBlocking {
            prefsStore.setShuffleEnabled(false)
            effectsStore.savePlaybackSpeed(1.0f)
            sessionStore.saveSession(
                track = savedTracks[savedIndex],
                positionMs = savedPosMs,
                queue = savedTracks,
            )
        }

        val serviceController = Robolectric.buildService(PlaybackService::class.java).create()
        val service = serviceController.get()
        service.mediaLibraryRepository = repo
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

        try {
            val sessionField = PlaybackService::class.java.getDeclaredField("mediaSession").apply { isAccessible = true }
            val session = sessionField.get(service) as MediaSession
            // Simulate post-LOW_MEMORY_KILL state: ExoPlayer is completely empty.
            assertEquals("Precondition: ExoPlayer must start empty", 0, session.player.mediaItemCount)
            block(app, service, session, controller, savedTracks)
        } finally {
            controller.release()
            serviceController.destroy()
            service.awaitShutdownPersistenceForTesting()
            db.close()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun connectRawController(app: Application, session: MediaSession): MediaController {
        val future = MediaController.Builder(app, session.token).buildAsync()
        waitUntil { future.isDone && session.connectedControllers.isNotEmpty() }
        return future.get()
    }

    private fun dispatchMediaKeyDown(
        service: PlaybackService,
        session: MediaSession,
        keyCode: Int,
    ) {
        val callbackField = PlaybackService::class.java.getDeclaredField("mediaSessionCallback")
        callbackField.isAccessible = true
        val callback = callbackField.get(service) as MediaSession.Callback
        val controllerInfo = session.connectedControllers.firstOrNull()
        val method = callback.javaClass.getMethod(
            "onMediaButtonEvent",
            MediaSession::class.java,
            MediaSession.ControllerInfo::class.java,
            Intent::class.java,
        )
        val intent = Intent(Intent.ACTION_MEDIA_BUTTON).apply {
            putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        }
        val targetInfo = controllerInfo ?: throw AssertionError("No connected controller on MediaSession")
        method.invoke(callback, session, targetInfo, intent)
    }

    @Test
    fun `first skipToNext on empty player restores saved queue and advances to next track`() {
        withFreshColdService(savedIndex = 2, savedPosMs = 12_000L) { _, _, session, controller, savedTracks ->
            assertEquals(0, session.player.mediaItemCount)

            controller.skipToNext()
            waitUntil {
                session.player.mediaItemCount == savedTracks.size &&
                    session.player.currentMediaItemIndex == 3 &&
                    session.player.playWhenReady
            }

            assertEquals(savedTracks.map { it.id }, mediaIds(session))
            assertEquals(3, session.player.currentMediaItemIndex)
            assertEquals(savedTracks[3].id, session.player.currentMediaItem?.mediaId?.toLong())
            assertTrue("Player should start playing after restore+next", session.player.playWhenReady)
        }
    }

    @Test
    fun `first skipToPrevious on empty player restores saved queue and moves to previous track`() {
        withFreshColdService(savedIndex = 2, savedPosMs = 12_000L) { _, _, session, controller, savedTracks ->
            assertEquals(0, session.player.mediaItemCount)

            controller.skipToPrevious()
            waitUntil {
                session.player.mediaItemCount == savedTracks.size &&
                    session.player.currentMediaItemIndex == 1 &&
                    session.player.playWhenReady
            }

            assertEquals(savedTracks.map { it.id }, mediaIds(session))
            assertEquals(1, session.player.currentMediaItemIndex)
            assertEquals(savedTracks[1].id, session.player.currentMediaItem?.mediaId?.toLong())
            assertTrue("Player should start playing after restore+previous", session.player.playWhenReady)
        }
    }

    @Test
    fun `first direct play on empty player restores saved queue at saved position and plays`() {
        withFreshColdService(savedIndex = 2, savedPosMs = 12_000L) { _, _, session, _, savedTracks ->
            assertEquals(0, session.player.mediaItemCount)

            session.player.play()
            waitUntil {
                session.player.mediaItemCount == savedTracks.size &&
                    session.player.playWhenReady
            }

            assertEquals(savedTracks.map { it.id }, mediaIds(session))
            assertEquals(2, session.player.currentMediaItemIndex)
            assertEquals(savedTracks[2].id, session.player.currentMediaItem?.mediaId?.toLong())
            assertTrue(
                "Expected restored position near 12000ms, got ${session.player.currentPosition}",
                session.player.currentPosition >= 11_000L,
            )
            assertTrue(session.player.playWhenReady)
        }
    }

    @Test
    fun `headset media keys on empty player restore saved queue and execute command`() {
        val keyCases = listOf(
            KeyEvent.KEYCODE_MEDIA_NEXT to 3,
            KeyEvent.KEYCODE_MEDIA_PREVIOUS to 1,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE to 2,
            KeyEvent.KEYCODE_HEADSETHOOK to 2,
            KeyEvent.KEYCODE_MEDIA_PLAY to 2,
        )

        keyCases.forEach { (keyCode, expectedIndex) ->
            withFreshColdService(savedIndex = 2, savedPosMs = 12_000L) { app, service, session, _, savedTracks ->
                val rawController = connectRawController(app, session)
                try {
                    assertEquals(0, session.player.mediaItemCount)

                    dispatchMediaKeyDown(service, session, keyCode)
                    waitUntil {
                        session.player.mediaItemCount == savedTracks.size &&
                            session.player.currentMediaItemIndex == expectedIndex &&
                            session.player.playWhenReady
                    }

                    assertEquals("key=$keyCode queue order", savedTracks.map { it.id }, mediaIds(session))
                    assertEquals("key=$keyCode index", expectedIndex, session.player.currentMediaItemIndex)
                    assertTrue("key=$keyCode playWhenReady", session.player.playWhenReady)
                    if (expectedIndex == 2) {
                        assertTrue(
                            "key=$keyCode expected position near 12000ms, got ${session.player.currentPosition}",
                            session.player.currentPosition >= 11_000L,
                        )
                    }
                } finally {
                    rawController.release()
                }
            }
        }
    }

    @Test
    fun `widget next command on empty player restores from session store preserving order`() {
        withFreshColdService(savedIndex = 2, savedPosMs = 12_000L) { _, service, session, _, savedTracks ->
            assertEquals(0, session.player.mediaItemCount)

            val handleWidget = PlaybackService::class.java.getDeclaredMethod("handleWidgetCommand", String::class.java)
            handleWidget.isAccessible = true
            handleWidget.invoke(service, WidgetColdStartResolver.ACTION_NEXT)

            waitUntil {
                session.player.mediaItemCount == savedTracks.size &&
                    session.player.currentMediaItemIndex == 3 &&
                    session.player.playWhenReady
            }

            assertEquals(savedTracks.map { it.id }, mediaIds(session))
            assertEquals(3, session.player.currentMediaItemIndex)
            assertTrue(session.player.playWhenReady)
        }
    }

    @Test
    fun `onTrimMemory UI_HIDDEN and onLowMemory clear application and service image caches`() {
        val app = ApplicationProvider.getApplicationContext<VPlayerApplication>()
        val imageLoader = SingletonImageLoader.get(app)
        val memCache = imageLoader.memoryCache
        assertNotNull(memCache)

        val testBitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        val coilKey = MemoryCache.Key("trim_test_key")
        memCache!!.set(coilKey, MemoryCache.Value(testBitmap.asImage()))
        assertNotNull(memCache[coilKey])

        // Populate DefaultVinylArtwork, HalftoneArtworkHelper, and VideoThumbnailLoader caches.
        val vinylBitmap = DefaultVinylArtwork.getOrCreateNotificationBitmap(app)
        assertNotNull(vinylBitmap)
        val halftoneField = HalftoneArtworkHelper::class.java.getDeclaredField("artworkCache").apply { isAccessible = true }
        val halftoneCache = halftoneField.get(HalftoneArtworkHelper) as LruCache<*, *>
        HalftoneArtworkHelper.clearCache()
        assertEquals(0, halftoneCache.size())

        val vinylField = DefaultVinylArtwork::class.java.getDeclaredField("bitmapCache").apply { isAccessible = true }
        val vinylCache = vinylField.get(DefaultVinylArtwork) as LruCache<*, *>
        assertTrue(vinylCache.size() > 0)

        // Populate NotificationArtworkBitmapLoader cache inside PlaybackService.
        val serviceController = Robolectric.buildService(PlaybackService::class.java).create()
        val service = serviceController.get()
        try {
            val loaderField = PlaybackService::class.java.getDeclaredField("notificationBitmapLoader").apply { isAccessible = true }
            val notifLoader = loaderField.get(service) as NotificationArtworkBitmapLoader
            val notifCacheField = NotificationArtworkBitmapLoader::class.java.getDeclaredField("cache").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            val notifCache = notifCacheField.get(notifLoader) as LruCache<String, Bitmap>
            notifCache.put("notif_key", testBitmap)
            assertEquals(1, notifCache.size())

            // Act: UI_HIDDEN background transition
            app.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
            service.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)

            assertEquals("Coil memory cache must be cleared on TRIM_MEMORY_UI_HIDDEN", 0L, memCache.size)
            assertEquals("DefaultVinylArtwork cache must be cleared on TRIM_MEMORY_UI_HIDDEN", 0, vinylCache.size())
            assertEquals("NotificationArtworkBitmapLoader cache must be cleared on TRIM_MEMORY_UI_HIDDEN", 0, notifCache.size())

            // Repopulate and verify onLowMemory() also clears caches.
            memCache.set(coilKey, MemoryCache.Value(testBitmap.asImage()))
            DefaultVinylArtwork.getOrCreateNotificationBitmap(app)
            notifCache.put("notif_key_2", testBitmap)

            app.onLowMemory()
            service.onLowMemory()

            assertEquals("Coil memory cache must be cleared on onLowMemory", 0L, memCache.size)
            assertEquals("DefaultVinylArtwork cache must be cleared on onLowMemory", 0, vinylCache.size())
            assertEquals("NotificationArtworkBitmapLoader cache must be cleared on onLowMemory", 0, notifCache.size())
        } finally {
            serviceController.destroy()
        }
    }
}
