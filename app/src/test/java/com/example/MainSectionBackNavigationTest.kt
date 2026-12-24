package com.example

import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.LayoutDirection
import com.vplayer.core.data.model.MediaAlbum
import com.vplayer.core.data.model.MediaArtist
import com.vplayer.core.data.model.MediaFolder
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.data.model.Playlist
import com.vplayer.core.designsystem.theme.VPlayerTheme
import com.vplayer.core.player.model.PlayerUiState
import com.vplayer.feature.library.LibraryScreen
import com.vplayer.feature.library.LibraryTab
import com.vplayer.feature.library.LibraryUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w360dp-h800dp-xhdpi")
class MainSectionBackNavigationTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val sampleTrack = MediaTrack(
        id = 1L,
        title = "Echoes",
        artist = "Artist",
        album = "Album",
        folderName = "Music",
        folderPath = "/storage/emulated/0/Music",
        durationMs = 120_000L,
        sizeBytes = 2_000_000L,
        mimeType = "audio/mpeg",
        dateAddedSec = 100L,
        contentUri = "content://media/external/audio/media/1",
        albumArtUri = null,
    )

    @Test
    fun `system back returns to Tracks main section from every tab and exits only from Tracks`() {
        var currentTab by mutableStateOf(LibraryTab.FOLDERS)
        var selectedFolder by mutableStateOf<MediaFolder?>(null)
        var selectedArtist by mutableStateOf<MediaArtist?>(null)
        var selectedAlbum by mutableStateOf<MediaAlbum?>(null)
        var selectedPlaylist by mutableStateOf<Playlist?>(null)
        var favoritesSelected by mutableStateOf(false)
        var searchQuery by mutableStateOf("")
        var unhandledBackCount = 0

        composeRule.runOnUiThread {
            composeRule.activity.onBackPressedDispatcher.addCallback(
                composeRule.activity,
                object : OnBackPressedCallback(true) {
                    override fun handleOnBackPressed() {
                        unhandledBackCount++
                    }
                },
            )
        }

        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Ltr, languageTag = "en") {
                LibraryScreen(
                    uiState = LibraryUiState.Content(
                        selectedTab = currentTab,
                        searchQuery = searchQuery,
                        tracks = listOf(sampleTrack),
                        folders = listOf(MediaFolder("Music", "/storage/emulated/0/Music", 1, 120_000L)),
                        artists = listOf(MediaArtist("artist", "Artist", isUnknown = false, trackCount = 1, totalDurationMs = 120_000L)),
                        albums = listOf(MediaAlbum("album", "Album", isUnknown = false, artistLabel = "Artist", isArtistUnknown = false, trackCount = 1, totalDurationMs = 120_000L)),
                        playlists = listOf(Playlist(10L, "Chill", 100L, 1)),
                        favoriteTracks = listOf(sampleTrack.copy(isFavorite = true)),
                        selectedFolder = selectedFolder,
                        folderTracks = if (selectedFolder != null) listOf(sampleTrack) else emptyList(),
                        selectedArtist = selectedArtist,
                        artistTracks = if (selectedArtist != null) listOf(sampleTrack) else emptyList(),
                        selectedAlbum = selectedAlbum,
                        albumTracks = if (selectedAlbum != null) listOf(sampleTrack) else emptyList(),
                        selectedPlaylist = selectedPlaylist,
                        playlistTracks = if (selectedPlaylist != null) listOf(sampleTrack) else emptyList(),
                        isFavoritesPlaylistSelected = favoritesSelected,
                    ),
                    playerState = PlayerUiState(),
                    snackbarHostState = remember { SnackbarHostState() },
                    onRequestPermission = {},
                    onRefresh = {},
                    onSelectTab = { currentTab = it },
                    onSearchQueryChange = { searchQuery = it },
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
                    onOpenFavoritesPlaylist = { favoritesSelected = true },
                    onCloseFavoritesPlaylist = { favoritesSelected = false },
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

        fun pressBack() {
            composeRule.runOnUiThread {
                composeRule.activity.onBackPressedDispatcher.onBackPressed()
            }
            composeRule.waitForIdle()
        }

        // 1. Inside Folder detail -> first Back closes folder, second Back goes to Tracks
        selectedFolder = MediaFolder("Music", "/storage/emulated/0/Music", 1, 120_000L)
        composeRule.waitForIdle()
        pressBack()
        assertNull(selectedFolder)
        assertEquals(LibraryTab.FOLDERS, currentTab)
        pressBack()
        assertEquals(LibraryTab.TRACKS, currentTab)

        // 2. Playlists (Favorites & custom playlist) -> Back closes detail, then Back goes to Tracks
        currentTab = LibraryTab.PLAYLISTS
        favoritesSelected = true
        composeRule.waitForIdle()
        pressBack()
        assertTrue(!favoritesSelected)
        assertEquals(LibraryTab.PLAYLISTS, currentTab)
        pressBack()
        assertEquals(LibraryTab.TRACKS, currentTab)

        currentTab = LibraryTab.PLAYLISTS
        selectedPlaylist = Playlist(10L, "Chill", 100L, 1)
        composeRule.waitForIdle()
        pressBack()
        assertNull(selectedPlaylist)
        pressBack()
        assertEquals(LibraryTab.TRACKS, currentTab)

        // 3. Artists & Albums detail -> Back closes detail, next Back returns to Tracks
        currentTab = LibraryTab.ARTISTS
        selectedArtist = MediaArtist("artist", "Artist", isUnknown = false, trackCount = 1, totalDurationMs = 120_000L)
        composeRule.waitForIdle()
        pressBack()
        assertNull(selectedArtist)
        assertEquals(LibraryTab.ARTISTS, currentTab)
        pressBack()
        assertEquals(LibraryTab.TRACKS, currentTab)

        currentTab = LibraryTab.ALBUMS
        selectedAlbum = MediaAlbum("album", "Album", isUnknown = false, artistLabel = "Artist", isArtistUnknown = false, trackCount = 1, totalDurationMs = 120_000L)
        composeRule.waitForIdle()
        pressBack()
        assertNull(selectedAlbum)
        assertEquals(LibraryTab.ALBUMS, currentTab)
        pressBack()
        assertEquals(LibraryTab.TRACKS, currentTab)

        // 4. Videos tab -> Back returns to Tracks
        currentTab = LibraryTab.VIDEOS
        composeRule.waitForIdle()
        pressBack()
        assertEquals(LibraryTab.TRACKS, currentTab)

        // 4. Tracks with search query -> Back clears search first, next Back leaves Library (app exit)
        searchQuery = "Echo"
        composeRule.waitForIdle()
        assertEquals(0, unhandledBackCount)
        pressBack()
        assertEquals("", searchQuery)
        assertEquals(0, unhandledBackCount)

        pressBack()
        assertEquals(1, unhandledBackCount)
    }
}
