package com.example

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.LayoutDirection
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.designsystem.theme.VPlayerTheme
import com.vplayer.core.player.model.PlayerUiState
import com.vplayer.feature.library.LibraryScreen
import com.vplayer.feature.library.LibraryTab
import com.vplayer.feature.library.LibraryUiState
import com.vplayer.feature.library.MiniPlayerBar
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w360dp-h800dp-xhdpi")
class LibraryMultiSelectAndMiniPlayerTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun track(id: Long, title: String, durationMs: Long = 276_000L) = MediaTrack(
        id = id,
        title = title,
        artist = "فنان $id",
        album = "ألبوم",
        folderName = "Music",
        folderPath = "/storage/emulated/0/Music",
        durationMs = durationMs,
        sizeBytes = 3_500_000L,
        mimeType = "audio/mpeg",
        dateAddedSec = id,
        contentUri = "content://media/external/audio/media/$id",
        albumArtUri = null,
    )

    @Test
    fun `mini player time toggles between remaining and total duration without opening player`() {
        val sample = track(1L, "أغنية", durationMs = 276_000L) // 04:36
        var openPlayerClicks = 0
        var toggleCalls = 0

        composeRule.setContent {
            var showTotal by remember { mutableStateOf(false) }
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl, languageTag = "ar") {
                MiniPlayerBar(
                    playerState = PlayerUiState(
                        currentTrack = sample,
                        isPlaying = true,
                        positionMs = 0L,
                        durationMs = 276_000L,
                    ),
                    showTotalDuration = showTotal,
                    onToggleTimeDisplay = {
                        toggleCalls++
                        showTotal = !showTotal
                    },
                    onTogglePlayPause = {},
                    onSkipNext = {},
                    onOpenFullPlayer = { openPlayerClicks++ },
                )
            }
        }

        composeRule.onNodeWithTag("mini_player_time", useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule.onNodeWithText("-04:36", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("mini_player_time").performClick()

        assertEquals(1, toggleCalls)
        assertEquals(0, openPlayerClicks)

        // Verify total format "04:36" vs remaining "-04:36"
        composeRule.onNodeWithText("04:36", useUnmergedTree = true).assertIsDisplayed()

        composeRule.onNodeWithTag("mini_player_time").performClick()
        assertEquals(2, toggleCalls)
        assertEquals(0, openPlayerClicks)
        composeRule.onNodeWithText("-04:36", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun `library removes 3-dot button and long press enables multi-select menu`() {
        val t1 = track(1L, "أول أغنية")
        val t2 = track(2L, "تاني أغنية")
        val sharedIds = mutableListOf<Long>()

        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl, languageTag = "ar") {
                LibraryScreen(
                    uiState = LibraryUiState.Content(
                        selectedTab = LibraryTab.TRACKS,
                        tracks = listOf(t1, t2),
                    ),
                    playerState = PlayerUiState(),
                    snackbarHostState = remember { SnackbarHostState() },
                    onRequestPermission = {},
                    onRefresh = {},
                    onSelectTab = {},
                    onSearchQueryChange = {},
                    onSelectSort = {},
                    onPlayTrack = { _, _ -> },
                    onOpenFolder = {},
                    onCloseFolder = {},
                    onCreatePlaylist = {},
                    onAddTrackToPlaylist = { _, _ -> },
                    onDeletePlaylist = {},
                    onShareTrack = {},
                    onShareTracks = { tracks -> sharedIds.addAll(tracks.map { it.id }) },
                    onSetRingtone = {},
                    onDeleteTrack = {},
                    onTogglePlayPause = {},
                    onSkipNext = {},
                    onOpenFullPlayer = {},
                )
            }
        }

        // No 3-dot menu button anywhere on track rows
        composeRule.onNodeWithTag("track_more_1").assertDoesNotExist()
        composeRule.onNodeWithTag("track_more_2").assertDoesNotExist()

        // Long press track 1 -> selects it, shows selection bar, opens actions menu
        composeRule.onNodeWithTag("track_row_1").performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("action_share").assertIsDisplayed()
        composeRule.onNodeWithTag("library_selection_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("track_select_badge_1", useUnmergedTree = true).assertIsDisplayed()

        // Dismiss the menu sheet via scrim tap; selection mode remains active so user can tap track 2
        composeRule.onNode(isDialog()).performTouchInput {
            click(Offset(centerX, 16f))
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("library_selection_bar").assertIsDisplayed()

        composeRule.onNodeWithTag("track_row_2").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("track_select_badge_2", useUnmergedTree = true).assertIsDisplayed()

        // Open menu from selection bar and execute batch share
        composeRule.onNodeWithTag("selection_actions_button").performClick()
        composeRule.waitForIdle()
        // For multi-select (>1), info and ringtone must be hidden
        composeRule.onNodeWithTag("action_info").assertDoesNotExist()
        composeRule.onNodeWithTag("action_ringtone").assertDoesNotExist()
        composeRule.onNodeWithTag("action_share").performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(1L, 2L), sharedIds)
        composeRule.onNodeWithTag("library_selection_bar").assertDoesNotExist()
    }
}
