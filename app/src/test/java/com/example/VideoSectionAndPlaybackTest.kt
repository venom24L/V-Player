package com.example

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.LayoutDirection
import androidx.core.content.ContextCompat
import androidx.test.core.app.ApplicationProvider
import com.vplayer.core.data.logging.AppErrorLog
import com.vplayer.core.data.video.VideoItem
import com.vplayer.core.data.video.VideoLibraryCache
import com.vplayer.core.data.video.VideoMediaStoreObserver
import com.vplayer.core.data.video.VideoPlaybackStore
import com.vplayer.core.data.video.VideoResumePolicy
import com.vplayer.core.data.video.VideoScanner
import com.vplayer.core.designsystem.theme.VPlayerTheme
import com.vplayer.core.player.model.PlayerUiState
import com.vplayer.feature.library.LibraryScreen
import com.vplayer.feature.library.LibraryTab
import com.vplayer.feature.library.LibraryUiState
import com.vplayer.feature.video.VideoGestureAxis
import com.vplayer.feature.video.VideoGestureController
import com.vplayer.feature.video.VideoPlayerEntryPoint
import com.vplayer.feature.video.VideoPlayerRoute
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VideoSectionAndPlaybackTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleVideo(
        id: Long,
        title: String,
        folder: String,
        folderPath: String = folder,
        dateAddedSec: Long = 100L,
        durationMs: Long = 60_000L,
        generationModified: Long = 1L,
    ) = VideoItem(
        id = id,
        title = title,
        displayName = "$title.mp4",
        contentUri = "content://media/external/video/media/$id",
        folderName = folder,
        folderPath = folderPath,
        durationMs = durationMs,
        sizeBytes = 10_000_000L,
        mimeType = "video/mp4",
        dateAddedSec = dateAddedSec,
        dateModifiedSec = dateAddedSec,
        generationModified = generationModified,
    )

    @Test
    fun videosTabIsEnabledAndNotComingSoon() {
        assertFalse(LibraryTab.VIDEOS.isComingSoon)
    }

    @Test
    fun hiltSingletonComponentIncludesVideoPlayerEntryPoint() {
        val singletonComponent = Class.forName(
            "com.example.VPlayerApplication_HiltComponents\$SingletonC",
        )
        assertTrue(
            "Expected Hilt SingletonC to implement VideoPlayerEntryPoint",
            VideoPlayerEntryPoint::class.java.isAssignableFrom(singletonComponent),
        )
    }

    @Test
    fun resumePolicyHandlesStartMiddleAndEndThresholds() {
        assertEquals(0L, VideoResumePolicy.resolveResumePositionMs(1_500L, 120_000L))
        assertEquals(42_000L, VideoResumePolicy.resolveResumePositionMs(42_000L, 120_000L))
        // Within last 3 seconds -> clear resume
        assertEquals(0L, VideoResumePolicy.resolveResumePositionMs(118_000L, 120_000L))
        // >= 95% complete -> clear resume
        assertEquals(0L, VideoResumePolicy.resolveResumePositionMs(115_000L, 120_000L))
        assertEquals(0.5f, VideoResumePolicy.progressFraction(60_000L, 120_000L), 0.001f)
    }

    @Test
    fun videoPlaybackStorePersistsResumeAndSeparateWatchTime() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("test_video_store", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val store = VideoPlaybackStore(prefs)

        val key = "content://media/external/video/media/99"
        store.savePositionMs(key, positionMs = 35_000L, durationMs = 120_000L)
        assertEquals(35_000L, store.getPositionMs(key, 120_000L))

        // Saving near the end clears resume position
        store.savePositionMs(key, positionMs = 119_000L, durationMs = 120_000L)
        assertEquals(0L, store.getPositionMs(key, 120_000L))

        // Separate watch time accumulates independently
        assertEquals(12_000L, store.addWatchTimeMs(12_000L))
        assertEquals(20_500L, store.addWatchTimeMs(8_500L))
        assertEquals(20_500L, store.totalWatchTimeMs.value)
    }

    @Test
    fun scannerSortsNewestFirstGroupsFoldersAndFiltersQuery() {
        val v1 = sampleVideo(id = 1, title = "Old Clip", folder = "Camera", dateAddedSec = 10L)
        val v2 = sampleVideo(id = 2, title = "Trip Highlight", folder = "Movies", dateAddedSec = 30L)
        val v3 = sampleVideo(id = 3, title = "New Camera", folder = "Camera", dateAddedSec = 20L)

        val sorted = VideoScanner.sortNewestFirst(listOf(v1, v2, v3))
        assertEquals(listOf(2L, 3L, 1L), sorted.map { it.id })

        val folders = VideoScanner.groupIntoFolders(listOf(v1, v2, v3))
        assertEquals(listOf("Movies", "Camera"), folders.map { it.name })
        assertEquals(listOf(3L, 1L), folders[1].videos.map { it.id })

        val filtered = VideoScanner.filterVideos(sorted, "trip")
        assertEquals(listOf(2L), filtered.map { it.id })
        val byFolder = VideoScanner.filterVideos(sorted, "camera")
        assertEquals(listOf(3L, 1L), byFolder.map { it.id })
    }

    @Test
    fun incrementalMergeAddsUpdatesDeletesAndPreservesUnchangedItems() {
        val v1Old = sampleVideo(id = 1, title = "Old Title", folder = "Camera", dateAddedSec = 10L, generationModified = 2L)
        val v2Keep = sampleVideo(id = 2, title = "Unchanged", folder = "Movies", dateAddedSec = 25L, generationModified = 2L)
        val v3Deleted = sampleVideo(id = 3, title = "Deleted", folder = "Camera", dateAddedSec = 30L, generationModified = 2L)

        val v1Updated = sampleVideo(id = 1, title = "Renamed Title", folder = "Camera", dateAddedSec = 10L, generationModified = 5L)
        val v4Added = sampleVideo(id = 4, title = "Brand New", folder = "Downloads", dateAddedSec = 40L, generationModified = 6L)

        val result = VideoScanner.mergeIncrementalVideos(
            existing = listOf(v1Old, v2Keep, v3Deleted),
            changedOrAdded = listOf(v1Updated, v4Added),
            presentIds = setOf(1L, 2L, 4L),
        )

        assertEquals(1, result.addedCount)
        assertEquals(1, result.updatedCount)
        assertEquals(1, result.deletedCount)
        assertEquals(listOf(4L, 2L, 1L), result.mergedVideos.map { it.id })
        assertEquals("Renamed Title", result.mergedVideos.first { it.id == 1L }.title)
        assertSame(v2Keep, result.mergedVideos.first { it.id == 2L })
    }

    @Test
    fun videoObserverAndCacheOperateSafely() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val observer = VideoMediaStoreObserver(context.contentResolver, debounceMs = 100L)
        try {
            observer.start(scope) {}
            observer.stop()
        } finally {
            scope.cancel()
        }

        VideoLibraryCache.clear()
        assertFalse(VideoLibraryCache.hasLoadedOnce)
        assertEquals(0L, VideoLibraryCache.lastGeneration)

        val sample = listOf(sampleVideo(id = 7, title = "Cached", folder = "DCIM", generationModified = 12L))
        VideoLibraryCache.update(sample, newGeneration = 12L)
        assertTrue(VideoLibraryCache.hasLoadedOnce)
        assertEquals(12L, VideoLibraryCache.lastGeneration)
        assertEquals(sample, VideoLibraryCache.videos.value)
        VideoLibraryCache.clear()
    }

    @Test
    fun gestureControllerMapsLeftToBrightnessRightToVolumeAndHorizontalToSeek() {
        val controller = VideoGestureController(touchSlopPx = 10f)

        // Left vertical drag -> brightness
        controller.beginDrag(initialX = 100f, widthPx = 1000f, heightPx = 1000f)
        val brightnessAxis = controller.onDragDelta(deltaX = 0f, deltaY = -80f)
        assertEquals(VideoGestureAxis.VERTICAL_BRIGHTNESS, brightnessAxis)
        assertTrue(controller.computeVerticalLevel(startLevel = 0.5f, minLevel = 0.02f) > 0.5f)
        controller.endDrag()

        // Right vertical drag -> volume
        controller.beginDrag(initialX = 800f, widthPx = 1000f, heightPx = 1000f)
        val volumeAxis = controller.onDragDelta(deltaX = 0f, deltaY = -80f)
        assertEquals(VideoGestureAxis.VERTICAL_VOLUME, volumeAxis)
        assertTrue(controller.computeVerticalLevel(startLevel = 0.5f, minLevel = 0f) > 0.5f)
        controller.endDrag()

        // Horizontal drag -> seek
        controller.beginDrag(initialX = 500f, widthPx = 1000f, heightPx = 1000f)
        val seekAxis = controller.onDragDelta(deltaX = 120f, deltaY = 5f)
        assertEquals(VideoGestureAxis.HORIZONTAL_SEEK, seekAxis)
        assertTrue(controller.computeSeekTargetMs(startPositionMs = 30_000L, durationMs = 120_000L) > 30_000L)
        controller.endDrag()
    }

    @Test
    fun lastCrashIsPersistedIncludedInReportAndExportedToFile() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        AppErrorLog.init(context, versionName = "1.0", versionCode = 1L)
        AppErrorLog.clear()

        AppErrorLog.logFatalSync(
            tag = "VideoPlayerTest",
            message = "Simulated video crash",
            throwable = IllegalStateException("Boom on open"),
        )

        val crashFile = File(context.filesDir, "vplayer_last_crash.txt")
        assertTrue(crashFile.exists())
        assertTrue(AppErrorLog.lastCrashText.value.contains("Simulated video crash"))
        assertTrue(AppErrorLog.lastCrashText.value.contains("Boom on open"))

        val shareReport = AppErrorLog.buildShareReport()
        assertTrue(shareReport.contains("Last Fatal Crash:"))
        assertTrue(shareReport.contains("Simulated video crash"))

        val exportedFile = AppErrorLog.createLastCrashShareFile(context)
        assertTrue(exportedFile.exists())
        val exportedContent = exportedFile.readText(Charsets.UTF_8)
        assertTrue(exportedContent.contains("V-Player Last Crash Report"))
        assertTrue(exportedContent.contains("Simulated video crash"))

        AppErrorLog.clear()
        assertEquals("", AppErrorLog.lastCrashText.value)
        assertFalse(crashFile.exists())
    }

    @Test
    @Config(application = android.app.Application::class)
    fun videoPlayerRouteHandlesMissingEntryPointWithErrorOverlayInsteadOfCrash() {
        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl) {
                VideoPlayerRoute(
                    videoUri = Uri.parse("content://media/external/video/media/999999"),
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("video_player_root").assertIsDisplayed()
        composeRule.onNodeWithTag("video_error_overlay").assertIsDisplayed()
    }

    @Test
    fun videoPlayerRouteMountsWithRealHiltEntryPointWithoutCrashing() {
        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl) {
                VideoPlayerRoute(
                    videoUri = Uri.parse("content://media/external/video/media/999999"),
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("video_player_root").assertIsDisplayed()
    }

    @Test
    fun videosTabShowsRealContentOrPermissionStateInRtl() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val hasPerm = ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.READ_MEDIA_VIDEO,
        ) == PackageManager.PERMISSION_GRANTED

        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl) {
                LibraryScreen(
                    uiState = LibraryUiState.Content(selectedTab = LibraryTab.VIDEOS),
                    playerState = PlayerUiState(),
                    snackbarHostState = SnackbarHostState(),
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
                    onSetRingtone = {},
                    onDeleteTrack = {},
                    onTogglePlayPause = {},
                    onSkipNext = {},
                    onOpenFullPlayer = {},
                    videoPlayTimeMs = 90_000L,
                )
            }
        }

        composeRule.onNodeWithTag("videos_tab_content").assertIsDisplayed()
        if (!hasPerm) {
            composeRule.onNodeWithTag("video_permission_denied_state").assertIsDisplayed()
            composeRule.onNodeWithTag("video_permission_grant_button").assertIsDisplayed()
        }
    }

    @Test
    fun videosTabIsPinnedToPhysicalRightWithDividerInRtl() {
        assertVideosTabPinnedRight(LayoutDirection.Rtl)
    }

    @Test
    fun videosTabIsPinnedToPhysicalRightWithDividerInLtr() {
        assertVideosTabPinnedRight(LayoutDirection.Ltr)
    }

    private fun assertVideosTabPinnedRight(direction: LayoutDirection) {
        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = direction) {
                LibraryScreen(
                    uiState = LibraryUiState.Content(selectedTab = LibraryTab.TRACKS),
                    playerState = PlayerUiState(),
                    snackbarHostState = SnackbarHostState(),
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
                    onSetRingtone = {},
                    onDeleteTrack = {},
                    onTogglePlayPause = {},
                    onSkipNext = {},
                    onOpenFullPlayer = {},
                )
            }
        }
        composeRule.waitForIdle()

        val barBounds = composeRule.onNodeWithTag("library_tabs_bar").assertIsDisplayed().getUnclippedBoundsInRoot()
        val dividerBounds = composeRule.onNodeWithTag("library_tab_videos_divider").assertIsDisplayed().getUnclippedBoundsInRoot()
        val videosBounds = composeRule.onNodeWithTag("library_tab_videos").assertIsDisplayed().getUnclippedBoundsInRoot()

        assertTrue(
            "Expected divider left (${dividerBounds.left}) < videos left (${videosBounds.left}) in $direction",
            dividerBounds.left < videosBounds.left,
        )
        assertTrue(
            "Expected videos right (${videosBounds.right}) near tabs bar right (${barBounds.right}) in $direction",
            videosBounds.right.value >= barBounds.right.value - 24f,
        )
    }
}
