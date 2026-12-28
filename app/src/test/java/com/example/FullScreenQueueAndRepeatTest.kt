package com.example

import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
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

        // Queue rows omit X button; drag handle sits at the end (left of art in RTL), row height ~80dp, art 56dp
        composeRule.onNodeWithTag("queue_remove_0").assertDoesNotExist()
        composeRule.onNodeWithTag("queue_remove_1").assertDoesNotExist()
        val art1Bounds = composeRule.onNodeWithTag("queue_art_1", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val drag1Bounds = composeRule.onNodeWithTag("queue_drag_1", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val row1Bounds = composeRule.onNodeWithTag("queue_item_1").getUnclippedBoundsInRoot()
        assertTrue("Expected drag handle (${drag1Bounds.left}) left of art (${art1Bounds.left}) in RTL", drag1Bounds.right <= art1Bounds.left)
        assertTrue("Expected row height >= 80dp, was ${row1Bounds.bottom - row1Bounds.top}", (row1Bounds.bottom - row1Bounds.top).value >= 79.9f)
        assertTrue("Expected artwork 56dp, was ${art1Bounds.right - art1Bounds.left}", kotlin.math.abs((art1Bounds.right - art1Bounds.left).value - 56f) <= 1f)

        // Queue tap & swipe (>50%) remove callbacks
        composeRule.onNodeWithTag("queue_item_1").performClick()
        assertEquals(1, playedIndex)
        composeRule.onNodeWithTag("queue_swipe_1").performTouchInput {
            down(androidx.compose.ui.geometry.Offset(width * 0.85f, height / 2f))
            moveBy(androidx.compose.ui.geometry.Offset(-width * 0.7f, 0f))
            up()
        }
        composeRule.waitForIdle()
        assertEquals(1, removedIndex)

        // Open Repeat counter and verify LTR ordering: `-` | count | `+`
        composeRule.onNodeWithTag("queue_mode_repeat").performClick()
        composeRule.onNodeWithTag("queue_repeat_counter_panel").assertIsDisplayed()
        composeRule.onNodeWithTag("queue_repeat_count_value", useUnmergedTree = true).assertTextEquals("3")

        val decBounds = composeRule.onNodeWithTag("queue_repeat_decrement").getUnclippedBoundsInRoot()
        val valueBounds = composeRule.onNodeWithTag("queue_repeat_count_value", useUnmergedTree = true).getUnclippedBoundsInRoot()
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

    @Test
    fun `queue opens centered on active track with played history above and scroll up reveals history`() {
        val tracks = (0 until 24).map { idx -> track(idx.toLong() + 1L, "Track ${idx + 1}") }
        // Deterministic rotated shuffle order placing track index 14 at display position 14
        val shuffleOrder = List(24) { idx -> (idx + 7) % 24 }
        val activeRealIndex = shuffleOrder[14]
        val activeTrack = tracks[activeRealIndex]

        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Ltr, languageTag = "en") {
                QueueScreen(
                    queue = tracks,
                    currentTrack = activeTrack,
                    isPlaying = true,
                    isShuffleEnabled = true,
                    shuffleOrder = shuffleOrder,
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
        composeRule.waitForIdle()

        // Active track at display position 14 is visible immediately & roughly vertically centered
        val listBounds = composeRule.onNodeWithTag("queue_lazy_column").getUnclippedBoundsInRoot()
        val activeNode = composeRule.onNodeWithTag("queue_item_14")
        activeNode.assertIsDisplayed()
        val activeBounds = activeNode.getUnclippedBoundsInRoot()
        val listCenterY = (listBounds.top + listBounds.bottom) / 2f
        val activeCenterY = (activeBounds.top + activeBounds.bottom) / 2f
        assertTrue(
            "Expected active track center ($activeCenterY) near viewport center ($listCenterY)",
            kotlin.math.abs((activeCenterY - listCenterY).value) <= 90f,
        )

        // Upcoming header immediately follows the active track
        composeRule.onNodeWithTag("queue_up_next_header").assertIsDisplayed()

        // First history track starts off-screen above the viewport
        composeRule.onNodeWithTag("queue_item_0").assertDoesNotExist()

        // Scrolling up reveals the Played section header and earliest played track
        composeRule.onNodeWithTag("queue_lazy_column").performScrollToIndex(0)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("queue_played_header").assertIsDisplayed()
        composeRule.onNodeWithTag("queue_item_0").assertIsDisplayed()
    }

    @Test
    fun `dragging from two-line handle reorders across multiple slots while row body does not`() {
        val initialTracks = (1L..6L).map { id -> track(id, "Track $id") }
        val queueState = androidx.compose.runtime.mutableStateOf(initialTracks)
        val moves = mutableListOf<Pair<Int, Int>>()

        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Ltr, languageTag = "en") {
                QueueScreen(
                    queue = queueState.value,
                    currentTrack = queueState.value.first(),
                    isPlaying = true,
                    isShuffleEnabled = false,
                    trackRepeatCount = 1,
                    onTogglePlayPause = {},
                    onPlayIndex = {},
                    onMoveItem = { from, to ->
                        moves.add(from to to)
                        val updated = queueState.value.toMutableList()
                        val moved = updated.removeAt(from)
                        updated.add(to, moved)
                        queueState.value = updated
                    },
                    onRemoveIndex = {},
                    onSetShuffleEnabled = {},
                    onIncrementRepeatCount = {},
                    onDecrementRepeatCount = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Dragging vertically from the row body (not the handle) must NOT reorder
        val rowBounds = composeRule.onNodeWithTag("queue_item_1").getUnclippedBoundsInRoot()
        composeRule.onNodeWithTag("queue_item_1").performTouchInput {
            val rightCenter = androidx.compose.ui.geometry.Offset(
                x = width * 0.65f,
                y = height / 2f,
            )
            down(rightCenter)
            moveBy(androidx.compose.ui.geometry.Offset(0f, (rowBounds.bottom - rowBounds.top).value * 4f))
            up()
        }
        composeRule.waitForIdle()
        assertTrue("Expected dragging row body not to reorder, got $moves", moves.isEmpty())

        // Dragging vertically from the two-line handle moves track 2 down by at least 2 slots continuously
        val stepPx = with(composeRule.density) { 80.dp.toPx() }
        composeRule.onNodeWithTag("queue_drag_1", useUnmergedTree = true).performTouchInput {
            down(center)
            moveBy(androidx.compose.ui.geometry.Offset(0f, stepPx * 1.2f))
            moveBy(androidx.compose.ui.geometry.Offset(0f, stepPx * 1.2f))
            up()
        }
        composeRule.waitForIdle()
        assertEquals("Expected continuous sequential swaps from handle drag", listOf(1 to 2, 2 to 3), moves)
        assertEquals(listOf(1L, 3L, 4L, 2L, 5L, 6L), queueState.value.map { it.id })
    }

    @Test
    fun `horizontal swipe removes item in LTR and undo restores exact same position`() {
        val initialTracks = (1L..4L).map { id -> track(id, "Track $id") }
        val queueState = androidx.compose.runtime.mutableStateOf(initialTracks)
        var restoredCall: Triple<Long, Int, Int>? = null
        var removedIndex: Int? = null

        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Ltr, languageTag = "en") {
                QueueScreen(
                    queue = queueState.value,
                    currentTrack = queueState.value.firstOrNull(),
                    isPlaying = true,
                    isShuffleEnabled = false,
                    trackRepeatCount = 1,
                    onTogglePlayPause = {},
                    onPlayIndex = {},
                    onMoveItem = { _, _ -> },
                    onRemoveIndex = { idx ->
                        removedIndex = idx
                        queueState.value = queueState.value.toMutableList().apply { removeAt(idx) }
                    },
                    onRestoreItem = { restoredTrack, rawIndex, shufflePos ->
                        restoredCall = Triple(restoredTrack.id, rawIndex, shufflePos)
                        queueState.value = queueState.value.toMutableList().apply {
                            add(rawIndex.coerceIn(0, size), restoredTrack)
                        }
                    },
                    onSetShuffleEnabled = {},
                    onIncrementRepeatCount = {},
                    onDecrementRepeatCount = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Swipe track 2 (index 1) from right to left across row body
        composeRule.onNodeWithTag("queue_swipe_1").performTouchInput {
            down(androidx.compose.ui.geometry.Offset(width * 0.8f, height / 2f))
            moveBy(androidx.compose.ui.geometry.Offset(-width * 0.7f, 0f))
            up()
        }
        composeRule.waitForIdle()

        assertEquals(1, removedIndex)
        assertEquals(listOf(1L, 3L, 4L), queueState.value.map { it.id })
        composeRule.onNodeWithTag("queue_undo_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("queue_undo_button").assertIsDisplayed()

        // Undo must restore track 2 back to exact index 1
        composeRule.onNodeWithTag("queue_undo_button").performClick()
        composeRule.waitForIdle()

        assertEquals(Triple(2L, 1, -1), restoredCall)
        assertEquals(listOf(1L, 2L, 3L, 4L), queueState.value.map { it.id })
        composeRule.onNodeWithTag("queue_undo_banner").assertDoesNotExist()
    }

    @Test
    fun `horizontal swipe works in Arabic RTL under shuffle and undo restores exact shuffle slot`() {
        val initialTracks = (1L..4L).map { id -> track(id, "أغنية $id") }
        // Effective order: [3, 1, 4, 2]
        val initialShuffle = intArrayOf(2, 0, 3, 1)
        val queueState = androidx.compose.runtime.mutableStateOf(initialTracks)
        val shuffleState = androidx.compose.runtime.mutableStateOf(initialShuffle)
        var restoredCall: Triple<Long, Int, Int>? = null

        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl, languageTag = "ar") {
                QueueScreen(
                    queue = queueState.value,
                    currentTrack = queueState.value.firstOrNull { it.id == 1L },
                    isPlaying = true,
                    isShuffleEnabled = true,
                    shuffleOrder = shuffleState.value.toList(),
                    trackRepeatCount = 1,
                    onTogglePlayPause = {},
                    onPlayIndex = {},
                    onMoveItem = { _, _ -> },
                    onRemoveIndex = { rawIdx ->
                        val removed = com.vplayer.core.player.engine.QueueOrderOperations.removeAtQueueIndex(
                            items = queueState.value,
                            currentIndex = 0,
                            isShuffleEnabled = true,
                            shuffleOrder = shuffleState.value,
                            removeIndex = rawIdx,
                        )
                        queueState.value = removed.items
                        shuffleState.value = removed.shuffleOrder
                    },
                    onRestoreItem = { restoredTrack, rawIndex, shufflePos ->
                        restoredCall = Triple(restoredTrack.id, rawIndex, shufflePos)
                        val restored = com.vplayer.core.player.engine.QueueOrderOperations.restoreItemAtPosition(
                            items = queueState.value,
                            currentIndex = 0,
                            isShuffleEnabled = true,
                            shuffleOrder = shuffleState.value,
                            item = restoredTrack,
                            rawIndex = rawIndex,
                            shuffleDisplayPos = shufflePos,
                        )
                        queueState.value = restored.items
                        shuffleState.value = restored.shuffleOrder
                    },
                    onSetShuffleEnabled = {},
                    onIncrementRepeatCount = {},
                    onDecrementRepeatCount = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Swipe display item 2 (Track 4, raw index 3) from left to right in RTL
        composeRule.onNodeWithTag("queue_swipe_2").performTouchInput {
            down(androidx.compose.ui.geometry.Offset(width * 0.2f, height / 2f))
            moveBy(androidx.compose.ui.geometry.Offset(width * 0.7f, 0f))
            up()
        }
        composeRule.waitForIdle()

        assertEquals(listOf(1L, 2L, 3L), queueState.value.map { it.id })
        composeRule.onNodeWithTag("queue_undo_banner").assertIsDisplayed()

        // Undo restores Track 4 to exact rawIndex 3 and shuffleDisplayPos 2
        composeRule.onNodeWithTag("queue_undo_button").performClick()
        composeRule.waitForIdle()

        assertEquals(Triple(4L, 3, 2), restoredCall)
        assertEquals(listOf(1L, 2L, 3L, 4L), queueState.value.map { it.id })
        assertTrue(initialShuffle.contentEquals(shuffleState.value))
    }

    @Test
    fun `undo banner remains visible after removing final track and restores it`() {
        val single = listOf(track(9L, "الأخيرة"))
        val queueState = androidx.compose.runtime.mutableStateOf(single)

        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl, languageTag = "ar") {
                QueueScreen(
                    queue = queueState.value,
                    currentTrack = queueState.value.firstOrNull(),
                    isPlaying = false,
                    isShuffleEnabled = false,
                    trackRepeatCount = 1,
                    onTogglePlayPause = {},
                    onPlayIndex = {},
                    onMoveItem = { _, _ -> },
                    onRemoveIndex = { idx ->
                        queueState.value = queueState.value.toMutableList().apply { removeAt(idx) }
                    },
                    onRestoreItem = { restoredTrack, rawIndex, _ ->
                        queueState.value = queueState.value.toMutableList().apply {
                            add(rawIndex.coerceIn(0, size), restoredTrack)
                        }
                    },
                    onSetShuffleEnabled = {},
                    onIncrementRepeatCount = {},
                    onDecrementRepeatCount = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("queue_swipe_0").performTouchInput {
            down(androidx.compose.ui.geometry.Offset(width * 0.8f, height / 2f))
            moveBy(androidx.compose.ui.geometry.Offset(-width * 0.7f, 0f))
            up()
        }
        composeRule.waitForIdle()

        assertTrue(queueState.value.isEmpty())
        composeRule.onNodeWithTag("queue_undo_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("queue_undo_button").performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(9L), queueState.value.map { it.id })
        composeRule.onNodeWithTag("queue_item_0").assertIsDisplayed()
    }

    @Test
    fun `now playing repeat button opens same counter panel above button with editable count`() {
        val sampleTrack = track(1L, "تراك تجربة")
        val repeatCount = androidx.compose.runtime.mutableStateOf(3)
        var setCalls = mutableListOf<Int>()
        var incCalls = 0
        var decCalls = 0

        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl, languageTag = "ar") {
                NowPlayingScreen(
                    uiState = PlayerScreenUiState(
                        playerState = PlayerUiState(
                            currentTrack = sampleTrack,
                            queue = listOf(sampleTrack),
                            isPlaying = true,
                            positionMs = 15_000L,
                            durationMs = 180_000L,
                            trackRepeatCount = repeatCount.value,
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
                    onIncrementRepeatCount = {
                        incCalls++
                        repeatCount.value += 1
                    },
                    onDecrementRepeatCount = {
                        decCalls++
                        repeatCount.value -= 1
                    },
                    onSetRepeatCount = { value ->
                        setCalls.add(value)
                        repeatCount.value = value
                    },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("np_repeat_counter_panel").assertDoesNotExist()
        composeRule.onNodeWithTag("np_repeat_button").performClick()
        composeRule.waitForIdle()

        val panelBounds = composeRule.onNodeWithTag("np_repeat_counter_panel").assertIsDisplayed().getUnclippedBoundsInRoot()
        val repeatBtnBounds = composeRule.onNodeWithTag("np_repeat_button").getUnclippedBoundsInRoot()
        assertTrue(
            "Repeat panel should appear above the Repeat button",
            panelBounds.bottom <= repeatBtnBounds.top,
        )

        // Tap number to open numeric input alongside - and + buttons
        composeRule.onNodeWithTag("np_repeat_count_value_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("np_repeat_count_input").assertIsDisplayed()
        composeRule.onNodeWithTag("np_repeat_decrement").assertIsDisplayed()
        composeRule.onNodeWithTag("np_repeat_increment").assertIsDisplayed()

        // Enter Arabic-Indic digits "١٢" -> normalized to 12
        composeRule.onNodeWithTag("np_repeat_count_input").performTextReplacement("١٢")
        composeRule.onNodeWithTag("np_repeat_count_confirm").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(12), setCalls)
        composeRule.onNodeWithTag("np_repeat_count_value", useUnmergedTree = true).assertTextEquals("12")

        // Pressing +/- while editing exits edit mode cleanly and updates count
        composeRule.onNodeWithTag("np_repeat_count_value_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("np_repeat_decrement").performClick()
        composeRule.onNodeWithTag("np_repeat_increment").performClick()
        composeRule.waitForIdle()
        assertEquals(1, decCalls)
        assertEquals(1, incCalls)
        composeRule.onNodeWithTag("np_repeat_count_input").assertDoesNotExist()

        // Close button dismisses panel
        composeRule.onNodeWithTag("np_repeat_counter_close").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("np_repeat_counter_panel").assertDoesNotExist()
    }

    @Test
    fun `queue repeat counter allows typing zero for infinite repeat`() {
        val sampleTrack = track(1L, "Queue Track")
        val repeatCount = androidx.compose.runtime.mutableStateOf(2)

        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Ltr, languageTag = "en") {
                QueueScreen(
                    queue = listOf(sampleTrack),
                    currentTrack = sampleTrack,
                    isPlaying = true,
                    isShuffleEnabled = false,
                    trackRepeatCount = repeatCount.value,
                    onTogglePlayPause = {},
                    onPlayIndex = {},
                    onMoveItem = { _, _ -> },
                    onRemoveIndex = {},
                    onSetShuffleEnabled = {},
                    onIncrementRepeatCount = {},
                    onDecrementRepeatCount = {},
                    onSetRepeatCount = { repeatCount.value = it },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("queue_mode_repeat").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("queue_repeat_count_value_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("queue_repeat_count_input").performTextReplacement("0")
        composeRule.onNodeWithTag("queue_repeat_count_confirm").performClick()
        composeRule.waitForIdle()

        assertEquals(0, repeatCount.value)
        composeRule.onNodeWithTag("queue_repeat_count_value", useUnmergedTree = true).assertTextEquals("∞")
    }

    @Test
    fun `ltr queue places drag handle at end with 80dp row height and 56dp thumbnail`() {
        val tracks = (1L..3L).map { id -> track(id, "English Track $id") }
        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Ltr, languageTag = "en") {
                QueueScreen(
                    queue = tracks,
                    currentTrack = tracks.first(),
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
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("queue_remove_0").assertDoesNotExist()
        composeRule.onNodeWithTag("queue_remove_1").assertDoesNotExist()
        val artBounds = composeRule.onNodeWithTag("queue_art_1", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val dragBounds = composeRule.onNodeWithTag("queue_drag_1", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val rowBounds = composeRule.onNodeWithTag("queue_item_1").getUnclippedBoundsInRoot()
        assertTrue(
            "Expected drag handle (${dragBounds.left}) on the right of art (${artBounds.right}) in LTR",
            dragBounds.left >= artBounds.right,
        )
        assertTrue("Expected row height >= 80dp, was ${rowBounds.bottom - rowBounds.top}", (rowBounds.bottom - rowBounds.top).value >= 79.9f)
        assertTrue("Expected artwork 56dp", kotlin.math.abs((artBounds.right - artBounds.left).value - 56f) <= 1f)
    }

    @Test
    fun `short fast fling under 50 percent does not delete and snaps row back`() {
        val initialTracks = (1L..4L).map { id -> track(id, "Track $id") }
        val queueState = androidx.compose.runtime.mutableStateOf(initialTracks)
        var removedCount = 0

        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Ltr, languageTag = "en") {
                QueueScreen(
                    queue = queueState.value,
                    currentTrack = queueState.value.firstOrNull(),
                    isPlaying = true,
                    isShuffleEnabled = false,
                    trackRepeatCount = 1,
                    onTogglePlayPause = {},
                    onPlayIndex = {},
                    onMoveItem = { _, _ -> },
                    onRemoveIndex = { idx ->
                        removedCount++
                        queueState.value = queueState.value.toMutableList().apply { removeAt(idx) }
                    },
                    onRestoreItem = { restoredTrack, rawIndex, _ ->
                        queueState.value = queueState.value.toMutableList().apply {
                            add(rawIndex.coerceIn(0, size), restoredTrack)
                        }
                    },
                    onSetShuffleEnabled = {},
                    onIncrementRepeatCount = {},
                    onDecrementRepeatCount = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()
        val baselineLeft = composeRule.onNodeWithTag("queue_item_1").getUnclippedBoundsInRoot().left

        // Fast short swipe right (< 50% width) must bounce back without deleting
        composeRule.onNodeWithTag("queue_swipe_1").performTouchInput {
            swipeRight(
                startX = width * 0.10f,
                endX = width * 0.45f,
                durationMillis = 25L,
            )
        }
        composeRule.waitForIdle()

        // Fast short swipe left (< 50% width) must also bounce back without deleting
        composeRule.onNodeWithTag("queue_swipe_1").performTouchInput {
            swipeLeft(
                startX = width * 0.90f,
                endX = width * 0.55f,
                durationMillis = 25L,
            )
        }
        composeRule.waitForIdle()

        assertEquals(0, removedCount)
        assertEquals(listOf(1L, 2L, 3L, 4L), queueState.value.map { it.id })
        composeRule.onNodeWithTag("queue_undo_banner").assertDoesNotExist()
        composeRule.onNodeWithTag("queue_swipe_bg_1", useUnmergedTree = true).assertDoesNotExist()
        val settledLeft = composeRule.onNodeWithTag("queue_item_1").getUnclippedBoundsInRoot().left
        assertTrue(
            "Expected row to settle back near $baselineLeft, was $settledLeft",
            kotlin.math.abs((settledLeft - baselineLeft).value) <= 1f,
        )
    }

    @Test
    fun `repeated delete and undo on same and different songs resets swipe background in English LTR`() {
        val initialTracks = (1L..4L).map { id -> track(id, "English Song $id") }
        val queueState = androidx.compose.runtime.mutableStateOf(initialTracks)

        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Ltr, languageTag = "en") {
                QueueScreen(
                    queue = queueState.value,
                    currentTrack = queueState.value.firstOrNull(),
                    isPlaying = true,
                    isShuffleEnabled = false,
                    trackRepeatCount = 1,
                    onTogglePlayPause = {},
                    onPlayIndex = {},
                    onMoveItem = { _, _ -> },
                    onRemoveIndex = { idx ->
                        queueState.value = queueState.value.toMutableList().apply { removeAt(idx) }
                    },
                    onRestoreItem = { restoredTrack, rawIndex, _ ->
                        queueState.value = queueState.value.toMutableList().apply {
                            add(rawIndex.coerceIn(0, size), restoredTrack)
                        }
                    },
                    onSetShuffleEnabled = {},
                    onIncrementRepeatCount = {},
                    onDecrementRepeatCount = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()
        val baselineLeft = composeRule.onNodeWithTag("queue_item_1").getUnclippedBoundsInRoot().left

        fun swipeOutAndUndo(displayIndex: Int) {
            composeRule.onNodeWithTag("queue_swipe_$displayIndex").performTouchInput {
                down(androidx.compose.ui.geometry.Offset(width * 0.85f, height / 2f))
                moveBy(androidx.compose.ui.geometry.Offset(-width * 0.70f, 0f))
                up()
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("queue_undo_button").assertIsDisplayed().performClick()
            composeRule.waitForIdle()

            assertEquals(listOf(1L, 2L, 3L, 4L), queueState.value.map { it.id })
            composeRule.onNodeWithTag("queue_undo_banner").assertDoesNotExist()
            composeRule.onNodeWithTag("queue_swipe_bg_$displayIndex", useUnmergedTree = true).assertDoesNotExist()
            assertEquals(0, composeRule.onAllNodesWithText("Remove", useUnmergedTree = true).fetchSemanticsNodes().size)
            assertEquals(0, composeRule.onAllNodesWithText("إزالة", useUnmergedTree = true).fetchSemanticsNodes().size)
            val restoredRow = composeRule.onNodeWithTag("queue_item_$displayIndex").assertIsDisplayed()
            val restoredLeft = restoredRow.getUnclippedBoundsInRoot().left
            assertTrue(
                "Expected restored row $displayIndex left ($restoredLeft) at baseline ($baselineLeft)",
                kotlin.math.abs((restoredLeft - baselineLeft).value) <= 1f,
            )
        }

        // Repeat 3 consecutive delete + undo cycles on the SAME song (index 1)
        repeat(3) {
            swipeOutAndUndo(1)
        }
        // Then delete + undo DIFFERENT songs (index 2 and index 3)
        swipeOutAndUndo(2)
        swipeOutAndUndo(3)
        // And delete + undo index 1 one more time
        swipeOutAndUndo(1)
    }

    @Test
    fun `repeated delete and undo on same and different songs resets swipe background in Arabic RTL`() {
        val initialTracks = (1L..4L).map { id -> track(id, "أغنية عربية $id") }
        val queueState = androidx.compose.runtime.mutableStateOf(initialTracks)

        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl, languageTag = "ar") {
                QueueScreen(
                    queue = queueState.value,
                    currentTrack = queueState.value.firstOrNull(),
                    isPlaying = true,
                    isShuffleEnabled = false,
                    trackRepeatCount = 1,
                    onTogglePlayPause = {},
                    onPlayIndex = {},
                    onMoveItem = { _, _ -> },
                    onRemoveIndex = { idx ->
                        queueState.value = queueState.value.toMutableList().apply { removeAt(idx) }
                    },
                    onRestoreItem = { restoredTrack, rawIndex, _ ->
                        queueState.value = queueState.value.toMutableList().apply {
                            add(rawIndex.coerceIn(0, size), restoredTrack)
                        }
                    },
                    onSetShuffleEnabled = {},
                    onIncrementRepeatCount = {},
                    onDecrementRepeatCount = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()
        val baselineLeft = composeRule.onNodeWithTag("queue_item_1").getUnclippedBoundsInRoot().left

        fun swipeOutAndUndoRtl(displayIndex: Int, swipeRightToDismiss: Boolean) {
            composeRule.onNodeWithTag("queue_swipe_$displayIndex").performTouchInput {
                if (swipeRightToDismiss) {
                    down(androidx.compose.ui.geometry.Offset(width * 0.15f, height / 2f))
                    moveBy(androidx.compose.ui.geometry.Offset(width * 0.70f, 0f))
                } else {
                    down(androidx.compose.ui.geometry.Offset(width * 0.85f, height / 2f))
                    moveBy(androidx.compose.ui.geometry.Offset(-width * 0.70f, 0f))
                }
                up()
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("queue_undo_button").assertIsDisplayed().performClick()
            composeRule.waitForIdle()

            assertEquals(listOf(1L, 2L, 3L, 4L), queueState.value.map { it.id })
            composeRule.onNodeWithTag("queue_undo_banner").assertDoesNotExist()
            composeRule.onNodeWithTag("queue_swipe_bg_$displayIndex", useUnmergedTree = true).assertDoesNotExist()
            assertEquals(0, composeRule.onAllNodesWithText("Remove", useUnmergedTree = true).fetchSemanticsNodes().size)
            assertEquals(0, composeRule.onAllNodesWithText("إزالة", useUnmergedTree = true).fetchSemanticsNodes().size)
            val restoredRow = composeRule.onNodeWithTag("queue_item_$displayIndex").assertIsDisplayed()
            val restoredLeft = restoredRow.getUnclippedBoundsInRoot().left
            assertTrue(
                "Expected restored RTL row $displayIndex left ($restoredLeft) at baseline ($baselineLeft)",
                kotlin.math.abs((restoredLeft - baselineLeft).value) <= 1f,
            )
        }

        // Repeat 3 consecutive delete + undo cycles on the SAME song (alternating swipe directions)
        swipeOutAndUndoRtl(1, swipeRightToDismiss = true)
        swipeOutAndUndoRtl(1, swipeRightToDismiss = false)
        swipeOutAndUndoRtl(1, swipeRightToDismiss = true)
        // Then delete + undo DIFFERENT songs in Arabic RTL
        swipeOutAndUndoRtl(2, swipeRightToDismiss = false)
        swipeOutAndUndoRtl(3, swipeRightToDismiss = true)
    }

    @Test
    fun `queue swipe row follows physical finger direction in Arabic RTL`() {
        val initialTracks = (1L..3L).map { id -> track(id, "أغنية عربية $id") }
        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl, languageTag = "ar") {
                QueueScreen(
                    queue = initialTracks,
                    currentTrack = initialTracks.first(),
                    isPlaying = true,
                    isShuffleEnabled = false,
                    trackRepeatCount = 1,
                    onTogglePlayPause = {},
                    onPlayIndex = {},
                    onMoveItem = { _, _ -> },
                    onRemoveIndex = {},
                    onRestoreItem = { _, _, _ -> },
                    onSetShuffleEnabled = {},
                    onIncrementRepeatCount = {},
                    onDecrementRepeatCount = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()
        val baselineLeft = composeRule.onNodeWithTag("queue_item_1").getUnclippedBoundsInRoot().left

        // Drag right by ~35% width and hold: row must physically shift RIGHT (left increases).
        composeRule.onNodeWithTag("queue_swipe_1").performTouchInput {
            down(androidx.compose.ui.geometry.Offset(width * 0.25f, height / 2f))
            moveBy(androidx.compose.ui.geometry.Offset(width * 0.35f, 0f))
        }
        composeRule.waitForIdle()
        val afterRightDragLeft = composeRule.onNodeWithTag("queue_item_1").getUnclippedBoundsInRoot().left
        assertTrue(
            "Expected RTL row to move RIGHT with finger (after=$afterRightDragLeft, baseline=$baselineLeft)",
            afterRightDragLeft > baselineLeft,
        )
        composeRule.onNodeWithTag("queue_swipe_1").performTouchInput { up() }
        composeRule.waitForIdle()

        // Drag left by ~35% width and hold: row must physically shift LEFT (left decreases).
        composeRule.onNodeWithTag("queue_swipe_1").performTouchInput {
            down(androidx.compose.ui.geometry.Offset(width * 0.75f, height / 2f))
            moveBy(androidx.compose.ui.geometry.Offset(-width * 0.35f, 0f))
        }
        composeRule.waitForIdle()
        val afterLeftDragLeft = composeRule.onNodeWithTag("queue_item_1").getUnclippedBoundsInRoot().left
        assertTrue(
            "Expected RTL row to move LEFT with finger (after=$afterLeftDragLeft, baseline=$baselineLeft)",
            afterLeftDragLeft < baselineLeft,
        )
        composeRule.onNodeWithTag("queue_swipe_1").performTouchInput { up() }
        composeRule.waitForIdle()
    }

    @Test
    fun `swiping to the end then dragging back before releasing does not delete`() {
        val initialTracks = (1L..4L).map { id -> track(id, "Track $id") }
        val queueState = androidx.compose.runtime.mutableStateOf(initialTracks)
        var removedCount = 0

        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Ltr, languageTag = "en") {
                QueueScreen(
                    queue = queueState.value,
                    currentTrack = queueState.value.firstOrNull(),
                    isPlaying = true,
                    isShuffleEnabled = false,
                    trackRepeatCount = 1,
                    onTogglePlayPause = {},
                    onPlayIndex = {},
                    onMoveItem = { _, _ -> },
                    onRemoveIndex = { idx ->
                        removedCount++
                        queueState.value = queueState.value.toMutableList().apply { removeAt(idx) }
                    },
                    onRestoreItem = { restoredTrack, rawIndex, _ ->
                        queueState.value = queueState.value.toMutableList().apply {
                            add(rawIndex.coerceIn(0, size), restoredTrack)
                        }
                    },
                    onSetShuffleEnabled = {},
                    onIncrementRepeatCount = {},
                    onDecrementRepeatCount = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()
        val baselineLeft = composeRule.onNodeWithTag("queue_item_1").getUnclippedBoundsInRoot().left

        // Swipe right all the way to ~90%, then drag back to ~10% WITHOUT releasing, then release.
        composeRule.onNodeWithTag("queue_swipe_1").performTouchInput {
            down(androidx.compose.ui.geometry.Offset(width * 0.05f, height / 2f))
            moveBy(androidx.compose.ui.geometry.Offset(width * 0.90f, 0f))
            moveBy(androidx.compose.ui.geometry.Offset(-width * 0.85f, 0f))
            up()
        }
        composeRule.waitForIdle()

        assertEquals("Must not delete after swiping right to end and dragging back", 0, removedCount)
        assertEquals(listOf(1L, 2L, 3L, 4L), queueState.value.map { it.id })
        composeRule.onNodeWithTag("queue_swipe_bg_1", useUnmergedTree = true).assertDoesNotExist()
        val settledAfterRight = composeRule.onNodeWithTag("queue_item_1").getUnclippedBoundsInRoot().left
        assertTrue(
            "Expected row to return to $baselineLeft, was $settledAfterRight",
            kotlin.math.abs((settledAfterRight - baselineLeft).value) <= 1f,
        )

        // Swipe left all the way to ~90%, then drag back to ~10% WITHOUT releasing, then release.
        composeRule.onNodeWithTag("queue_swipe_1").performTouchInput {
            down(androidx.compose.ui.geometry.Offset(width * 0.95f, height / 2f))
            moveBy(androidx.compose.ui.geometry.Offset(-width * 0.90f, 0f))
            moveBy(androidx.compose.ui.geometry.Offset(width * 0.85f, 0f))
            up()
        }
        composeRule.waitForIdle()

        assertEquals("Must not delete after swiping left to end and dragging back", 0, removedCount)
        assertEquals(listOf(1L, 2L, 3L, 4L), queueState.value.map { it.id })
        composeRule.onNodeWithTag("queue_swipe_bg_1", useUnmergedTree = true).assertDoesNotExist()
        val settledAfterLeft = composeRule.onNodeWithTag("queue_item_1").getUnclippedBoundsInRoot().left
        assertTrue(
            "Expected row to return to $baselineLeft, was $settledAfterLeft",
            kotlin.math.abs((settledAfterLeft - baselineLeft).value) <= 1f,
        )
    }

    @Test
    fun `clicking sequential jumps directly to the current playing song in the middle of the queue`() {
        val tracks = (1L..60L).map { id -> track(id, "Library Song $id") }
        val activeTrack = tracks[29] // Track 30 (middle of queue)
        val shuffleEnabled = androidx.compose.runtime.mutableStateOf(true)
        val shuffleOrder = buildList {
            add(29) // Active track sits at top (display index 0) in Shuffle mode
            for (i in 0 until 60) {
                if (i != 29) add(i)
            }
        }

        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Ltr, languageTag = "en") {
                QueueScreen(
                    queue = tracks,
                    currentTrack = activeTrack,
                    isPlaying = true,
                    isShuffleEnabled = shuffleEnabled.value,
                    shuffleOrder = shuffleOrder,
                    trackRepeatCount = 1,
                    onTogglePlayPause = {},
                    onPlayIndex = {},
                    onMoveItem = { _, _ -> },
                    onRemoveIndex = {},
                    onSetShuffleEnabled = { shuffleEnabled.value = it },
                    onIncrementRepeatCount = {},
                    onDecrementRepeatCount = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        // In Shuffle mode, track 30 is displayed at the top (index 0).
        composeRule.onNodeWithTag("queue_item_0").assertIsDisplayed()

        // Clicking Sequential must immediately jump to track 30's position (index 29) in the queue.
        composeRule.onNodeWithTag("queue_mode_sequential").performClick()
        composeRule.waitForIdle()

        assertEquals(false, shuffleEnabled.value)
        composeRule.onNodeWithTag("queue_item_29").assertIsDisplayed()
        composeRule.onNodeWithTag("queue_item_0").assertDoesNotExist()
    }

    @Test
    fun `deleting a song before the active track does not jump scroll position and tapping sequential refocuses`() {
        val tracks = (1L..60L).map { id -> track(id, "Song $id") }
        val queueState = androidx.compose.runtime.mutableStateOf(tracks)
        val activeTrack = tracks[39] // Track 40 (deep in queue)

        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Ltr, languageTag = "en") {
                QueueScreen(
                    queue = queueState.value,
                    currentTrack = activeTrack,
                    isPlaying = true,
                    isShuffleEnabled = false,
                    trackRepeatCount = 1,
                    onTogglePlayPause = {},
                    onPlayIndex = {},
                    onMoveItem = { _, _ -> },
                    onRemoveIndex = { idx ->
                        queueState.value = queueState.value.toMutableList().apply { removeAt(idx) }
                    },
                    onSetShuffleEnabled = {},
                    onIncrementRepeatCount = {},
                    onDecrementRepeatCount = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Initially focused on track 40 (index 39).
        composeRule.onNodeWithTag("queue_item_39").assertIsDisplayed()

        // Scroll manually all the way back to the top of the queue.
        composeRule.onNodeWithTag("queue_lazy_column").performScrollToIndex(0)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("queue_item_0").assertIsDisplayed()

        // Delete track 2 (before track 40, shifting track 40's real index from 39 -> 38).
        composeRule.onNodeWithTag("queue_swipe_1").performTouchInput {
            down(androidx.compose.ui.geometry.Offset(width * 0.85f, height / 2f))
            moveBy(androidx.compose.ui.geometry.Offset(-width * 0.70f, 0f))
            up()
        }
        composeRule.waitForIdle()

        // Scroll MUST remain at the top — deleting a song must never jump to track 40.
        assertEquals(59, queueState.value.size)
        composeRule.onNodeWithTag("queue_item_0").assertIsDisplayed()
        composeRule.onNodeWithTag("queue_item_38").assertDoesNotExist()

        // Tapping Sequential again explicitly focuses back on track 40 (now index 38).
        composeRule.onNodeWithTag("queue_mode_sequential").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("queue_item_38").assertIsDisplayed()
        composeRule.onNodeWithTag("queue_item_0").assertDoesNotExist()
    }

    @Test
    fun `clicking sequential centers onto active track even when queue sorts on a subsequent frame`() {
        val shuffledTracks = (1L..40L).map { id -> track(id, "Song $id") }
        val sortedTracks = shuffledTracks.reversed() // active track (id 10) moves from index 9 -> index 30
        val activeTrack = shuffledTracks[9] // id 10
        val queueState = androidx.compose.runtime.mutableStateOf(shuffledTracks)
        val shuffleEnabled = androidx.compose.runtime.mutableStateOf(true)

        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Ltr, languageTag = "en") {
                QueueScreen(
                    queue = queueState.value,
                    currentTrack = activeTrack,
                    isPlaying = true,
                    isShuffleEnabled = shuffleEnabled.value,
                    trackRepeatCount = 1,
                    onTogglePlayPause = {},
                    onPlayIndex = {},
                    onMoveItem = { _, _ -> },
                    onRemoveIndex = {},
                    onSetShuffleEnabled = { enabled ->
                        // Flip mode first on frame N; queue reorder arrives on frame N+1.
                        shuffleEnabled.value = enabled
                    },
                    onIncrementRepeatCount = {},
                    onDecrementRepeatCount = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("queue_item_9").assertIsDisplayed()

        // Step 1: Click Sequential -> mode becomes false before queue reorders.
        composeRule.onNodeWithTag("queue_mode_sequential").performClick()
        composeRule.waitForIdle()

        // Step 2: Queue reorders asynchronously to newest-first/reversed order (active track now at index 30).
        composeRule.runOnUiThread {
            queueState.value = sortedTracks
        }
        composeRule.waitForIdle()

        // Viewport must center onto index 30 (with Up Next visible below and item 0 scrolled above offscreen).
        composeRule.onNodeWithTag("queue_item_30").assertIsDisplayed()
        composeRule.onNodeWithTag("queue_up_next_header").assertIsDisplayed()
        composeRule.onNodeWithTag("queue_item_0").assertDoesNotExist()
    }
}
