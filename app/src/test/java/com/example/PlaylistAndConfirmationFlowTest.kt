package com.example

import android.content.Context
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.vplayer.core.data.local.db.PlaylistEntity
import com.vplayer.core.data.local.db.PlaylistTrackCrossRef
import com.vplayer.core.data.local.db.TrackEntity
import com.vplayer.core.data.local.db.VPlayerDatabase
import com.vplayer.core.data.logging.AppErrorLog
import com.vplayer.core.data.logging.LogShareRange
import com.vplayer.core.data.model.MediaFolder
import com.vplayer.core.data.model.MediaGrouping
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.data.model.MediaType
import com.vplayer.core.data.model.Playlist
import com.vplayer.core.designsystem.R as DsR
import com.vplayer.core.designsystem.components.ConfirmDeleteDialog
import com.vplayer.core.designsystem.theme.VPlayerTheme
import com.vplayer.core.player.engine.AppLanguage
import com.vplayer.core.player.engine.AppPreferences
import com.vplayer.core.player.model.PlayerUiState
import com.vplayer.feature.library.LibraryScreen
import com.vplayer.feature.library.LibraryTab
import com.vplayer.feature.library.LibraryUiState
import com.vplayer.feature.library.SettingsScreen
import com.vplayer.feature.player.LrcParser
import com.vplayer.feature.player.LyricsSheet
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w360dp-h800dp-xhdpi")
class PlaylistAndConfirmationFlowTest {

    @get:Rule
    val composeRule = createComposeRule()

    private var dbToClose: VPlayerDatabase? = null

    @After
    fun tearDown() {
        dbToClose?.close()
        dbToClose = null
        AppErrorLog.clear()
    }

    private fun sampleTrack(
        id: Long,
        title: String = "أغنية رقم $id",
        artist: String = "فنان $id",
        album: String = "ألبوم $id",
        folderPath: String = "/storage/emulated/0/Music/Folder$id",
    ) = MediaTrack(
        id = id,
        title = title,
        artist = artist,
        album = album,
        folderName = "Folder$id",
        folderPath = folderPath,
        durationMs = 180_000L,
        sizeBytes = 3_000_000L,
        mimeType = "audio/mpeg",
        dateAddedSec = id * 10L,
        contentUri = "content://media/external/audio/media/$id",
        albumArtUri = null,
    )

    @Test
    fun `playlist dao observes ordered tracks removes from playlist without deleting file and batch deletes playlists`(): Unit =
        runBlocking {
            val context: Context = ApplicationProvider.getApplicationContext()
            val db = Room.inMemoryDatabaseBuilder(context, VPlayerDatabase::class.java)
                .allowMainThreadQueries()
                .build()
            dbToClose = db
            val trackDao = db.trackDao()
            val playlistDao = db.playlistDao()

            trackDao.insertNewTracks(
                listOf(
                    TrackEntity(
                        id = 1L,
                        title = "Track One",
                        artist = "Artist",
                        album = "Album",
                        folderName = "Music",
                        folderPath = "Music",
                        duration = 120_000L,
                        size = 1_000_000L,
                        mimeType = "audio/mpeg",
                        dateAdded = 10L,
                        uri = "content://media/1",
                        albumArtUri = null,
                    ),
                    TrackEntity(
                        id = 2L,
                        title = "Track Two",
                        artist = "Artist",
                        album = "Album",
                        folderName = "Music",
                        folderPath = "Music",
                        duration = 150_000L,
                        size = 1_200_000L,
                        mimeType = "audio/mpeg",
                        dateAdded = 20L,
                        uri = "content://media/2",
                        albumArtUri = null,
                    ),
                ),
            )
            val p1 = playlistDao.insertPlaylist(PlaylistEntity(name = "Morning"))
            val p2 = playlistDao.insertPlaylist(PlaylistEntity(name = "Night"))
            playlistDao.addTrackToPlaylist(PlaylistTrackCrossRef(playlistId = p1, trackId = 2L, position = 0))
            playlistDao.addTrackToPlaylist(PlaylistTrackCrossRef(playlistId = p1, trackId = 1L, position = 1))
            playlistDao.addTrackToPlaylist(PlaylistTrackCrossRef(playlistId = p2, trackId = 1L, position = 0))

            // Tracks returned in playlist position order (2 then 1)
            val p1Tracks = playlistDao.observeTracksInPlaylist(p1).first()
            assertEquals(listOf(2L, 1L), p1Tracks.map { it.id })

            // Removing track from playlist keeps file in library
            playlistDao.removeTrackFromPlaylist(playlistId = p1, trackId = 2L)
            assertEquals(listOf(1L), playlistDao.observeTracksInPlaylist(p1).first().map { it.id })
            assertEquals(2, trackDao.observeTracksByNameAsc(MediaType.AUDIO.name).first().size)

            // Batch deleting playlists leaves all tracks intact in library
            playlistDao.deletePlaylistsByIds(listOf(p1, p2))
            assertTrue(playlistDao.observePlaylistsWithTracks().first().isEmpty())
            assertEquals(2, trackDao.observeTracksByNameAsc(MediaType.AUDIO.name).first().size)
        }

