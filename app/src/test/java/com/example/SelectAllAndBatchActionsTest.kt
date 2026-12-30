package com.example

import android.content.Context
import android.content.res.Configuration
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.test.core.app.ApplicationProvider
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.data.video.TrashedVideoItem
import com.vplayer.core.data.video.VideoItem
import com.vplayer.core.data.video.VideoPlaybackStore
import com.vplayer.core.designsystem.R as DsR
import com.vplayer.core.designsystem.theme.VPlayerTheme
import com.vplayer.core.player.engine.AppLanguage
import com.vplayer.core.player.engine.AppPreferences
import com.vplayer.feature.library.HiddenFilesScreen
import com.vplayer.feature.library.PlaylistAddTracksDialog
import com.vplayer.feature.library.RecentlyDeletedScreen
import com.vplayer.feature.library.SettingsScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w360dp-h800dp-xhdpi")
class SelectAllAndBatchActionsTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun sampleTrack(id: Long, title: String = "Track $id") = MediaTrack(
        id = id,
        title = title,
        artist = "Artist $id",
        album = "Album",
        folderName = "Music",
        folderPath = "/storage/emulated/0/Music",
        durationMs = 180_000L,
        sizeBytes = 3_000_000L,
        mimeType = "audio/mpeg",
        dateAddedSec = id,
        contentUri = "content://media/external/audio/media/$id",
        albumArtUri = null,
    )

    @Test
    fun recentlyDeleted_selectAll_triggersBatchRestoreAndDelete() {
        val tracks = listOf(sampleTrack(1), sampleTrack(2), sampleTrack(3))
        var restoredIds: List<Long> = emptyList()
        var deletedIds: List<Long> = emptyList()

        composeTestRule.setContent {
            VPlayerTheme {
                RecentlyDeletedScreen(
                    trashedTracks = tracks,
                    onRestoreTrack = {},
                    onRestoreTracks = { restoredIds = it.map { t -> t.id } },
                    onPermanentDeleteTrack = {},
                    onPermanentDeleteTracks = { deletedIds = it.map { t -> t.id } },
                    onDismiss = {},
                )
            }
        }

        composeTestRule.onNodeWithTag("recently_deleted_select_all_button").assertIsDisplayed().performClick()
        composeTestRule.onNodeWithTag("recently_deleted_selection_bar").assertIsDisplayed()
        composeTestRule.onNodeWithTag("recently_deleted_batch_restore_button").performClick()
        assertEquals(listOf(1L, 2L, 3L), restoredIds)

        composeTestRule.onNodeWithTag("recently_deleted_select_all_button").performClick()
        composeTestRule.onNodeWithTag("recently_deleted_batch_delete_button").performClick()
        assertEquals(listOf(1L, 2L, 3L), deletedIds)
    }

    @Test
    fun hiddenFiles_selectAll_triggersBatchUnhide() {
        val tracks = listOf(sampleTrack(10), sampleTrack(20))
        var unhiddenIds: List<Long> = emptyList()

        composeTestRule.setContent {
            VPlayerTheme {
                HiddenFilesScreen(
                    hiddenTracks = tracks,
                    onUnhideTrack = {},
                    onUnhideTracks = { unhiddenIds = it.map { t -> t.id } },
                    onDismiss = {},
                )
            }
        }

        composeTestRule.onNodeWithTag("hidden_files_select_all_button").assertIsDisplayed().performClick()
        composeTestRule.onNodeWithTag("hidden_files_selection_bar").assertIsDisplayed()
        composeTestRule.onNodeWithTag("hidden_files_batch_unhide_button").performClick()
        assertEquals(listOf(10L, 20L), unhiddenIds)
    }

    @Test
    fun playlistAddTracksDialog_selectAll_selectsOnlyNewTracks() {
        val tracks = listOf(sampleTrack(1), sampleTrack(2), sampleTrack(3))
        var addedIds: List<Long> = emptyList()

        composeTestRule.setContent {
            VPlayerTheme {
                PlaylistAddTracksDialog(
                    playlistName = "Favorites",
                    libraryTracks = tracks,
                    existingTrackIds = setOf(2L),
                    onConfirmAdd = { addedIds = it.map { t -> t.id } },
                    onDismiss = {},
                )
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("playlist_add_select_all_button").assertIsDisplayed().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("playlist_add_tracks_confirm").assertIsEnabled().performClick()
        composeTestRule.waitForIdle()
        assertEquals(listOf(1L, 3L), addedIds)
    }

    private fun sampleTrashedVideo(id: Long) = TrashedVideoItem(
        video = VideoItem(
            id = id,
            title = "Video $id",
            displayName = "video_$id.mp4",
            contentUri = "content://media/external/video/media/$id",
            folderName = "Movies",
            folderPath = "Movies",
            durationMs = 60_000L,
            sizeBytes = 10_000_000L,
            mimeType = "video/mp4",
            dateAddedSec = id,
            dateModifiedSec = id,
        ),
        trashedAtMs = 1_700_000_000_000L,
        expiresAtMs = 1_702_592_000_000L,
    )

    @Test
    fun recentlyDeleted_videoSelectAllAndDeselectAll_handlesOffscreenItemsAndBatchActions() {
        val videos = (1L..15L).map { sampleTrashedVideo(it) }
        val expectedKeys = videos.map { it.video.stableKey }
        var restoredKeys: List<String> = emptyList()
        var deletedKeys: List<String> = emptyList()

        composeTestRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Ltr, languageTag = "en") {
                RecentlyDeletedScreen(
                    trashedTracks = emptyList(),
                    trashedVideos = videos,
                    onRestoreTrack = {},
                    onPermanentDeleteTrack = {},
                    onRestoreVideos = { restoredKeys = it.map { v -> v.video.stableKey } },
                    onPermanentDeleteVideos = { deletedKeys = it.map { v -> v.video.stableKey } },
                    onDismiss = {},
                )
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("trash_tab_video").assertIsDisplayed().performClick()
        composeTestRule.waitForIdle()

        // Top-bar select all selects every video including off-screen rows (1..15)
        composeTestRule.onNodeWithTag("recently_deleted_select_all_button").assertIsDisplayed().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("recently_deleted_video_selection_bar").assertIsDisplayed()
        composeTestRule.onNodeWithTag("recently_deleted_video_selected_count")
            .assertIsDisplayed()
            .assertTextEquals("Selected: 15 videos")
        composeTestRule.onNodeWithTag("recently_deleted_video_selection_toggle_all_button")
            .assertIsDisplayed()
        composeTestRule.onNodeWithText("Deselect all").assertIsDisplayed()

        // Deselect all clears selection mode
        composeTestRule.onNodeWithTag("recently_deleted_video_selection_toggle_all_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("recently_deleted_video_selection_bar").assertDoesNotExist()

        // Re-select all and run batch delete -> receives all 15 videos and keeps selection bar until removed
        composeTestRule.onNodeWithTag("recently_deleted_select_all_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("recently_deleted_video_batch_delete_button").performClick()
        composeTestRule.waitForIdle()
        assertEquals(expectedKeys, deletedKeys)
        composeTestRule.onNodeWithTag("recently_deleted_video_selection_bar").assertIsDisplayed()

        // Run batch restore -> receives all 15 videos
        composeTestRule.onNodeWithTag("recently_deleted_video_batch_restore_button").performClick()
        composeTestRule.waitForIdle()
        assertEquals(expectedKeys, restoredKeys)
    }

    @Test
    fun recentlyDeleted_videoSelection_usesArabicPlurals() {
        val videos = listOf(sampleTrashedVideo(1), sampleTrashedVideo(2))
        composeTestRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl, languageTag = "ar") {
                RecentlyDeletedScreen(
                    trashedTracks = emptyList(),
                    trashedVideos = videos,
                    onRestoreTrack = {},
                    onPermanentDeleteTrack = {},
                    onDismiss = {},
                )
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("trash_tab_video").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("recently_deleted_select_all_button").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("recently_deleted_video_selected_count")
            .assertIsDisplayed()
            .assertTextEquals("محدد: فيديوهان")
        composeTestRule.onNodeWithText("إلغاء الكل").assertIsDisplayed()
    }

    @Test
    fun settingsHub_recentlyDeletedBadge_reflectsCombinedAudioAndVideoCountAndUpdatesImmediately() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("test_trash_badge_${System.nanoTime()}", Context.MODE_PRIVATE)
        val videoStore = VideoPlaybackStore(prefs)
        var audioTrashedCount by mutableIntStateOf(2)

        composeTestRule.setContent {
            val trashedVideos by videoStore.trashedVideos.collectAsState()
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Ltr, languageTag = "en") {
                SettingsScreen(
                    appPreferences = AppPreferences(isRtl = false, language = AppLanguage.ENGLISH),
                    trashedTracksCount = audioTrashedCount + trashedVideos.size,
                    onSelectLayoutDirection = {},
                    onSelectLanguage = {},
                    onDismiss = {},
                )
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("settings_recently_deleted_row_badge", useUnmergedTree = true)
            .assertIsDisplayed()
        composeTestRule.onNode(
            hasText("2"),
            useUnmergedTree = true,
        ).assertIsDisplayed()

        // Delete 3 videos -> combined badge updates immediately to 5
        composeTestRule.runOnIdle {
            videoStore.markVideosTrashed((1L..3L).map { sampleTrashedVideo(it).video })
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("5", useUnmergedTree = true).assertIsDisplayed()

        // Restore 1 video and delete 1 audio -> combined badge updates immediately to 3
        composeTestRule.runOnIdle {
            videoStore.removeTrashedVideosByKeys(listOf(sampleTrashedVideo(1).video.stableKey))
            audioTrashedCount = 1
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("3", useUnmergedTree = true).assertIsDisplayed()

        // Clear remaining items -> badge disappears
        composeTestRule.runOnIdle {
            videoStore.removeTrashedVideosByKeys(listOf(sampleTrashedVideo(2).video.stableKey, sampleTrashedVideo(3).video.stableKey))
            audioTrashedCount = 0
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("settings_recently_deleted_row_badge", useUnmergedTree = true)
            .assertDoesNotExist()
    }

    @Test
    fun trashPlurals_arabicAndEnglish_resolveExpectedForms() {
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        val arConfig = Configuration(baseContext.resources.configuration).apply {
            setLocale(Locale.forLanguageTag("ar"))
        }
        val enConfig = Configuration(baseContext.resources.configuration).apply {
            setLocale(Locale.forLanguageTag("en"))
        }
        val arRes = baseContext.createConfigurationContext(arConfig).resources
        val enRes = baseContext.createConfigurationContext(enConfig).resources

        assertEquals("محدد: فيديو واحد", arRes.getQuantityString(DsR.plurals.trash_selected_videos_count, 1, 1))
        assertEquals("محدد: فيديوهان", arRes.getQuantityString(DsR.plurals.trash_selected_videos_count, 2, 2))
        assertEquals("محدد: ٥ فيديوهات", arRes.getQuantityString(DsR.plurals.trash_selected_videos_count, 5, 5))
        assertEquals("محدد: ١١ فيديو", arRes.getQuantityString(DsR.plurals.trash_selected_videos_count, 11, 11))
        assertEquals("حذف ٤ فيديوهات نهائياً؟", arRes.getQuantityString(DsR.plurals.confirm_delete_videos_title, 4, 4))
        assertTrue(arRes.getQuantityString(DsR.plurals.confirm_delete_videos_permanent_msg, 12, 12).contains("١٢"))
        assertEquals("تمت استعادة فيديوهين من المحذوفة مؤخراً", arRes.getQuantityString(DsR.plurals.videos_restored_count, 2, 2))
        assertEquals("تم حذف ٣ فيديوهات نهائياً", arRes.getQuantityString(DsR.plurals.videos_deleted_forever_count, 3, 3))
        assertEquals("المحذوفة مؤخراً: ملفان محذوفان", arRes.getQuantityString(DsR.plurals.trash_deleted_files_badge_cd, 2, 2))

        assertEquals("Selected: 1 video", enRes.getQuantityString(DsR.plurals.trash_selected_videos_count, 1, 1))
        assertEquals("Selected: 5 videos", enRes.getQuantityString(DsR.plurals.trash_selected_videos_count, 5, 5))
        assertEquals("Delete 3 videos?", enRes.getQuantityString(DsR.plurals.confirm_delete_videos_title, 3, 3))
        assertTrue(enRes.getQuantityString(DsR.plurals.confirm_delete_videos_permanent_msg, 3, 3).contains("3 videos"))
        assertEquals("Restored 2 videos from Recently Deleted", enRes.getQuantityString(DsR.plurals.videos_restored_count, 2, 2))
        assertEquals("Permanently deleted 1 video", enRes.getQuantityString(DsR.plurals.videos_deleted_forever_count, 1, 1))
        assertEquals("Recently deleted: 1 file", enRes.getQuantityString(DsR.plurals.trash_deleted_files_badge_cd, 1, 1))
        assertEquals("Recently deleted: 4 files", enRes.getQuantityString(DsR.plurals.trash_deleted_files_badge_cd, 4, 4))
    }

    @Test
    @Config(sdk = [36], qualifiers = "w320dp-h700dp-xhdpi")
    fun recentlyDeleted_narrowPhone_englishLtr_compactLayoutAndTouchTargets() {
        val tracks = listOf(sampleTrack(1), sampleTrack(2))
        val videos = listOf(sampleTrashedVideo(1), sampleTrashedVideo(2), sampleTrashedVideo(3))

        composeTestRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Ltr, languageTag = "en") {
                RecentlyDeletedScreen(
                    trashedTracks = tracks,
                    trashedVideos = videos,
                    onRestoreTrack = {},
                    onPermanentDeleteTrack = {},
                    onDismiss = {},
                )
            }
        }

        composeTestRule.waitForIdle()
        // Top bar shows back, title, and total combined count (2 + 3 = 5)
        composeTestRule.onNodeWithTag("recently_deleted_top_bar").assertIsDisplayed()
        composeTestRule.onNodeWithTag("recently_deleted_back_button").assertHeightIsAtLeast(48.dp)
        composeTestRule.onNodeWithTag("recently_deleted_total_count")
            .assertIsDisplayed()
            .assertTextEquals("5")
        // Segmented tabs have >= 48dp touch target
        composeTestRule.onNodeWithTag("trash_tab_audio").assertHeightIsAtLeast(48.dp)
        composeTestRule.onNodeWithTag("trash_tab_video").assertHeightIsAtLeast(48.dp)
        // Row buttons have >= 48dp touch target
        composeTestRule.onNodeWithTag("trash_restore_1").assertHeightIsAtLeast(48.dp)
        composeTestRule.onNodeWithTag("trash_delete_1").assertHeightIsAtLeast(48.dp)

        // Enter Video selection mode -> slim bottom bar with 3 icon+label actions fits within 320dp
        composeTestRule.onNodeWithTag("trash_tab_video").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("recently_deleted_select_all_button").performClick()
        composeTestRule.waitForIdle()

        val barBounds = composeTestRule.onNodeWithTag("recently_deleted_video_selection_bar").getUnclippedBoundsInRoot()
        val selectBounds = composeTestRule.onNodeWithTag("recently_deleted_video_selection_toggle_all_button").getUnclippedBoundsInRoot()
        val restoreBounds = composeTestRule.onNodeWithTag("recently_deleted_video_batch_restore_button").getUnclippedBoundsInRoot()
        val deleteBounds = composeTestRule.onNodeWithTag("recently_deleted_video_batch_delete_button").getUnclippedBoundsInRoot()

        assertTrue("Bottom bar should be slim (<= 60dp), was ${barBounds.height}", barBounds.height <= 60.dp)
        assertTrue("Select all touch height >= 48dp, was ${selectBounds.height}", selectBounds.height >= 48.dp)
        assertTrue("Restore touch height >= 48dp, was ${restoreBounds.height}", restoreBounds.height >= 48.dp)
        assertTrue("Delete touch height >= 48dp, was ${deleteBounds.height}", deleteBounds.height >= 48.dp)
        assertTrue("Actions must not overlap horizontally", selectBounds.right <= restoreBounds.left && restoreBounds.right <= deleteBounds.left)
        assertTrue("Bottom bar actions must fit within 320dp width", deleteBounds.right <= 320.dp && selectBounds.left >= 0.dp)
        assertTrue("Select button must have sensible width", selectBounds.width >= 90.dp)
    }

    @Test
    @Config(sdk = [36], qualifiers = "w320dp-h700dp-xhdpi")
    fun recentlyDeleted_narrowPhone_arabicRtl_compactLayoutAndNoOverlap() {
        val tracks = listOf(sampleTrack(1))
        val videos = listOf(sampleTrashedVideo(1), sampleTrashedVideo(2))

        composeTestRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl, languageTag = "ar") {
                RecentlyDeletedScreen(
                    trashedTracks = tracks,
                    trashedVideos = videos,
                    onRestoreTrack = {},
                    onPermanentDeleteTrack = {},
                    onDismiss = {},
                )
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("recently_deleted_total_count")
            .assertIsDisplayed()
            .assertTextEquals("3")

        composeTestRule.onNodeWithTag("trash_tab_video").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("recently_deleted_select_all_button").performClick()
        composeTestRule.waitForIdle()

        val barBounds = composeTestRule.onNodeWithTag("recently_deleted_video_selection_bar").getUnclippedBoundsInRoot()
        val selectBounds = composeTestRule.onNodeWithTag("recently_deleted_video_selection_toggle_all_button").getUnclippedBoundsInRoot()
        val restoreBounds = composeTestRule.onNodeWithTag("recently_deleted_video_batch_restore_button").getUnclippedBoundsInRoot()
        val deleteBounds = composeTestRule.onNodeWithTag("recently_deleted_video_batch_delete_button").getUnclippedBoundsInRoot()

        assertTrue("Bottom bar should be slim (<= 60dp), was ${barBounds.height}", barBounds.height <= 60.dp)
        assertTrue("Select all touch height >= 48dp, was ${selectBounds.height}", selectBounds.height >= 48.dp)
        assertTrue("Restore touch height >= 48dp, was ${restoreBounds.height}", restoreBounds.height >= 48.dp)
        assertTrue("Delete touch height >= 48dp, was ${deleteBounds.height}", deleteBounds.height >= 48.dp)
        // In RTL, Select all is on the right, Restore in the middle, Delete on the left.
        assertTrue("RTL actions must not overlap horizontally", deleteBounds.right <= restoreBounds.left && restoreBounds.right <= selectBounds.left)
        assertTrue("RTL bottom bar actions must fit within 320dp width", selectBounds.right <= 320.dp && deleteBounds.left >= 0.dp)
        composeTestRule.onNodeWithTag("recently_deleted_video_selection_toggle_all_button").assertTextEquals("إلغاء الكل")
        composeTestRule.onNodeWithTag("recently_deleted_video_batch_restore_button").assertTextEquals("استرجاع")
        composeTestRule.onNodeWithTag("recently_deleted_video_batch_delete_button").assertTextEquals("حذف")
    }
}
