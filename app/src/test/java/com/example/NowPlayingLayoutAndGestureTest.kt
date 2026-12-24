package com.example

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.designsystem.theme.VPlayerTheme
import com.vplayer.core.player.model.PlayerUiState
import com.vplayer.feature.player.NowPlayingScreen
import com.vplayer.feature.player.PlayerScreenUiState
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w360dp-h800dp-xhdpi")
class NowPlayingLayoutAndGestureTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleTrack(id: Long = 1L) = MediaTrack(
        id = id,
        title = "Track $id Title",
        artist = "Artist $id",
        album = "Album",
        folderName = "Music",
        folderPath = "/storage/emulated/0/Music",
        durationMs = 210_000L,
        sizeBytes = 4_200_000L,
        mimeType = "audio/mpeg",
        dateAddedSec = id,
        contentUri = "content://media/external/audio/media/$id",
        albumArtUri = null,
    )

    private fun assertArtworkStrictlyInsideSlot() {
        val closeBounds = composeRule.onNodeWithTag("np_close_button").getUnclippedBoundsInRoot()
        val artBounds = composeRule.onNodeWithTag("np_album_art").getUnclippedBoundsInRoot()
        val titleBounds = composeRule.onNodeWithTag("np_track_title").getUnclippedBoundsInRoot()
        val pullAreaBounds = composeRule.onNodeWithTag("np_pull_down_area").getUnclippedBoundsInRoot()

        assertTrue(
            "Album art top (${artBounds.top}) must be below close button bottom (${closeBounds.bottom})",
            artBounds.top >= closeBounds.bottom - 1.dp,
        )
        assertTrue(
            "Album art bottom (${artBounds.bottom}) must be above track title top (${titleBounds.top})",
            artBounds.bottom <= titleBounds.top + 1.dp,
        )
        assertTrue(
            "Album art top (${artBounds.top}) must stay inside its bounded slot (${pullAreaBounds.top})",
            artBounds.top >= pullAreaBounds.top - 1.dp,
        )
        assertTrue(
            "Album art bottom (${artBounds.bottom}) must stay inside its bounded slot (${pullAreaBounds.bottom})",
            artBounds.bottom <= pullAreaBounds.bottom + 1.dp,
        )
    }

    @Test
    fun `first open places album art cleanly below header and above title with status bar padding`() {
        val track = sampleTrack()
        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Ltr, languageTag = "en") {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(top = 28.dp),
                ) {
                    NowPlayingScreen(
                        uiState = PlayerScreenUiState(
                            playerState = PlayerUiState(
                                currentTrack = track,
                                queue = listOf(track),
                                isPlaying = true,
                                durationMs = 210_000L,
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
        }

        composeRule.onNodeWithTag("np_close_button").assertIsDisplayed()
        composeRule.onNodeWithTag("np_album_art").assertIsDisplayed()
        composeRule.onNodeWithTag("np_track_title").assertIsDisplayed()
        assertArtworkStrictlyInsideSlot()
    }

    @Test
    fun `compact height screen shrinks artwork without overlapping header or controls`() {
        val track = sampleTrack(2L)
        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl, languageTag = "ar") {
                Box(
                    modifier = Modifier
                        .width(360.dp)
                        .height(640.dp)
                        .padding(top = 24.dp),
                ) {
                    NowPlayingScreen(
                        uiState = PlayerScreenUiState(
                            playerState = PlayerUiState(
                                currentTrack = track,
                                queue = listOf(track),
                                isPlaying = false,
                                durationMs = 180_000L,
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
        }

        assertArtworkStrictlyInsideSlot()
    }

    @Test
    fun `reopening from mini player notification and rapid toggles always resets drag offset and keeps art bounded`() {
        val track = sampleTrack(3L)
        var sessionId by mutableIntStateOf(1)
        var dismissed by mutableStateOf(false)

        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Ltr, languageTag = "en") {
                NowPlayingScreen(
                    uiState = PlayerScreenUiState(
                        playerState = PlayerUiState(
                            currentTrack = track,
                            queue = listOf(track),
                            isPlaying = true,
                            durationMs = 200_000L,
                        ),
                    ),
                    resetGestureKey = sessionId,
                    onDismiss = { dismissed = true },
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

        val initialHeaderTop = composeRule.onNodeWithTag("np_close_button").getUnclippedBoundsInRoot().top
        assertArtworkStrictlyInsideSlot()

        // Pull down far enough to trigger dismiss (simulating mini-player dismiss gesture)
        composeRule.onNodeWithTag("np_pull_down_area").performTouchInput {
            swipeDown(startY = centerY, endY = centerY + 600f, durationMillis = 120)
        }
        composeRule.waitForIdle()
        assertTrue("Pull-down gesture should trigger onDismiss", dismissed)

        // Rapid reopen (e.g. from notification or mini player) increments resetGestureKey
        dismissed = false
        sessionId++
        composeRule.waitForIdle()

        val reopenedHeaderTop = composeRule.onNodeWithTag("np_close_button").getUnclippedBoundsInRoot().top
        assertTrue(
            "Header top after reopen ($reopenedHeaderTop) must match initial top ($initialHeaderTop)",
            kotlin.math.abs(reopenedHeaderTop.value - initialHeaderTop.value) <= 1f,
        )
        assertArtworkStrictlyInsideSlot()
    }

    @Test
    fun `tapping left or right of track title never changes track or falls through to library underneath`() {
        val track = sampleTrack(4L)
        var underlyingClicks = 0
        var nextClicks = 0
        var prevClicks = 0

        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Ltr, languageTag = "en") {
                Box(modifier = Modifier.fillMaxSize()) {
                    // Simulate LibraryRoute sitting directly beneath the NowPlayingScreen overlay
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clickable { underlyingClicks++ },
                    )
                    NowPlayingScreen(
                        uiState = PlayerScreenUiState(
                            playerState = PlayerUiState(
                                currentTrack = track,
                                queue = listOf(track),
                                isPlaying = true,
                                durationMs = 200_000L,
                            ),
                        ),
                        onDismiss = {},
                        onSeekTo = {},
                        onSeekForward15s = {},
                        onSeekBackward15s = {},
                        onTogglePlayPause = {},
                        onSkipNext = { nextClicks++ },
                        onSkipPrevious = { prevClicks++ },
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
        }

        // Tap far left and far right of the track title, plus on the title itself
        composeRule.onNodeWithTag("np_track_title").performTouchInput {
            click(Offset(4f, centerY))
            click(Offset(width - 4f, centerY))
            click(center)
        }
        composeRule.onNodeWithTag("np_time_labels_row").performTouchInput {
            click(Offset(10f, centerY))
            click(Offset(width - 10f, centerY))
        }
        composeRule.waitForIdle()

        assertTrue("Expected zero underlying clicks, got $underlyingClicks", underlyingClicks == 0)
        assertTrue("Expected zero skipNext clicks, got $nextClicks", nextClicks == 0)
        assertTrue("Expected zero skipPrev clicks, got $prevClicks", prevClicks == 0)

        // Verify explicit Next and Previous buttons still work
        composeRule.onNodeWithTag("np_next_button").performClick()
        composeRule.onNodeWithTag("np_prev_button").performClick()
        assertTrue("Expected 1 next click, got $nextClicks", nextClicks == 1)
        assertTrue("Expected 1 prev click, got $prevClicks", prevClicks == 1)
    }

    @Test
    fun `tapping remaining time toggles between countdown and total duration without changing track or seeking`() {
        val track = sampleTrack(5L).copy(durationMs = 143_000L)
        var nextClicks = 0
        var prevClicks = 0
        var seekCalls = 0

        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl, languageTag = "ar") {
                NowPlayingScreen(
                    uiState = PlayerScreenUiState(
                        playerState = PlayerUiState(
                            currentTrack = track,
                            queue = listOf(track),
                            isPlaying = true,
                            positionMs = 60_000L, // 01:00 elapsed, 01:23 remaining, 02:23 total
                            durationMs = 143_000L,
                        ),
                    ),
                    onDismiss = {},
                    onSeekTo = { seekCalls++ },
                    onSeekForward15s = {},
                    onSeekBackward15s = {},
                    onTogglePlayPause = {},
                    onSkipNext = { nextClicks++ },
                    onSkipPrevious = { prevClicks++ },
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

        // Initially displays countdown (-01:23) and elapsed (01:00), not total (02:23)
        composeRule.onNodeWithText("01:00").assertIsDisplayed()
        composeRule.onNodeWithText("-01:23").assertIsDisplayed()
        composeRule.onNodeWithText("02:23").assertDoesNotExist()

        // Tap once -> switches to original total duration (02:23)
        composeRule.onNodeWithTag("np_remaining_time_toggle").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("02:23").assertIsDisplayed()
        composeRule.onNodeWithText("-01:23").assertDoesNotExist()

        // Tap again -> returns to remaining countdown (-01:23)
        composeRule.onNodeWithTag("np_remaining_time_toggle").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("-01:23").assertIsDisplayed()
        composeRule.onNodeWithText("02:23").assertDoesNotExist()

        assertTrue("Expected zero next skips, got $nextClicks", nextClicks == 0)
        assertTrue("Expected zero prev skips, got $prevClicks", prevClicks == 0)
        assertTrue("Expected zero seek calls, got $seekCalls", seekCalls == 0)
    }
}