    @Test
    fun `playlists tab removes row delete icon supports multi-select delete confirmation and opens detail with remove action`() {
        val t1 = sampleTrack(1L, title = "سهر الليالي")
        val t2 = sampleTrack(2L, title = "نسيم الصباح")
        val playlists = listOf(
            Playlist(id = 10L, name = "مفضلة السفر", createdAtMs = 100L, trackCount = 2),
            Playlist(id = 20L, name = "أغاني هادئة", createdAtMs = 200L, trackCount = 1),
        )
        var removedPair: Pair<Playlist, List<MediaTrack>>? = null
        var deletedTracksCalls = 0
        var playAllTracks: List<MediaTrack>? = null
        var shuffleTracks: List<MediaTrack>? = null
        val deletedPlaylistsHistory = mutableListOf<List<Long>>()

        composeRule.setContent {
            var activePlaylist by remember { mutableStateOf<Playlist?>(null) }
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl, languageTag = "ar") {
                LibraryScreen(
                    uiState = LibraryUiState.Content(
                        selectedTab = LibraryTab.PLAYLISTS,
                        tracks = listOf(t1, t2),
                        playlists = playlists,
                        selectedPlaylist = activePlaylist,
                        playlistTracks = if (activePlaylist?.id == 10L) listOf(t1, t2) else emptyList(),
                    ),
                    playerState = PlayerUiState(),
                    snackbarHostState = remember { SnackbarHostState() },
                    onRequestPermission = {},
                    onRefresh = {},
                    onSelectTab = {},
                    onSearchQueryChange = {},
                    onSelectSort = {},
                    onPlayTrack = { _, _ -> },
                    onPlayAll = { playAllTracks = it },
                    onShufflePlay = { shuffleTracks = it },
                    onOpenPlaylist = { activePlaylist = it },
                    onClosePlaylist = { activePlaylist = null },
                    onOpenFolder = {},
                    onCloseFolder = {},
                    onCreatePlaylist = {},
                    onAddTrackToPlaylist = { _, _ -> },
                    onRemoveTracksFromPlaylist = { playlist, tracks -> removedPair = playlist to tracks },
                    onDeletePlaylist = {},
                    onDeletePlaylists = { list -> deletedPlaylistsHistory.add(list.map { it.id }) },
                    onShareTrack = {},
                    onSetRingtone = {},
                    onDeleteTrack = { deletedTracksCalls++ },
                    onDeleteTracks = { deletedTracksCalls++ },
                    onTogglePlayPause = {},
                    onSkipNext = {},
                    onOpenFullPlayer = {},
                )
            }
        }
        composeRule.waitForIdle()

        // No visible per-row delete button on playlists
        val context: Context = ApplicationProvider.getApplicationContext()
        composeRule.onAllNodesWithContentDescription(
            context.getString(DsR.string.lib_cd_delete_playlist, playlists[0].name),
        ).assertCountEquals(0)
        composeRule.onAllNodesWithContentDescription(
            context.getString(DsR.string.lib_cd_delete_playlist, playlists[1].name),
        ).assertCountEquals(0)

