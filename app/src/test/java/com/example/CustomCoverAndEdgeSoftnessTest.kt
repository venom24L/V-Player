package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.LayoutDirection
import androidx.media3.common.MediaMetadata
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.vplayer.core.data.local.db.TrackEntity
import com.vplayer.core.data.local.db.TrackFingerprint
import com.vplayer.core.data.local.db.TrackOverrideEntity
import com.vplayer.core.data.local.db.VPlayerDatabase
import com.vplayer.core.data.local.db.toDomainWithOverride
import com.vplayer.core.data.local.mediastore.EmbeddedTrackArtwork
import com.vplayer.core.data.local.mediastore.TrackCoverStorage
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.data.model.MediaType
import com.vplayer.core.designsystem.components.EditTrackInfoDialog
import com.vplayer.core.designsystem.theme.VPlayerTheme
import com.vplayer.core.player.model.PlayerUiState
import com.vplayer.core.player.service.DefaultVinylArtwork
import com.vplayer.core.player.service.NotificationArtworkBitmapLoader
import com.vplayer.core.player.service.PlaybackService
import com.vplayer.feature.player.NowPlayingScreen
import com.vplayer.feature.player.PlayerScreenUiState
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w360dp-h800dp-xhdpi")
class CustomCoverAndEdgeSoftnessTest {

    @get:Rule
    val composeRule = createComposeRule()

    private var dbToClose: VPlayerDatabase? = null

    @After
    fun tearDown() {
        dbToClose?.close()
        dbToClose = null
        val context = ApplicationProvider.getApplicationContext<Context>()
        TrackCoverStorage.coverDirectory(context).deleteRecursively()
    }

    @Test
    fun `computeTargetSize caps longest edge at 1024px and never upscales smaller images`() {
        assertEquals(1024 to 512, TrackCoverStorage.computeTargetSize(2048, 1024))
        assertEquals(768 to 1024, TrackCoverStorage.computeTargetSize(1500, 2000))
        assertEquals(640 to 480, TrackCoverStorage.computeTargetSize(640, 480))
    }

