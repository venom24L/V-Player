package com.example

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.vplayer.core.data.local.db.BookmarkEntity
import com.vplayer.core.data.local.db.TrackEntity
import com.vplayer.core.data.local.db.TrackFingerprint
import com.vplayer.core.data.local.db.TrackLyricsEntity
import com.vplayer.core.data.local.db.TrackOverrideEntity
import com.vplayer.core.data.local.db.TrackStatsEntity
import com.vplayer.core.data.local.db.VPlayerDatabase
import com.vplayer.core.data.local.mediastore.AudioScanner
import com.vplayer.core.data.local.mediastore.SafHiddenAudioScanner
import com.vplayer.core.data.model.MediaTrackSource
import com.vplayer.core.data.model.MediaType
import com.vplayer.core.data.model.PlaybackSource
import com.vplayer.core.data.repository.LocalMediaLibraryRepository
import com.vplayer.core.player.engine.ManualPlayCountTracker
import com.vplayer.core.player.engine.TrackRepeatController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DataFoundationAndManualPlayTest {

    private var dbToClose: VPlayerDatabase? = null

    @After
    fun tearDown() {
        dbToClose?.close()
        dbToClose = null
    }

    @Test
    fun `migration 8 to 9 preserves existing data and seeds hasLyrics without polluting manualPlayCount`(): Unit = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        val dbName = "migration_v8_v9_test.db"
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()
        if (dbFile.exists()) dbFile.delete()

        val v8Sql = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        v8Sql.execSQL(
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
                dateModified INTEGER NOT NULL DEFAULT 0,
                fileName TEXT NOT NULL DEFAULT ''
            )
            """.trimIndent(),
        )
        v8Sql.execSQL(
            """
            CREATE TABLE playlists (
                id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                name TEXT NOT NULL,
                createdAtMs INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        v8Sql.execSQL(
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
        v8Sql.execSQL(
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
        v8Sql.execSQL(
            """
            CREATE TABLE hidden_track_keys (
                stableKey TEXT NOT NULL,
                folderPath TEXT NOT NULL,
                fileName TEXT NOT NULL,
                sizeBytes INTEGER NOT NULL,
                hiddenAtMs INTEGER NOT NULL,
                PRIMARY KEY(stableKey)
            )
            """.trimIndent(),
        )
        v8Sql.execSQL("CREATE INDEX index_tracks_mediaType ON tracks(mediaType)")
        v8Sql.execSQL("CREATE INDEX index_tracks_title ON tracks(title)")
        v8Sql.execSQL("CREATE INDEX index_tracks_artist ON tracks(artist)")
        v8Sql.execSQL("CREATE INDEX index_tracks_folderName ON tracks(folderName)")
        v8Sql.execSQL("CREATE INDEX index_tracks_folderPath ON tracks(folderPath)")
        v8Sql.execSQL("CREATE INDEX index_tracks_isFavorite ON tracks(isFavorite)")
        v8Sql.execSQL("CREATE INDEX index_tracks_playCount ON tracks(playCount)")
        v8Sql.execSQL("CREATE INDEX index_tracks_dateAdded ON tracks(dateAdded)")
        v8Sql.execSQL("CREATE INDEX index_tracks_isHidden ON tracks(isHidden)")
        v8Sql.execSQL("CREATE INDEX index_tracks_source ON tracks(source)")
        v8Sql.execSQL("CREATE INDEX index_tracks_isTrashed ON tracks(isTrashed)")
        v8Sql.execSQL("CREATE INDEX index_playlist_track_cross_ref_trackId ON playlist_track_cross_ref(trackId)")

        v8Sql.execSQL(
            """
            INSERT INTO tracks VALUES (
                101, 'Fairuz Song', 'Fairuz', 'Classic', 'Music', 'Music',
                210000, 4500000, 'audio/mpeg', 1000, 'content://media/101', NULL,
                25, 1, 12000, 'AUDIO', 0, 'MEDIASTORE', 0, NULL, NULL, 9999, 2, 2000, 'Fairuz.mp3'
            )
            """.trimIndent(),
        )
        v8Sql.execSQL("INSERT INTO playlists VALUES (1, 'Morning', 5000)")
        v8Sql.execSQL("INSERT INTO playlist_track_cross_ref VALUES (1, 101, 0)")
        v8Sql.execSQL("INSERT INTO track_lyrics VALUES (101, '[00:01.00]Hello', 7000)")
        v8Sql.version = 8
        v8Sql.close()

        val migrated = Room.databaseBuilder(context, VPlayerDatabase::class.java, dbName)
            .addMigrations(
                VPlayerDatabase.MIGRATION_8_9,
                VPlayerDatabase.MIGRATION_9_10,
            )
            .allowMainThreadQueries()
            .build()
        dbToClose = migrated

        val track = migrated.trackDao().getTrackById(101L)
        assertNotNull(track)
        assertEquals(25, track?.playCount)
        assertTrue(track?.isFavorite == true)
        assertEquals("[00:01.00]Hello", migrated.trackLyricsDao().getLyrics(101L))
        assertEquals(listOf(101L), migrated.playlistDao().observeTracksInPlaylist(1L).first().map { it.id })

        val seededStats = migrated.trackStatsDao().getByTrackId(101L)
        assertNotNull(seededStats)
        assertEquals("4500000|210000|fairuz.mp3", seededStats?.fingerprint)
        assertTrue(seededStats?.hasLyrics == true)
        assertEquals(0, seededStats?.manualPlayCount)
        assertEquals(0L, seededStats?.lastManualPlayedAt)

        dbFile.delete()
    }

    @Test
    fun `stats overrides and bookmarks survive MediaStore ID change and relink via fingerprint`() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        val db = Room.inMemoryDatabaseBuilder(context, VPlayerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dbToClose = db

        val oldTrack = sampleTrack(id = 10L, size = 5_000_000L, duration = 180_000L, fileName = "Track_A.mp3")
        val fp = TrackFingerprint.fromTrack(oldTrack)
        db.trackDao().insertNewTracks(listOf(oldTrack))

        db.trackStatsDao().recordManualPlay(10L, fp, 1_000L)
        db.trackStatsDao().recordManualPlay(10L, fp, 2_000L)
        db.trackStatsDao().setHasLyrics(10L, fp, true)
        db.trackOverrideDao().upsert(
            TrackOverrideEntity(
                trackId = 10L,
                fingerprint = fp,
                customTitle = "Custom A",
                fontKey = "doto",
                coverPath = "/files/covers/a.jpg",
                edgeSoftness = 0.4f,
            ),
        )
        db.bookmarkDao().insert(BookmarkEntity(trackId = 10L, fingerprint = fp, positionMs = 45_000L))
        db.bookmarkDao().insert(BookmarkEntity(trackId = 10L, fingerprint = fp, positionMs = 95_000L))

        // Simulate MediaStore re-indexing: old ID 10 deleted, new ID 999 inserted with same fingerprint.
        val newTrack = oldTrack.copy(id = 999L, uri = "content://media/999")
        db.trackDao().applyIncrementalSync(
            newTracks = listOf(newTrack),
            updatedTracks = emptyList(),
            deletedIds = listOf(10L),
        )

        db.trackStatsDao().relinkOrphanedByFingerprint(999L, fp)
        db.trackOverrideDao().relinkOrphanedByFingerprint(999L, fp)
        db.bookmarkDao().relinkOrphanedByFingerprint(999L, fp)

        val relinkedStats = db.trackStatsDao().getByTrackId(999L)
        assertNotNull(relinkedStats)
        assertEquals(2, relinkedStats?.manualPlayCount)
        assertEquals(2_000L, relinkedStats?.lastManualPlayedAt)
        assertTrue(relinkedStats?.hasLyrics == true)

        val relinkedOverride = db.trackOverrideDao().getByTrackId(999L)
        assertEquals("Custom A", relinkedOverride?.customTitle)
        assertEquals("doto", relinkedOverride?.fontKey)
        assertEquals("/files/covers/a.jpg", relinkedOverride?.coverPath)
        assertEquals(0.4f, relinkedOverride?.edgeSoftness)

        val relinkedBookmarks = db.bookmarkDao().getByTrackId(999L)
        assertEquals(listOf(45_000L, 95_000L), relinkedBookmarks.map { it.positionMs })
    }

    @Test
    fun `top 100 limit is query only and never deletes stats outside top 100`() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        val db = Room.inMemoryDatabaseBuilder(context, VPlayerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dbToClose = db

        for (i in 1..120) {
            db.trackStatsDao().upsert(
                TrackStatsEntity(
                    trackId = i.toLong(),
                    fingerprint = "${1000 + i}|120000|song_$i.mp3",
                    manualPlayCount = i,
                    lastManualPlayedAt = i * 1_000L,
                    hasLyrics = false,
                ),
            )
        }

        val allRows = db.trackStatsDao().getAll()
        val top100 = db.trackStatsDao().observeTopStats(limit = 100).first()

        assertEquals(120, allRows.size)
        assertEquals(100, top100.size)
        assertEquals(120L, top100.first().trackId)
        assertEquals(21L, top100.last().trackId)
        assertNotNull(db.trackStatsDao().getByTrackId(1L))
    }

    @Test
    fun `save and delete lyrics keep track_stats hasLyrics in sync`() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        val db = Room.inMemoryDatabaseBuilder(context, VPlayerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dbToClose = db

        val repo = LocalMediaLibraryRepository(
            context = context,
            trackDao = db.trackDao(),
            playlistDao = db.playlistDao(),
            trackLyricsDao = db.trackLyricsDao(),
            trackStatsDao = db.trackStatsDao(),
            trackOverrideDao = db.trackOverrideDao(),
            bookmarkDao = db.bookmarkDao(),
            audioScanner = AudioScanner(context, context.contentResolver, Dispatchers.Unconfined),
            safHiddenAudioScanner = SafHiddenAudioScanner(context, context.contentResolver, Dispatchers.Unconfined),
            contentResolver = context.contentResolver,
            ioDispatcher = Dispatchers.Unconfined,
        )

        val track = sampleTrack(id = 77L, size = 2_000_000L, duration = 150_000L, fileName = "LyricsSong.mp3")
        db.trackDao().insertNewTracks(listOf(track))

        repo.saveTrackLyrics(77L, "[00:05.00]Line")
        assertTrue(db.trackStatsDao().getByTrackId(77L)?.hasLyrics == true)

        repo.deleteTrackLyrics(77L)
        assertFalse(db.trackStatsDao().getByTrackId(77L)?.hasLyrics == true)
    }

    @Test
    fun `end to end manual click auto-next shuffle and 3 repeats persist exact track_stats counts`() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        val db = Room.inMemoryDatabaseBuilder(context, VPlayerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dbToClose = db

        val trackA = sampleTrack(id = 1L, size = 3_000_000L, duration = 180_000L, fileName = "A.mp3")
        val trackB = sampleTrack(id = 2L, size = 3_100_000L, duration = 190_000L, fileName = "B.mp3")
        val trackC = sampleTrack(id = 3L, size = 3_200_000L, duration = 200_000L, fileName = "C.mp3")
        db.trackDao().insertNewTracks(listOf(trackA, trackB, trackC))

        val fpById = listOf(trackA, trackB, trackC).associate { it.id to TrackFingerprint.fromTrack(it) }
        var fakeNowMs = 1_000L
        val tracker = ManualPlayCountTracker(clockMs = { fakeNowMs })
        val repeatController = TrackRepeatController()

        suspend fun handle(eventTrackId: Long?) {
            if (eventTrackId != null) {
                db.trackStatsDao().recordManualPlay(eventTrackId, fpById.getValue(eventTrackId), System.currentTimeMillis())
            }
        }

        // 1. Manual click on track A -> does NOT count on start, counts +1 after 30s real playback
        tracker.onPlayRequested(1L, PlaybackSource.LIBRARY)
        handle(tracker.onPlaybackStarted(1L, durationMs = 180_000L)?.trackId)
        assertEquals(null, db.trackStatsDao().getByTrackId(1L))
        fakeNowMs += 30_000L
        handle(tracker.onAdvanceClock(durationMs = 180_000L)?.trackId)
        assertEquals(1, db.trackStatsDao().getByTrackId(1L)?.manualPlayCount)

        // 2. Auto-next to track B -> unchanged (0) even after 60s
        val remAuto = repeatController.onTrackCompletedNaturally()
        handle(tracker.onNaturalTransition(1L, 2L, false, remAuto, false)?.trackId)
        tracker.onActiveItemChanged(2L, durationMs = 190_000L, isPlayNextItem = false, isPlaying = true)
        fakeNowMs += 60_000L
        handle(tracker.onAdvanceClock(durationMs = 190_000L)?.trackId)
        assertEquals(null, db.trackStatsDao().getByTrackId(2L))

        // 3. Shuffle start on track C -> unchanged (0) even after 60s
        tracker.onPlayRequested(3L, PlaybackSource.SHUFFLE)
        handle(tracker.onPlaybackStarted(3L, durationMs = 200_000L)?.trackId)
        fakeNowMs += 60_000L
        handle(tracker.onAdvanceClock(durationMs = 200_000L)?.trackId)
        assertEquals(null, db.trackStatsDao().getByTrackId(3L))

        // 4. Manual click on track B + 3 repeats (4 total plays) -> +4 when initial hits threshold and all repeats complete
        tracker.onPlayRequested(2L, PlaybackSource.PLAYLIST)
        handle(tracker.onPlaybackStarted(2L, durationMs = 190_000L)?.trackId)
        fakeNowMs += 30_000L
        handle(tracker.onAdvanceClock(durationMs = 190_000L)?.trackId)
        repeatController.setCount(4)
        tracker.onUserRepeatCountChanged(2L, 4, fromUserUi = true)

        repeat(3) {
            val rem = repeatController.onTrackCompletedNaturally()
            handle(tracker.onNaturalTransition(2L, 2L, true, rem, false)?.trackId)
        }
        val finalRem = repeatController.onTrackCompletedNaturally()
        handle(tracker.onNaturalTransition(2L, 3L, false, finalRem, false)?.trackId)

        assertEquals(1, db.trackStatsDao().getByTrackId(1L)?.manualPlayCount)
        assertEquals(4, db.trackStatsDao().getByTrackId(2L)?.manualPlayCount)
        assertEquals(null, db.trackStatsDao().getByTrackId(3L))
    }

    private fun sampleTrack(
        id: Long,
        size: Long,
        duration: Long,
        fileName: String,
    ) = TrackEntity(
        id = id,
        title = fileName.substringBeforeLast('.'),
        artist = "Artist",
        album = "Album",
        folderName = "Music",
        folderPath = "Music",
        duration = duration,
        size = size,
        mimeType = "audio/mpeg",
        dateAdded = 1_000L,
        uri = "content://media/$id",
        albumArtUri = null,
        mediaType = MediaType.AUDIO.name,
        source = MediaTrackSource.MEDIASTORE.name,
        fileName = fileName,
    )
}