        // Long press first playlist -> enters multi-select, tap second -> delete button appears in selection bar
        composeRule.onNodeWithTag("playlist_row_10").performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("playlist_selection_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("playlist_select_badge_10", useUnmergedTree = true).assertIsDisplayed()

        composeRule.onNodeWithTag("playlist_row_20").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("selection_delete_playlists_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        // Confirmation dialog appears with count, Cancel & Delete; Cancel deletes nothing
        composeRule.onNodeWithTag("playlist_delete_confirm_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("playlist_delete_cancel_button").performClick()
        composeRule.waitForIdle()
        assertTrue(deletedPlaylistsHistory.isEmpty())

        // Re-tap delete and confirm
        composeRule.onNodeWithTag("selection_delete_playlists_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("playlist_delete_confirm_button").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(listOf(10L, 20L)), deletedPlaylistsHistory)
        composeRule.onNodeWithTag("playlist_selection_bar").assertDoesNotExist()

        // Open playlist detail -> verify Play All, Shuffle, and remove track without deleting file
        composeRule.onNodeWithTag("playlist_row_10").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("playlist_detail").assertIsDisplayed()
        composeRule.onNodeWithText("تشغيل الكل").assertIsDisplayed()
        composeRule.onNodeWithText("عشوائي").assertIsDisplayed()

        composeRule.onNodeWithTag("collection_play_all_button").performClick()
        assertEquals(listOf(t1, t2), playAllTracks)
        composeRule.onNodeWithTag("collection_shuffle_button").performClick()
        assertEquals(listOf(t1, t2), shuffleTracks)

        composeRule.onNodeWithTag("playlist_remove_track_1").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(10L, removedPair?.first?.id)
        assertEquals(listOf(1L), removedPair?.second?.map { it.id })
        assertEquals(0, deletedTracksCalls)
    }

    @Test
    fun `track delete shows in-app confirmation dialog with name or count in English and cancels cleanly`() {
        val t1 = sampleTrack(1L, title = "Midnight Signal")
        val t2 = sampleTrack(2L, title = "Desert Dawn")
        val deletedBatches = mutableListOf<List<Long>>()

        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Ltr, languageTag = "en") {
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
                    onSetRingtone = {},
                    onDeleteTrack = {},
                    onDeleteTracks = { tracks -> deletedBatches.add(tracks.map { it.id }) },
                    onTogglePlayPause = {},
                    onSkipNext = {},
                    onOpenFullPlayer = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Single track delete -> dialog mentions exact song name + Cancel + Delete
        composeRule.onNodeWithTag("track_row_1").performTouchInput { longClick() }
        composeRule.onNodeWithTag("selection_actions_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("action_delete").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("track_delete_confirm_dialog").assertIsDisplayed()
        composeRule.onNodeWithText("\"Midnight Signal\" will be moved to Trash.").assertIsDisplayed()
        composeRule.onNodeWithText("Cancel").assertIsDisplayed()
        composeRule.onNodeWithText("Delete").assertIsDisplayed()

        // Canceling keeps selection / deletes nothing
        composeRule.onNodeWithTag("track_delete_cancel_button").performClick()
        composeRule.waitForIdle()
        assertTrue(deletedBatches.isEmpty())

        // Add second track -> dialog shows item count "2"
        composeRule.onNodeWithTag("track_row_2").performClick()
        composeRule.onNodeWithTag("selection_actions_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("action_delete").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("2 tracks will be moved to Trash.").assertIsDisplayed()

        composeRule.onNodeWithTag("track_delete_confirm_button").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(listOf(1L, 2L)), deletedBatches)
    }

    @Test
    fun `error log clear requires in-app confirmation before deleting`() {
        val context: Context = ApplicationProvider.getApplicationContext()
        AppErrorLog.init(context)
        AppErrorLog.logFatalSync("TestTag", "Sample crash detail")

        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl, languageTag = "ar") {
                SettingsScreen(
                    appPreferences = AppPreferences(isRtl = true, language = AppLanguage.ARABIC),
                    onSelectLayoutDirection = {},
                    onSelectLanguage = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("settings_error_log_row").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("error_log_clear_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("error_log_clear_confirm_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("error_log_clear_cancel_button").performClick()
        composeRule.waitForIdle()
        assertFalse(AppErrorLog.logText.value.isBlank())

        composeRule.onNodeWithTag("error_log_clear_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("error_log_clear_confirm_button").performClick()
        composeRule.waitForIdle()
        assertTrue(AppErrorLog.logText.value.isBlank())
    }

    @Test
    fun `error log share opens range picker dialog and exports txt file via FileProvider`() {
        val context: Context = ApplicationProvider.getApplicationContext()
        AppErrorLog.init(context)
        AppErrorLog.clear()
        AppErrorLog.logFatalSync("TestShare", "Exportable crash detail")

        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl, languageTag = "ar") {
                SettingsScreen(
                    appPreferences = AppPreferences(isRtl = true, language = AppLanguage.ARABIC),
                    onSelectLayoutDirection = {},
                    onSelectLanguage = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("settings_error_log_row").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("error_log_share_button").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("error_log_share_range_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("error_log_share_range_last_hour").assertIsDisplayed().assertIsSelected()
        composeRule.onNodeWithTag("error_log_share_range_today").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("error_log_share_range_today").assertIsSelected()
        composeRule.onNodeWithTag("error_log_share_range_all").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("error_log_share_range_all").assertIsSelected()

        composeRule.onNodeWithTag("error_log_share_cancel_button").performClick()
        composeRule.waitForIdle()

        val exportedFile = AppErrorLog.createShareLogFile(context, LogShareRange.LAST_HOUR)
        assertTrue(exportedFile.exists())
        assertTrue(exportedFile.name.endsWith(".txt"))
        val content = exportedFile.readText(Charsets.UTF_8)
        assertTrue(content.contains("V-Player Diagnostic Log"))
        assertTrue(content.contains("Range: Last hour"))
        assertTrue(content.contains("System Process Exits"))
        assertTrue(content.contains("Exportable crash detail"))

        val uriResult = AppErrorLog.exportShareLogUri(context, LogShareRange.TODAY)
        assertTrue(uriResult.isSuccess)
        val uri = uriResult.getOrThrow()
        assertEquals("content", uri.scheme)
        assertTrue(uri.authority?.endsWith(".fileprovider") == true)
    }

    @Test
    fun `lyrics delete dialog displays song title and cancels cleanly`() {
        var lyricsDeleted = false

        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl, languageTag = "ar") {
                LyricsSheet(
                    lyrics = LrcParser.parse("[00:05.00]أول سطر"),
                    rawLyricsText = "[00:05.00]أول سطر",
                    isLoading = false,
                    currentPositionMs = 5_000L,
                    trackTitle = "قمر الليل",
                    onSeekTo = {},
                    onUploadFile = {},
                    onSaveLyrics = {},
                    onDeleteLyrics = { lyricsDeleted = true },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lyrics_delete_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("سيتم حذف الكلمات المحفوظة لمقطع «قمر الليل» فقط.").assertIsDisplayed()
        composeRule.onNodeWithTag("lyrics_delete_cancel_button").performClick()
        assertFalse(lyricsDeleted)

        composeRule.onNodeWithTag("lyrics_delete_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lyrics_delete_confirm_button").performClick()
        assertTrue(lyricsDeleted)
    }

    @Test
    fun `trash permanent confirmation dialog displays item name and cancels without deleting`() {
        var confirmed = false
        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Ltr, languageTag = "en") {
                ConfirmDeleteDialog(
                    title = "Delete permanently?",
                    message = "\"Archived Track\" will be permanently deleted from your device and cannot be undone.",
                    dialogTestTag = "trash_permanent_confirm_dialog",
                    onConfirm = { confirmed = true },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("trash_permanent_confirm_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("confirm_delete_cancel_button").performClick()
        assertFalse(confirmed)
        composeRule.onNodeWithTag("confirm_delete_confirm_button").performClick()
        assertTrue(confirmed)
    }

    @Test
    fun `scroll positions are preserved across tab switches and detail navigation for every library list`() {
        val manyTracks = (1L..40L).map { idx ->
            sampleTrack(
                id = idx,
                title = "Track $idx",
                artist = "Artist $idx",
                album = "Album $idx",
                folderPath = "/music/folder_$idx",
            )
        }
        val (artists, artistMap) = MediaGrouping.groupByArtist(manyTracks)
        val (albums, albumMap) = MediaGrouping.groupByAlbum(manyTracks)
        val folders = manyTracks.map {
            MediaFolder(
                name = it.folderName,
                path = it.folderPath,
                trackCount = 1,
                totalDurationMs = it.durationMs,
            )
        }
        val playlists = (1L..40L).map { idx -> Playlist(id = idx, name = "Playlist $idx", createdAtMs = idx, trackCount = 1) }

        val tracksListState = LazyListState()
        val playlistsListState = LazyListState()
        val foldersListState = LazyListState()
        val artistsListState = LazyListState()
        val albumsListState = LazyListState()
        val artistDetailListState = LazyListState()
        val albumDetailListState = LazyListState()
        val folderDetailListState = LazyListState()
        val playlistDetailListState = LazyListState()

        var scrollTriggerScope: kotlinx.coroutines.CoroutineScope? = null
        var activeTab by mutableStateOf(LibraryTab.TRACKS)
        var selectedPlaylist by mutableStateOf<Playlist?>(null)
        var selectedFolder by mutableStateOf<MediaFolder?>(null)
        var selectedArtist by mutableStateOf(artists.firstOrNull()?.takeIf { false })
        var selectedAlbum by mutableStateOf(albums.firstOrNull()?.takeIf { false })

        composeRule.setContent {
            scrollTriggerScope = rememberCoroutineScope()
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Ltr, languageTag = "en") {
                LibraryScreen(
                    uiState = LibraryUiState.Content(
                        selectedTab = activeTab,
                        tracks = manyTracks,
                        artists = artists,
                        selectedArtist = selectedArtist,
                        artistTracks = selectedArtist?.let { artistMap[it.key].orEmpty() }.orEmpty(),
                        albums = albums,
                        selectedAlbum = selectedAlbum,
                        albumTracks = selectedAlbum?.let { albumMap[it.key].orEmpty() }.orEmpty(),
                        folders = folders,
                        selectedFolder = selectedFolder,
                        folderTracks = selectedFolder?.let { listOf(manyTracks.first()) }.orEmpty(),
                        playlists = playlists,
                        selectedPlaylist = selectedPlaylist,
                        playlistTracks = if (selectedPlaylist != null) listOf(manyTracks.first()) else emptyList(),
                    ),
                    playerState = PlayerUiState(),
                    snackbarHostState = remember { SnackbarHostState() },
                    onRequestPermission = {},
                    onRefresh = {},
                    onSelectTab = { activeTab = it },
                    onSearchQueryChange = {},
                    onSelectSort = {},
                    onPlayTrack = { _, _ -> },
                    onOpenArtist = { selectedArtist = it },
                    onCloseArtist = { selectedArtist = null },
                    onOpenAlbum = { selectedAlbum = it },
                    onCloseAlbum = { selectedAlbum = null },
                    onOpenFolder = { selectedFolder = it },
                    onCloseFolder = { selectedFolder = null },
                    onOpenPlaylist = { selectedPlaylist = it },
                    onClosePlaylist = { selectedPlaylist = null },
                    onCreatePlaylist = {},
                    onAddTrackToPlaylist = { _, _ -> },
                    onDeletePlaylist = {},
                    onShareTrack = {},
                    onSetRingtone = {},
                    onDeleteTrack = {},
                    onTogglePlayPause = {},
                    onSkipNext = {},
                    onOpenFullPlayer = {},
                    tracksListState = tracksListState,
                    playlistsListState = playlistsListState,
                    foldersListState = foldersListState,
                    artistsListState = artistsListState,
                    albumsListState = albumsListState,
                    artistDetailListState = artistDetailListState,
                    albumDetailListState = albumDetailListState,
                    folderDetailListState = folderDetailListState,
                    playlistDetailListState = playlistDetailListState,
                )
            }
        }
        composeRule.waitForIdle()

        // 1. Tracks: scroll, switch tabs away & back -> exact position restored
        composeRule.runOnIdle {
            scrollTriggerScope?.launch { tracksListState.scrollToItem(15, 42) }
        }
        composeRule.waitForIdle()
        assertEquals(15, tracksListState.firstVisibleItemIndex)

        activeTab = LibraryTab.PLAYLISTS
        composeRule.waitForIdle()

        // 2. Playlists: scroll, enter detail & press back -> exact position restored
        composeRule.runOnIdle {
            scrollTriggerScope?.launch { playlistsListState.scrollToItem(12, 24) }
        }
        composeRule.waitForIdle()
        selectedPlaylist = playlists[12]
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("playlist_detail_back_button").performClick()
        composeRule.waitForIdle()
        assertEquals(12, playlistsListState.firstVisibleItemIndex)
        assertEquals(24, playlistsListState.firstVisibleItemScrollOffset)

        // 3. Folders: scroll, enter detail & press back -> exact position restored
        activeTab = LibraryTab.FOLDERS
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            scrollTriggerScope?.launch { foldersListState.scrollToItem(10, 18) }
        }
        composeRule.waitForIdle()
        selectedFolder = folders[10]
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("folder_detail_back_button").performClick()
        composeRule.waitForIdle()
        assertEquals(10, foldersListState.firstVisibleItemIndex)
        assertEquals(18, foldersListState.firstVisibleItemScrollOffset)

        // 4. Artists: scroll, enter detail & press back -> exact position restored
        activeTab = LibraryTab.ARTISTS
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            scrollTriggerScope?.launch { artistsListState.scrollToItem(9, 14) }
        }
        composeRule.waitForIdle()
        selectedArtist = artists[9]
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("artist_detail_back_button").performClick()
        composeRule.waitForIdle()
        assertEquals(9, artistsListState.firstVisibleItemIndex)
        assertEquals(14, artistsListState.firstVisibleItemScrollOffset)

        // 5. Albums: scroll, enter detail & press back -> exact position restored
        activeTab = LibraryTab.ALBUMS
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            scrollTriggerScope?.launch { albumsListState.scrollToItem(8, 12) }
        }
        composeRule.waitForIdle()
        selectedAlbum = albums[8]
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("album_detail_back_button").performClick()
        composeRule.waitForIdle()
        assertEquals(8, albumsListState.firstVisibleItemIndex)
        assertEquals(12, albumsListState.firstVisibleItemScrollOffset)

        // 6. Switch back to Tracks -> still at (15, 42)
        activeTab = LibraryTab.TRACKS
        composeRule.waitForIdle()
        assertEquals(15, tracksListState.firstVisibleItemIndex)
        assertEquals(42, tracksListState.firstVisibleItemScrollOffset)
    }

    @Test
    fun `settings hub scroll position is preserved across subpage navigation`() {
        val hubScroll = ScrollState(0)
        var scrollScope: kotlinx.coroutines.CoroutineScope? = null

        composeRule.setContent {
            scrollScope = rememberCoroutineScope()
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Ltr, languageTag = "en") {
                Box(
                    modifier = Modifier.size(width = 360.dp, height = 280.dp),
                ) {
                    SettingsScreen(
                        appPreferences = AppPreferences(isRtl = false, language = AppLanguage.ENGLISH),
                        onSelectLayoutDirection = {},
                        onSelectLanguage = {},
                        onDismiss = {},
                        hubScrollState = hubScroll,
                    )
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            scrollScope?.launch { hubScroll.scrollTo(95) }
        }
        composeRule.waitForIdle()
        val scrolledOffset = hubScroll.value
        assertTrue("Settings hub should scroll to non-zero offset", scrolledOffset > 0)

        composeRule.onNodeWithTag("settings_language_row").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_back_button").performClick()
        composeRule.waitForIdle()
        assertEquals(scrolledOffset, hubScroll.value)
    }

    @Test
    fun `playlist detail shows add from library button for empty and non-empty playlists and batch adds selected songs`() {
        val t1 = sampleTrack(1L, title = "First Sunset")
        val t2 = sampleTrack(2L, title = "Ocean Drift")
        val t3 = sampleTrack(3L, title = "City Rain")
        val emptyPlaylist = Playlist(id = 100L, name = "Roadtrip", createdAtMs = 100L, trackCount = 0)
        val nonEmptyPlaylist = Playlist(id = 200L, name = "Focus", createdAtMs = 200L, trackCount = 1)
        val addedHistory = mutableListOf<Pair<Long, List<Long>>>()

        composeRule.setContent {
            var activePlaylist by remember { mutableStateOf<Playlist?>(emptyPlaylist) }
            var currentPlaylistTracks by remember { mutableStateOf<List<MediaTrack>>(emptyList()) }

            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Ltr, languageTag = "en") {
                LibraryScreen(
                    uiState = LibraryUiState.Content(
                        selectedTab = LibraryTab.PLAYLISTS,
                        tracks = listOf(t1, t2, t3),
                        allAudioTracks = listOf(t1, t2, t3),
                        playlists = listOf(emptyPlaylist, nonEmptyPlaylist),
                        selectedPlaylist = activePlaylist,
                        playlistTracks = currentPlaylistTracks,
                    ),
                    playerState = PlayerUiState(),
                    snackbarHostState = remember { SnackbarHostState() },
                    onRequestPermission = {},
                    onRefresh = {},
                    onSelectTab = {},
                    onSearchQueryChange = {},
                    onSelectSort = {},
                    onPlayTrack = { _, _ -> },
                    onOpenPlaylist = { playlist ->
                        activePlaylist = playlist
                        currentPlaylistTracks = if (playlist.id == 200L) listOf(t1) else emptyList()
                    },
                    onClosePlaylist = { activePlaylist = null },
                    onOpenFolder = {},
                    onCloseFolder = {},
                    onCreatePlaylist = {},
                    onAddTrackToPlaylist = { _, _ -> },
                    onAddTracksToPlaylist = { playlist, tracks ->
                        addedHistory.add(playlist.id to tracks.map { it.id })
                        currentPlaylistTracks = currentPlaylistTracks + tracks
                    },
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

        // Empty playlist displays Add from library button
        composeRule.onNodeWithTag("playlist_detail").assertIsDisplayed()
        composeRule.onNodeWithTag("playlist_add_tracks_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("playlist_add_tracks_dialog").assertIsDisplayed()

        // Confirm disabled until at least 1 song selected
        composeRule.onNodeWithTag("playlist_add_tracks_confirm").assertIsNotEnabled()

        // Select t1 and t2, verify confirm enables, then confirm batch add
        composeRule.onNodeWithTag("playlist_add_track_row_1").performClick()
        composeRule.onNodeWithTag("playlist_add_track_row_2").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("playlist_add_tracks_confirm").assertIsEnabled().performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(100L to listOf(1L, 2L)), addedHistory)
        composeRule.onNodeWithTag("playlist_add_tracks_dialog").assertDoesNotExist()

        // Non-empty playlist still shows Add from library button and marks already-added tracks
        composeRule.onNodeWithTag("playlist_add_tracks_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText("Added").assertCountEquals(2)
        composeRule.onNodeWithTag("playlist_add_tracks_search").performTextInput("City")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("playlist_add_track_row_3").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("playlist_add_tracks_confirm").assertIsEnabled().performClick()
        composeRule.waitForIdle()

        assertEquals(
            listOf(100L to listOf(1L, 2L), 100L to listOf(3L)),
            addedHistory,
        )
    }
}
