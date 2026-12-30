package com.example

import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.LayoutDirection
import androidx.core.content.ContextCompat
import androidx.test.core.app.ApplicationProvider
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import com.vplayer.core.data.logging.AppErrorLog
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.data.video.TrashedVideoItem
import com.vplayer.core.data.video.VideoItem
import com.vplayer.core.data.video.VideoLibraryCache
import com.vplayer.core.data.video.VideoMediaStoreObserver
import com.vplayer.core.data.video.VideoPlaybackStore
import com.vplayer.core.data.video.VideoResumePolicy
import com.vplayer.core.data.video.VideoScanner
import com.vplayer.core.designsystem.theme.VPlayerTheme
import com.vplayer.core.player.model.PlayerUiState
import com.vplayer.feature.library.HiddenFilesScreen
import com.vplayer.feature.library.LibraryScreen
import com.vplayer.feature.library.LibraryTab
import com.vplayer.feature.library.LibraryUiState
import com.vplayer.feature.library.RecentlyDeletedScreen
import com.vplayer.feature.video.VideoGestureAxis
import com.vplayer.feature.video.VideoGestureController
import com.vplayer.feature.video.VideoPlayerContent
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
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
    fun gestureControllerMapsVerticalToDragAndHorizontalToSeekWithoutVolumeOrBrightness() {
        val controller = VideoGestureController(touchSlopPx = 10f)

        // Downward vertical drag -> VERTICAL_DRAG (positive deltaY)
        controller.beginDrag(initialX = 100f, widthPx = 1000f, heightPx = 1000f)
        val downAxis = controller.onDragDelta(deltaX = 0f, deltaY = 80f)
        assertEquals(VideoGestureAxis.VERTICAL_DRAG, downAxis)
        assertEquals(80f, controller.deltaY, 0.01f)
        controller.endDrag()

        // Upward vertical drag -> VERTICAL_DRAG (negative deltaY)
        controller.beginDrag(initialX = 800f, widthPx = 1000f, heightPx = 1000f)
        val upAxis = controller.onDragDelta(deltaX = 0f, deltaY = -90f)
        assertEquals(VideoGestureAxis.VERTICAL_DRAG, upAxis)
        assertEquals(-90f, controller.deltaY, 0.01f)
        controller.endDrag()

        // Horizontal drag -> seek (axis stays locked even with later vertical delta)
        controller.beginDrag(initialX = 500f, widthPx = 1000f, heightPx = 1000f)
        val seekAxis = controller.onDragDelta(deltaX = 120f, deltaY = 5f)
        assertEquals(VideoGestureAxis.HORIZONTAL_SEEK, seekAxis)
        assertEquals(VideoGestureAxis.HORIZONTAL_SEEK, controller.onDragDelta(deltaX = 10f, deltaY = 200f))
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

    @Test
    fun videoPlaybackStoreHidesRestoresAndTracksTrashSeparately() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("test_video_hide_trash", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val store = VideoPlaybackStore(prefs)

        val v1 = sampleVideo(id = 11L, title = "Clip A", folder = "Camera")
        val v2 = sampleVideo(id = 12L, title = "Clip B", folder = "Movies")

        store.hideVideos(listOf(v1))
        assertTrue(store.isHidden(v1))
        assertFalse(store.isHidden(v2))
        assertEquals(listOf(11L), store.hiddenVideos.value.map { it.id })

        store.unhideVideo(v1.stableKey)
        assertFalse(store.isHidden(v1))
        assertTrue(store.hiddenVideos.value.isEmpty())

        store.markVideosTrashed(listOf(v2), trashedAtMs = 1_000L)
        assertEquals(listOf(12L), store.trashedVideos.value.map { it.video.id })
        store.removeTrashedVideosByKeys(listOf(v2.stableKey))
        assertTrue(store.trashedVideos.value.isEmpty())
    }

    @Test
    fun videoItemIsMp4DetectsExtensionAndMimeTypeAccurately() {
        val mp4ByExt = sampleVideo(id = 1L, title = "a", folder = "DCIM").copy(
            displayName = "movie.MP4",
            mimeType = "application/octet-stream",
        )
        val mp4ByMime = sampleVideo(id = 2L, title = "b", folder = "DCIM").copy(
            displayName = "movie",
            mimeType = "video/mp4",
        )
        val mkv = sampleVideo(id = 3L, title = "c", folder = "DCIM").copy(
            displayName = "clip.mkv",
            mimeType = "video/x-matroska",
        )
        assertTrue(mp4ByExt.isMp4)
        assertTrue(mp4ByMime.isMp4)
        assertFalse(mkv.isMp4)
    }

    @Test
    fun videosTabLongPressShowsThreeBottomActionsAndMp4ButtonOpensEditDialog() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(android.Manifest.permission.READ_MEDIA_VIDEO)

        var mp4Title = "Family Trip"
        var mp4DisplayName = "Family Trip.mp4"
        var updateCalledCount = 0

        val fakeProvider = object : android.content.ContentProvider() {
            override fun onCreate(): Boolean = true
            override fun query(
                uri: Uri,
                projection: Array<out String>?,
                selection: String?,
                selectionArgs: Array<out String>?,
                sortOrder: String?,
            ): android.database.Cursor {
                val cols = projection ?: arrayOf(android.provider.MediaStore.Video.Media._ID)
                val cursor = android.database.MatrixCursor(cols)
                if (selection?.contains("GENERATION_MODIFIED", ignoreCase = true) == true) {
                    return cursor
                }
                fun rowFor(
                    id: Long,
                    title: String,
                    displayName: String,
                    folder: String,
                    mime: String,
                    dateAdded: Long,
                ): Array<Any?> = Array(cols.size) { idx ->
                    when (cols[idx]) {
                        android.provider.MediaStore.Video.Media._ID -> id
                        android.provider.MediaStore.Video.Media.TITLE -> title
                        android.provider.MediaStore.Video.Media.DISPLAY_NAME -> displayName
                        android.provider.MediaStore.Video.Media.DURATION -> 60_000L
                        android.provider.MediaStore.Video.Media.SIZE -> 10_000_000L
                        android.provider.MediaStore.Video.Media.MIME_TYPE -> mime
                        android.provider.MediaStore.Video.Media.DATE_ADDED -> dateAdded
                        android.provider.MediaStore.Video.Media.DATE_MODIFIED -> dateAdded
                        android.provider.MediaStore.Video.Media.WIDTH -> 1280
                        android.provider.MediaStore.Video.Media.HEIGHT -> 720
                        android.provider.MediaStore.Video.Media.GENERATION_MODIFIED -> 5L
                        android.provider.MediaStore.Video.Media.RELATIVE_PATH -> "$folder/"
                        android.provider.MediaStore.Video.Media.BUCKET_DISPLAY_NAME -> folder
                        else -> null
                    }
                }
                cursor.addRow(rowFor(201L, mp4Title, mp4DisplayName, "Camera", "video/mp4", 50L))
                cursor.addRow(rowFor(202L, "Sample MKV", "Sample MKV.mkv", "Downloads", "video/x-matroska", 40L))
                return cursor
            }

            override fun getType(uri: Uri): String = "video/mp4"
            override fun insert(uri: Uri, values: android.content.ContentValues?): Uri? = null
            override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
            override fun update(
                uri: Uri,
                values: android.content.ContentValues?,
                selection: String?,
                selectionArgs: Array<out String>?,
            ): Int {
                updateCalledCount++
                values?.getAsString(android.provider.MediaStore.Video.Media.TITLE)?.let { mp4Title = it }
                values?.getAsString(android.provider.MediaStore.Video.Media.DISPLAY_NAME)?.let { mp4DisplayName = it }
                return 1
            }
        }
        val info = android.content.pm.ProviderInfo().apply {
            authority = android.provider.MediaStore.AUTHORITY
            exported = true
        }
        fakeProvider.attachInfo(app, info)
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal(
            android.provider.MediaStore.AUTHORITY,
            fakeProvider,
        )

        val mp4Video = sampleVideo(id = 201L, title = "Family Trip", folder = "Camera", dateAddedSec = 50L)
        VideoLibraryCache.clear()
        val store = VideoPlaybackStore.getInstance(app)
        store.unhideVideos(store.hiddenVideos.value.map { it.stableKey })
        store.removeTrashedVideosByKeys(store.trashedVideos.value.map { it.video.stableKey })

        try {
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
                    )
                }
            }
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                VideoLibraryCache.videos.value.size == 2
            }
            composeRule.waitForIdle()

            // MP4 shows edit button; MKV does not
            composeRule.onNodeWithTag("video_edit_mp4_201").assertIsDisplayed()
            composeRule.onNodeWithTag("video_edit_mp4_202").assertDoesNotExist()

            // Tapping MP4 edit button opens dialog and saves via MediaStore update
            composeRule.onNodeWithTag("video_edit_mp4_201").performClick()
            composeRule.onNodeWithTag("mp4_edit_dialog").assertIsDisplayed()
            composeRule.onNodeWithTag("mp4_edit_input").assertIsDisplayed()
            composeRule.onNodeWithTag("mp4_edit_save_button").performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) { updateCalledCount > 0 }
            assertEquals("Family Trip.mp4", mp4DisplayName)
            composeRule.waitForIdle()

            // Long-press enters multi-select and reveals the 3 bottom actions
            composeRule.onNodeWithTag("video_item_201").performTouchInput { longClick() }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("video_selection_bar").assertIsDisplayed()
            composeRule.onNodeWithTag("video_selection_bottom_bar").assertIsDisplayed()
            composeRule.onNodeWithTag("video_action_hide").assertIsDisplayed()
            composeRule.onNodeWithTag("video_action_share").assertIsDisplayed()
            composeRule.onNodeWithTag("video_action_delete").assertIsDisplayed()

            // Hide removes video strictly from app view and adds it to Hidden store
            composeRule.onNodeWithTag("video_action_hide").performClick()
            composeRule.waitForIdle()
            assertTrue(store.isHidden(mp4Video))
            store.unhideVideo(mp4Video.stableKey)
        } finally {
            VideoLibraryCache.clear()
        }
    }

    @Test
    fun hiddenFilesScreenDisplaysHiddenVideosAndRestoresOnTap() {
        val hiddenVideo = sampleVideo(id = 301L, title = "Secret Clip", folder = "Private")
        var restoredVideo: VideoItem? = null

        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl) {
                HiddenFilesScreen(
                    hiddenTracks = emptyList(),
                    hiddenVideos = listOf(hiddenVideo),
                    onUnhideTrack = {},
                    onUnhideVideo = { restoredVideo = it },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("hidden_section_video_header").assertIsDisplayed()
        composeRule.onNodeWithTag("hidden_video_row_301").assertIsDisplayed()
        composeRule.onNodeWithTag("hidden_video_unhide_301").performClick()
        assertEquals(301L, restoredVideo?.id)
    }

    @Test
    fun recentlyDeletedScreenSplitsAudioAndVideoWithRemainingDaysAndActions() {
        val nowMs = 1_700_000_000_000L
        val fiveDaysMs = 5L * 24L * 60L * 60L * 1_000L
        val audio = MediaTrack(
            id = 401L,
            title = "Deleted Song",
            artist = "Artist",
            album = "Album",
            folderName = "Music",
            folderPath = "Music",
            durationMs = 180_000L,
            sizeBytes = 3_000_000L,
            mimeType = "audio/mpeg",
            dateAddedSec = 10L,
            contentUri = "content://media/external/audio/media/401",
            albumArtUri = null,
            isTrashed = true,
            trashedAtMs = nowMs,
            trashExpiresAtMs = nowMs + fiveDaysMs,
        )
        val trashedVideo = TrashedVideoItem(
            video = sampleVideo(id = 501L, title = "Deleted Video", folder = "Camera"),
            trashedAtMs = nowMs,
            expiresAtMs = nowMs + fiveDaysMs,
        )
        var restoredVideoId: Long? = null
        var deletedVideoId: Long? = null

        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl) {
                RecentlyDeletedScreen(
                    trashedTracks = listOf(audio),
                    trashedVideos = listOf(trashedVideo),
                    nowMs = nowMs,
                    onRestoreTrack = {},
                    onPermanentDeleteTrack = {},
                    onRestoreVideo = { restoredVideoId = it.video.id },
                    onPermanentDeleteVideo = { deletedVideoId = it.video.id },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Starts on Audio section
        composeRule.onNodeWithTag("trash_section_tabs").assertIsDisplayed()
        composeRule.onNodeWithTag("trash_tab_audio").assertIsDisplayed()
        composeRule.onNodeWithTag("trash_tab_video").assertIsDisplayed()
        composeRule.onNodeWithTag("trash_track_row_401").assertIsDisplayed()

        // Switch to Video section
        composeRule.onNodeWithTag("trash_tab_video").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("trash_video_row_501").assertIsDisplayed()
        composeRule.onNodeWithTag("trash_video_days_501", useUnmergedTree = true).assertIsDisplayed()

        composeRule.onNodeWithTag("trash_video_restore_501").performClick()
        assertEquals(501L, restoredVideoId)

        composeRule.onNodeWithTag("trash_video_delete_501").performClick()
        assertEquals(501L, deletedVideoId)
    }

    @Test
    @Config(qualifiers = "w360dp-h780dp")
    fun videoPlayerTopMoreMenuShowsEditInfoAndDeleteAndOpensDialogs() {
        val sample = sampleVideo(id = 601L, title = "Ocean Sunrise Very Long Title For Checking Top Bar", folder = "Camera")
        var savedTitle: String? = null
        var deleteRequested = false
        var closeNonce = 0

        composeRule.setContent {
            var meta by remember { mutableStateOf(sample) }
            var editCloseNonce by remember { mutableStateOf(0) }
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl) {
                VideoPlayerContent(
                    videoMeta = meta,
                    videoTitle = meta.title,
                    currentVideoKey = meta.stableKey,
                    isPlaying = false,
                    isBuffering = false,
                    currentPosMs = 15_000L,
                    durationMs = 90_000L,
                    resumedFromMs = 0L,
                    showResumeBadge = false,
                    playbackError = null,
                    playlistVideos = listOf(meta),
                    isSavingEdit = false,
                    editCloseNonce = editCloseNonce,
                    snackbarHostState = SnackbarHostState(),
                    currentPositionProvider = { 15_000L },
                    durationProvider = { 90_000L },
                    onTogglePlayPause = {},
                    onSeekTo = {},
                    onSeekRelative = {},
                    onSelectSpeed = {},
                    onToggleOrientation = {},
                    onRetry = {},
                    onSelectPlaylistVideo = {},
                    onSaveEdit = { newTitle ->
                        savedTitle = newTitle
                        meta = meta.copy(title = newTitle)
                        closeNonce++
                        editCloseNonce = closeNonce
                    },
                    onDeleteVideo = { deleteRequested = true },
                    onPlaylistSheetOpened = {},
                    onDismiss = {},
                    videoSurfaceContent = {},
                )
            }
        }
        composeRule.waitForIdle()

        val rootBounds = composeRule.onNodeWithTag("video_player_root").assertIsDisplayed().getUnclippedBoundsInRoot()
        val moreButton = composeRule.onNodeWithTag("video_more_menu_button").assertIsDisplayed()
        val moreBounds = moreButton.getUnclippedBoundsInRoot()
        assertTrue(
            "Expected 3-dots menu (${moreBounds.left}..${moreBounds.right}) inside root (${rootBounds.left}..${rootBounds.right})",
            moreBounds.left >= rootBounds.left && moreBounds.right <= rootBounds.right,
        )

        moreButton.performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("video_menu_edit_item").assertIsDisplayed()
        composeRule.onNodeWithTag("video_menu_info_item").assertIsDisplayed()
        composeRule.onNodeWithTag("video_menu_delete_item").assertIsDisplayed()

        // Delete item invokes delete callback
        composeRule.onNodeWithTag("video_menu_delete_item").performClick()
        composeRule.waitForIdle()
        assertTrue(deleteRequested)

        // File Info item opens Info dialog
        composeRule.onNodeWithTag("video_more_menu_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("video_menu_info_item").performClick()
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            runCatching { composeRule.onNodeWithTag("video_info_dialog").assertIsDisplayed(); true }.getOrDefault(false)
        }
        composeRule.onNodeWithTag("video_info_close_button").performClick()
        composeRule.waitForIdle()

        // Edit Info item opens Edit dialog & saves
        composeRule.onNodeWithTag("video_more_menu_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("video_menu_edit_item").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("video_edit_dialog").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("video_edit_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("video_edit_input").performTextReplacement("Renamed Sunset")
        composeRule.onNodeWithTag("video_edit_save_button").performClick()
        composeRule.waitForIdle()
        assertEquals("Renamed Sunset", savedTitle)
        composeRule.onNodeWithTag("video_edit_dialog").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w360dp-h780dp")
    fun videoPlayerSwipeUpOpensPlaylistSheetAndSwipeDownDismisses() {
        val v1 = sampleVideo(id = 701L, title = "First Clip", folder = "Camera", dateAddedSec = 50L)
        val v2 = sampleVideo(id = 702L, title = "Second Clip", folder = "Camera", dateAddedSec = 40L)

        var selectedVideo: VideoItem? = null
        var dismissed = false
        composeRule.setContent {
            var current by remember { mutableStateOf(v1) }
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl) {
                VideoPlayerContent(
                    videoMeta = current,
                    videoTitle = current.title,
                    currentVideoKey = current.stableKey,
                    isPlaying = true,
                    isBuffering = false,
                    currentPosMs = 5_000L,
                    durationMs = 60_000L,
                    resumedFromMs = 0L,
                    showResumeBadge = false,
                    playbackError = null,
                    playlistVideos = listOf(v1, v2),
                    isSavingEdit = false,
                    editCloseNonce = 0,
                    snackbarHostState = SnackbarHostState(),
                    currentPositionProvider = { 5_000L },
                    durationProvider = { 60_000L },
                    onTogglePlayPause = {},
                    onSeekTo = {},
                    onSeekRelative = {},
                    onSelectSpeed = {},
                    onToggleOrientation = {},
                    onRetry = {},
                    onSelectPlaylistVideo = { picked ->
                        selectedVideo = picked
                        current = picked
                    },
                    onSaveEdit = {},
                    onDeleteVideo = {},
                    onPlaylistSheetOpened = {},
                    onDismiss = { dismissed = true },
                    videoSurfaceContent = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Swipe up -> opens videos playlist sheet (and no volume/brightness HUD)
        composeRule.onNodeWithTag("video_player_body").performTouchInput {
            swipeUp(startY = bottom * 0.80f, endY = top + 120f, durationMillis = 150L)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("video_hud_volume").assertDoesNotExist()
        composeRule.onNodeWithTag("video_hud_brightness").assertDoesNotExist()
        composeRule.onNodeWithTag("video_player_list_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("video_sheet_item_702").assertIsDisplayed()

        // Select second clip -> switches in place and closes sheet
        composeRule.onNodeWithTag("video_sheet_item_702").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("video_player_list_sheet").assertDoesNotExist()
        assertEquals(702L, selectedVideo?.id)
        assertFalse(dismissed)

        // Swipe down -> pulls player body down and closes on full pull down
        composeRule.onNodeWithTag("video_player_body").performTouchInput {
            swipeDown(startY = top + 140f, endY = bottom - 40f, durationMillis = 180L)
        }
        composeRule.waitUntil(timeoutMillis = 3_000L) { dismissed }
        assertTrue(dismissed)
    }
}
