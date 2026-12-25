package com.example

import android.content.Context
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.LayoutDirection
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.vplayer.core.data.local.db.TrackEntity
import com.vplayer.core.data.local.db.TrackFingerprint
import com.vplayer.core.data.local.db.TrackStatsEntity
import com.vplayer.core.data.local.db.VPlayerDatabase
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.data.model.MediaType
import com.vplayer.core.data.model.MostPlayedTrack
import com.vplayer.core.designsystem.R as DsR
import com.vplayer.core.designsystem.theme.VPlayerTheme
import com.vplayer.core.player.model.PlayerUiState
import com.vplayer.feature.library.LibraryScreen
import com.vplayer.feature.library.LibraryTab
import com.vplayer.feature.library.LibraryUiState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w360dp-h800dp-xhdpi")
class MostPlayedSmartPlaylistTest {

    @get:Rule
    val composeRule = createComposeRule()

    private var dbToClose: VPlayerDatabase? = null

    @After
    fun tearDown() {
        dbToClose?.close()
        dbToClose = null
    }

    private fun trackEntity(
        id: Long,
        title: String = "Track $id",
        artist: String = "Artist $id",
        isHidden: Boolean = false,
        isTrashed: Boolean = false,
        duration: Long = 180_000L,
    ) = TrackEntity(
        id = id,
        title = title,
        artist = artist,
        album = "Album $id",
        folderName = "Music",
        folderPath = "/storage/emulated/0/Music",
        duration = duration,
        size = 3_000_000L + id,
        mimeType = "audio/mpeg",
        dateAdded = id * 10L,
        uri = "content://media/external/audio/media/$id",
        albumArtUri = null,
        isHidden = isHidden,
        isTrashed = isTrashed,
        fileName = "track_$id.mp3",
    )

    private fun mediaTrack(
        id: Long,
        title: String = "Track $id",
        artist: String = "Artist $id",
    ) = MediaTrack(
        id = id,
        title = title,
        artist = artist,
        album = "Album $id",
        folderName = "Music",
        folderPath = "/storage/emulated/0/Music",
        durationMs = 180_000L,
        sizeBytes = 3_000_000L + id,
        mimeType = "audio/mpeg",
        dateAddedSec = id * 10L,
        contentUri = "content://media/external/audio/media/$id",
        albumArtUri = null,
    )

