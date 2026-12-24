package com.example

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.LayoutDirection
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.vplayer.core.data.local.db.PlaylistEntity
import com.vplayer.core.data.local.db.PlaylistTrackCrossRef
import com.vplayer.core.data.local.db.TrackEntity
import com.vplayer.core.data.local.db.VPlayerDatabase
import com.vplayer.core.data.local.db.toDomain
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.data.model.MediaTrackSource
import com.vplayer.core.data.model.MediaType
import com.vplayer.core.designsystem.theme.VPlayerTheme
import com.vplayer.core.player.engine.AppLanguage
import com.vplayer.core.player.engine.AppPreferences
import com.vplayer.feature.library.LibraryMediaActions
import com.vplayer.feature.library.PermanentDeleteWarningDialog
import com.vplayer.feature.library.RecentlyDeletedScreen
import com.vplayer.feature.library.SettingsScreen
import com.vplayer.feature.library.TrashSupport
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RecentlyDeletedAndTrashTest {

    @get:Rule
    val composeRule = createComposeRule()

    private var dbToClose: VPlayerDatabase? = null

    @After
    fun tearDown() {
        dbToClose?.close()
        dbToClose = null
    }

    @Test
    fun `migration 3 to 4 preserves tracks hidden state source favorites playlists playCount and position`(): Unit =
        runBlocking {
            val context: Context = ApplicationProvider.getApplicationContext()
            val dbName = "migration_v3_v4_test.db"
            val dbFile = context.getDatabasePath(dbName)
            dbFile.parentFile?.mkdirs()
            if (dbFile.exists()) dbFile.delete()

            val v3Sql = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
            v3Sql.execSQL(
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
                    mediaType TEXT NOT NULL,
                    isHidden INTEGER NOT NULL DEFAULT 0,
                    source TEXT NOT NULL DEFAULT 'MEDIASTORE'
                )
                """.trimIndent(),
            )
            v3Sql.execSQL(
                """
                CREATE TABLE playlists (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    name TEXT NOT NULL,
                    createdAtMs INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            v3Sql.execSQL(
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
            v3Sql.execSQL("CREATE INDEX IF NOT EXISTS index_tracks_mediaType ON tracks(mediaType)")
            v3Sql.execSQL("CREATE INDEX IF NOT EXISTS index_tracks_title ON tracks(title)")
            v3Sql.execSQL("CREATE INDEX IF NOT EXISTS index_tracks_artist ON tracks(artist)")
            v3Sql.execSQL("CREATE INDEX IF NOT EXISTS index_tracks_folderName ON tracks(folderName)")
            v3Sql.execSQL("CREATE INDEX IF NOT EXISTS index_tracks_folderPath ON tracks(folderPath)")
            v3Sql.execSQL("CREATE INDEX IF NOT EXISTS index_tracks_isFavorite ON tracks(isFavorite)")
            v3Sql.execSQL("CREATE INDEX IF NOT EXISTS index_tracks_playCount ON tracks(playCount)")
            v3Sql.execSQL("CREATE INDEX IF NOT EXISTS index_tracks_dateAdded ON tracks(dateAdded)")
            v3Sql.execSQL("CREATE INDEX IF NOT EXISTS index_tracks_isHidden ON tracks(isHidden)")
            v3Sql.execSQL("CREATE INDEX IF NOT EXISTS index_tracks_source ON tracks(source)")
            v3Sql.execSQL("CREATE INDEX IF NOT EXISTS index_playlist_track_cross_ref_trackId ON playlist_track_cross_ref(trackId)")
            v3Sql.execSQL(
                """
                INSERT INTO tracks VALUES (
                    77, 'V3 Song', 'Artist Z', 'Album Z', 'Music', 'Music',
                    200000, 6000000, 'audio/mpeg', 2000, 'content://media/external/audio/media/77', NULL,
                    12, 1, 55000, 'AUDIO', 0, 'MEDIASTORE'
                )
                """.trimIndent(),
            )
            v3Sql.execSQL("INSERT INTO playlists VALUES (2, 'Roadtrip', 9000)")
            v3Sql.execSQL("INSERT INTO playlist_track_cross_ref VALUES (2, 77, 0)")
            v3Sql.version = 3
            v3Sql.close()

            val migratedDb = Room.databaseBuilder(context, VPlayerDatabase::class.java, dbName)
                .addMigrations(
                    VPlayerDatabase.MIGRATION_2_3,
                    VPlayerDatabase.MIGRATION_3_4,
                    VPlayerDatabase.MIGRATION_4_5,
                    VPlayerDatabase.MIGRATION_5_6,
                    VPlayerDatabase.MIGRATION_6_7,
                    VPlayerDatabase.MIGRATION_7_8,
                )
                .allowMainThreadQueries()
                .build()
            dbToClose = migratedDb

            val track = migratedDb.trackDao().observeTracksByNameAsc(MediaType.AUDIO.name).first().single()
            assertEquals(77L, track.id)
            assertEquals(12, track.playCount)
            assertTrue(track.isFavorite)
            assertEquals(55_000L, track.lastPlayedPosition)
            assertFalse(track.isHidden)
            assertEquals(MediaTrackSource.MEDIASTORE.name, track.source)
            assertFalse(track.isTrashed)
            assertNull(track.trashedAtMs)
            assertNull(track.trashExpiresAtMs)

            val playlist = migratedDb.playlistDao().observePlaylistsWithTracks().first().single()
            assertEquals("Roadtrip", playlist.playlist.name)
            assertEquals(listOf(77L), playlist.tracks.map { it.id })

            dbFile.delete()
        }

    @Test
    fun `trashed track survives sync preserves user data restores cleanly and deletes permanently`(): Unit =
        runBlocking {
            val context: Context = ApplicationProvider.getApplicationContext()
            val db = Room.inMemoryDatabaseBuilder(context, VPlayerDatabase::class.java)
                .allowMainThreadQueries()
                .build()
            dbToClose = db
            val trackDao = db.trackDao()
            val playlistDao = db.playlistDao()

            val song = TrackEntity(
                id = 101L,
                title = "Favorite Track",
                artist = "Artist One",
                album = "Album One",
                folderName = "Music",
                folderPath = "Music",
                duration = 180_000L,
                size = 4_000_000L,
                mimeType = "audio/mpeg",
                dateAdded = 500L,
                uri = "content://media/external/audio/media/101",
                albumArtUri = null,
                playCount = 9,
                isFavorite = true,
                lastPlayedPosition = 33_000L,
                source = MediaTrackSource.MEDIASTORE.name,
            )
            trackDao.insertNewTracks(listOf(song))
            val playlistId = playlistDao.insertPlaylist(PlaylistEntity(name = "My Favorites"))
            playlistDao.addTrackToPlaylist(PlaylistTrackCrossRef(playlistId = playlistId, trackId = 101L, position = 0))

            // Move to Trash
            val nowMs = 1_700_000_000_000L
            val expiresMs = nowMs + 25L * LibraryMediaActions.DAY_MS
            trackDao.setTrashed(101L, isTrashed = true, trashedAtMs = nowMs, trashExpiresAtMs = expiresMs)

            // Excluded from active library & hidden list, present in trashed list
            assertTrue(trackDao.observeTracksByNameAsc(MediaType.AUDIO.name).first().isEmpty())
            assertTrue(trackDao.observeHiddenTracks(MediaType.AUDIO.name).first().isEmpty())
            assertEquals(listOf(101L), trackDao.observeTrashedTracks(MediaType.AUDIO.name).first().map { it.id })
            // Active playlist trackCount hides trashed items while cross-ref remains intact
            assertEquals(0, playlistDao.observePlaylistsWithTracks().first().single().toDomain().trackCount)

            // Simulate MediaStore sync with EMPTY scan (because normal MediaStore queries hide trashed items)
            trackDao.syncTracksPreservingUserData(
                mediaType = MediaType.AUDIO.name,
                scannedTracks = emptyList(),
                source = MediaTrackSource.MEDIASTORE.name,
            )

            // Trashed row and all user metadata MUST survive!
            val stillTrashed = trackDao.observeTrashedTracks(MediaType.AUDIO.name).first().single()
            assertEquals(101L, stillTrashed.id)
            assertEquals(9, stillTrashed.playCount)
            assertTrue(stillTrashed.isFavorite)
            assertEquals(33_000L, stillTrashed.lastPlayedPosition)
            assertEquals(expiresMs, stillTrashed.trashExpiresAtMs)

            // Restore from Trash
            trackDao.setTrashed(101L, isTrashed = false, trashedAtMs = null, trashExpiresAtMs = null)
            val restored = trackDao.observeTracksByNameAsc(MediaType.AUDIO.name).first().single()
            assertEquals(101L, restored.id)
            assertEquals(9, restored.playCount)
            assertTrue(restored.isFavorite)
            assertEquals(33_000L, restored.lastPlayedPosition)
            assertFalse(restored.isTrashed)
            assertEquals(1, playlistDao.observePlaylistsWithTracks().first().single().toDomain().trackCount)

            // Permanent delete removes track row and cascades playlist cross-ref
            trackDao.deleteTrackById(101L)
            assertTrue(trackDao.observeTracksByNameAsc(MediaType.AUDIO.name).first().isEmpty())
            assertTrue(trackDao.observeTrashedTracks(MediaType.AUDIO.name).first().isEmpty())
            assertEquals(0, playlistDao.observePlaylistsWithTracks().first().single().toDomain().trackCount)
        }

    @Test
    fun `trash support detects mediastore api30 legacy api29 and saf separately`() {
        val mediaTrack = sampleTrack(
            id = 1L,
            contentUri = "content://media/external/audio/media/1",
            source = MediaTrackSource.MEDIASTORE,
        )
        val safTrack = sampleTrack(
            id = -5L,
            contentUri = "content://com.android.externalstorage.documents/document/primary%3A.hidden%2Fsong.mp3",
            source = MediaTrackSource.SAF_HIDDEN,
        )
        val unknownAuthorityTrack = sampleTrack(
            id = 2L,
            contentUri = "content://com.example.provider/audio/2",
            source = MediaTrackSource.MEDIASTORE,
        )

        assertEquals(TrashSupport.SUPPORTED, LibraryMediaActions.checkTrashSupport(mediaTrack, sdkInt = 35))
        assertEquals(TrashSupport.SUPPORTED, LibraryMediaActions.checkTrashSupport(mediaTrack, sdkInt = 30))
        assertEquals(TrashSupport.UNSUPPORTED_LEGACY_ANDROID, LibraryMediaActions.checkTrashSupport(mediaTrack, sdkInt = 29))
        assertEquals(TrashSupport.UNSUPPORTED_SAF, LibraryMediaActions.checkTrashSupport(safTrack, sdkInt = 35))
        assertEquals(TrashSupport.UNSUPPORTED_SAF, LibraryMediaActions.checkTrashSupport(safTrack, sdkInt = 29))
        assertEquals(TrashSupport.UNSUPPORTED_SAF, LibraryMediaActions.checkTrashSupport(unknownAuthorityTrack, sdkInt = 35))
    }

    @Test
    fun `calculate remaining days uses expiresAtMs fallback and clamps at zero`() {
        val now = 1_700_000_000_000L
        assertEquals(
            12,
            LibraryMediaActions.calculateRemainingDays(
                expiresAtMs = now + 12L * LibraryMediaActions.DAY_MS,
                trashedAtMs = now,
                nowMs = now,
            ),
        )
        assertEquals(
            27,
            LibraryMediaActions.calculateRemainingDays(
                expiresAtMs = null,
                trashedAtMs = now - 3L * LibraryMediaActions.DAY_MS,
                nowMs = now,
            ),
        )
        assertEquals(
            0,
            LibraryMediaActions.calculateRemainingDays(
                expiresAtMs = now - LibraryMediaActions.DAY_MS,
                trashedAtMs = now - 35L * LibraryMediaActions.DAY_MS,
                nowMs = now,
            ),
        )
    }

    @Test
    fun `settings screen shows recently deleted row directly on compact hub`() {
        var opened = false
        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl, languageTag = "ar") {
                SettingsScreen(
                    appPreferences = AppPreferences(isRtl = true, language = AppLanguage.ARABIC),
                    trashedTracksCount = 3,
                    onSelectLayoutDirection = {},
                    onSelectLanguage = {},
                    onOpenRecentlyDeleted = { opened = true },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()
        val row = composeRule.onNodeWithTag("settings_recently_deleted_row")
        row.assertIsDisplayed()
        row.performClick()
        assertTrue(opened)
    }

    @Test
    fun `recently deleted screen displays remaining days restore delete and closes on back`() {
        val nowMs = 1_700_000_000_000L
        val trashed = sampleTrack(
            id = 55L,
            contentUri = "content://media/external/audio/media/55",
            source = MediaTrackSource.MEDIASTORE,
            isTrashed = true,
            trashedAtMs = nowMs - 5L * LibraryMediaActions.DAY_MS,
            trashExpiresAtMs = nowMs + 14L * LibraryMediaActions.DAY_MS,
        )
        var restoredId: Long? = null
        var deletedId: Long? = null
        var dismissed = false

        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl, languageTag = "ar") {
                RecentlyDeletedScreen(
                    trashedTracks = listOf(trashed),
                    nowMs = nowMs,
                    onRestoreTrack = { restoredId = it.id },
                    onPermanentDeleteTrack = { deletedId = it.id },
                    onDismiss = { dismissed = true },
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Sample Song").assertIsDisplayed()
        composeRule.onNodeWithTag("trash_days_55", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("trash_restore_55").performClick()
        assertEquals(55L, restoredId)
        composeRule.onNodeWithTag("trash_delete_55").performClick()
        assertEquals(55L, deletedId)
        composeRule.onNodeWithTag("recently_deleted_back_button").performClick()
        assertTrue(dismissed)
    }

    @Test
    fun `permanent delete warning dialog distinguishes saf from legacy and confirms`() {
        var confirmed = false
        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl, languageTag = "ar") {
                PermanentDeleteWarningDialog(
                    trackTitle = "Secret Clip",
                    isSafUnsupported = true,
                    onConfirm = { confirmed = true },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("permanent_delete_warning_dialog").assertIsDisplayed()
        composeRule.onNodeWithText("الملف لا يدعم سلة المهملات").assertIsDisplayed()
        composeRule.onNodeWithTag("permanent_delete_confirm_button").performClick()
        assertTrue(confirmed)
    }

    private fun sampleTrack(
        id: Long,
        contentUri: String,
        source: MediaTrackSource,
        isTrashed: Boolean = false,
        trashedAtMs: Long? = null,
        trashExpiresAtMs: Long? = null,
    ) = MediaTrack(
        id = id,
        title = "Sample Song",
        artist = "Artist",
        album = "Album",
        folderName = "Music",
        folderPath = "Music",
        durationMs = 180_000L,
        sizeBytes = 3_500_000L,
        mimeType = "audio/mpeg",
        dateAddedSec = 100L,
        contentUri = contentUri,
        albumArtUri = null,
        source = source,
        isTrashed = isTrashed,
        trashedAtMs = trashedAtMs,
        trashExpiresAtMs = trashExpiresAtMs,
    )
}
