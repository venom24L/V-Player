package com.example

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.LayoutDirection
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.vplayer.core.data.local.db.TrackEntity
import com.vplayer.core.data.local.db.VPlayerDatabase
import com.vplayer.core.data.local.mediastore.SafHiddenAudioScanner
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.data.model.MediaTrackSource
import com.vplayer.core.data.model.MediaType
import com.vplayer.core.designsystem.theme.VPlayerTheme
import com.vplayer.core.player.engine.AppLanguage
import com.vplayer.core.player.engine.AppPreferences
import com.vplayer.feature.library.HiddenFilesScreen
import com.vplayer.feature.library.SettingsScreen
import com.vplayer.feature.library.TrackActionsBottomSheet
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LibraryVisibilityAndMigrationTest {

    @get:Rule
    val composeRule = createComposeRule()

    private var dbToClose: VPlayerDatabase? = null

    @After
    fun tearDown() {
        dbToClose?.close()
        dbToClose = null
    }

    @Test
    fun `migration 2 to 3 preserves tracks playlists favorites playCount and position`(): Unit = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        val dbName = "migration_v2_v3_test.db"
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()
        if (dbFile.exists()) dbFile.delete()

        // Create legacy v2 schema with user data
        val legacySql = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        legacySql.execSQL(
            """
            CREATE TABLE tracks (
                id INTEGER NOT NULL PRIMARY KEY,
                title TEXT NOT NULL,
                artist TEXT NOT NULL,
                album TEXT NOT NULL,
                folderName TEXT NOT NULL,
                folderPath TEXT NOT NULL,
                duration INTEGER NOT NULL,
                size INTEGER NOT NULL,
                mimeType TEXT NOT NULL,
                dateAdded INTEGER NOT NULL,
                uri TEXT NOT NULL,
                albumArtUri TEXT,
                playCount INTEGER NOT NULL,
                isFavorite INTEGER NOT NULL,
                lastPlayedPosition INTEGER NOT NULL,
                mediaType TEXT NOT NULL
            )
            """.trimIndent(),
        )
        legacySql.execSQL(
            """
            CREATE TABLE playlists (
                id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                name TEXT NOT NULL,
                createdAtMs INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        legacySql.execSQL(
            """
            CREATE TABLE playlist_track_cross_ref (
                playlistId INTEGER NOT NULL,
                trackId INTEGER NOT NULL,
                position INTEGER NOT NULL,
                PRIMARY KEY(playlistId, trackId),
                FOREIGN KEY(playlistId) REFERENCES playlists(id) ON UPDATE NO ACTION ON DELETE CASCADE,
                FOREIGN KEY(trackId) REFERENCES tracks(id) ON UPDATE NO ACTION ON DELETE CASCADE
            )
            """.trimIndent(),
        )
        legacySql.execSQL("CREATE INDEX IF NOT EXISTS index_tracks_mediaType ON tracks(mediaType)")
        legacySql.execSQL("CREATE INDEX IF NOT EXISTS index_tracks_title ON tracks(title)")
        legacySql.execSQL("CREATE INDEX IF NOT EXISTS index_tracks_artist ON tracks(artist)")
        legacySql.execSQL("CREATE INDEX IF NOT EXISTS index_tracks_folderName ON tracks(folderName)")
        legacySql.execSQL("CREATE INDEX IF NOT EXISTS index_tracks_folderPath ON tracks(folderPath)")
        legacySql.execSQL("CREATE INDEX IF NOT EXISTS index_tracks_isFavorite ON tracks(isFavorite)")
        legacySql.execSQL("CREATE INDEX IF NOT EXISTS index_tracks_playCount ON tracks(playCount)")
        legacySql.execSQL("CREATE INDEX IF NOT EXISTS index_tracks_dateAdded ON tracks(dateAdded)")
        legacySql.execSQL("CREATE INDEX IF NOT EXISTS index_playlist_track_cross_ref_trackId ON playlist_track_cross_ref(trackId)")
        legacySql.execSQL(
            """
            INSERT INTO tracks VALUES (
                10, 'Legacy Song', 'Artist A', 'Album A', 'Music', 'Music',
                180000, 5000000, 'audio/mpeg', 1000, 'content://media/10', NULL,
                7, 1, 42000, 'AUDIO'
            )
            """.trimIndent(),
        )
        legacySql.execSQL("INSERT INTO playlists VALUES (1, 'Favorites Mix', 5000)")
        legacySql.execSQL("INSERT INTO playlist_track_cross_ref VALUES (1, 10, 0)")
        legacySql.version = 2
        legacySql.close()

        // Run real Room migration 2 -> 3 -> 4 -> 5 -> 6
        val migratedDb = Room.databaseBuilder(context, VPlayerDatabase::class.java, dbName)
            .addMigrations(
                VPlayerDatabase.MIGRATION_2_3,
                VPlayerDatabase.MIGRATION_3_4,
                VPlayerDatabase.MIGRATION_4_5,
                VPlayerDatabase.MIGRATION_5_6,
                VPlayerDatabase.MIGRATION_6_7,
                VPlayerDatabase.MIGRATION_7_8,
                VPlayerDatabase.MIGRATION_8_9,
                VPlayerDatabase.MIGRATION_9_10,
            )
            .allowMainThreadQueries()
            .build()
        dbToClose = migratedDb

        val tracks = migratedDb.trackDao().observeTracksByNameAsc(MediaType.AUDIO.name).first()
        assertEquals(1, tracks.size)
        val track = tracks.first()
        assertEquals(10L, track.id)
        assertEquals("Legacy Song", track.title)
        assertEquals(7, track.playCount)
        assertTrue(track.isFavorite)
        assertEquals(42_000L, track.lastPlayedPosition)
        assertFalse(track.isHidden)
        assertEquals(MediaTrackSource.MEDIASTORE.name, track.source)
        assertEquals(0L, track.lastPlayedAtMs)
        assertEquals(0, track.skipCount)

        migratedDb.trackDao().recordTrackPlayed(10L, 123_456L)
        migratedDb.trackDao().incrementSkipCount(10L)
        val stats = migratedDb.trackDao().getTrackShuffleStatsByIds(listOf(10L))
        assertEquals(1, stats.size)
        assertEquals(123_456L, stats.first().lastPlayedAtMs)
        assertEquals(1, stats.first().skipCount)

        val playlists = migratedDb.playlistDao().observePlaylistsWithTracks().first()
        assertEquals(1, playlists.size)
        assertEquals("Favorites Mix", playlists.first().playlist.name)
        assertEquals(listOf(10L), playlists.first().tracks.map { it.id })

        dbFile.delete()
    }

    @Test
    fun `dao filters short audio user hidden and saf system hidden tracks and preserves across sync`() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        val db = Room.inMemoryDatabaseBuilder(context, VPlayerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dbToClose = db
        val dao = db.trackDao()

        val normalTrack = TrackEntity(
            id = 1L,
            title = "Normal",
            artist = "A",
            album = "Al",
            folderName = "Music",
            folderPath = "Music",
            duration = 60_000L,
            size = 1000L,
            mimeType = "audio/mpeg",
            dateAdded = 100L,
            uri = "content://media/1",
            albumArtUri = null,
            playCount = 3,
            isFavorite = true,
            lastPlayedPosition = 12_000L,
            source = MediaTrackSource.MEDIASTORE.name,
        )
        val shortTrack = TrackEntity(
            id = 2L,
            title = "Short Chime",
            artist = "B",
            album = "Al",
            folderName = "Notifications",
            folderPath = "Notifications",
            duration = 4_000L,
            size = 100L,
            mimeType = "audio/ogg",
            dateAdded = 101L,
            uri = "content://media/2",
            albumArtUri = null,
            source = MediaTrackSource.MEDIASTORE.name,
        )
        val safHiddenTrack = TrackEntity(
            id = SafHiddenAudioScanner.stableNegativeId("content://saf/.nomedia/secret.mp3"),
            title = ".secret",
            artist = "C",
            album = "",
            folderName = ".hidden",
            folderPath = ".hidden",
            duration = 90_000L,
            size = 2000L,
            mimeType = "audio/mpeg",
            dateAdded = 102L,
            uri = "content://saf/.nomedia/secret.mp3",
            albumArtUri = null,
            source = MediaTrackSource.SAF_HIDDEN.name,
        )

        dao.insertNewTracks(listOf(normalTrack, shortTrack, safHiddenTrack))

        // Default: only normal track (excludes short < 15s and SAF_HIDDEN)
        assertEquals(
            listOf(1L),
            dao.observeTracksByNameAsc(MediaType.AUDIO.name, includeShort = false, includeSystemHidden = false)
                .first().map { it.id },
        )

        // Enable short audio
        assertEquals(
            listOf(1L, 2L),
            dao.observeTracksByNameAsc(MediaType.AUDIO.name, includeShort = true, includeSystemHidden = false)
                .first().map { it.id },
        )

        // Enable system hidden files
        assertEquals(
            listOf(safHiddenTrack.id, 1L, 2L),
            dao.observeTracksByNameAsc(MediaType.AUDIO.name, includeShort = true, includeSystemHidden = true)
                .first().map { it.id },
        )

        // Hide normal track -> disappears from main list, appears in hidden list
        dao.setHidden(1L, true)
        assertEquals(
            emptyList<Long>(),
            dao.observeTracksByNameAsc(MediaType.AUDIO.name, includeShort = false, includeSystemHidden = false)
                .first().map { it.id },
        )
        assertEquals(
            listOf(1L),
            dao.observeHiddenTracks(MediaType.AUDIO.name).first().map { it.id },
        )

        // MediaStore re-sync must preserve isHidden, playCount, isFavorite, lastPlayedPosition AND keep SAF_HIDDEN
        dao.syncTracksPreservingUserData(
            mediaType = MediaType.AUDIO.name,
            scannedTracks = listOf(normalTrack.copy(title = "Normal Renamed")),
            source = MediaTrackSource.MEDIASTORE.name,
        )
        val hiddenAfterSync = dao.observeHiddenTracks(MediaType.AUDIO.name).first()
        assertEquals(1, hiddenAfterSync.size)
        assertEquals("Normal Renamed", hiddenAfterSync.first().title)
        assertEquals(3, hiddenAfterSync.first().playCount)
        assertTrue(hiddenAfterSync.first().isFavorite)
        assertEquals(12_000L, hiddenAfterSync.first().lastPlayedPosition)
        assertTrue(hiddenAfterSync.first().isHidden)

        // SAF_HIDDEN row survived MediaStore sync
        val safStillPresent = dao.observeTracksByNameAsc(
            mediaType = MediaType.AUDIO.name,
            includeShort = false,
            includeSystemHidden = true,
        ).first()
        assertEquals(listOf(safHiddenTrack.id), safStillPresent.map { it.id })

        // Unhide normal track
        dao.setHidden(1L, false)
        assertEquals(
            listOf(1L),
            dao.observeTracksByNameAsc(MediaType.AUDIO.name, includeShort = false, includeSystemHidden = false)
                .first().map { it.id },
        )
    }

    @Test
    fun `saf scanner helpers classify audio and produce stable negative ids`() {
        assertTrue(SafHiddenAudioScanner.isAudioDocument("audio/mpeg", "song.dat"))
        assertTrue(SafHiddenAudioScanner.isAudioDocument("", ".voice_note.opus"))
        assertFalse(SafHiddenAudioScanner.isAudioDocument("image/jpeg", "cover.jpg"))
        assertFalse(SafHiddenAudioScanner.isAudioDocument("application/octet-stream", ".nomedia"))

        val id1 = SafHiddenAudioScanner.stableNegativeId("content://tree/primary/.secret/track.mp3")
        val id2 = SafHiddenAudioScanner.stableNegativeId("content://tree/primary/.secret/track.mp3")
        val id3 = SafHiddenAudioScanner.stableNegativeId("content://tree/primary/.secret/other.mp3")
        assertTrue(id1 < 0L)
        assertEquals(id1, id2)
        assertNotEquals(id1, id3)
    }

    @Test
    fun `settings screen shows library visibility toggles defaulting off and hidden files row`() {
        var shortToggled: Boolean? = null
        var hiddenOpened = false
        var systemHiddenToggled: Boolean? = null

        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl, languageTag = "ar") {
                SettingsScreen(
                    appPreferences = AppPreferences(
                        isRtl = true,
                        language = AppLanguage.ARABIC,
                    ),
                    hiddenTracksCount = 2,
                    onSelectLayoutDirection = {},
                    onSelectLanguage = {},
                    onToggleShortAudio = { shortToggled = it },
                    onOpenHiddenFiles = { hiddenOpened = true },
                    onToggleSystemHiddenFiles = { systemHiddenToggled = it },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("settings_files_row").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("settings_subpage_files")
            .performScrollToNode(hasTestTag("settings_short_audio_toggle"))
        composeRule.onNodeWithTag("settings_short_audio_toggle").assertIsOff()
        composeRule.onNodeWithTag("settings_short_audio_toggle").performClick()
        assertEquals(true, shortToggled)

        composeRule.onNodeWithTag("settings_subpage_files")
            .performScrollToNode(hasTestTag("settings_hidden_files_row"))
        val hiddenRowNode = composeRule.onNodeWithTag("settings_hidden_files_row")
        hiddenRowNode.assertIsDisplayed()
        composeRule.onNodeWithTag("settings_hidden_files_row_badge", useUnmergedTree = true)
            .assertIsDisplayed()
        hiddenRowNode.performClick()
        assertTrue(hiddenOpened)

        composeRule.onNodeWithTag("settings_subpage_files")
            .performScrollToNode(hasTestTag("settings_system_hidden_toggle"))
        composeRule.onNodeWithTag("settings_system_hidden_toggle").assertIsOff()
        composeRule.onNodeWithTag("settings_system_hidden_toggle").performClick()
        assertEquals(true, systemHiddenToggled)

        composeRule.onNodeWithTag("settings_subpage_files")
            .performScrollToNode(hasTestTag("settings_saf_pick_folder_button"))
        composeRule.onNodeWithTag("settings_saf_pick_folder_button").assertIsDisplayed()
    }

    @Test
    fun `track actions sheet includes hide option`() {
        val sampleTrack = MediaTrack(
            id = 42L,
            title = "Hidden Track",
            artist = "Test Artist",
            album = "Test Album",
            folderName = "Music",
            folderPath = "Music",
            durationMs = 120_000L,
            sizeBytes = 3_000_000L,
            mimeType = "audio/mpeg",
            dateAddedSec = 100L,
            contentUri = "",
            albumArtUri = null,
            isHidden = true,
        )
        var hideClicked = false

        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl, languageTag = "ar") {
                TrackActionsBottomSheet(
                    tracks = listOf(sampleTrack),
                    onAddToPlaylist = {},
                    onShare = {},
                    onShowInfo = {},
                    onSetRingtone = {},
                    onHide = { hideClicked = true },
                    onDelete = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("action_hide").assertIsDisplayed().performClick()
        assertTrue(hideClicked)
    }

    @Test
    fun `hidden files screen restores tracks and closes on back`() {
        val sampleTrack = MediaTrack(
            id = 42L,
            title = "Hidden Track",
            artist = "Test Artist",
            album = "Test Album",
            folderName = "Music",
            folderPath = "Music",
            durationMs = 120_000L,
            sizeBytes = 3_000_000L,
            mimeType = "audio/mpeg",
            dateAddedSec = 100L,
            contentUri = "",
            albumArtUri = null,
            isHidden = true,
        )
        var restoredTrack: MediaTrack? = null
        var dismissed = false

        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl, languageTag = "ar") {
                HiddenFilesScreen(
                    hiddenTracks = listOf(sampleTrack),
                    onUnhideTrack = { restoredTrack = it },
                    onDismiss = { dismissed = true },
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Hidden Track").assertIsDisplayed()
        composeRule.onNodeWithTag("hidden_unhide_42").performClick()
        assertEquals(42L, restoredTrack?.id)
        composeRule.onNodeWithTag("hidden_files_back_button").performClick()
        assertTrue(dismissed)
    }
}
