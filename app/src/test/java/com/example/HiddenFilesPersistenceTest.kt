package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.vplayer.core.data.local.db.HiddenTrackKey
import com.vplayer.core.data.local.db.TrackEntity
import com.vplayer.core.data.local.db.VPlayerDatabase
import com.vplayer.core.data.model.MediaTrackSource
import com.vplayer.core.data.model.MediaType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HiddenFilesPersistenceTest {

    private var dbToClose: VPlayerDatabase? = null

    @After
    fun tearDown() {
        dbToClose?.close()
        dbToClose = null
    }

    @Test
    fun `hidden track stays hidden after rescan assigns a new MediaStore id and unhiding clears stable key`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, VPlayerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dbToClose = db
        val dao = db.trackDao()

        val original = TrackEntity(
            id = 101L,
            title = "Voice Memo",
            artist = "Unknown",
            album = "Recordings",
            folderName = "Recordings",
            folderPath = "Recordings/Private",
            duration = 60_000L,
            size = 2_048_576L,
            mimeType = "audio/mpeg",
            dateAdded = 1_000L,
            uri = "content://media/external/audio/media/101",
            albumArtUri = null,
            mediaType = MediaType.AUDIO.name,
            source = MediaTrackSource.MEDIASTORE.name,
            fileName = "voice_memo.mp3",
        )
        dao.insertNewTracks(listOf(original))
        dao.setHiddenPersistent(101L, true)

        assertTrue(dao.observeTracksByNameAsc(MediaType.AUDIO.name).first().isEmpty())
        assertEquals(listOf(101L), dao.observeHiddenTracks(MediaType.AUDIO.name).first().map { it.id })
        assertTrue(dao.getAllHiddenTrackKeys().isNotEmpty())

        // Simulate MediaStore re-indexing the exact same file with a brand-new _ID (999L)
        val reindexed = original.copy(
            id = 999L,
            uri = "content://media/external/audio/media/999",
            title = "Voice Memo Updated Tag",
            folderPath = "recordings/private/", // different casing & trailing slash
        )
        dao.applyIncrementalSync(
            newTracks = listOf(reindexed),
            updatedTracks = emptyList(),
            deletedIds = listOf(101L),
        )

        assertTrue(
            "Re-indexed hidden track must NOT reappear in visible library",
            dao.observeTracksByNameAsc(MediaType.AUDIO.name).first().isEmpty(),
        )
        val hiddenAfterRescan = dao.observeHiddenTracks(MediaType.AUDIO.name).first()
        assertEquals(listOf(999L), hiddenAfterRescan.map { it.id })
        assertTrue(hiddenAfterRescan.single().isHidden)

        // Now unhide the track -> removes stable key so future rescans keep it visible
        dao.setHiddenPersistent(999L, false)
        assertEquals(listOf(999L), dao.observeTracksByNameAsc(MediaType.AUDIO.name).first().map { it.id })
        assertTrue(dao.observeHiddenTracks(MediaType.AUDIO.name).first().isEmpty())

        // Re-index again with ID 1234L after unhiding -> must remain visible
        val afterUnhideRescan = reindexed.copy(
            id = 1234L,
            uri = "content://media/external/audio/media/1234",
        )
        dao.applyIncrementalSync(
            newTracks = listOf(afterUnhideRescan),
            updatedTracks = emptyList(),
            deletedIds = listOf(999L),
        )
        assertEquals(listOf(1234L), dao.observeTracksByNameAsc(MediaType.AUDIO.name).first().map { it.id })
        assertTrue(dao.observeHiddenTracks(MediaType.AUDIO.name).first().isEmpty())
    }

    @Test
    fun `migration 7 to 8 seeds legacy hidden tracks and keeps them hidden when rescanned with fileName and new id`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "vplayer_migration_7_8_test.db"
        context.deleteDatabase(dbName)

        // Create a real SQLite v7 schema with one already-hidden track (no fileName column yet)
        val v7Sql = context.openOrCreateDatabase(dbName, Context.MODE_PRIVATE, null)
        v7Sql.execSQL(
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
                trashExpiresAtMs INTEGER,
                lastPlayedAtMs INTEGER NOT NULL DEFAULT 0,
                skipCount INTEGER NOT NULL DEFAULT 0,
                dateModified INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent(),
        )
        v7Sql.execSQL("CREATE TABLE playlists (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, name TEXT NOT NULL, createdAtMs INTEGER NOT NULL)")
        v7Sql.execSQL(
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
        v7Sql.execSQL(
            """
            CREATE TABLE track_lyrics (
                trackId INTEGER NOT NULL,
                content TEXT NOT NULL,
                updatedAtMs INTEGER NOT NULL,
                PRIMARY KEY(trackId),
                FOREIGN KEY(trackId) REFERENCES tracks(id) ON UPDATE NO ACTION ON DELETE CASCADE
            )
            """.trimIndent(),
        )
        v7Sql.execSQL("CREATE INDEX index_tracks_mediaType ON tracks(mediaType)")
        v7Sql.execSQL("CREATE INDEX index_tracks_title ON tracks(title)")
        v7Sql.execSQL("CREATE INDEX index_tracks_artist ON tracks(artist)")
        v7Sql.execSQL("CREATE INDEX index_tracks_folderName ON tracks(folderName)")
        v7Sql.execSQL("CREATE INDEX index_tracks_folderPath ON tracks(folderPath)")
        v7Sql.execSQL("CREATE INDEX index_tracks_isFavorite ON tracks(isFavorite)")
        v7Sql.execSQL("CREATE INDEX index_tracks_playCount ON tracks(playCount)")
        v7Sql.execSQL("CREATE INDEX index_tracks_dateAdded ON tracks(dateAdded)")
        v7Sql.execSQL("CREATE INDEX index_tracks_isHidden ON tracks(isHidden)")
        v7Sql.execSQL("CREATE INDEX index_tracks_source ON tracks(source)")
        v7Sql.execSQL("CREATE INDEX index_tracks_isTrashed ON tracks(isTrashed)")
        v7Sql.execSQL("CREATE INDEX index_playlist_track_cross_ref_trackId ON playlist_track_cross_ref(trackId)")
        v7Sql.execSQL(
            """
            INSERT INTO tracks VALUES (
                50, 'SecretTrack', 'Artist X', 'Album', 'HiddenDir', 'Music/HiddenDir',
                120000, 3333333, 'audio/mpeg', 1000, 'content://media/external/audio/media/50', NULL,
                0, 0, 0, 'AUDIO', 1, 'MEDIASTORE', 0, NULL, NULL, 0, 0, 1000
            )
            """.trimIndent(),
        )
        v7Sql.version = 7
        v7Sql.close()

        val migrated = Room.databaseBuilder(context, VPlayerDatabase::class.java, dbName)
            .addMigrations(
                VPlayerDatabase.MIGRATION_7_8,
                VPlayerDatabase.MIGRATION_8_9,
                VPlayerDatabase.MIGRATION_9_10,
            )
            .allowMainThreadQueries()
            .build()
        dbToClose = migrated
        val dao = migrated.trackDao()

        val seededKeys = dao.getAllHiddenTrackKeys()
        assertEquals(1, seededKeys.size)
        assertEquals("music/hiddendir|secrettrack|3333333", seededKeys.single().stableKey)

        // Rescan assigns a brand new ID, populates fileName with extension, and cleans ID3 title
        val rescanned = TrackEntity(
            id = 777L,
            title = "Secret Track Clean",
            artist = "Artist X",
            album = "Album",
            folderName = "HiddenDir",
            folderPath = "Music/HiddenDir",
            duration = 120_000L,
            size = 3_333_333L,
            mimeType = "audio/mpeg",
            dateAdded = 1_000L,
            uri = "content://media/external/audio/media/777",
            albumArtUri = null,
            mediaType = MediaType.AUDIO.name,
            source = MediaTrackSource.MEDIASTORE.name,
            fileName = "SecretTrack.mp3",
        )
        dao.applyIncrementalSync(
            newTracks = listOf(rescanned),
            updatedTracks = emptyList(),
            deletedIds = listOf(50L),
        )

        assertTrue(dao.observeTracksByNameAsc(MediaType.AUDIO.name).first().isEmpty())
        assertEquals(listOf(777L), dao.observeHiddenTracks(MediaType.AUDIO.name).first().map { it.id })
        assertFalse(dao.getAllHiddenTrackKeys().none { it.stableKey == HiddenTrackKey.build("Music/HiddenDir", "SecretTrack.mp3", sizeBytes = 3_333_333L) })

        context.deleteDatabase(dbName)
    }
}
