package com.example

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.LayoutDirection
import com.vplayer.core.data.model.MediaGrouping
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.designsystem.theme.VPlayerTheme
import com.vplayer.core.player.model.PlayerUiState
import com.vplayer.feature.library.LibraryScreen
import com.vplayer.feature.library.LibraryTab
import com.vplayer.feature.library.LibraryUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ArtistsAlbumsRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun track(
        id: Long,
        title: String,
        artist: String,
        album: String,
        durationMs: Long = 120_000L,
        artUri: String? = null,
    ) = MediaTrack(
        id = id,
        title = title,
        artist = artist,
        album = album,
        folderName = "Music",
        folderPath = "Music",
        durationMs = durationMs,
        sizeBytes = 3_000_000L,
        mimeType = "audio/mpeg",
        dateAddedSec = id,
        contentUri = "content://media/$id",
        albumArtUri = artUri,
    )

    @Test
    fun `groupByArtist merges all unknown variants last and picks first artwork`() {
        val sample = listOf(
            track(1, "A", "", "Alb1"),
            track(2, "B", "<unknown>", "Alb1"),
            track(3, "C", "فنان غير معروف", "Alb1", artUri = "content://art/1"),
            track(4, "D", "Unknown Artist", "Alb1"),
            track(5, "E", "amr diab", "Tamally", artUri = "content://art/2"),
            track(6, "F", "Amr Diab", "Tamally"),
            track(7, "G", "Alpha", "One"),
        )

        val (artists, map) = MediaGrouping.groupByArtist(sample)

        assertEquals(3, artists.size)
        assertEquals("Alpha", artists[0].name)
        assertEquals("amr diab", artists[1].name)
        assertEquals(2, artists[1].trackCount)
        assertEquals("content://art/2", artists[1].artworkUri)

        val unknownGroup = artists.last()
        assertTrue(unknownGroup.isUnknown)
        assertEquals(MediaGrouping.UNKNOWN_GROUP_KEY, unknownGroup.key)
        assertEquals(4, unknownGroup.trackCount)
        assertEquals("content://art/1", unknownGroup.artworkUri)
        assertEquals(4, map[MediaGrouping.UNKNOWN_GROUP_KEY]?.size)
    }

    @Test
    fun `groupByAlbum merges unknown variants last and resolves single artist`() {
        val sample = listOf(
            track(1, "T1", "Fairuz", ""),
            track(2, "T2", "Fairuz", "<unknown>"),
            track(3, "T3", "Other", "ألبوم غير معروف"),
            track(4, "T4", "Cairo Kee", "Nocturne"),
            track(5, "T5", "Cairo Kee", "nocturne", artUri = "content://art/9"),
        )

        val (albums, map) = MediaGrouping.groupByAlbum(sample)

        assertEquals(2, albums.size)
        assertEquals("Nocturne", albums[0].title)
        assertEquals("Cairo Kee", albums[0].artistLabel)
        assertEquals(2, albums[0].trackCount)
        assertEquals("content://art/9", albums[0].artworkUri)

        val unknownAlbum = albums.last()
        assertTrue(unknownAlbum.isUnknown)
        assertEquals(3, unknownAlbum.trackCount)
        assertEquals(null, unknownAlbum.artistLabel)
        assertEquals(3, map[MediaGrouping.UNKNOWN_GROUP_KEY]?.size)
    }

    @Test
    fun `library shows horizontally scrollable Artists and Albums tabs with unknown label`() {
        val sample = listOf(
            track(1, "Track One", "Fairuz", "Best Of"),
            track(2, "Track Two", "", "<unknown>"),
        )
        val (artists, _) = MediaGrouping.groupByArtist(sample)
        var openedArtistKey: String? = null

        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl, languageTag = "ar") {
                LibraryScreen(
                    uiState = LibraryUiState.Content(
                        selectedTab = LibraryTab.ARTISTS,
                        tracks = sample,
                        artists = artists,
                    ),
                    playerState = PlayerUiState(),
                    snackbarHostState = remember { SnackbarHostState() },
                    onRequestPermission = {},
                    onRefresh = {},
                    onSelectTab = {},
                    onSearchQueryChange = {},
                    onSelectSort = {},
                    onPlayTrack = { _, _ -> },
                    onOpenArtist = { openedArtistKey = it.key },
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

        // Verify all tabs exist in the scrollable strip
        composeRule.onNodeWithTag("library_tab_tracks").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("library_tab_artists").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("library_tab_albums").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("library_tab_playlists").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("library_tab_folders").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("library_tab_videos").performScrollTo().assertIsDisplayed()

        // Unknown artist shows under "غير معروف"
        composeRule.onNodeWithText("غير معروف").assertIsDisplayed()
        composeRule.onNodeWithTag("artist_row_fairuz").performClick()
        assertEquals("fairuz", openedArtistKey)
    }

    @Test
    fun `artist detail shows play all and shuffle actions and back closes detail`() {
        val artistTracks = listOf(
            track(10, "Song A", "Fairuz", "Evening"),
            track(11, "Song B", "Fairuz", "Evening"),
        )
        val (artists, _) = MediaGrouping.groupByArtist(artistTracks)
        var playAllTracks: List<MediaTrack>? = null
        var shuffleTracks: List<MediaTrack>? = null
        var closed = false

        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl, languageTag = "ar") {
                LibraryScreen(
                    uiState = LibraryUiState.Content(
                        selectedTab = LibraryTab.ARTISTS,
                        tracks = artistTracks,
                        artists = artists,
                        selectedArtist = artists.first(),
                        artistTracks = artistTracks,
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
                    onCloseArtist = { closed = true },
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

        composeRule.onNodeWithTag("artist_detail").assertIsDisplayed()
        composeRule.onNodeWithText("تشغيل الكل").assertIsDisplayed()
        composeRule.onNodeWithText("عشوائي").assertIsDisplayed()

        composeRule.onNodeWithTag("collection_play_all_button").performClick()
        assertEquals(artistTracks, playAllTracks)

        composeRule.onNodeWithTag("collection_shuffle_button").performClick()
        assertEquals(artistTracks, shuffleTracks)

        composeRule.onNodeWithTag("artist_detail_back_button").performClick()
        assertTrue(closed)
    }

    @Test
    fun `clicking track in Tracks search results enqueues entire library starting from clicked track and respects shuffle`() {
        val fullLibrary = listOf(
            track(1L, "Alpha Dawn", "Fairuz", "Best"),
            track(2L, "Night Breeze", "Amr Diab", "Night"),
            track(3L, "نشيد الفجر", "مشاري", "الفجر"),
            track(4L, "Last Echo", "Ziad", "End"),
        )
        val filteredSearch = listOf(fullLibrary[2])
        var playedQueue: List<MediaTrack>? = null
        var playedIndex: Int = -1

        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl, languageTag = "ar") {
                LibraryScreen(
                    uiState = LibraryUiState.Content(
                        selectedTab = LibraryTab.TRACKS,
                        searchQuery = "الفجر",
                        tracks = filteredSearch,
                        allAudioTracks = fullLibrary,
                    ),
                    playerState = PlayerUiState(isShuffleEnabled = true),
                    snackbarHostState = remember { SnackbarHostState() },
                    onRequestPermission = {},
                    onRefresh = {},
                    onSelectTab = {},
                    onSearchQueryChange = {},
                    onSelectSort = {},
                    onPlayTrack = { queue, idx ->
                        playedQueue = queue
                        playedIndex = idx
                    },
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

        composeRule.onNodeWithTag("track_row_3").performClick()

        assertEquals(
            "Playing from Tracks search results must enqueue full library, not filtered search subset",
            fullLibrary,
            playedQueue,
        )
        assertEquals(
            "Start index must point to clicked track inside full library queue",
            2,
            playedIndex,
        )
    }

    @Test
    fun `artists tab shows search bar filters Arabic and English artists and handles empty results`() {
        val sample = listOf(
            track(1L, "Track 1", "Fairuz", "Best"),
            track(2L, "Track 2", "Amr Diab", "Night"),
            track(3L, "Track 3", "مشاري راشد", "أناشيد"),
        )
        val (allArtists, _) = MediaGrouping.groupByArtist(sample)
        var currentQuery = ""
        val filteredArtists = mutableListOf<com.vplayer.core.data.model.MediaArtist>().apply {
            addAll(allArtists)
        }

        composeRule.setContent {
            val queryState = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf("") }
            val visibleArtists = androidx.compose.runtime.remember(queryState.value) {
                val q = queryState.value.trim()
                if (q.isEmpty()) allArtists
                else allArtists.filter { it.name.contains(q, ignoreCase = true) }
            }
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl, languageTag = "ar") {
                LibraryScreen(
                    uiState = LibraryUiState.Content(
                        selectedTab = LibraryTab.ARTISTS,
                        tracks = sample,
                        artists = visibleArtists,
                        artistSearchQuery = queryState.value,
                    ),
                    playerState = PlayerUiState(),
                    snackbarHostState = remember { SnackbarHostState() },
                    onRequestPermission = {},
                    onRefresh = {},
                    onSelectTab = {},
                    onSearchQueryChange = {},
                    onArtistSearchQueryChange = {
                        currentQuery = it
                        queryState.value = it
                        filteredArtists.clear()
                        filteredArtists.addAll(allArtists.filter { a -> a.name.contains(it, ignoreCase = true) })
                    },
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

        composeRule.onNodeWithTag("artists_search_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("artists_search_input").performTextInput("مشاري")
        composeRule.waitForIdle()

        composeRule.onNodeWithText("مشاري راشد").assertIsDisplayed()
        assertEquals(1, filteredArtists.size)

        // Clear search and test unmatched query shows empty search state
        composeRule.onNodeWithTag("artists_search_clear").performClick()
        composeRule.waitForIdle()
        assertEquals("", currentQuery)

        composeRule.onNodeWithTag("artists_search_input").performTextInput("NonExistentArtistXYZ")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("library_state_artists_no_results").assertIsDisplayed()
    }
}
