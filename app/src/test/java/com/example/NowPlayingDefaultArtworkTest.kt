package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color as AndroidColor
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.media3.common.MediaMetadata
import androidx.test.core.app.ApplicationProvider
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.designsystem.theme.VPlayerTheme
import com.vplayer.core.designsystem.theme.VPlayerThemePresets
import com.vplayer.core.designsystem.theme.VPlayerThemeSpec
import com.vplayer.core.designsystem.theme.VPlayerThemeStyle
import com.vplayer.core.player.model.PlayerUiState
import com.vplayer.core.player.service.DefaultVinylArtwork
import com.vplayer.core.player.service.NotificationArtworkBitmapLoader
import com.vplayer.feature.player.HalftoneArtworkHelper
import com.vplayer.feature.player.NowPlayingScreen
import com.vplayer.feature.player.PlayerScreenUiState
import com.vplayer.core.designsystem.R as DsR
import com.vplayer.feature.library.AlbumArtThumbnail
import com.vplayer.feature.library.MiniPlayerBar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w360dp-h800dp-xhdpi")
class NowPlayingDefaultArtworkTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleTrack(id: Long, dateModifiedSec: Long = 100L) = MediaTrack(
        id = id,
        title = "Cosmic Track $id",
        artist = "Artist $id",
        album = "Album",
        folderName = "Music",
        folderPath = "/storage/emulated/0/Music",
        durationMs = 210_000L,
        sizeBytes = 4_200_000L,
        mimeType = "audio/mpeg",
        dateAddedSec = id,
        dateModifiedSec = dateModifiedSec,
        contentUri = "content://media/external/audio/media/$id",
        albumArtUri = null,
    )

    @Test
    fun `missing cover in dark theme displays blended default artwork inside slot with no dotted box or overlap`() {
        val track = sampleTrack(id = 701L)
        composeRule.setContent {
            VPlayerTheme(
                darkTheme = true,
                layoutDirection = LayoutDirection.Rtl,
                languageTag = "ar",
                themeSpec = VPlayerThemeSpec(presetId = VPlayerThemePresets.ID_NOTHING_BLACK),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(top = 24.dp),
                ) {
                    renderNowPlaying(track)
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("np_default_artwork").assertIsDisplayed()
        composeRule.onNodeWithTag("np_dotted_artwork_frame").assertDoesNotExist()
        composeRule.onNodeWithTag("np_album_art").assertHasNoClickAction()
        composeRule.onNodeWithTag("np_track_title").assertIsDisplayed()
        composeRule.onNodeWithTag("np_play_pause_button").assertIsDisplayed()
        assertStrictlyBoundedInSlot()
    }

    @Test
    fun `missing cover in navy dark preset displays blended default artwork without dotted frame`() {
        val track = sampleTrack(id = 704L)
        composeRule.setContent {
            VPlayerTheme(
                darkTheme = true,
                layoutDirection = LayoutDirection.Rtl,
                languageTag = "ar",
                themeSpec = VPlayerThemeSpec(presetId = VPlayerThemePresets.ID_NAVY),
            ) {
                Box(modifier = Modifier.fillMaxSize()) {
                    renderNowPlaying(track)
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("np_default_artwork").assertIsDisplayed()
        composeRule.onNodeWithTag("np_dotted_artwork_frame").assertDoesNotExist()
        assertStrictlyBoundedInSlot()
    }

    @Test
    fun `missing cover in light theme displays blended default artwork inside slot with no dotted box or overlap`() {
        val track = sampleTrack(id = 702L)
        composeRule.setContent {
            VPlayerTheme(
                darkTheme = false,
                layoutDirection = LayoutDirection.Ltr,
                languageTag = "en",
                themeSpec = VPlayerThemeSpec(presetId = VPlayerThemePresets.ID_LIGHT),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(top = 24.dp),
                ) {
                    renderNowPlaying(track)
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("np_default_artwork").assertIsDisplayed()
        composeRule.onNodeWithTag("np_dotted_artwork_frame").assertDoesNotExist()
        composeRule.onNodeWithTag("np_album_art").assertHasNoClickAction()
        composeRule.onNodeWithTag("np_track_title").assertIsDisplayed()
        composeRule.onNodeWithTag("np_play_pause_button").assertIsDisplayed()
        assertStrictlyBoundedInSlot()
    }

    @Test
    fun `track with embedded artwork preserves dotted frame and does not use default artwork`() {
        val track = sampleTrack(id = 703L, dateModifiedSec = 999L)
        val embedded = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888).apply {
            eraseColor(AndroidColor.rgb(210, 60, 40))
        }.asImageBitmap()
        HalftoneArtworkHelper.cacheArtworkForTest(
            trackId = track.id,
            dateModifiedSec = track.dateModifiedSec,
            sizeBytes = track.sizeBytes,
            original = embedded,
        )

        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Ltr, languageTag = "en") {
                Box(modifier = Modifier.fillMaxSize()) {
                    renderNowPlaying(track)
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("np_dotted_artwork_frame").assertIsDisplayed()
        composeRule.onNodeWithTag("np_default_artwork").assertDoesNotExist()
    }

    @Test
    fun `drawable resource decodes cleanly as valid WebP and notification loader stays unchanged`() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val resId = DsR.drawable.ic_default_cover_emblem
        assertTrue("Expected valid ic_default_cover_emblem drawable resource", resId != 0)
        val rawBytes = context.resources.openRawResource(resId).use { it.readBytes() }
        assertTrue("Expected non-empty WebP resource", rawBytes.size > 12)
        assertEquals("RIFF", String(rawBytes, 0, 4, Charsets.US_ASCII))
        assertEquals("WEBP", String(rawBytes, 8, 4, Charsets.US_ASCII))
        val decoded = BitmapFactory.decodeResource(context.resources, resId)
        assertNotNull("Expected ic_default_cover_emblem WebP resource to decode", decoded)

        // Notification artwork loader must continue returning the dark vinyl fallback, untouched
        val notifLoader = NotificationArtworkBitmapLoader(context)
        val notifBitmap = notifLoader.loadBitmapFromMetadata(MediaMetadata.EMPTY).get()
        assertEquals(DefaultVinylArtwork.DEFAULT_NOTIFICATION_PX, notifBitmap.width)
        notifLoader.release()
    }

    @Test
    fun `library thumbnail and mini player render default emblem across dark, navy, dark red, and light themes`() {
        val track = sampleTrack(id = 705L)
        val presets = listOf(
            VPlayerThemePresets.ID_NOTHING_BLACK to true,
            VPlayerThemePresets.ID_NAVY to true,
            VPlayerThemePresets.ID_DARK_RED to true,
            VPlayerThemePresets.ID_LIGHT to false,
        )
        composeRule.setContent {
            Column(modifier = Modifier.fillMaxSize()) {
                presets.forEach { (presetId, isDark) ->
                    VPlayerTheme(
                        darkTheme = isDark,
                        layoutDirection = LayoutDirection.Ltr,
                        languageTag = "en",
                        themeSpec = VPlayerThemeSpec(presetId = presetId),
                    ) {
                        Column {
                            AlbumArtThumbnail(
                                albumArtUri = null,
                                contentDescription = track.title,
                                size = 48.dp,
                            )
                            MiniPlayerBar(
                                playerState = PlayerUiState(
                                    currentTrack = track,
                                    queue = listOf(track),
                                    isPlaying = false,
                                    positionMs = 45_000L,
                                    durationMs = track.durationMs,
                                ),
                                onTogglePlayPause = {},
                                onSkipNext = {},
                                onOpenFullPlayer = {},
                            )
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        // Each preset renders AlbumArtThumbnail + MiniPlayerBar AlbumArtThumbnail (2 emblems per preset = 8 nodes)
        composeRule.onAllNodesWithTag("default_cover_emblem", useUnmergedTree = true).onFirst().assertIsDisplayed()
        assertEquals(
            presets.size * 2,
            composeRule.onAllNodesWithTag("default_cover_emblem", useUnmergedTree = true).fetchSemanticsNodes().size,
        )
    }

    @androidx.compose.runtime.Composable
    private fun renderNowPlaying(track: MediaTrack) {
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

    private fun assertStrictlyBoundedInSlot() {
        val headerBounds = composeRule.onNodeWithTag("np_pull_down_header").getUnclippedBoundsInRoot()
        val artBounds = composeRule.onNodeWithTag("np_album_art").getUnclippedBoundsInRoot()
        val titleBounds = composeRule.onNodeWithTag("np_track_title").getUnclippedBoundsInRoot()
        val pullAreaBounds = composeRule.onNodeWithTag("np_pull_down_area").getUnclippedBoundsInRoot()

        assertTrue("Art top >= header bottom", artBounds.top >= headerBounds.bottom - 1.dp)
        assertTrue("Art bottom <= title top", artBounds.bottom <= titleBounds.top + 1.dp)
        assertTrue("Art top >= slot top", artBounds.top >= pullAreaBounds.top - 1.dp)
        assertTrue("Art bottom <= slot bottom", artBounds.bottom <= pullAreaBounds.bottom + 1.dp)
    }

    @Test
    fun `velvet dusk song artwork toggles between heart frame and rounded frame`() {
        val track = sampleTrack(id = 709L)
        var showHeart by androidx.compose.runtime.mutableStateOf(true)
        composeRule.setContent {
            VPlayerTheme(
                darkTheme = true,
                layoutDirection = LayoutDirection.Rtl,
                languageTag = "ar",
                themeSpec = VPlayerThemeSpec(
                    themeStyle = VPlayerThemeStyle.VELVET_DUSK,
                    showMiniPlayerHeart = showHeart,
                ),
            ) {
                Box(modifier = Modifier.fillMaxSize()) {
                    renderNowPlaying(track)
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("np_heart_artwork_frame").assertIsDisplayed()
        composeRule.onNodeWithTag("np_rounded_artwork_frame").assertDoesNotExist()

        composeRule.runOnIdle { showHeart = false }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("np_rounded_artwork_frame").assertIsDisplayed()
        composeRule.onNodeWithTag("np_heart_artwork_frame").assertDoesNotExist()
    }
}
