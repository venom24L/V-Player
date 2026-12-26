package com.example

import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.LayoutDirection
import com.vplayer.core.data.local.mediastore.EmbeddedTrackArtwork
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.designsystem.theme.VPlayerTheme
import com.vplayer.core.player.model.PlayerUiState
import com.vplayer.feature.player.NowPlayingScreen
import com.vplayer.feature.player.PlayerScreenUiState
import com.vplayer.feature.player.QueueScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w360dp-h800dp-xhdpi")
class FullScreenQueueAndRepeatTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun track(id: Long, title: String) = MediaTrack(
        id = id,
        title = title,
        artist = "فنان $id",
        album = "ألبوم",
        folderName = "Music",
        folderPath = "/storage/emulated/0/Music",
        durationMs = 180_000L,
        sizeBytes = 3_500_000L,
        mimeType = "audio/mpeg",
        dateAddedSec = id,
        contentUri = "content://media/external/audio/media/$id",
        albumArtUri = null,
    )

    @Test
    fun `tapping queue tool opens full screen queue and top bar returns to player`() {
        val t1 = track(1L, "الأغنية الأولى")
        val t2 = track(2L, "الأغنية الثانية")
        var playPauseClicks = 0

        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl, languageTag = "ar") {
                NowPlayingScreen(
                    uiState = PlayerScreenUiState(
                        playerState = PlayerUiState(
                            currentTrack = t1,
                            queue = listOf(t1, t2),
                            isPlaying = true,
                            durationMs = 180_000L,
                        ),
                    ),
                    onDismiss = {},
                    onSeekTo = {},
                    onSeekForward15s = {},
                    onSeekBackward15s = {},
                    onTogglePlayPause = { playPauseClicks++ },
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

        composeRule.onNodeWithTag("np_tool_queue").performClick()
        composeRule.onNodeWithTag("queue_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("queue_now_playing_title", useUnmergedTree = true)
            .assertTextEquals("الأغنية الأولى")

        composeRule.onNodeWithTag("queue_play_pause_button").performClick()
        assertEquals(1, playPauseClicks)

        // Tapping top now-playing row returns to NowPlayingScreen
        composeRule.onNodeWithTag("queue_now_playing_bar").performClick()
        composeRule.onNodeWithTag("np_tool_queue").assertIsDisplayed()
    }

    @Test
    fun `bottom mode bar and repeat counter stay strictly LTR under RTL Arabic locale`() {
        val t1 = track(1L, "أغنية تجربة")
        val t2 = track(2L, "أغنية ثانية")
        var selectedShuffle: Boolean? = null
        var incrementClicks = 0
        var decrementClicks = 0
        var playedIndex: Int? = null
        var removedIndex: Int? = null

        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl, languageTag = "ar") {
                QueueScreen(
                    queue = listOf(t1, t2),
                    currentTrack = t1,
                    isPlaying = true,
                    isShuffleEnabled = false,
                    trackRepeatCount = 3,
                    onTogglePlayPause = {},
                    onPlayIndex = { playedIndex = it },
                    onMoveItem = { _, _ -> },
                    onRemoveIndex = { removedIndex = it },
                    onSetShuffleEnabled = { selectedShuffle = it },
                    onIncrementRepeatCount = { incrementClicks++ },
                    onDecrementRepeatCount = { decrementClicks++ },
                    onDismiss = {},
                )
            }
        }

        // Fixed bottom bar strictly ordered LTR: Repeat | Sequential | Shuffle
        val repeatBounds = composeRule.onNodeWithTag("queue_mode_repeat").getUnclippedBoundsInRoot()
        val sequentialBounds = composeRule.onNodeWithTag("queue_mode_sequential").getUnclippedBoundsInRoot()
        val shuffleBounds = composeRule.onNodeWithTag("queue_mode_shuffle").getUnclippedBoundsInRoot()

        assertTrue(
            "Expected Repeat (${repeatBounds.left}) left of Sequential (${sequentialBounds.left})",
            repeatBounds.left < sequentialBounds.left,
        )
        assertTrue(
            "Expected Sequential (${sequentialBounds.left}) left of Shuffle (${shuffleBounds.left})",
            sequentialBounds.left < shuffleBounds.left,
        )

        // Switching Sequential / Shuffle
        composeRule.onNodeWithTag("queue_mode_shuffle").performClick()
        assertEquals(true, selectedShuffle)
        composeRule.onNodeWithTag("queue_mode_sequential").performClick()
        assertEquals(false, selectedShuffle)

        // Queue tap & remove callbacks
        composeRule.onNodeWithTag("queue_item_1").performClick()
        assertEquals(1, playedIndex)
        composeRule.onNodeWithTag("queue_remove_1").performClick()
        assertEquals(1, removedIndex)

        // Open Repeat counter and verify LTR ordering: `-` | count | `+`
        composeRule.onNodeWithTag("queue_mode_repeat").performClick()
        composeRule.onNodeWithTag("queue_repeat_counter_panel").assertIsDisplayed()
        composeRule.onNodeWithTag("queue_repeat_count_value", useUnmergedTree = true).assertTextEquals("3")

        val decBounds = composeRule.onNodeWithTag("queue_repeat_decrement").getUnclippedBoundsInRoot()
        val valueBounds = composeRule.onNodeWithTag("queue_repeat_count_value").getUnclippedBoundsInRoot()
        val incBounds = composeRule.onNodeWithTag("queue_repeat_increment").getUnclippedBoundsInRoot()

        assertTrue("Expected '-' left of value", decBounds.left < valueBounds.left)
        assertTrue("Expected value left of '+'", valueBounds.left < incBounds.left)

        composeRule.onNodeWithTag("queue_repeat_decrement").performClick()
        composeRule.onNodeWithTag("queue_repeat_increment").performClick()
        assertEquals(1, decrementClicks)
        assertEquals(1, incrementClicks)
    }

    @Test
    fun `repeat counter displays infinity symbol when count is less than 1`() {
        val t1 = track(1L, "أغنية مكررة")
        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl, languageTag = "ar") {
                QueueScreen(
                    queue = listOf(t1),
                    currentTrack = t1,
                    isPlaying = false,
                    isShuffleEnabled = true,
                    trackRepeatCount = 0,
                    onTogglePlayPause = {},
                    onPlayIndex = {},
                    onMoveItem = { _, _ -> },
                    onRemoveIndex = {},
                    onSetShuffleEnabled = {},
                    onIncrementRepeatCount = {},
                    onDecrementRepeatCount = {},
                    onDismiss = {},
                )
            }
        }

        composeRule.onNodeWithTag("queue_mode_repeat").performClick()
        composeRule.onNodeWithTag("queue_repeat_count_value", useUnmergedTree = true).assertTextEquals("∞")
    }

    @Test
    fun `transport controls enforce 48dp touch targets and repeat icon mapping`() {
        val t1 = track(1L, "أغنية تجربة")
        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl, languageTag = "ar") {
                NowPlayingScreen(
                    uiState = PlayerScreenUiState(
                        playerState = PlayerUiState(
                            currentTrack = t1,
                            isPlaying = true,
                            durationMs = 180_000L,
                            trackRepeatCount = 2,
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

        val tags = listOf(
            "np_repeat_button",
            "np_prev_button",
            "np_play_pause_button",
            "np_next_button",
            "np_shuffle_button",
        )
        val boundsByTag = tags.associateWith { tag ->
            val bounds = composeRule.onNodeWithTag(tag).getUnclippedBoundsInRoot()
            assertTrue("Expected $tag width >= 48dp, was ${bounds.right - bounds.left}", (bounds.right - bounds.left).value >= 47.9f)
            assertTrue("Expected $tag height >= 48dp, was ${bounds.bottom - bounds.top}", (bounds.bottom - bounds.top).value >= 47.9f)
            bounds
        }

        // Verify strictly LTR transport order: Repeat | Previous | Play/Pause | Next | Shuffle
        assertTrue("Expected Repeat left of Previous", boundsByTag.getValue("np_repeat_button").left < boundsByTag.getValue("np_prev_button").left)
        assertTrue("Expected Previous left of Play/Pause", boundsByTag.getValue("np_prev_button").left < boundsByTag.getValue("np_play_pause_button").left)
        assertTrue("Expected Play/Pause left of Next", boundsByTag.getValue("np_play_pause_button").left < boundsByTag.getValue("np_next_button").left)
        assertTrue("Expected Next left of Shuffle", boundsByTag.getValue("np_next_button").left < boundsByTag.getValue("np_shuffle_button").left)

        // Removed halftone toggle & metadata line; album art is non-clickable & enlarged
        composeRule.onNodeWithTag("np_halftone_toggle").assertDoesNotExist()
        composeRule.onNodeWithTag("np_file_metadata").assertDoesNotExist()
        val artNode = composeRule.onNodeWithTag("np_album_art")
        artNode.assertHasNoClickAction()
        val artBounds = artNode.getUnclippedBoundsInRoot()
        val artWidthDp = (artBounds.right - artBounds.left).value
        assertTrue("Expected enlarged album art (>= 260dp inside 360dp frame), was $artWidthDp", artWidthDp >= 260f)

        assertEquals(
            com.vplayer.core.designsystem.components.VPlayerTransportIcons.RepeatInfinite,
            com.vplayer.core.designsystem.components.VPlayerTransportIcons.repeatForCount(0),
        )
        assertEquals(
            com.vplayer.core.designsystem.components.VPlayerTransportIcons.RepeatInfinite,
            com.vplayer.core.designsystem.components.VPlayerTransportIcons.repeatForCount(-3),
        )
        assertEquals(
            com.vplayer.core.designsystem.components.VPlayerTransportIcons.Repeat1,
            com.vplayer.core.designsystem.components.VPlayerTransportIcons.repeatForCount(1),
        )
        assertEquals(
            com.vplayer.core.designsystem.components.VPlayerTransportIcons.Repeat2,
            com.vplayer.core.designsystem.components.VPlayerTransportIcons.repeatForCount(2),
        )
        assertEquals(
            com.vplayer.core.designsystem.components.VPlayerTransportIcons.Repeat3,
            com.vplayer.core.designsystem.components.VPlayerTransportIcons.repeatForCount(3),
        )
        assertEquals(
            com.vplayer.core.designsystem.components.VPlayerTransportIcons.Repeat,
            com.vplayer.core.designsystem.components.VPlayerTransportIcons.repeatForCount(5),
        )
    }

    @Test
    fun `shuffle button invokes onReshuffle even when shuffle is already active`() {
        val t1 = track(1L, "أغنية تجربة")
        var reshuffleCalls = 0
        var setShuffleCalls = 0

        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl, languageTag = "ar") {
                NowPlayingScreen(
                    uiState = PlayerScreenUiState(
                        playerState = PlayerUiState(
                            currentTrack = t1,
                            isPlaying = true,
                            isShuffleEnabled = true,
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
                    onToggleShuffle = { setShuffleCalls++ },
                    onReshuffle = { reshuffleCalls++ },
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

        composeRule.onNodeWithTag("np_shuffle_button").performClick()
        assertEquals(1, reshuffleCalls)
        assertEquals(0, setShuffleCalls)
    }

    @Test
    fun `500 item queue with repeated tracks renders thumbnails and fast scrolls without duplicate key crash`() {
        val uniquePool = (1L..50L).map { id ->
            track(id, "Track $id").copy(
                dateModifiedSec = 1_700_000_000L + id,
                albumArtUri = if (id % 3L == 0L) {
                    "content://media/external/audio/albumart/$id"
                } else {
                    EmbeddedTrackArtwork.buildUri(id, 1_700_000_000L + id, "content://media/external/audio/media/$id")
                },
            )
        }
        val repeatedQueue = List(500) { idx -> uniquePool[idx % uniquePool.size] }
        val activeTrack = repeatedQueue[250]

        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Ltr, languageTag = "en") {
                QueueScreen(
                    queue = repeatedQueue,
                    currentTrack = activeTrack,
                    isPlaying = true,
                    isShuffleEnabled = false,
                    trackRepeatCount = 1,
                    onTogglePlayPause = {},
                    onPlayIndex = {},
                    onMoveItem = { _, _ -> },
                    onRemoveIndex = {},
                    onSetShuffleEnabled = {},
                    onIncrementRepeatCount = {},
                    onDecrementRepeatCount = {},
                    onDismiss = {},
                )
            }
        }

        // Opens immediately at the current track (position 0 in rotated effective order) with its thumbnail
        composeRule.onNodeWithTag("queue_now_playing_art", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("queue_item_0").assertIsDisplayed()
        composeRule.onNodeWithTag("queue_art_0", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("queue_now_playing_title", useUnmergedTree = true)
            .assertTextEquals(activeTrack.title)

        // Fast scroll to the end and back through all 500 items (with repeated track IDs)
        composeRule.onNodeWithTag("queue_lazy_column").performScrollToIndex(499)
        composeRule.onNodeWithTag("queue_item_499").assertIsDisplayed()
        composeRule.onNodeWithTag("queue_art_499", useUnmergedTree = true).assertIsDisplayed()

        composeRule.onNodeWithTag("queue_lazy_column").performScrollToIndex(250)
        composeRule.onNodeWithTag("queue_art_250", useUnmergedTree = true).assertIsDisplayed()

        composeRule.onNodeWithTag("queue_lazy_column").performScrollToIndex(0)
        composeRule.onNodeWithTag("queue_item_0").assertIsDisplayed()
    }

    @Test
    fun `embedded artwork resolver replaces shared albumart and preserves custom cover`() {
        val contentUri = "content://media/external/audio/media/77"
        val sharedReplaced = EmbeddedTrackArtwork.resolveArtUri(
            trackId = 77L,
            dateModifiedSec = 1_700_000_077L,
            contentUri = contentUri,
            albumArtUri = "${EmbeddedTrackArtwork.SHARED_ALBUM_ART_PREFIX}/999",
            isAudio = true,
        )
        assertTrue(EmbeddedTrackArtwork.isEmbeddedArtUri(sharedReplaced))
        assertEquals(77L, EmbeddedTrackArtwork.parseUri(sharedReplaced)?.trackId)

        val customPreserved = EmbeddedTrackArtwork.resolveArtUri(
            trackId = 77L,
            dateModifiedSec = 1_700_000_077L,
            contentUri = contentUri,
            albumArtUri = sharedReplaced,
            coverPath = "/data/user/0/com.aistudio.vplayer.ndqkrw/files/track_covers/cover_77.jpg",
            isAudio = true,
        )
        assertEquals(
            "file:///data/user/0/com.aistudio.vplayer.ndqkrw/files/track_covers/cover_77.jpg",
            customPreserved,
        )

        val blankResolved = EmbeddedTrackArtwork.resolveArtUri(
            trackId = 88L,
            dateModifiedSec = 123L,
            contentUri = "content://media/external/audio/media/88",
            albumArtUri = null,
            isAudio = true,
        )
        assertTrue(EmbeddedTrackArtwork.isEmbeddedArtUri(blankResolved))
        assertEquals(88L, EmbeddedTrackArtwork.parseUri(blankResolved)?.trackId)
    }

    @Test
    fun `repeated track renders cleanly and highlights only a single active row`() {
        val t1 = track(10L, "Repeated Song")
        val t2 = track(20L, "Other Song")
        val queue = listOf(t1, t2, t1, t2, t1)

        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl, languageTag = "ar") {
                QueueScreen(
                    queue = queue,
                    currentTrack = t1,
                    isPlaying = true,
                    isShuffleEnabled = false,
                    trackRepeatCount = 1,
                    onTogglePlayPause = {},
                    onPlayIndex = {},
                    onMoveItem = { _, _ -> },
                    onRemoveIndex = {},
                    onSetShuffleEnabled = {},
                    onIncrementRepeatCount = {},
                    onDecrementRepeatCount = {},
                    onDismiss = {},
                )
            }
        }

        for (idx in queue.indices) {
            composeRule.onNodeWithTag("queue_item_$idx").assertIsDisplayed()
            composeRule.onNodeWithTag("queue_art_$idx", useUnmergedTree = true).assertIsDisplayed()
        }
        // Only the active occurrence inside the queue list displays the active status dot
        assertEquals(
            1,
            composeRule.onAllNodes(
                androidx.compose.ui.test.hasContentDescription(t1.title) and
                    androidx.compose.ui.test.hasAnyAncestor(
                        androidx.compose.ui.test.hasTestTag("queue_lazy_column"),
                    ),
                useUnmergedTree = true,
            ).fetchSemanticsNodes().size,
        )
    }
}
