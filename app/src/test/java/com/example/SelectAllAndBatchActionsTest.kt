package com.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.designsystem.theme.VPlayerTheme
import com.vplayer.feature.library.HiddenFilesScreen
import com.vplayer.feature.library.PlaylistAddTracksDialog
import com.vplayer.feature.library.RecentlyDeletedScreen
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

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
}
