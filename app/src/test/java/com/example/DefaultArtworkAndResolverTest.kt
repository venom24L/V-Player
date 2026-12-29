package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color as AndroidColor
import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.vplayer.core.data.local.mediastore.ArtworkResolver
import com.vplayer.core.data.local.mediastore.DefaultArtworkConfig
import com.vplayer.core.data.local.mediastore.DefaultArtworkStorage
import com.vplayer.core.data.local.mediastore.EmbeddedTrackArtwork
import com.vplayer.core.data.local.mediastore.ResolvedArtwork
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.designsystem.theme.DefaultArtworkUiState
import com.vplayer.core.designsystem.theme.VPlayerTheme
import com.vplayer.core.designsystem.theme.VPlayerThemeSpec
import com.vplayer.core.player.engine.AppPreferencesStore
import com.vplayer.core.player.model.PlayerUiState
import com.vplayer.feature.library.AlbumArtThumbnail
import com.vplayer.feature.library.ThemeSettingsScreen
import com.vplayer.feature.player.HalftoneArtworkHelper
import com.vplayer.feature.player.NowPlayingScreen
import com.vplayer.feature.player.PlayerScreenUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
class DefaultArtworkAndResolverTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `ArtworkResolver enforces strict priority custom over file over default over logo`() {
        val defaultV1 = DefaultArtworkConfig(uri = "/data/user/0/app/files/default_artwork/default_cover_100.jpg", version = 100L)
        val defaultV2 = DefaultArtworkConfig(uri = "/data/user/0/app/files/default_artwork/default_cover_200.jpg", version = 200L)

        // 1. Custom cover always wins
        val custom = ArtworkResolver.resolve(
            customCoverPath = "/data/user/0/app/files/track_covers/cover_1_10.jpg",
            fileArtworkUri = "vplayer-art://1?v=10&src=content%3A%2F%2Faudio%2F1",
            defaultArtwork = defaultV1,
        )
        assertTrue(custom is ResolvedArtwork.CustomCover)

        // Changing default artwork never alters custom cover resolution or cache key
        val customAfterDefaultChange = ArtworkResolver.resolve(
            customCoverPath = "/data/user/0/app/files/track_covers/cover_1_10.jpg",
            fileArtworkUri = "vplayer-art://1?v=10&src=content%3A%2F%2Faudio%2F1",
            defaultArtwork = defaultV2,
        )
        assertEquals(custom, customAfterDefaultChange)

        // 2. File artwork beats default cover and logo
        val fileArt = ArtworkResolver.resolve(
            customCoverPath = null,
            fileArtworkUri = "vplayer-art://2?v=20&src=content%3A%2F%2Faudio%2F2",
            defaultArtwork = defaultV1,
        )
        assertTrue(fileArt is ResolvedArtwork.FileArtwork)
        val fileArtAfterDefaultChange = ArtworkResolver.resolve(
            customCoverPath = null,
            fileArtworkUri = "vplayer-art://2?v=20&src=content%3A%2F%2Faudio%2F2",
            defaultArtwork = defaultV2,
        )
        assertEquals(fileArt, fileArtAfterDefaultChange)

        // Shared MediaStore albumart URI is ignored so unrelated tracks never share wrong art
        val ignoredShared = ArtworkResolver.resolve(
            customCoverPath = null,
            fileArtworkUri = "${EmbeddedTrackArtwork.SHARED_ALBUM_ART_PREFIX}/99",
            defaultArtwork = defaultV1,
        )
        assertTrue(ignoredShared is ResolvedArtwork.DefaultCover)

        // 3. Default cover beats logo when no custom or file cover exists
        val def1 = ArtworkResolver.resolve(
            customCoverPath = null,
            fileArtworkUri = null,
            defaultArtwork = defaultV1,
        )
        val def2 = ArtworkResolver.resolve(
            customCoverPath = null,
            fileArtworkUri = null,
            defaultArtwork = defaultV2,
        )
        assertTrue(def1 is ResolvedArtwork.DefaultCover)
        assertTrue(def2 is ResolvedArtwork.DefaultCover)
        assertNotEquals(
            (def1 as ResolvedArtwork.DefaultCover).cacheKey,
            (def2 as ResolvedArtwork.DefaultCover).cacheKey,
        )