    @Test
    fun `copyAndDownscale stores sharp 1024px max JPEG and deleteUnusedCoverFiles preserves other tracks`(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val source1 = File(context.cacheDir, "big_cover_1.png")
        val source2 = File(context.cacheDir, "small_cover_2.png")

        val bigBitmap = Bitmap.createBitmap(1600, 800, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.RED)
        }
        FileOutputStream(source1).use { bigBitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bigBitmap.recycle()

        val smallBitmap = Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.BLUE)
        }
        FileOutputStream(source2).use { smallBitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        smallBitmap.recycle()

        val savedPath1 = TrackCoverStorage.copyAndDownscale(
            context = context,
            trackId = 101L,
            sourceUri = Uri.fromFile(source1),
        )
        assertNotNull(savedPath1)
        val file1 = File(savedPath1!!)
        assertTrue(file1.isFile)

        val decoded1 = BitmapFactory.decodeFile(file1.absolutePath)
        assertEquals(1024, maxOf(decoded1.width, decoded1.height))
        assertEquals(512, minOf(decoded1.width, decoded1.height))
        // Stored file stays sharp/opaque — zero edge softness baked into pixels on disk
        assertEquals(255, Color.alpha(decoded1.getPixel(0, 0)))
        decoded1.recycle()

        val savedPath2 = TrackCoverStorage.copyAndDownscale(
            context = context,
            trackId = 202L,
            sourceUri = Uri.fromFile(source2),
        )
        assertNotNull(savedPath2)
        val file2 = File(savedPath2!!)
        val decoded2 = BitmapFactory.decodeFile(file2.absolutePath)
        assertEquals(400, decoded2.width)
        assertEquals(400, decoded2.height)
        decoded2.recycle()

        // Suppose track 101 removed its cover; track 202 still references savedPath2
        val deleted = TrackCoverStorage.deleteUnusedCoverFiles(
            context = context,
            referencedPaths = setOf(savedPath2),
        )
        assertEquals(1, deleted)
        assertFalse(file1.exists())
        assertTrue(file2.exists())

        source1.delete()
        source2.delete()
    }

    @Test
    fun `track overrides isolate custom cover and edge softness per track cleanly`(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, VPlayerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dbToClose = db

        val coverFile = File(TrackCoverStorage.coverDirectory(context).apply { mkdirs() }, "cover_11.jpg")
        coverFile.writeBytes(byteArrayOf(1, 2, 3))

        val track1 = TrackEntity(
            id = 11L,
            title = "Track One",
            artist = "Artist",
            album = "Album",
            folderName = "Music",
            folderPath = "/Music",
            duration = 120_000L,
            size = 1024L,
            mimeType = "audio/mpeg",
            dateAdded = 100L,
            uri = "content://media/external/audio/media/11",
            albumArtUri = null,
            fileName = "one.mp3",
            mediaType = MediaType.AUDIO.name,
        )
        val track2 = track1.copy(
            id = 22L,
            title = "Track Two",
            uri = "content://media/external/audio/media/22",
            fileName = "two.mp3",
        )
        db.trackDao().insertNewTracks(listOf(track1, track2))

        val override1 = TrackOverrideEntity(
            trackId = 11L,
            fingerprint = TrackFingerprint.fromTrack(track1),
            coverPath = coverFile.absolutePath,
            edgeSoftness = 0.72f,
        )
        db.trackOverrideDao().upsert(override1)

        val mapped1 = track1.toDomainWithOverride(db.trackOverrideDao().getByTrackId(11L))
        val mapped2 = track2.toDomainWithOverride(db.trackOverrideDao().getByTrackId(22L))

        assertEquals(Uri.fromFile(coverFile).toString(), mapped1.albumArtUri)
        assertEquals(coverFile.absolutePath, mapped1.coverPath)
        assertEquals(0.72f, mapped1.edgeSoftness ?: -1f, 0.001f)

        assertNull(mapped2.coverPath)
        assertNull(mapped2.edgeSoftness)
        assertEquals(22L, EmbeddedTrackArtwork.parseUri(mapped2.albumArtUri)?.trackId)
        assertEquals(listOf(coverFile.absolutePath), db.trackOverrideDao().getAllCoverPaths())
    }

    @Test
    fun `notification bitmap loader renders custom file cover crisply with zero edge softness`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val coverDir = TrackCoverStorage.coverDirectory(context).apply { mkdirs() }
        val coverFile = File(coverDir, "cover_notif_test.png")
        val srcBitmap = Bitmap.createBitmap(800, 800, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(30, 180, 90))
        }
        FileOutputStream(coverFile).use { srcBitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        srcBitmap.recycle()

        val loader = NotificationArtworkBitmapLoader(context = context)
        val extras = Bundle().apply {
            putLong(PlaybackService.EXTRA_TRACK_ID, 55L)
            putLong(PlaybackService.EXTRA_DATE_MODIFIED_SEC, 123L)
            putString(PlaybackService.EXTRA_CONTENT_URI, "content://media/external/audio/media/55")
        }
        val metadata = MediaMetadata.Builder()
            .setArtworkUri(Uri.fromFile(coverFile))
            .setExtras(extras)
            .build()

        val loaded = loader.loadBitmapFromMetadata(metadata).get()
        assertFalse(loaded.isRecycled)
        assertTrue(maxOf(loaded.width, loaded.height) <= NotificationArtworkBitmapLoader.TARGET_ART_PX)
        // Corner pixel must remain completely sharp & opaque (alpha = 255) — NO edge softness in notification
        val cornerPx = loaded.getPixel(0, 0)
        assertEquals(255, Color.alpha(cornerPx))
        assertEquals(Color.green(cornerPx) > 150, true)

        // Missing file falls back cleanly to default vinyl
        coverFile.delete()
        val fallbackMeta = MediaMetadata.Builder()
            .setArtworkUri(Uri.fromFile(coverFile))
            .build()
        val fallbackLoaded = loader.loadBitmapFromMetadata(fallbackMeta).get()
        assertEquals(DefaultVinylArtwork.DEFAULT_NOTIFICATION_PX, fallbackLoaded.width)
        loader.release()
    }

    @Test
    fun `edit info dialog renders dark and light live previews, LTR softness slider, and remove cover action`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val coverDir = TrackCoverStorage.coverDirectory(context).apply { mkdirs() }
        val coverFile = File(coverDir, "cover_dialog_test.jpg")
        val bmp = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.MAGENTA) }
        FileOutputStream(coverFile).use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        bmp.recycle()

        var savedRemoveCover: Boolean? = null
        var savedEdgeSoftness: Float? = null

        composeRule.setContent {
            VPlayerTheme(
                darkTheme = true,
                layoutDirection = LayoutDirection.Rtl,
                languageTag = "ar",
            ) {
                EditTrackInfoDialog(
                    currentDisplayTitle = "Track With Cover",
                    originalTitle = "Track With Cover",
                    currentFontKey = null,
                    currentCoverPath = coverFile.absolutePath,
                    currentEdgeSoftness = 0.25f,
                    onSaveWithCover = { _, _, _, _, removeCover, edgeSoftness ->
                        savedRemoveCover = removeCover
                        savedEdgeSoftness = edgeSoftness
                    },
                    onReset = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("edit_info_pick_cover_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("edit_info_remove_cover_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("edit_info_cover_preview_dark").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("edit_info_cover_preview_light").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("edit_info_edge_softness_slider").performScrollTo().assertIsEnabled()

        // Adjust edge softness slider via accessibility action and verify saved value updates
        composeRule.onNodeWithTag("edit_info_edge_softness_slider").performSemanticsAction(
            SemanticsActions.SetProgress,
        ) { action ->
            action.invoke(0.8f)
        }
        composeRule.onNodeWithTag("edit_info_save_button").performClick()
        composeRule.runOnIdle {
            assertEquals(false, savedRemoveCover)
            assertEquals(0.8f, savedEdgeSoftness ?: -1f, 0.02f)
        }

        // Remove cover clears draft and disables slider
        composeRule.onNodeWithTag("edit_info_remove_cover_button").performScrollTo().performClick()
        composeRule.onNodeWithTag("edit_info_edge_softness_slider").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("edit_info_save_button").performClick()
        composeRule.runOnIdle {
            assertEquals(true, savedRemoveCover)
            assertNull(savedEdgeSoftness)
        }
    }

    @Test
    fun `now playing renders custom cover with edge softness in both dark and light themes`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val coverDir = TrackCoverStorage.coverDirectory(context).apply { mkdirs() }
        val coverFile = File(coverDir, "cover_np_test.jpg")
        val bmp = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.CYAN) }
        FileOutputStream(coverFile).use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        bmp.recycle()

        val track = MediaTrack(
            id = 303L,
            title = "Feathered Cover Song",
            artist = "Artist",
            album = "Album",
            folderName = "Music",
            folderPath = "/Music",
            durationMs = 150_000L,
            sizeBytes = 2048L,
            mimeType = "audio/mpeg",
            dateAddedSec = 100L,
            contentUri = "content://media/external/audio/media/303",
            albumArtUri = Uri.fromFile(coverFile).toString(),
            coverPath = coverFile.absolutePath,
            edgeSoftness = 0.85f,
        )

        var isDarkTheme by androidx.compose.runtime.mutableStateOf(true)
        composeRule.setContent {
            VPlayerTheme(
                darkTheme = isDarkTheme,
                layoutDirection = LayoutDirection.Rtl,
                languageTag = "ar",
            ) {
                NowPlayingScreen(
                    uiState = PlayerScreenUiState(
                        playerState = PlayerUiState(
                            currentTrack = track,
                            queue = listOf(track),
                            isPlaying = true,
                            durationMs = 150_000L,
                        ),
                    ),
                    onDismiss = {},
                    onSeekTo = {},
                    onSeekForward15s = {},
                    onSeekBackward15s = {},
                    onTogglePlayPause = {},
                    onSkipNext = {},
                    onSkipPrevious = {},
                    onToggleShuffle = {},
                    onCycleRepeat = {},
                    onSelectSpeed = {},
                    onToggleHalftone = {},
                    onToggleFavorite = {},
                    onShareTrack = {},
                    onToggleEqEnabled = {},
                    onSelectEqPreset = {},
                    onSetEqBandLevel = { _, _ -> },
                    onSetBassBoost = {},
                    onStartSleepTimer = {},
                    onCancelSleepTimer = {},
                    onPlayQueueIndex = {},
                    onMoveQueueItem = { _, _ -> },
                    onRemoveQueueItem = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("np_album_art").assertIsDisplayed()
        composeRule.onNodeWithTag("np_track_title").assertIsDisplayed()

        // Switch live to Light theme and re-verify
        composeRule.runOnIdle { isDarkTheme = false }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("np_album_art").assertIsDisplayed()
        composeRule.onNodeWithTag("np_track_title").assertIsDisplayed()
    }
}
