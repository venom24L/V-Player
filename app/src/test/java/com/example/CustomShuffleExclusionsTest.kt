package com.example

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.LayoutDirection
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.test.core.app.ApplicationProvider
import com.vplayer.core.data.logging.AppErrorLog
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.data.model.PlaybackSource
import com.vplayer.core.designsystem.theme.VPlayerTheme
import com.vplayer.core.player.engine.AppLanguage
import com.vplayer.core.player.engine.AppPreferences
import com.vplayer.core.player.engine.AppPreferencesStore
import com.vplayer.core.player.engine.AudioEffectsPreferencesStore
import com.vplayer.core.player.engine.Media3PlayerController
import com.vplayer.core.player.engine.UniformShuffle
import com.vplayer.core.player.service.PlaybackService
import com.vplayer.feature.library.SettingsScreen
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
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
class CustomShuffleExclusionsTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun track(
        id: Long,
        title: String,
        artist: String,
        durationMs: Long = 180_000L,
        contentUri: String = "content://media/external/audio/media/$id",
    ): MediaTrack = MediaTrack(
        id = id,
        title = title,
        artist = artist,
        album = "Album",
        folderName = "Music",
        folderPath = "/Music",
        durationMs = durationMs,
        sizeBytes = 1024L,
        mimeType = "audio/mpeg",
        dateAddedSec = id,
        contentUri = contentUri,
        albumArtUri = null,
    )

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

    @Test
    fun `preferences store persists excluded shuffle track ids across restarts`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val store1 = AppPreferencesStore(app, Dispatchers.IO)
        store1.setExcludedShuffleTrackIds(setOf(2L, 5L, 9L))
        assertEquals(setOf(2L, 5L, 9L), store1.preferencesFlow.first().excludedShuffleTrackIds)

        val store2 = AppPreferencesStore(app, Dispatchers.IO)
        assertEquals(setOf(2L, 5L, 9L), store2.preferencesFlow.first().excludedShuffleTrackIds)

        store2.setExcludedShuffleTrackIds(emptySet())
        assertTrue(store1.preferencesFlow.first().excludedShuffleTrackIds.isEmpty())
    }

    @Test
    fun `uniform shuffle excludes custom ids regardless of long tracks switch`() {
        val longDuration = 25L * 60L * 1000L
        val tracks = listOf(
            track(1L, "Short 1", "Artist A"),
            track(2L, "Short Excluded", "Artist B"),
            track(3L, "Long Normal", "Artist C", durationMs = longDuration),
            track(4L, "Long Excluded", "Artist D", durationMs = longDuration),
            track(5L, "Short 2", "Artist E"),
        )
        val excluded = setOf(2L, 4L)

        // When includeLongTracks = false: excludes custom AND long tracks
        val resultNoLong = UniformShuffle.weightedShuffleTracks(
            tracks = tracks,
            includeLongTracks = false,
            excludedTrackIds = excluded,
            fallbackToAllIfEmpty = true,
        )
        assertEquals(setOf(1L, 5L), resultNoLong.map { it.id }.toSet())

        // When includeLongTracks = true: includes track 3 (long), STILL excludes custom tracks 2 and 4
        val resultWithLong = UniformShuffle.weightedShuffleTracks(
            tracks = tracks,
            includeLongTracks = true,
            excludedTrackIds = excluded,
            fallbackToAllIfEmpty = true,
        )
        assertEquals(setOf(1L, 3L, 5L), resultWithLong.map { it.id }.toSet())

        // All excluded returns empty list even when fallbackToAllIfEmpty = true
        val allExcluded = UniformShuffle.weightedShuffleTracks(
            tracks = listOf(tracks[1], tracks[3]),
            includeLongTracks = true,
            excludedTrackIds = excluded,
            fallbackToAllIfEmpty = true,
        )
        assertTrue(allExcluded.isEmpty())

        // MediaItem variant honors custom exclusions regardless of includeLongTracks
        val items = tracks.map { t ->
            MediaItem.Builder()
                .setMediaId(t.id.toString())
                .setMediaMetadata(MediaMetadata.Builder().setTitle(t.title).setArtist(t.artist).build())
                .build()
        }
        val durationsById = tracks.associate { it.id to it.durationMs }
        val itemResult = UniformShuffle.weightedShuffleMediaItems(
            items = items,
            durationsById = durationsById,
            includeLongTracks = true,
            excludedTrackIds = excluded,
        )
        assertEquals(setOf("1", "3", "5"), itemResult.map { it.mediaId }.toSet())
    }

    @Test
    fun `custom picker search keeps selections, cancel discards, done saves and handles deleted or trashed files`() {
        val library = listOf(
            track(1L, "Midnight Drive", "Luna"),
            track(2L, "أغنية المساء", "فيروز"),
            track(3L, "Morning Light", "Sol"),
            track(4L, "موسيقى الفجر", "أحمد"),
        )
        val initialExcluded = setOf(1L, 99L, 200L) // 99L permanently deleted, 200L in trash
        val trashedIds = setOf(200L)
        var savedIds: Set<Long>? = null

        composeRule.setContent {
            VPlayerTheme(
                darkTheme = true,
                layoutDirection = LayoutDirection.Ltr,
                languageTag = "en",
            ) {
                SettingsScreen(
                    appPreferences = AppPreferences(
                        isRtl = false,
                        language = AppLanguage.ENGLISH,
                        excludedShuffleTrackIds = initialExcluded,
                    ),
                    availableTracks = library,
                    trashedTrackIds = trashedIds,
                    onSaveExcludedShuffleTrackIds = { savedIds = it },
                    onSelectLayoutDirection = {},
                    onSelectLanguage = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Navigate to Playback page
        composeRule.onNodeWithTag("settings_playback_row").performClick()
        composeRule.waitForIdle()

        // Custom row is inside the long-tracks card and counts only active library files (1 file, not 3)
        composeRule.onNodeWithTag("settings_group_shuffle_long_tracks").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_shuffle_custom_row").assertIsDisplayed()
        composeRule.onNodeWithText("Custom").assertIsDisplayed()
        composeRule.onNodeWithText("1 file excluded").assertIsDisplayed()

        // Open picker; track 1 is pre-selected
        composeRule.onNodeWithTag("settings_shuffle_custom_row").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("shuffle_exclusions_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("shuffle_exclusions_item_1").assertIsSelected()
        composeRule.onNodeWithTag("shuffle_exclusions_item_2").assertIsNotSelected()

        // Search in Arabic (without hamza on أغنية) and select track 2 while track 1 is hidden
        composeRule.onNodeWithTag("shuffle_exclusions_search_input").performTextInput("اغنية")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("shuffle_exclusions_item_2").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("shuffle_exclusions_item_2").assertIsSelected()

        // Clear search and verify both track 1 and track 2 are selected
        composeRule.onNodeWithTag("shuffle_exclusions_search_clear").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("shuffle_exclusions_item_1").assertIsSelected()
        composeRule.onNodeWithTag("shuffle_exclusions_item_2").assertIsSelected()

        // Cancel discards changes
        composeRule.onNodeWithTag("shuffle_exclusions_cancel_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_subpage_playback").assertIsDisplayed()
        assertEquals(null, savedIds)

        // Reopen, toggle track 3 via artist search "Sol", keep track 1 selected, and tap Done
        composeRule.onNodeWithTag("settings_shuffle_custom_row").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("shuffle_exclusions_item_1").assertIsSelected()
        composeRule.onNodeWithTag("shuffle_exclusions_item_2").assertIsNotSelected()

        composeRule.onNodeWithTag("shuffle_exclusions_search_input").performTextInput("sol")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("shuffle_exclusions_item_3").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("shuffle_exclusions_done_button").performClick()
        composeRule.waitForIdle()

        // Saved set contains {1, 3} plus preserved trashed ID 200; permanently deleted 99 is pruned
        assertEquals(setOf(1L, 3L, 200L), savedIds)
        composeRule.onNodeWithTag("settings_subpage_playback").assertIsDisplayed()
    }

    @Test
    fun `arabic rtl displays custom row and picker with correct labels`() {
        val library = listOf(
            track(1L, "حكاية ليل", "فنان أول"),
            track(2L, "سفر", "فنان ثاني"),
        )
        composeRule.setContent {
            VPlayerTheme(
                darkTheme = true,
                layoutDirection = LayoutDirection.Rtl,
                languageTag = "ar",
            ) {
                SettingsScreen(
                    appPreferences = AppPreferences(
                        isRtl = true,
                        language = AppLanguage.ARABIC,
                        excludedShuffleTrackIds = setOf(1L, 2L),
                    ),
                    availableTracks = library,
                    onSelectLayoutDirection = {},
                    onSelectLanguage = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("settings_playback_row").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("مخصص").assertIsDisplayed()
        composeRule.onNodeWithText("ملفان مستبعدان").assertIsDisplayed()

        composeRule.onNodeWithTag("settings_shuffle_custom_row").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("استبعاد ملفات من العشوائي").assertIsDisplayed()
        composeRule.onNodeWithText("تم").assertIsDisplayed()
        composeRule.onNodeWithText("إلغاء").assertIsDisplayed()
    }

    @Test
    fun `controller excludes custom tracks across shuffle, keeps current excluded track first, and restores on shuffle off`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        AppErrorLog.init(app)
        AppErrorLog.clear()

        val effectsStore = AudioEffectsPreferencesStore(app, Dispatchers.IO)
        val prefsStore = AppPreferencesStore(app, Dispatchers.IO)
        runBlocking {
            prefsStore.setShuffleEnabled(false)
            prefsStore.setIncludeLongTracksInShuffle(true)
            prefsStore.setExcludedShuffleTrackIds(setOf(502L, 505L))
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
            val wavDir = File(app.cacheDir, "custom_shuffle_wavs").apply { mkdirs() }
            val sharedWav = createSilentWavFile(wavDir, "tone.wav")
            val uriString = Uri.fromFile(sharedWav).toString()
            val tracks = (1..6).map { idx ->
                track(
                    id = 500L + idx,
                    title = "Song $idx",
                    artist = "Artist $idx",
                    durationMs = if (idx == 6) 25L * 60L * 1000L else 120_000L,
                    contentUri = uriString,
                )
            }

            // Manually play excluded track #2 (502) -> plays normally
            controller.playTrack(tracks[1], tracks, source = PlaybackSource.LIBRARY)
            waitUntil {
                val s = service.sessions.firstOrNull()
                s != null && s.player.mediaItemCount == tracks.size &&
                    controller.uiState.value.currentTrack?.id == 502L
            }
            val session = service.sessions.first()
            assertEquals(502L, controller.uiState.value.currentTrack?.id)

            // Turn shuffle ON while current song is excluded #2:
            // #2 stays as #1 (index 0); #5 (505) is excluded; long track #6 (506) IS included
            controller.enableOrReshuffle()
            waitUntil {
                session.sessionExtras.getBoolean(PlaybackService.EXTRA_SHUFFLE_ENABLED, false) &&
                    mediaIds(session).size == 5
            }
            val shuffledIds = mediaIds(session)
            assertEquals(502L, shuffledIds.first())
            assertFalse("Excluded track 505 must be omitted from shuffle", shuffledIds.contains(505L))
            assertTrue("Long track 506 must be included when long-tracks switch is ON", shuffledIds.contains(506L))
            assertEquals(setOf(501L, 502L, 503L, 504L, 506L), shuffledIds.toSet())
            assertEquals(shuffledIds, controller.uiState.value.queue.map { it.id })

            // Reshuffle keeps #2 first and 505 excluded
            controller.enableOrReshuffle()
            waitUntil {
                mediaIds(session).size == 5 &&
                    mediaIds(session).first() == 502L
            }
            assertFalse(mediaIds(session).contains(505L))

            // Turning shuffle OFF restores the full original queue including 505
            controller.setShuffleEnabled(false)
            waitUntil {
                !session.sessionExtras.getBoolean(PlaybackService.EXTRA_SHUFFLE_ENABLED, true) &&
                    mediaIds(session) == tracks.map { it.id }
            }
            assertEquals(tracks.map { it.id }, mediaIds(session))

            // shufflePlay omits BOTH custom-excluded tracks (502 & 505)
            controller.shufflePlay(tracks)
            waitUntil {
                session.sessionExtras.getBoolean(PlaybackService.EXTRA_SHUFFLE_ENABLED, false) &&
                    mediaIds(session).size == 4
            }
            val shufflePlayIds = mediaIds(session)
            assertEquals(setOf(501L, 503L, 504L, 506L), shufflePlayIds.toSet())
        } finally {
            controller.release()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            serviceController.destroy()
        }
    }
}