    private fun createInMemoryDb(): VPlayerDatabase {
        val context: Context = ApplicationProvider.getApplicationContext()
        return Room.inMemoryDatabaseBuilder(context, VPlayerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
            .also { dbToClose = it }
    }

    @Test
    fun `query orders by manualPlayCount desc, tie-breaks by recency, excludes zero and deleted tracks, and limits to 100`(): Unit =
        runBlocking {
            val db = createInMemoryDb()
            val trackDao = db.trackDao()
            val statsDao = db.trackStatsDao()

            // Insert 105 normal tracks + 1 hidden + 1 trashed + 1 zero-count
            val entities = (1L..105L).map { trackEntity(it, title = "Song $it") } +
                listOf(
                    trackEntity(200L, title = "Hidden Song", isHidden = true),
                    trackEntity(201L, title = "Trashed Song", isTrashed = true),
                    trackEntity(202L, title = "Never Played"),
                )
            trackDao.insertNewTracks(entities)

            // Stats for 1..105 (tracks 10 and 20 tie at 10 plays; 20 is newer)
            for (id in 1L..105L) {
                val plays = when (id) {
                    10L -> 10
                    20L -> 10
                    30L -> 12
                    else -> 1
                }
                val ts = when (id) {
                    10L -> 1_000L
                    20L -> 5_000L
                    30L -> 2_000L
                    else -> id
                }
                statsDao.upsert(
                    TrackStatsEntity(
                        trackId = id,
                        fingerprint = TrackFingerprint.fromTrack(entities.first { it.id == id }),
                        manualPlayCount = plays,
                        lastManualPlayedAt = ts,
                        hasLyrics = false,
                    ),
                )
            }
            // Deleted track (id 999 has stats but no row in tracks)
            statsDao.upsert(TrackStatsEntity(999L, "fp_deleted", manualPlayCount = 99, lastManualPlayedAt = 9_999L))
            // Hidden & trashed & zero-count stats
            statsDao.upsert(TrackStatsEntity(200L, "fp_hidden", manualPlayCount = 50, lastManualPlayedAt = 9_999L))
            statsDao.upsert(TrackStatsEntity(201L, "fp_trashed", manualPlayCount = 60, lastManualPlayedAt = 9_999L))
            statsDao.upsert(TrackStatsEntity(202L, "fp_zero", manualPlayCount = 0, lastManualPlayedAt = 9_999L))

            val rows = statsDao.observeTopMostPlayedRows(
                mediaType = MediaType.AUDIO.name,
                limit = 100,
                includeShort = false,
                includeSystemHidden = false,
            ).first()

            assertEquals(100, rows.size)
            assertEquals(30L, rows[0].track.id)
            assertEquals(12, rows[0].manualPlayCount)
            assertEquals(20L, rows[1].track.id)
            assertEquals(10, rows[1].manualPlayCount)
            assertEquals(10L, rows[2].track.id)
            assertEquals(10, rows[2].manualPlayCount)
            assertTrue(rows.none { it.track.id in setOf(999L, 200L, 201L, 202L) })

            // Verify disk retention: stats outside top 100 were NOT deleted
            assertTrue(statsDao.getAll().size >= 105)
        }

    @Test
    fun `flow re-emits reordered top list immediately when a manual play is recorded`(): Unit =
        runBlocking {
            val db = createInMemoryDb()
            val trackDao = db.trackDao()
            val statsDao = db.trackStatsDao()

            val t1 = trackEntity(1L, title = "Alpha")
            val t2 = trackEntity(2L, title = "Beta")
            trackDao.insertNewTracks(listOf(t1, t2))

            statsDao.upsert(TrackStatsEntity(1L, TrackFingerprint.fromTrack(t1), manualPlayCount = 2, lastManualPlayedAt = 100L))
            statsDao.upsert(TrackStatsEntity(2L, TrackFingerprint.fromTrack(t2), manualPlayCount = 1, lastManualPlayedAt = 200L))

            val emissions = mutableListOf<List<Pair<Long, Int>>>()
            val collector = launch {
                statsDao.observeTopMostPlayedRows(
                    mediaType = MediaType.AUDIO.name,
                    limit = 100,
                ).take(3).collect { rows ->
                    emissions.add(rows.map { it.track.id to it.manualPlayCount })
                }
            }

            // Wait for initial emission
            while (emissions.isEmpty()) kotlinx.coroutines.delay(10L)
            assertEquals(listOf(1L to 2, 2L to 1), emissions.last())

            // Play track 2 manually -> tie at 2 plays, track 2 is more recent -> jumps to #1 immediately
            statsDao.recordManualPlay(2L, TrackFingerprint.fromTrack(t2), playedAtMs = 500L)
            while (emissions.size < 2) kotlinx.coroutines.delay(10L)
            assertEquals(listOf(2L to 2, 1L to 2), emissions.last())

            // Play track 2 again -> 3 plays
            statsDao.recordManualPlay(2L, TrackFingerprint.fromTrack(t2), playedAtMs = 600L)
            while (emissions.size < 3) kotlinx.coroutines.delay(10L)
            assertEquals(listOf(2L to 3, 1L to 2), emissions.last())

            collector.cancel()
        }

    @Test
    fun `playlists tab opens empty state, renders featured rank 1 and Arabic plurals, and reorders live without reopening`() {
        val t1 = mediaTrack(1L, title = "نسيم الليل", artist = "فنان أول")
        val t2 = mediaTrack(2L, title = "فجر هادئ", artist = "فنان ثاني")
        val t3 = mediaTrack(3L, title = "رحلة صوتية", artist = "فنان ثالث")

        composeRule.setContent {
            var isOpen by remember { mutableStateOf(false) }
            var entries by remember { mutableStateOf<List<MostPlayedTrack>>(emptyList()) }

            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl, languageTag = "ar") {
                LibraryScreen(
                    uiState = LibraryUiState.Content(
                        selectedTab = LibraryTab.PLAYLISTS,
                        tracks = listOf(t1, t2, t3),
                        mostPlayedTracks = entries,
                        isMostPlayedPlaylistSelected = isOpen,
                        allAudioTracks = listOf(t1, t2, t3),
                    ),
                    playerState = PlayerUiState(),
                    snackbarHostState = remember { SnackbarHostState() },
                    onRequestPermission = {},
                    onRefresh = {
                        // Seed initial counts: t1=3, t2=2, t3=1
                        entries = listOf(
                            MostPlayedTrack(t1, manualPlayCount = 3, lastManualPlayedAt = 300L),
                            MostPlayedTrack(t2, manualPlayCount = 2, lastManualPlayedAt = 200L),
                            MostPlayedTrack(t3, manualPlayCount = 1, lastManualPlayedAt = 100L),
                        )
                    },
                    onSelectTab = {},
                    onSearchQueryChange = {},
                    onSelectSort = {},
                    onPlayTrack = { tracks, index ->
                        // Simulate manual play incrementing the clicked track and live-reordering
                        val played = tracks[index]
                        val updated = entries.map { entry ->
                            if (entry.track.id == played.id) {
                                entry.copy(
                                    manualPlayCount = entry.manualPlayCount + 1,
                                    lastManualPlayedAt = 1_000L + entry.manualPlayCount,
                                )
                            } else {
                                entry
                            }
                        }.sortedWith(
                            compareByDescending<MostPlayedTrack> { it.manualPlayCount }
                                .thenByDescending { it.lastManualPlayedAt },
                        )
                        entries = updated
                    },
                    onOpenMostPlayedPlaylist = { isOpen = true },
                    onCloseMostPlayedPlaylist = { isOpen = false },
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

        // Smart card is always visible on Playlists tab
        composeRule.onNodeWithTag("most_played_playlist_card").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        // Clear empty state when there are no manually played tracks
        composeRule.onNodeWithTag("most_played_empty_state").assertIsDisplayed()

        // Seed 3 tracks with counts 3, 2, 1 while staying on the open screen
        composeRule.onNodeWithTag("library_refresh_button").performClick()
        composeRule.waitForIdle()

        // Featured card shows #1 track (t1, 3 plays -> Arabic few plural with locale digits)
        val arLocale = java.util.Locale.forLanguageTag("ar")
        val threePlays = String.format(arLocale, "%d مرات", 3)
        composeRule.onNode(
            hasText("نسيم الليل") and hasAnyAncestor(hasTestTag("most_played_featured_card")),
            useUnmergedTree = true,
        ).assertIsDisplayed()
        composeRule.onNode(
            hasText(threePlays) and hasAnyAncestor(hasTestTag("most_played_featured_card")),
            useUnmergedTree = true,
        ).assertIsDisplayed()

        // Ranked rows show Arabic dual ("مرتان") and singular ("مرة واحدة")
        composeRule.onNode(
            hasText("مرتان") and hasAnyAncestor(hasTestTag("most_played_row_2")),
            useUnmergedTree = true,
        ).assertIsDisplayed()
        composeRule.onNode(
            hasText("مرة واحدة") and hasAnyAncestor(hasTestTag("most_played_row_3")),
            useUnmergedTree = true,
        ).assertIsDisplayed()

        // Tap t2 (2 -> 3 tie-break newer -> #1 immediately without reopening!)
        composeRule.onNodeWithTag("most_played_row_2").performClick()
        composeRule.waitForIdle()
        composeRule.onNode(
            hasText("فجر هادئ") and hasAnyAncestor(hasTestTag("most_played_featured_card")),
            useUnmergedTree = true,
        ).assertIsDisplayed()
        composeRule.onNode(
            hasText(threePlays) and hasAnyAncestor(hasTestTag("most_played_featured_card")),
            useUnmergedTree = true,
        ).assertIsDisplayed()
        // Former #1 moved down to row_1
        composeRule.onNodeWithTag("most_played_row_1").assertIsDisplayed()
    }

    @Test
    fun `most played renders English plurals correctly in LTR`() {
        val t1 = mediaTrack(1L, title = "Midnight Signal", artist = "Signal One")
        val t2 = mediaTrack(2L, title = "Quiet Dawn", artist = "Dawn Duo")

        composeRule.setContent {
            VPlayerTheme(darkTheme = false, layoutDirection = LayoutDirection.Ltr, languageTag = "en") {
                LibraryScreen(
                    uiState = LibraryUiState.Content(
                        selectedTab = LibraryTab.PLAYLISTS,
                        tracks = listOf(t1, t2),
                        mostPlayedTracks = listOf(
                            MostPlayedTrack(t1, manualPlayCount = 11, lastManualPlayedAt = 200L),
                            MostPlayedTrack(t2, manualPlayCount = 1, lastManualPlayedAt = 100L),
                        ),
                        isMostPlayedPlaylistSelected = true,
                        allAudioTracks = listOf(t1, t2),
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

        composeRule.onNodeWithText("Most Played").assertIsDisplayed()
        composeRule.onNodeWithText("#1 Top Track").assertIsDisplayed()
        composeRule.onNode(
            hasText("11 plays") and hasAnyAncestor(hasTestTag("most_played_featured_card")),
            useUnmergedTree = true,
        ).assertIsDisplayed()
        composeRule.onNode(
            hasText("1 play") and hasAnyAncestor(hasTestTag("most_played_row_2")),
            useUnmergedTree = true,
        ).assertIsDisplayed()

        // Verify Arabic CLDR plurals directly via Context resources for 1, 2, 3, 11, 100
        val arLocale = java.util.Locale.forLanguageTag("ar")
        val baseContext: Context = ApplicationProvider.getApplicationContext()
        val arConfig = android.content.res.Configuration(baseContext.resources.configuration).apply {
            setLocale(arLocale)
        }
        val arRes = baseContext.createConfigurationContext(arConfig).resources
        assertEquals("مرة واحدة", arRes.getQuantityString(DsR.plurals.plays_count, 1, 1))
        assertEquals("مرتان", arRes.getQuantityString(DsR.plurals.plays_count, 2, 2))
        assertEquals(String.format(arLocale, "%d مرات", 3), arRes.getQuantityString(DsR.plurals.plays_count, 3, 3))
        assertEquals(String.format(arLocale, "%d مرة", 11), arRes.getQuantityString(DsR.plurals.plays_count, 11, 11))
        assertEquals(String.format(arLocale, "%d مرة", 100), arRes.getQuantityString(DsR.plurals.plays_count, 100, 100))
    }
}
