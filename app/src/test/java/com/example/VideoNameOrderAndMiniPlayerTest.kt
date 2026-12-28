package com.example

import android.app.Application
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.MediaStore
import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.LayoutDirection
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.vplayer.core.data.local.db.TrackEntity
import com.vplayer.core.data.local.db.VPlayerDatabase
import com.vplayer.core.data.local.mediastore.IncrementalLibrarySync
import com.vplayer.core.data.local.mediastore.MediaStoreTrackFingerprint
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.data.model.MediaTrackSource
import com.vplayer.core.data.model.MediaType
import com.vplayer.core.data.video.VideoItem
import com.vplayer.core.data.video.VideoLibraryCache
import com.vplayer.core.data.video.VideoMetadataEditResult
import com.vplayer.core.data.video.VideoPlaybackStore
import com.vplayer.core.data.video.VideoScanResult
import com.vplayer.core.data.video.VideoScanner
import com.vplayer.core.designsystem.theme.VPlayerTheme
import com.vplayer.core.player.model.PlayerUiState
import com.vplayer.feature.library.LibraryScreen
import com.vplayer.feature.library.LibraryTab
import com.vplayer.feature.library.LibraryUiState
import com.vplayer.feature.video.VideoPlayerContent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VideoNameOrderAndMiniPlayerTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val defaultScannerInvoker = VideoScanner.mediaScannerInvoker

    @After
    fun tearDown() {
        VideoScanner.mediaScannerInvoker = defaultScannerInvoker
        VideoLibraryCache.clear()
    }

    private data class FakeVideoRow(
        var id: Long,
        var title: String,
        var displayName: String,
        var folder: String,
        var dateAddedSec: Long,
        var dateModifiedSec: Long,
        var generationModified: Long,
        var dataPath: String,
    )

    private fun registerFakeVideoProvider(
        app: Application,
        rows: MutableList<FakeVideoRow>,
        revertTitleOnUpdateTo: String? = null,
        bumpDateAddedOnUpdateTo: Long? = null,
        bumpDateModifiedOnUpdateTo: Long? = null,
        assignNewIdOnUpdateTo: Long? = null,
    ) {
        val provider = object : ContentProvider() {
            override fun onCreate(): Boolean = true

            override fun query(
                uri: Uri,
                projection: Array<out String>?,
                selection: String?,
                selectionArgs: Array<out String>?,
                sortOrder: String?,
            ): Cursor {
                val cols = projection ?: arrayOf(MediaStore.Video.Media._ID)
                val cursor = MatrixCursor(cols)
                val parsedId = runCatching { ContentUris.parseId(uri) }.getOrNull()
                val filtered = when {
                    parsedId != null && parsedId > 0L -> rows.filter { it.id == parsedId }
                    selection?.contains(MediaStore.Video.Media.GENERATION_MODIFIED) == true &&
                        !selectionArgs.isNullOrEmpty() -> {
                        val minGen = selectionArgs[0].toLongOrNull() ?: 0L
                        rows.filter { it.generationModified > minGen }
                    }
                    selection == "${MediaStore.Video.Media._ID} = ?" && !selectionArgs.isNullOrEmpty() -> {
                        val targetId = selectionArgs[0].toLongOrNull() ?: -1L
                        rows.filter { it.id == targetId }
                    }
                    else -> rows.toList()
                }
                for (row in filtered) {
                    val values = Array<Any?>(cols.size) { idx ->
                        when (cols[idx]) {
                            MediaStore.Video.Media._ID -> row.id
                            MediaStore.Video.Media.TITLE -> row.title
                            MediaStore.Video.Media.DISPLAY_NAME -> row.displayName
                            MediaStore.Video.Media.DURATION -> 60_000L
                            MediaStore.Video.Media.SIZE -> 5_000_000L
                            MediaStore.Video.Media.MIME_TYPE -> "video/mp4"
                            MediaStore.Video.Media.DATE_ADDED -> row.dateAddedSec
                            MediaStore.Video.Media.DATE_MODIFIED -> row.dateModifiedSec
                            MediaStore.Video.Media.WIDTH -> 1280
                            MediaStore.Video.Media.HEIGHT -> 720
                            MediaStore.Video.Media.GENERATION_MODIFIED -> row.generationModified
                            MediaStore.Video.Media.RELATIVE_PATH -> "${row.folder}/"
                            MediaStore.Video.Media.BUCKET_DISPLAY_NAME -> row.folder
                            MediaStore.Video.Media.DATA -> row.dataPath
                            else -> null
                        }
                    }
                    cursor.addRow(values)
                }
                return cursor
            }

            override fun getType(uri: Uri): String = "video/mp4"
            override fun insert(uri: Uri, values: ContentValues?): Uri? = null
            override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

            override fun update(
                uri: Uri,
                values: ContentValues?,
                selection: String?,
                selectionArgs: Array<out String>?,
            ): Int {
                val targetId = runCatching { ContentUris.parseId(uri) }.getOrNull() ?: return 0
                val row = rows.firstOrNull { it.id == targetId } ?: return 0
                val newDisplayName = values?.getAsString(MediaStore.Video.Media.DISPLAY_NAME)
                val newTitle = values?.getAsString(MediaStore.Video.Media.TITLE)
                if (!newDisplayName.isNullOrBlank()) {
                    row.displayName = newDisplayName
                    row.dataPath = File(File(row.dataPath).parentFile, newDisplayName).absolutePath
                }
                // Simulate MediaProvider restoring stale embedded MP4 TITLE on re-index.
                row.title = revertTitleOnUpdateTo ?: newTitle ?: row.title
                if (bumpDateAddedOnUpdateTo != null) {
                    row.dateAddedSec = bumpDateAddedOnUpdateTo
                }
                if (bumpDateModifiedOnUpdateTo != null) {
                    row.dateModifiedSec = bumpDateModifiedOnUpdateTo
                }
                if (assignNewIdOnUpdateTo != null) {
                    row.id = assignNewIdOnUpdateTo
                }
                row.generationModified += 5L
                return 1
            }
        }
        val info = ProviderInfo().apply {
            authority = MediaStore.AUTHORITY
            exported = true
        }
        provider.attachInfo(app, info)
        ShadowContentResolver.registerProviderInternal(MediaStore.AUTHORITY, provider)
    }

    @Test
    fun videoRenameSurvivesStaleTitleRestartAndRefreshWithoutJumpingToTop() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).grantPermissions(
            android.Manifest.permission.READ_MEDIA_VIDEO,
            android.Manifest.permission.READ_EXTERNAL_STORAGE,
        )
        val prefs = app.getSharedPreferences("test_video_rename_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val initialStore = VideoPlaybackStore(prefs)

        val rows = mutableListOf(
            FakeVideoRow(
                id = 101L,
                title = "Old Embedded Title",
                displayName = "Old Clip.mp4",
                folder = "Camera",
                dateAddedSec = 100L,
                dateModifiedSec = 100L,
                generationModified = 2L,
                dataPath = "/storage/emulated/0/DCIM/Camera/Old Clip.mp4",
            ),
            FakeVideoRow(
                id = 102L,
                title = "Newer Clip",
                displayName = "Newer Clip.mp4",
                folder = "Camera",
                dateAddedSec = 500L,
                dateModifiedSec = 500L,
                generationModified = 2L,
                dataPath = "/storage/emulated/0/DCIM/Camera/Newer Clip.mp4",
            ),
        )
        registerFakeVideoProvider(
            app = app,
            rows = rows,
            revertTitleOnUpdateTo = "Old Embedded Title",
            bumpDateAddedOnUpdateTo = 9_999L,
            bumpDateModifiedOnUpdateTo = 9_999L,
        )

        var scannedPaths: List<String> = emptyList()
        VideoScanner.mediaScannerInvoker = { _, paths, _, callback ->
            scannedPaths = paths.toList()
            paths.forEach { path ->
                val uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, 101L)
                callback(path, uri)
            }
        }

        // 1. Initial scan -> Newer (500) before Older (100)
        val initialScan = VideoScanner.syncVideosIncremental(
            context = app,
            existingVideos = emptyList(),
            lastGeneration = 0L,
            store = initialStore,
        ) as VideoScanResult.Success
        assertEquals(listOf(102L, 101L), initialScan.videos.map { it.id })
        val olderVideo = initialScan.videos.first { it.id == 101L }

        // 2. Rename older video while MediaProvider reverts TITLE to old tag and bumps DATE_ADDED/DATE_MODIFIED
        val editResult = VideoScanner.updateVideoMetadata(
            context = app,
            video = olderVideo,
            newTitle = "Beach Sunset",
            store = initialStore,
        ) as VideoMetadataEditResult.Success
        assertTrue(
            "MediaScannerConnection.scanFile must be called with the renamed path",
            scannedPaths.any { it.endsWith("Beach Sunset.mp4") },
        )
        assertEquals("Beach Sunset", editResult.updatedVideo.title)
        assertEquals("Beach Sunset.mp4", editResult.updatedVideo.displayName)
        assertEquals(100L, editResult.updatedVideo.dateAddedSec)

        // 3. Simulate app close & reopen: clear in-memory cache + create a brand new VideoPlaybackStore instance
        VideoLibraryCache.clear()
        val reopenedStore = VideoPlaybackStore(prefs)

        // 4. Full refresh after reopen
        val afterRestartScan = VideoScanner.syncVideosIncremental(
            context = app,
            existingVideos = emptyList(),
            lastGeneration = 0L,
            store = reopenedStore,
        ) as VideoScanResult.Success
        assertEquals(listOf(102L, 101L), afterRestartScan.videos.map { it.id })
        val reloaded = afterRestartScan.videos.first { it.id == 101L }
        assertEquals("Beach Sunset", reloaded.title)
        assertEquals(100L, reloaded.dateAddedSec)

        // 5. Incremental refresh with bumped GENERATION_MODIFIED and stale TITLE still keeps new name & old date
        rows.first { it.id == 101L }.apply {
            title = "Old Embedded Title"
            dateAddedSec = 12_000L
            dateModifiedSec = 12_000L
            generationModified = afterRestartScan.newGeneration + 10L
        }
        val incrementalScan = VideoScanner.syncVideosIncremental(
            context = app,
            existingVideos = afterRestartScan.videos,
            lastGeneration = afterRestartScan.newGeneration,
            store = reopenedStore,
        ) as VideoScanResult.Success
        assertEquals(listOf(102L, 101L), incrementalScan.videos.map { it.id })
        val afterInc = incrementalScan.videos.first { it.id == 101L }
        assertEquals("Beach Sunset", afterInc.title)
        assertEquals(100L, afterInc.dateAddedSec)

        // 6. External rename changing DISPLAY_NAME drops stale override cleanly
        rows.first { it.id == 101L }.apply {
            displayName = "External Gallery Name.mp4"
            title = "Old Embedded Title"
            generationModified = incrementalScan.newGeneration + 10L
        }
        val externalRenameScan = VideoScanner.syncVideosIncremental(
            context = app,
            existingVideos = incrementalScan.videos,
            lastGeneration = incrementalScan.newGeneration,
            store = reopenedStore,
        ) as VideoScanResult.Success
        assertEquals(
            "External Gallery Name",
            externalRenameScan.videos.first { it.id == 101L }.title,
        )
    }

    @Test
    fun videoRenameWithNewMediaStoreIdMigratesResumeAndPreservesOriginalDate() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).grantPermissions(
            android.Manifest.permission.READ_MEDIA_VIDEO,
            android.Manifest.permission.READ_EXTERNAL_STORAGE,
        )
        val prefs = app.getSharedPreferences("test_video_new_id_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val store = VideoPlaybackStore(prefs)

        val rows = mutableListOf(
            FakeVideoRow(
                id = 201L,
                title = "Old Name",
                displayName = "Old Name.mp4",
                folder = "Movies",
                dateAddedSec = 100L,
                dateModifiedSec = 100L,
                generationModified = 3L,
                dataPath = "/storage/emulated/0/Movies/Old Name.mp4",
            ),
            FakeVideoRow(
                id = 202L,
                title = "Recent Movie",
                displayName = "Recent Movie.mp4",
                folder = "Movies",
                dateAddedSec = 500L,
                dateModifiedSec = 500L,
                generationModified = 3L,
                dataPath = "/storage/emulated/0/Movies/Recent Movie.mp4",
            ),
        )
        registerFakeVideoProvider(
            app = app,
            rows = rows,
            revertTitleOnUpdateTo = "Old Name",
            bumpDateAddedOnUpdateTo = 8_000L,
            bumpDateModifiedOnUpdateTo = 8_000L,
            assignNewIdOnUpdateTo = 901L,
        )
        VideoScanner.mediaScannerInvoker = { _, paths, _, callback ->
            val newUri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, 901L)
            paths.forEach { callback(it, newUri) }
        }

        val initial = VideoScanner.syncVideosIncremental(app, emptyList(), 0L, store) as VideoScanResult.Success
        val oldItem = initial.videos.first { it.id == 201L }
        store.savePositionMs(oldItem.stableKey, 25_000L, 60_000L)

        val edit = VideoScanner.updateVideoMetadata(app, oldItem, "Renamed Movie", store) as VideoMetadataEditResult.Success
        assertEquals(901L, edit.updatedVideo.id)
        assertEquals("Renamed Movie", edit.updatedVideo.title)
        assertEquals(100L, edit.updatedVideo.dateAddedSec)

        // Close & reopen store + refresh
        VideoLibraryCache.clear()
        val reopenedStore = VideoPlaybackStore(prefs)
        assertEquals(25_000L, reopenedStore.getPositionMs(edit.updatedVideo.stableKey, 60_000L))

        val refreshed = VideoScanner.syncVideosIncremental(app, emptyList(), 0L, reopenedStore) as VideoScanResult.Success
        assertEquals(listOf(202L, 901L), refreshed.videos.map { it.id })
        val reloaded = refreshed.videos.first { it.id == 901L }
        assertEquals("Renamed Movie", reloaded.title)
        assertEquals(100L, reloaded.dateAddedSec)
    }

    @Test
    fun audioRenameAndReopenDatabasePreservesOriginalDateAddedAndOrder() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbFile = context.getDatabasePath("test_preserve_date_added.db")
        dbFile.parentFile?.mkdirs()
        dbFile.delete()
        File("${dbFile.path}-wal").delete()
        File("${dbFile.path}-shm").delete()

        fun openDb() = Room.databaseBuilder(context, VPlayerDatabase::class.java, dbFile.absolutePath)
            .allowMainThreadQueries()
            .build()

        var db = openDb()
        try {
            val olderTrack = TrackEntity(
                id = 10L,
                title = "Old Song",
                artist = "Artist A",
                album = "Album A",
                folderName = "Music",
                folderPath = "Music",
                duration = 200_000L,
                size = 4_000_000L,
                mimeType = "audio/mpeg",
                dateAdded = 100L,
                dateModified = 100L,
                uri = "content://media/external/audio/media/10",
                albumArtUri = "vplayer-art://10?v=100",
                mediaType = MediaType.AUDIO.name,
                source = MediaTrackSource.MEDIASTORE.name,
                fileName = "Old Song.mp3",
                playCount = 7,
                isFavorite = true,
            )
            val newerTrack = olderTrack.copy(
                id = 20L,
                title = "New Song",
                uri = "content://media/external/audio/media/20",
                albumArtUri = "vplayer-art://20?v=500",
                dateAdded = 500L,
                dateModified = 500L,
                fileName = "New Song.mp3",
                playCount = 0,
                isFavorite = false,
            )
            db.trackDao().insertNewTracks(listOf(olderTrack, newerTrack))

            // Edit older song simulating MediaStore creating a new ID (30) with bumped DATE_ADDED & DATE_MODIFIED
            val newIdTrackPreInsertedByScanner = olderTrack.copy(
                id = 30L,
                title = "Renamed Song",
                fileName = "Renamed Song.mp3",
                dateAdded = 9_999L,
                dateModified = 9_999L,
                uri = "content://media/external/audio/media/30",
                albumArtUri = "vplayer-art://30?v=9999",
                playCount = 0,
                isFavorite = false,
            )
            db.trackDao().insertNewTracks(listOf(newIdTrackPreInsertedByScanner))

            db.trackDao().applyTrackFileRenameAndMetadataUpdate(
                trackId = 10L,
                newTitle = "Renamed Song",
                newFileName = "Renamed Song.mp3",
                newSizeBytes = 4_010_000L,
                newDateModifiedSec = 9_999L,
                newUri = "content://media/external/audio/media/30",
                newAlbumArtUri = "vplayer-art://30?v=9999",
                fontKey = null,
                durationFallbackMs = 200_000L,
                newTrackId = 30L,
                donorTrackIds = listOf(10L),
            )

            // Close and reopen Room database (simulating closing and reopening app)
            db.close()
            db = openDb()

            // Simulate post-reopen MediaStore refresh reporting new DATE_ADDED = 12_345L
            db.trackDao().applyIncrementalSync(
                newTracks = emptyList(),
                updatedTracks = listOf(
                    newIdTrackPreInsertedByScanner.copy(dateAdded = 12_345L, dateModified = 12_345L),
                ),
                deletedIds = emptyList(),
            )

            val orderedDesc = db.trackDao().observeTracksByDateDesc(MediaType.AUDIO.name).first()
            assertEquals(listOf(20L, 30L), orderedDesc.map { it.id })
            val renamed = orderedDesc.first { it.id == 30L }
            assertEquals("Renamed Song", renamed.title)
            assertEquals(100L, renamed.dateAdded)
            assertEquals(7, renamed.playCount)
            assertTrue(renamed.isFavorite)
        } finally {
            db.close()
            dbFile.delete()
        }
    }

    @Test
    fun incrementalSyncIgnoresNewerMediaStoreDateAddedWhenRoomPreservedOriginal() {
        val existing = TrackEntity(
            id = 55L,
            title = "Edited Song",
            artist = "Artist",
            album = "Album",
            folderName = "Music",
            folderPath = "Music",
            duration = 180_000L,
            size = 3_000_000L,
            mimeType = "audio/mpeg",
            dateAdded = 100L,
            dateModified = 9_000L,
            uri = "content://media/external/audio/media/55",
            albumArtUri = "vplayer-art://55?v=9000",
            fileName = "Edited Song.mp3",
        )
        val candidate = MediaStoreTrackFingerprint(
            id = 55L,
            duration = 180_000L,
            size = 3_000_000L,
            dateAdded = 9_000L,
            dateModified = 9_000L,
            mimeType = "audio/mpeg",
            folderPath = "Music",
            contentUri = "content://media/external/audio/media/55",
        )
        assertFalse(IncrementalLibrarySync.needsFullRead(existing, candidate))
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp")
    fun miniPlayerIsHiddenOnVideosTabAndVisibleOnTracksTab() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).grantPermissions(
            android.Manifest.permission.READ_MEDIA_VIDEO,
            android.Manifest.permission.READ_EXTERNAL_STORAGE,
        )
        val sampleVideos = (1..10).map { i ->
            VideoItem(
                id = 100L + i,
                title = "Video Clip $i",
                displayName = "Video Clip $i.mp4",
                contentUri = "content://media/external/video/media/${100L + i}",
                folderName = "Camera",
                folderPath = "DCIM/Camera",
                durationMs = 60_000L,
                sizeBytes = 4_000_000L,
                mimeType = "video/mp4",
                dateAddedSec = 1_000L - i,
                dateModifiedSec = 1_000L - i,
            )
        }
        val activeSong = MediaTrack(
            id = 77L,
            title = "Active Song",
            artist = "V-Player Artist",
            album = "Singles",
            folderName = "Music",
            folderPath = "Music",
            durationMs = 210_000L,
            sizeBytes = 5_000_000L,
            mimeType = "audio/mpeg",
            dateAddedSec = 500L,
            contentUri = "content://media/external/audio/media/77",
            albumArtUri = null,
        )
        val sampleRows = sampleVideos.map { v ->
            FakeVideoRow(
                id = v.id,
                title = v.title,
                displayName = v.displayName,
                folder = v.folderName,
                dateAddedSec = v.dateAddedSec,
                dateModifiedSec = v.dateModifiedSec,
                generationModified = 5L,
                dataPath = "/storage/emulated/0/DCIM/Camera/${v.displayName}",
            )
        }.toMutableList()
        registerFakeVideoProvider(app = app, rows = sampleRows)
        val liveFlow = MutableStateFlow(
            PlayerUiState(
                currentTrack = activeSong,
                isPlaying = true,
                positionMs = 30_000L,
                durationMs = 210_000L,
            ),
        )
        val selectedTab = MutableStateFlow(LibraryTab.VIDEOS)
        VideoLibraryCache.update(sampleVideos, newGeneration = 5L)

        composeRule.setContent {
            val tab = selectedTab.value
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl) {
                LibraryScreen(
                    uiState = LibraryUiState.Content(
                        selectedTab = tab,
                        tracks = listOf(activeSong),
                    ),
                    playerState = PlayerUiState(currentTrack = null),
                    livePlayerStateFlow = liveFlow,
                    snackbarHostState = SnackbarHostState(),
                    onRequestPermission = {},
                    onRefresh = {},
                    onSelectTab = { selectedTab.value = it },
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

        // Completely hidden on the Videos tab even when an audio track is active
        assertTrue(composeRule.onAllNodesWithTag("mini_player_bar").fetchSemanticsNodes().isEmpty())
        composeRule.onNodeWithTag("video_all_list").performScrollToIndex(sampleVideos.lastIndex)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("video_item_${sampleVideos.last().id}").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp")
    fun miniPlayerRemainsVisibleOnTracksTabWithLivePlayerState() {
        val activeSong = MediaTrack(
            id = 77L,
            title = "Active Song",
            artist = "V-Player Artist",
            album = "Singles",
            folderName = "Music",
            folderPath = "Music",
            durationMs = 210_000L,
            sizeBytes = 5_000_000L,
            mimeType = "audio/mpeg",
            dateAddedSec = 500L,
            contentUri = "content://media/external/audio/media/77",
            albumArtUri = null,
        )
        val liveFlow = MutableStateFlow(
            PlayerUiState(
                currentTrack = activeSong,
                isPlaying = true,
                positionMs = 30_000L,
                durationMs = 210_000L,
            ),
        )
        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl) {
                LibraryScreen(
                    uiState = LibraryUiState.Content(
                        selectedTab = LibraryTab.TRACKS,
                        tracks = listOf(activeSong),
                    ),
                    playerState = PlayerUiState(currentTrack = null),
                    livePlayerStateFlow = liveFlow,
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
        composeRule.onNodeWithTag("mini_player_bar").assertIsDisplayed()
    }

    @Test
    fun fullscreenVideoPlayerDoesNotDisplayMiniPlayer() {
        val video = VideoItem(
            id = 501L,
            title = "Fullscreen Clip",
            displayName = "Fullscreen Clip.mp4",
            contentUri = "content://media/external/video/media/501",
            folderName = "Camera",
            folderPath = "DCIM/Camera",
            durationMs = 60_000L,
            sizeBytes = 4_000_000L,
            mimeType = "video/mp4",
            dateAddedSec = 500L,
            dateModifiedSec = 500L,
        )
        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl) {
                VideoPlayerContent(
                    videoMeta = video,
                    videoTitle = video.title,
                    currentVideoKey = video.stableKey,
                    isPlaying = true,
                    isBuffering = false,
                    currentPosMs = 5_000L,
                    durationMs = 60_000L,
                    resumedFromMs = 0L,
                    showResumeBadge = false,
                    playbackError = null,
                    playlistVideos = listOf(video),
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
                    onSelectPlaylistVideo = {},
                    onSaveEdit = {},
                    onDeleteVideo = {},
                    onPlaylistSheetOpened = {},
                    onDismiss = {},
                    videoSurfaceContent = {},
                )
            }
        }
        composeRule.waitForIdle()
        assertTrue(composeRule.onAllNodesWithTag("mini_player_bar").fetchSemanticsNodes().isEmpty())
    }
}