        // Same URI with bumped version must still produce a new cache key
        val def1Bumped = ArtworkResolver.resolve(
            customCoverPath = null,
            fileArtworkUri = null,
            defaultArtwork = defaultV1.copy(version = 999L),
        ) as ResolvedArtwork.DefaultCover
        assertNotEquals(def1.cacheKey, def1Bumped.cacheKey)

        // 4. Logo fallback when everything is null/blank
        val logo = ArtworkResolver.resolve(
            customCoverPath = "  ",
            fileArtworkUri = "",
            defaultArtwork = DefaultArtworkConfig(uri = null, version = 0L),
        )
        assertEquals(ResolvedArtwork.LogoFallback, logo)
    }

    @Test
    fun `AppPreferencesStore persists default_artwork_uri and resets cleanly`() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        val store = AppPreferencesStore(context, Dispatchers.IO)

        store.setDefaultArtwork(uri = null, version = 10L)
        val initial = store.preferencesFlow.first()
        assertNull(initial.defaultArtworkUri)

        val expectedPath = "/data/user/0/com.example/files/default_artwork/default_cover_12345.jpg"
        store.setDefaultArtwork(uri = expectedPath, version = 12345L)
        val saved = store.preferencesFlow.first()
        assertEquals(expectedPath, saved.defaultArtworkUri)
        assertEquals(12345L, saved.defaultArtworkVersion)

        // Reset theme colors must NOT erase the user's chosen default cover
        store.resetThemeToDefault()
        val afterThemeReset = store.preferencesFlow.first()
        assertEquals(expectedPath, afterThemeReset.defaultArtworkUri)

        // Explicit reset clears default_artwork_uri and bumps version
        store.setDefaultArtwork(uri = null, version = 99999L)
        val afterClear = store.preferencesFlow.first()
        assertNull(afterClear.defaultArtworkUri)
        assertEquals(99999L, afterClear.defaultArtworkVersion)
    }

    @Test
    fun `DefaultArtworkStorage copies downscales replaces old file and deletes cleanly`(): Unit = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        val sourceFile = File(context.cacheDir, "picked_default_source.png")
        val bigBitmap = Bitmap.createBitmap(1600, 800, Bitmap.Config.ARGB_8888).apply {
            eraseColor(AndroidColor.rgb(30, 120, 200))
        }
        FileOutputStream(sourceFile).use { out ->
            bigBitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        bigBitmap.recycle()

        val firstPath = DefaultArtworkStorage.copyAndDownscale(
            context = context,
            sourceUri = Uri.fromFile(sourceFile),
            timestampMs = 1001L,
        )
        assertNotNull(firstPath)
        val firstFile = File(firstPath!!)
        assertTrue(firstFile.exists())

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(firstFile.absolutePath, bounds)
        assertTrue("Expected longest edge <= 1024", maxOf(bounds.outWidth, bounds.outHeight) <= 1024)

        // Second import removes the first file so internal storage never accumulates stale images
        val secondPath = DefaultArtworkStorage.copyAndDownscale(
            context = context,
            sourceUri = Uri.fromFile(sourceFile),
            timestampMs = 2002L,
        )
        assertNotNull(secondPath)
        assertFalse(firstFile.exists())
        assertTrue(File(secondPath!!).exists())

        DefaultArtworkStorage.deleteStoredDefaultArtwork(context)
        assertFalse(File(secondPath).exists())
        sourceFile.delete()
    }

    @Test
    fun `ThemeSettingsScreen Background tab renders Dark and Light previews and pick and reset controls`() {
        var pickCount = 0
        var resetCount = 0

        composeRule.setContent {
            VPlayerTheme(
                darkTheme = true,
                layoutDirection = LayoutDirection.Rtl,
                languageTag = "ar",
            ) {
                ThemeSettingsScreen(
                    themeSpec = VPlayerThemeSpec.Default,
                    defaultArtworkUri = null,
                    defaultArtworkVersion = 0L,
                    onSelectPreset = {},
                    onSelectAccentColor = {},
                    onSelectBackgroundColor = {},
                    onSelectCardColor = {},
                    onSelectCornerStyle = {},
                    onFontScaleChange = {},
                    onPickBackgroundImage = {},
                    onRemoveBackgroundImage = {},
                    onDimPercentChange = {},
                    onPickDefaultArtwork = { pickCount++ },
                    onResetDefaultArtwork = { resetCount++ },
                    onResetToDefault = {},
                    onDismiss = {},
                )
            }
        }

        composeRule.onNodeWithTag("theme_tab_background").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("theme_default_artwork_preview_dark").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("theme_default_artwork_preview_light").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("theme_default_artwork_pick_button").performScrollTo().assertIsEnabled().performClick()
        composeRule.onNodeWithTag("theme_default_artwork_reset_button").performScrollTo().assertIsNotEnabled()
        assertEquals(1, pickCount)
        assertEquals(0, resetCount)
    }

    @Test
    fun `ThemeSettingsScreen enables reset button when default artwork is configured`() {
        var resetCount = 0
        composeRule.setContent {
            VPlayerTheme(
                darkTheme = false,
                layoutDirection = LayoutDirection.Ltr,
                languageTag = "en",
            ) {
                ThemeSettingsScreen(
                    themeSpec = VPlayerThemeSpec.Default,
                    defaultArtworkUri = "/data/user/0/app/files/default_artwork/default_cover_55.jpg",
                    defaultArtworkVersion = 55L,
                    onSelectPreset = {},
                    onSelectAccentColor = {},
                    onSelectBackgroundColor = {},
                    onSelectCardColor = {},
                    onSelectCornerStyle = {},
                    onFontScaleChange = {},
                    onPickBackgroundImage = {},
                    onRemoveBackgroundImage = {},
                    onDimPercentChange = {},
                    onPickDefaultArtwork = {},
                    onResetDefaultArtwork = { resetCount++ },
                    onResetToDefault = {},
                    onDismiss = {},
                )
            }
        }

        composeRule.onNodeWithTag("theme_tab_background").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("theme_default_artwork_reset_button")
            .performScrollTo()
            .assertIsEnabled()
            .performClick()
        assertEquals(1, resetCount)
    }

    @Test
    fun `NowPlaying and AlbumArtThumbnail use default cover only when track lacks custom or file art`() {
        val trackWithoutArt = MediaTrack(
            id = 881L,
            title = "No Cover Song",
            artist = "Artist",
            album = "Album",
            folderName = "Music",
            folderPath = "/storage/emulated/0/Music",
            durationMs = 180_000L,
            sizeBytes = 3_000_000L,
            mimeType = "audio/mpeg",
            dateAddedSec = 1L,
            dateModifiedSec = 1L,
            contentUri = "content://media/external/audio/media/881",
            albumArtUri = null,
        )
        val trackWithEmbeddedArt = trackWithoutArt.copy(id = 882L, dateModifiedSec = 77L)
        HalftoneArtworkHelper.cacheArtworkForTest(
            trackId = trackWithEmbeddedArt.id,
            dateModifiedSec = trackWithEmbeddedArt.dateModifiedSec,
            sizeBytes = trackWithEmbeddedArt.sizeBytes,
            original = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply {
                eraseColor(AndroidColor.RED)
            }.asImageBitmap(),
        )

        composeRule.setContent {
            VPlayerTheme(
                darkTheme = true,
                layoutDirection = LayoutDirection.Ltr,
                languageTag = "en",
                defaultArtwork = DefaultArtworkUiState(
                    uri = "/nonexistent/default_cover_99.jpg",
                    version = 99L,
                ),
            ) {
                Column(modifier = Modifier.fillMaxSize()) {
                    AlbumArtThumbnail(
                        albumArtUri = null,
                        contentDescription = trackWithoutArt.title,
                        size = 48.dp,
                    )
                    NowPlayingScreen(
                        uiState = PlayerScreenUiState(
                            playerState = PlayerUiState(
                                currentTrack = trackWithEmbeddedArt,
                                queue = listOf(trackWithEmbeddedArt),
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
        composeRule.waitForIdle()

        // Track without art attempts to render the configured default cover image
        composeRule.onNodeWithTag("default_cover_image", useUnmergedTree = true).assertIsDisplayed()
        // Track with embedded art still keeps its dotted artwork frame and never shows default cover
        composeRule.onNodeWithTag("np_dotted_artwork_frame").assertIsDisplayed()
        composeRule.onNodeWithTag("np_default_artwork_image").assertDoesNotExist()
    }

    @Test
    fun `artwork cache keys include id dateModified and size and invalidateTrack evicts halftone cache`() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val trackId = 9942L
        val modSec = 1_700_000_000L

        val keySmall = EmbeddedTrackArtwork.cacheKeyFor(trackId, modSec, sizeBytes = 100_000L)
        val keyLarge = EmbeddedTrackArtwork.cacheKeyFor(trackId, modSec, sizeBytes = 104_857L)
        assertNotEquals("Same id+dateModified with different size must have distinct cache key", keySmall, keyLarge)

        val uriSmall = EmbeddedTrackArtwork.buildUri(
            trackId = trackId,
            dateModifiedSec = modSec,
            contentUri = "content://media/external/audio/media/$trackId",
            sizeBytes = 100_000L,
        )
        val uriLarge = EmbeddedTrackArtwork.buildUri(
            trackId = trackId,
            dateModifiedSec = modSec,
            contentUri = "content://media/external/audio/media/$trackId",
            sizeBytes = 104_857L,
        )
        assertNotEquals(uriSmall, uriLarge)
        assertEquals(104_857L, EmbeddedTrackArtwork.parseUri(uriLarge)?.sizeBytes)

        val resolvedSmall = ArtworkResolver.resolveForFields(
            trackId = trackId,
            dateModifiedSec = modSec,
            contentUri = "content://media/external/audio/media/$trackId",
            albumArtUri = null,
            coverPath = null,
            defaultArtwork = DefaultArtworkConfig(),
            sizeBytes = 100_000L,
        ) as ResolvedArtwork.FileArtwork
        val resolvedLarge = ArtworkResolver.resolveForFields(
            trackId = trackId,
            dateModifiedSec = modSec,
            contentUri = "content://media/external/audio/media/$trackId",
            albumArtUri = null,
            coverPath = null,
            defaultArtwork = DefaultArtworkConfig(),
            sizeBytes = 104_857L,
        ) as ResolvedArtwork.FileArtwork
        assertNotEquals(resolvedSmall.cacheKey, resolvedLarge.cacheKey)

        HalftoneArtworkHelper.cacheArtworkForTest(
            trackId = trackId,
            dateModifiedSec = modSec,
            sizeBytes = 100_000L,
            original = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply {
                eraseColor(AndroidColor.BLUE)
            }.asImageBitmap(),
        )
        assertNotNull(HalftoneArtworkHelper.peekCachedForTest(trackId, modSec, 100_000L))
        assertNull(HalftoneArtworkHelper.peekCachedForTest(trackId, modSec, 104_857L))

        EmbeddedTrackArtwork.invalidateTrack(context, trackId)
        assertNull(HalftoneArtworkHelper.peekCachedForTest(trackId, modSec, 100_000L))
        val keyAfterInvalidate = EmbeddedTrackArtwork.cacheKeyFor(trackId, modSec, sizeBytes = 100_000L)
        assertNotEquals(keySmall, keyAfterInvalidate)
    }
}
