package com.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.LayoutDirection
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.designsystem.theme.VPlayerTheme
import com.vplayer.core.player.engine.AppLanguage
import com.vplayer.core.player.engine.AppPreferences
import com.vplayer.core.player.model.PlayerUiState
import com.vplayer.core.player.widget.WidgetColdStartResolver
import com.vplayer.core.player.widget.WidgetPlaybackSnapshot
import com.vplayer.feature.library.SeekIntervalDialogCard
import com.vplayer.feature.library.SettingsScreen
import com.vplayer.feature.player.NowPlayingScreen
import com.vplayer.feature.player.PlayerScreenUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

import androidx.compose.ui.platform.LocalContext
import com.vplayer.core.designsystem.R as DsR

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w360dp-h800dp-xhdpi")
class PlayerBehaviorAndSeekIntervalTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleTrack(
        id: Long = 1L,
        album: String = "Download",
        folderName: String = "Download",
        durationMs: Long = 240_000L,
    ) = MediaTrack(
        id = id,
        title = "Evening Melody",
        artist = "Test Artist",
        album = album,
        folderName = folderName,
        folderPath = "/storage/emulated/0/Download",
        durationMs = durationMs,
        sizeBytes = 4_200_000L,
        mimeType = "audio/mpeg",
        dateAddedSec = id,
        contentUri = "content://media/external/audio/media/$id",
        albumArtUri = null,
    )

    @Test
    fun `seek interval parser and clamp enforce 1 to 600 seconds`() {
        assertEquals(1, AppPreferences.parseSeekIntervalSeconds("1"))
        assertEquals(15, AppPreferences.parseSeekIntervalSeconds("15"))
        assertEquals(45, AppPreferences.parseSeekIntervalSeconds(" 45 "))
        assertEquals(600, AppPreferences.parseSeekIntervalSeconds("600"))

        assertNull(AppPreferences.parseSeekIntervalSeconds("0"))
        assertNull(AppPreferences.parseSeekIntervalSeconds("-5"))
        assertNull(AppPreferences.parseSeekIntervalSeconds("601"))
        assertNull(AppPreferences.parseSeekIntervalSeconds("abc"))
        assertNull(AppPreferences.parseSeekIntervalSeconds(""))

        assertEquals(1, AppPreferences.clampSeekIntervalSeconds(-10))
        assertEquals(600, AppPreferences.clampSeekIntervalSeconds(999))
    }

    @Test
    fun `widget cold start resolver handles custom seek back and forward with clamping`() {
        val track = sampleTrack(id = 7L, durationMs = 100_000L)
        val snapshot = WidgetPlaybackSnapshot(
            trackId = track.id,
            title = track.title,
            contentUri = track.contentUri,
            durationMs = track.durationMs,
            seekIntervalSeconds = 45,
        )

        val forwardPlan = WidgetColdStartResolver.resolvePlan(
            action = WidgetColdStartResolver.ACTION_SEEK_FORWARD,
            snapshot = snapshot,
            dbQueue = listOf(track),
            savedPositionForCurrentMs = 30_000L,
        )
        assertNotNull(forwardPlan)
        assertEquals(0, forwardPlan!!.targetIndex)
        assertEquals(75_000L, forwardPlan.startPositionMs)

        val forwardClamped = WidgetColdStartResolver.resolvePlan(
            action = WidgetColdStartResolver.ACTION_SEEK_FORWARD,
            snapshot = snapshot,
            dbQueue = listOf(track),
            savedPositionForCurrentMs = 80_000L,
        )
        assertEquals(100_000L, forwardClamped!!.startPositionMs)

        val backClamped = WidgetColdStartResolver.resolvePlan(
            action = WidgetColdStartResolver.ACTION_SEEK_BACK,
            snapshot = snapshot,
            dbQueue = listOf(track),
            savedPositionForCurrentMs = 20_000L,
        )
        assertEquals(0L, backClamped!!.startPositionMs)
    }

    @Test
    fun `now playing hides folder and source name and displays dynamic seek labels`() {
        val track = sampleTrack(album = "Download", folderName = "Download")
        var expectedBack = ""
        var expectedForward = ""
        var expectedHeader = ""
        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl, languageTag = "ar") {
                val localizedCtx = LocalContext.current
                expectedHeader = localizedCtx.getString(DsR.string.np_header_title)
                expectedBack = localizedCtx.getString(DsR.string.player_seek_back_label_fmt, 45)
                expectedForward = localizedCtx.getString(DsR.string.player_seek_forward_label_fmt, 45)
                NowPlayingScreen(
                    uiState = PlayerScreenUiState(
                        playerState = PlayerUiState(
                            currentTrack = track,
                            isPlaying = true,
                            positionMs = 30_000L,
                            durationMs = 240_000L,
                            seekIntervalSeconds = 45,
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

        // Top bar title is "يعمل الآن", never folder/album "Download"
        composeRule.onNodeWithTag("np_header_title").assertTextEquals(expectedHeader)
        assertTrue(composeRule.onAllNodesWithText("Download", substring = true).fetchSemanticsNodes().isEmpty())
        // Source label "محلي" is no longer displayed in player metadata line
        assertTrue(composeRule.onAllNodesWithText("محلي", substring = true).fetchSemanticsNodes().isEmpty())

        // Dynamic seek pills reflect configured 45s interval (localized digits in Arabic locale)
        composeRule.onNode(hasText(expectedBack), useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNode(hasText(expectedForward), useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun `settings screen shows seek interval row with localized badge`() {
        var expectedBadge = ""
        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl, languageTag = "ar") {
                expectedBadge = LocalContext.current.resources.getQuantityString(
                    DsR.plurals.seconds_count,
                    30,
                    30,
                )
                SettingsScreen(
                    appPreferences = AppPreferences(
                        isRtl = true,
                        language = AppLanguage.ARABIC,
                        seekIntervalSeconds = 30,
                    ),
                    onSelectLayoutDirection = {},
                    onSelectLanguage = {},
                    onUpdateSeekInterval = {},
                    onDismiss = {},
                )
            }
        }

        composeRule.onNodeWithTag("settings_playback_row").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_seek_interval_row").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_seek_interval_row_badge", useUnmergedTree = true)
            .assertTextEquals(expectedBadge)
    }

    @Test
    fun `seek interval dialog validates range and saves valid value`() {
        var savedSeconds: Int? = null
        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl, languageTag = "ar") {
                SeekIntervalDialogCard(
                    initialSeconds = 15,
                    onDismiss = {},
                    onSave = { savedSeconds = it },
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_seek_interval_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_seek_interval_input").assertIsDisplayed()

        // Invalid: 0
        composeRule.onNodeWithTag("settings_seek_interval_input").performTextReplacement("0")
        composeRule.onNodeWithTag("settings_seek_interval_error").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_seek_interval_save_button").assertIsNotEnabled()

        // Invalid: 601
        composeRule.onNodeWithTag("settings_seek_interval_input").performTextReplacement("601")
        composeRule.onNodeWithTag("settings_seek_interval_error").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_seek_interval_save_button").assertIsNotEnabled()

        // Valid: 90
        composeRule.onNodeWithTag("settings_seek_interval_input").performTextReplacement("90")
        composeRule.onNodeWithTag("settings_seek_interval_save_button").assertIsEnabled()
        composeRule.onNodeWithTag("settings_seek_interval_save_button").performClick()

        assertEquals(90, savedSeconds)
    }
}
