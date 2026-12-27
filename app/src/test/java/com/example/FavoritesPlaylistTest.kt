package com.example

import android.content.Context
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.LayoutDirection
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.vplayer.core.data.local.db.TrackEntity
import com.vplayer.core.data.local.db.VPlayerDatabase
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.data.model.MediaType
import com.vplayer.core.designsystem.theme.VPlayerTheme
import com.vplayer.core.player.model.PlayerUiState
import com.vplayer.feature.library.LibraryScreen
import com.vplayer.feature.library.LibraryTab
import com.vplayer.feature.library.LibraryUiState
import com.vplayer.feature.player.NowPlayingScreen
import com.vplayer.feature.player.PlayerScreenUiState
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
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w360dp-h800dp-xhdpi")
class FavoritesPlaylistTest {

    @get:Rule
    val composeRule = createComposeRule()

    private var dbToClose: VPlayerDatabase? = null

    @After
    fun tearDown() {
        dbToClose?.close()
        dbToClose = null
    }

    private fun sampleTrack(
        id: Long,
        title: String = "Track $id",
        isFavorite: Boolean = false,
    ) = MediaTrack(
        id = id,
        title = title,
        artist = "Artist $id",
        album = "Album $id",
        folderName = "Music",
        folderPath = "/storage/emulated/0/Music",
        durationMs = 120_000L,
        sizeBytes = 2_000_000L,
        mimeType = "audio/mpeg",
        dateAddedSec = id * 10L,
        contentUri = "content://media/external/audio/media/$id",
        albumArtUri = null,
        isFavorite = isFavorite,
    )

