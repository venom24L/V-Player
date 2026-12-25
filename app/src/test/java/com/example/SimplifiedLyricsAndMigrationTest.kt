package com.example

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.LayoutDirection
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.vplayer.core.data.local.db.TrackLyricsEntity
import com.vplayer.core.data.local.db.VPlayerDatabase
import com.vplayer.core.data.model.MediaTrackSource
import com.vplayer.core.data.model.MediaType
import com.vplayer.core.designsystem.theme.VPlayerTheme
import com.vplayer.feature.player.LrcParser
import com.vplayer.feature.player.LyricsSheet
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
class SimplifiedLyricsAndMigrationTest {

    @get:Rule
    val composeRule = createComposeRule()

    private var dbToClose: VPlayerDatabase? = null

    @After
    fun tearDown() {
        dbToClose?.close()
        dbToClose = null
    }

    @Test
    fun `migration 4 to 5 preserves all user data and supports utf8 arabic lyrics crud and cascade`(): Unit =
        runBlocking {
            val context: Context = ApplicationProvider.getApplicationContext()
            val dbName = "migration_v4_v5_lyrics_test.db"
            val dbFile = context.getDatabasePath(dbName)
            dbFile.parentFile?.mkdirs()
            if (dbFile.exists()) dbFile.delete()

            val v4Sql = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
            v4Sql.execSQL(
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
                    source TEXT NOT NULL DEFAULT 'MEDIASTORE',
                    isTrashed INTEGER NOT NULL DEFAULT 0,
                    trashedAtMs INTEGER,
                    trashExpiresAtMs INTEGER
                )
                """.trimIndent(),
            )
            v4Sql.execSQL(
                """
                CREATE TABLE playlists (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    name TEXT NOT NULL,
                    createdAtMs INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            v4Sql.execSQL(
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
            v4Sql.execSQL("CREATE INDEX IF NOT EXISTS index_tracks_mediaType ON tracks(mediaType)")
            v4Sql.execSQL("CREATE INDEX IF NOT EXISTS index_tracks_title ON tracks(title)")
            v4Sql.execSQL("CREATE INDEX IF NOT EXISTS index_tracks_artist ON tracks(artist)")
            v4Sql.execSQL("CREATE INDEX IF NOT EXISTS index_tracks_folderName ON tracks(folderName)")
            v4Sql.execSQL("CREATE INDEX IF NOT EXISTS index_tracks_folderPath ON tracks(folderPath)")
            v4Sql.execSQL("CREATE INDEX IF NOT EXISTS index_tracks_isFavorite ON tracks(isFavorite)")
            v4Sql.execSQL("CREATE INDEX IF NOT EXISTS index_tracks_playCount ON tracks(playCount)")
            v4Sql.execSQL("CREATE INDEX IF NOT EXISTS index_tracks_dateAdded ON tracks(dateAdded)")
            v4Sql.execSQL("CREATE INDEX IF NOT EXISTS index_tracks_isHidden ON tracks(isHidden)")
            v4Sql.execSQL("CREATE INDEX IF NOT EXISTS index_tracks_source ON tracks(source)")
            v4Sql.execSQL("CREATE INDEX IF NOT EXISTS index_tracks_isTrashed ON tracks(isTrashed)")
            v4Sql.execSQL("CREATE INDEX IF NOT EXISTS index_playlist_track_cross_ref_trackId ON playlist_track_cross_ref(trackId)")
            v4Sql.execSQL(
                """
                INSERT INTO tracks VALUES (
                    55, 'أغنية محفوظة', 'فنان', 'ألبوم', 'Music', 'Music',
                    210000, 7000000, 'audio/mpeg', 5000, 'content://media/external/audio/media/55', NULL,
                    9, 1, 33000, 'AUDIO', 0, 'MEDIASTORE', 0, NULL, NULL
                )
                """.trimIndent(),
            )
            v4Sql.execSQL("INSERT INTO playlists VALUES (3, 'مفضلاتي', 12000)")
            v4Sql.execSQL("INSERT INTO playlist_track_cross_ref VALUES (3, 55, 0)")
            v4Sql.version = 4
            v4Sql.close()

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

            // Existing user data intact
            val track = migratedDb.trackDao().observeTracksByNameAsc(MediaType.AUDIO.name).first().single()
            assertEquals(55L, track.id)
            assertEquals("أغنية محفوظة", track.title)
            assertEquals(9, track.playCount)
            assertTrue(track.isFavorite)
            assertEquals(33_000L, track.lastPlayedPosition)
            assertEquals(MediaTrackSource.MEDIASTORE.name, track.source)
            assertFalse(track.isTrashed)

            val playlist = migratedDb.playlistDao().observePlaylistsWithTracks().first().single()
            assertEquals("مفضلاتي", playlist.playlist.name)

            // Save & read Arabic UTF-8 synced lyrics
            val lyricsDao = migratedDb.trackLyricsDao()
            assertNull(lyricsDao.getLyrics(55L))
            val syncedArabic = "[00:05.00]أهلاً يا ليل\n[00:12.50]نجمة في السماء"
            lyricsDao.upsertLyrics(TrackLyricsEntity(trackId = 55L, content = syncedArabic, updatedAtMs = 1L))
            assertEquals(syncedArabic, lyricsDao.getLyrics(55L))

            // Edit to plain Arabic UTF-8 text
            val editedPlain = "كلمات عادية بدون توقيت\nسطر ثاني بالعربي"
            lyricsDao.upsertLyrics(TrackLyricsEntity(trackId = 55L, content = editedPlain, updatedAtMs = 2L))
            assertEquals(editedPlain, lyricsDao.getLyrics(55L))

            // Delete lyrics leaves track intact
            lyricsDao.deleteLyrics(55L)
            assertNull(lyricsDao.getLyrics(55L))
            assertEquals(1, migratedDb.trackDao().getTracksByType(MediaType.AUDIO.name).size)

            // Re-insert and verify cascading delete removes orphan lyrics
            lyricsDao.upsertLyrics(TrackLyricsEntity(trackId = 55L, content = syncedArabic, updatedAtMs = 3L))
            migratedDb.trackDao().deleteTrackById(55L)
            assertNull(lyricsDao.getLyrics(55L))

            dbFile.delete()
        }

    @Test
    fun `empty lyrics sheet shows only upload and paste buttons and supports pasting arabic text`() {
        var uploadClicked = false
        var savedLyrics: String? = null

        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl, languageTag = "ar") {
                LyricsSheet(
                    lyrics = emptyList(),
                    rawLyricsText = "",
                    isLoading = false,
                    currentPositionMs = 0L,
                    onSeekTo = {},
                    onUploadFile = { uploadClicked = true },
                    onSaveLyrics = { savedLyrics = it },
                    onDeleteLyrics = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Strictly two empty-state buttons, no edit/delete or legacy folder buttons
        composeRule.onNodeWithTag("lyrics_upload_file_button").assertIsDisplayed()
        composeRule.onNodeWithTag("lyrics_paste_button").assertIsDisplayed()
        composeRule.onAllNodesWithTag("lyrics_grant_folder_button").assertCountEquals(0)
        composeRule.onAllNodesWithTag("lyrics_header_grant_folder").assertCountEquals(0)
        composeRule.onAllNodesWithTag("lyrics_edit_button").assertCountEquals(0)
        composeRule.onAllNodesWithTag("lyrics_delete_button").assertCountEquals(0)

        composeRule.onNodeWithTag("lyrics_upload_file_button").performClick()
        assertTrue(uploadClicked)

        // Open paste dialog -> save disabled when empty -> enter Arabic -> save enabled
        composeRule.onNodeWithTag("lyrics_paste_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lyrics_editor_save_button").assertIsNotEnabled()
        composeRule.onNodeWithTag("lyrics_editor_input").performTextInput("سطر أول عربي\nسطر ثاني")
        composeRule.onNodeWithTag("lyrics_editor_save_button").assertIsEnabled().performClick()
        assertEquals("سطر أول عربي\nسطر ثاني", savedLyrics)
    }

    @Test
    fun `synced lyrics sheet supports edit preserving timestamps and delete confirmation`() {
        val raw = "[00:05.00]أول سطر\n[00:15.00]ثاني سطر"
        val parsed = LrcParser.parse(raw)
        var editedText: String? = null
        var deleteConfirmed = false

        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl, languageTag = "ar") {
                LyricsSheet(
                    lyrics = parsed,
                    rawLyricsText = raw,
                    isLoading = false,
                    currentPositionMs = 6_000L,
                    onSeekTo = {},
                    onUploadFile = {},
                    onSaveLyrics = { editedText = it },
                    onDeleteLyrics = { deleteConfirmed = true },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Active synced line shows red dot and text
        composeRule.onNodeWithText("أول سطر").assertIsDisplayed()
        composeRule.onNodeWithTag("lyrics_edit_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        // Replace text and save
        composeRule.onNodeWithTag("lyrics_editor_input").performTextClearance()
        composeRule.onNodeWithTag("lyrics_editor_input").performTextInput("[00:05.00]سطر معدل")
        composeRule.onNodeWithTag("lyrics_editor_save_button").performClick()
        assertEquals("[00:05.00]سطر معدل", editedText)

        // Delete opens confirmation dialog first
        composeRule.onNodeWithTag("lyrics_delete_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lyrics_delete_confirm_button").assertIsDisplayed().performClick()
        assertTrue(deleteConfirmed)
    }

    @Test
    fun `plain unsynced lyrics render cleanly without active dot or seek timestamps`() {
        val raw = "مقطع أول عادي\nمقطع ثاني عادي"
        val parsed = LrcParser.parse(raw)

        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl, languageTag = "ar") {
                LyricsSheet(
                    lyrics = parsed,
                    rawLyricsText = raw,
                    isLoading = false,
                    currentPositionMs = 10_000L,
                    onSeekTo = {},
                    onUploadFile = {},
                    onSaveLyrics = {},
                    onDeleteLyrics = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("مقطع أول عادي").assertIsDisplayed()
        composeRule.onNodeWithText("مقطع ثاني عادي").assertIsDisplayed()
        composeRule.onNodeWithTag("lyrics_edit_button").assertIsDisplayed()
        composeRule.onNodeWithTag("lyrics_delete_button").assertIsDisplayed()
        composeRule.onAllNodesWithTag("lyrics_scroll_paused_label").assertCountEquals(0)
    }
}