    @Test
    fun `track dao observes favorite state and favorite tracks reactively without deleting files`(): Unit =
        runBlocking {
            val context: Context = ApplicationProvider.getApplicationContext()
            val db = Room.inMemoryDatabaseBuilder(context, VPlayerDatabase::class.java)
                .allowMainThreadQueries()
                .build()
            dbToClose = db
            val trackDao = db.trackDao()

            trackDao.insertNewTracks(
                listOf(
                    TrackEntity(
                        id = 1L,
                        title = "Dawn Breeze",
                        artist = "Artist A",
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
                        title = "Night Echo",
                        artist = "Artist B",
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

            assertEquals(false, trackDao.observeIsFavorite(1L).first())
            assertTrue(trackDao.observeFavoriteTracks(MediaType.AUDIO.name).first().isEmpty())

            trackDao.setFavorite(1L, true)
            assertEquals(true, trackDao.observeIsFavorite(1L).first())
            assertEquals(listOf(1L), trackDao.observeFavoriteTracks(MediaType.AUDIO.name).first().map { it.id })

            trackDao.setFavorites(listOf(1L, 2L), true)
            assertEquals(listOf(1L, 2L), trackDao.observeFavoriteTracks(MediaType.AUDIO.name).first().map { it.id })

            trackDao.setFavorite(1L, false)
            assertEquals(false, trackDao.observeIsFavorite(1L).first())
            assertEquals(listOf(2L), trackDao.observeFavoriteTracks(MediaType.AUDIO.name).first().map { it.id })
            // Unfavoriting preserves both tracks in the library
            assertEquals(2, trackDao.observeTracksByNameAsc(MediaType.AUDIO.name).first().size)
        }

    @Test
    fun `now playing favorite menu toggles state shows confirmation snackbar and updates label`() {
        val initialTrack = sampleTrack(10L, title = "Silver Horizon", isFavorite = false)

        composeRule.setContent {
            var currentTrack by remember { mutableStateOf(initialTrack) }
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl, languageTag = "ar") {
                NowPlayingScreen(
                    uiState = PlayerScreenUiState(
                        playerState = PlayerUiState(
                            currentTrack = currentTrack,
                            queue = listOf(currentTrack),
                            isPlaying = true,
                            durationMs = 120_000L,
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
                    onToggleFavorite = { track ->
                        currentTrack = track.copy(isFavorite = !track.isFavorite)
                    },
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

        // Tap heart button -> confirmation snackbar shows and state updates
        composeRule.onNodeWithTag("np_favorite_button").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("تمت الإضافة إلى قائمة المفضلة").assertIsDisplayed()

        // Tap heart button again -> removes from favorites
        composeRule.onNodeWithTag("np_favorite_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("تمت الإزالة من المفضلة").assertIsDisplayed()

        // Open quick menu -> verify favorite item was removed from menu
        composeRule.onNodeWithTag("np_quick_menu_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("np_menu_favorite_item").assertDoesNotExist()
        composeRule.onNodeWithText("إضافة إلى المفضلة").assertDoesNotExist()
    }

    @Test
    fun `playlists tab shows dedicated favorites card when favorites exist opens detail and removes safely`() {
        val t1 = sampleTrack(1L, title = "سكون الليل", isFavorite = true)
        val t2 = sampleTrack(2L, title = "نسيم الفجر", isFavorite = true)
        val t3 = sampleTrack(3L, title = "موسيقى الصباح", isFavorite = false)
        var playAllTracks: List<MediaTrack>? = null
        var shuffleTracks: List<MediaTrack>? = null
        var deletedTracksCalls = 0

        composeRule.setContent {
            var favoriteTracks by remember { mutableStateOf(emptyList<MediaTrack>()) }
            var favoritesOpen by remember { mutableStateOf(false) }

            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl, languageTag = "ar") {
                LibraryScreen(
                    uiState = LibraryUiState.Content(
                        selectedTab = LibraryTab.PLAYLISTS,
                        tracks = listOf(t1, t2, t3),
                        playlists = emptyList(),
                        favoriteTracks = favoriteTracks,
                        isFavoritesPlaylistSelected = favoritesOpen,
                        allAudioTracks = listOf(t1, t2, t3),
                    ),
                    playerState = PlayerUiState(),
                    snackbarHostState = remember { SnackbarHostState() },
                    onRequestPermission = {},
                    onRefresh = {
                        // Simulate user favoriting t1 & t2
                        favoriteTracks = listOf(t1, t2)
                    },
                    onSelectTab = {},
                    onSearchQueryChange = {},
                    onSelectSort = {},
                    onPlayTrack = { _, _ -> },
                    onPlayAll = { playAllTracks = it },
                    onShufflePlay = { shuffleTracks = it },
                    onOpenFavoritesPlaylist = { favoritesOpen = true },
                    onCloseFavoritesPlaylist = { favoritesOpen = false },
                    onSetTracksFavorite = { tracks, isFavorite ->
                        favoriteTracks = if (isFavorite) {
                            (favoriteTracks + tracks.map { it.copy(isFavorite = true) }).distinctBy { it.id }
                        } else {
                            val removeIds = tracks.map { it.id }.toSet()
                            favoriteTracks.filterNot { it.id in removeIds }
                        }
                    },
                    onOpenFolder = {},
                    onCloseFolder = {},
                    onCreatePlaylist = {},
                    onAddTrackToPlaylist = { _, _ -> },
                    onDeletePlaylist = {},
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

        // Initially no favorites -> dedicated Favorites card does not exist
        composeRule.onNodeWithTag("favorites_playlist_card").assertDoesNotExist()

        // Simulate adding songs to favorites via refresh hook -> dedicated Favorites card appears even with 0 user playlists
        composeRule.onNodeWithTag("library_refresh_button").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("favorites_playlist_card").assertIsDisplayed()
        composeRule.onNodeWithText("المفضلة").assertIsDisplayed()
        composeRule.onNodeWithText("مخصصة").assertIsDisplayed()

        // Tap Favorites card -> opens dedicated Favorites playlist detail
        composeRule.onNodeWithTag("favorites_playlist_card").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("favorites_playlist_detail").assertIsDisplayed()
        composeRule.onNodeWithTag("collection_play_all_button").performClick()
        assertEquals(listOf(t1, t2), playAllTracks)
        composeRule.onNodeWithTag("collection_shuffle_button").performClick()
        assertEquals(listOf(t1, t2), shuffleTracks)

        // Add track 3 from library directly into Favorites
        composeRule.onNodeWithTag("playlist_add_tracks_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("playlist_add_track_row_3").performClick()
        composeRule.onNodeWithTag("playlist_add_tracks_confirm").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("موسيقى الصباح").assertIsDisplayed()

        // Remove track 1 from Favorites without deleting any file
        composeRule.onNodeWithTag("favorites_remove_track_1").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("favorites_remove_track_1").assertDoesNotExist()
        assertEquals(0, deletedTracksCalls)
    }

    @Test
    fun `favorites playlist renders localized English title and dedicated badge in LTR`() {
        val t1 = sampleTrack(1L, title = "Golden Dusk", isFavorite = true)

        composeRule.setContent {
            VPlayerTheme(darkTheme = false, layoutDirection = LayoutDirection.Ltr, languageTag = "en") {
                LibraryScreen(
                    uiState = LibraryUiState.Content(
                        selectedTab = LibraryTab.PLAYLISTS,
                        tracks = listOf(t1),
                        playlists = emptyList(),
                        favoriteTracks = listOf(t1),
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
                    onTogglePlayPause = {},
                    onSkipNext = {},
                    onOpenFullPlayer = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("favorites_playlist_card").assertIsDisplayed()
        composeRule.onNodeWithText("Favorites").assertIsDisplayed()
        composeRule.onNodeWithText("Dedicated").assertIsDisplayed()
    }
}
