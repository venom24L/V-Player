package com.example

import android.content.Context
import android.database.sqlite.SQLiteDatabase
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
import com.vplayer.core.data.local.db.TrackFingerprint
import com.vplayer.core.data.local.db.TrackLyricsEntity
import com.vplayer.core.data.local.db.TrackStatsEntity
import com.vplayer.core.data.local.db.VPlayerDatabase
import com.vplayer.core.data.local.lyrics.EmbeddedLyricsDetector
import com.vplayer.core.data.local.lyrics.LyricsLibraryScanner
import com.vplayer.core.data.local.lyrics.SidecarLrcIndex
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.data.model.MediaType
import com.vplayer.core.data.model.MostPlayedTrack
import com.vplayer.core.designsystem.theme.VPlayerTheme
import com.vplayer.core.player.model.PlayerUiState
import com.vplayer.feature.library.LibraryScreen
import com.vplayer.feature.library.LibraryTab
import com.vplayer.feature.library.LibraryUiState
import kotlinx.coroutines.Dispatchers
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
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w360dp-h800dp-xhdpi")
class LyricsAndRecentlyPlayedSmartPlaylistsTest {

    @get:Rule
    val composeRule = createComposeRule()

    private var dbToClose: VPlayerDatabase? = null

    @After
    fun tearDown() {
        dbToClose?.close()
        dbToClose = null
    }

    private fun createInMemoryDb(): VPlayerDatabase {
        val context: Context = ApplicationProvider.getApplicationContext()
        return Room.inMemoryDatabaseBuilder(context, VPlayerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
            .also { dbToClose = it }
    }

    private fun trackEntity(
        id: Long,
        title: String = "Track $id",
        artist: String = "Artist $id",
        folderPath: String = "/storage/emulated/0/Music",
        dateModified: Long = 100L,
        isHidden: Boolean = false,
        isTrashed: Boolean = false,
        fileName: String = "track_$id.mp3",
    ) = TrackEntity(
        id = id,
        title = title,
        artist = artist,
        album = "Album $id",
        folderName = "Music",
        folderPath = folderPath,
        duration = 180_000L,
        size = 3_000_000L + id,
        mimeType = "audio/mpeg",
        dateAdded = id * 10L,
        uri = "content://media/external/audio/media/$id",
        albumArtUri = null,
        isHidden = isHidden,
        isTrashed = isTrashed,
        dateModified = dateModified,
        fileName = fileName,
    )

    private fun mediaTrack(id: Long, title: String = "Track $id", artist: String = "Artist $id") =
        MediaTrack(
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

    private fun buildId3v23WithUslt(lyrics: String): ByteArray {
        val textBytes = lyrics.toByteArray(Charsets.UTF_8)
        // encoding(1)=UTF-8(3) + lang(3)="eng" + empty descriptor terminator(1) + text
        val framePayload = ByteArrayOutputStream().apply {
            write(3)
            write("eng".toByteArray(Charsets.ISO_8859_1))
            write(0)
            write(textBytes)
        }.toByteArray()
        val tagSize = 10 + framePayload.size
        return ByteArrayOutputStream().apply {
            write("ID3".toByteArray(Charsets.ISO_8859_1))
            write(3) // major 2.3
            write(0) // minor
            write(0) // flags
            write((tagSize shr 21) and 0x7F)
            write((tagSize shr 14) and 0x7F)
            write((tagSize shr 7) and 0x7F)
            write(tagSize and 0x7F)
            write("USLT".toByteArray(Charsets.ISO_8859_1))
            write((framePayload.size shr 24) and 0xFF)
            write((framePayload.size shr 16) and 0xFF)
            write((framePayload.size shr 8) and 0xFF)
            write(framePayload.size and 0xFF)
            write(0)
            write(0)
            write(framePayload)
        }.toByteArray()
    }

    @Test
    fun `migration 9 to 10 preserves existing track_stats rows and adds lyrics scan columns`(): Unit =
        runBlocking {
            val context: Context = ApplicationProvider.getApplicationContext()
            val dbName = "mig_9_10_${UUID.randomUUID()}.db"
            val dbFile = context.getDatabasePath(dbName)
            dbFile.parentFile?.mkdirs()

            val v9 = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
            v9.execSQL(
                """
                CREATE TABLE IF NOT EXISTS tracks (
                    id INTEGER NOT NULL, title TEXT NOT NULL, artist TEXT NOT NULL, album TEXT NOT NULL,
                    folderName TEXT NOT NULL, folderPath TEXT NOT NULL, duration INTEGER NOT NULL,
                    size INTEGER NOT NULL, mimeType TEXT NOT NULL, dateAdded INTEGER NOT NULL,
                    uri TEXT NOT NULL, albumArtUri TEXT, lastPlayedPosition INTEGER NOT NULL,
                    playCount INTEGER NOT NULL, isFavorite INTEGER NOT NULL, mediaType TEXT NOT NULL,
                    isHidden INTEGER NOT NULL DEFAULT 0, source TEXT NOT NULL DEFAULT 'MEDIASTORE',
                    isTrashed INTEGER NOT NULL DEFAULT 0, trashedAtMs INTEGER, trashExpiresAtMs INTEGER,
                    lastPlayedAtMs INTEGER NOT NULL DEFAULT 0, skipCount INTEGER NOT NULL DEFAULT 0,
                    dateModified INTEGER NOT NULL DEFAULT 0, fileName TEXT NOT NULL DEFAULT '',
                    PRIMARY KEY(id)
                )
                """.trimIndent(),
            )
            listOf(
                "mediaType", "title", "artist", "folderName", "folderPath",
                "isFavorite", "playCount", "dateAdded", "isHidden", "source", "isTrashed",
            ).forEach { col ->
                v9.execSQL("CREATE INDEX IF NOT EXISTS index_tracks_$col ON tracks($col)")
            }
            v9.execSQL(
                "CREATE TABLE IF NOT EXISTS playlists (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, name TEXT NOT NULL, createdAtMs INTEGER NOT NULL)",
            )
            v9.execSQL(
                """
                CREATE TABLE IF NOT EXISTS playlist_track_cross_ref (
                    playlistId INTEGER NOT NULL, trackId INTEGER NOT NULL, position INTEGER NOT NULL,
                    PRIMARY KEY(playlistId, trackId),
                    FOREIGN KEY(playlistId) REFERENCES playlists(id) ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(trackId) REFERENCES tracks(id) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            v9.execSQL("CREATE INDEX IF NOT EXISTS index_playlist_track_cross_ref_trackId ON playlist_track_cross_ref(trackId)")
            v9.execSQL(
                """
                CREATE TABLE IF NOT EXISTS track_lyrics (
                    trackId INTEGER NOT NULL, content TEXT NOT NULL, updatedAtMs INTEGER NOT NULL,
                    PRIMARY KEY(trackId),
                    FOREIGN KEY(trackId) REFERENCES tracks(id) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            v9.execSQL(
                """
                CREATE TABLE IF NOT EXISTS hidden_track_keys (
                    stableKey TEXT NOT NULL, folderPath TEXT NOT NULL, fileName TEXT NOT NULL,
                    sizeBytes INTEGER NOT NULL, hiddenAtMs INTEGER NOT NULL,
                    PRIMARY KEY(stableKey)
                )
                """.trimIndent(),
            )
            v9.execSQL(
                """
                CREATE TABLE IF NOT EXISTS track_stats (
                    trackId INTEGER NOT NULL, fingerprint TEXT NOT NULL,
                    manualPlayCount INTEGER NOT NULL DEFAULT 0,
                    lastManualPlayedAt INTEGER NOT NULL DEFAULT 0,
                    hasLyrics INTEGER NOT NULL DEFAULT 0,
                    PRIMARY KEY(trackId)
                )
                """.trimIndent(),
            )
            v9.execSQL("CREATE INDEX IF NOT EXISTS index_track_stats_fingerprint ON track_stats(fingerprint)")
            v9.execSQL("CREATE INDEX IF NOT EXISTS index_track_stats_manualPlayCount_lastManualPlayedAt ON track_stats(manualPlayCount, lastManualPlayedAt)")
            v9.execSQL(
                """
                CREATE TABLE IF NOT EXISTS track_overrides (
                    trackId INTEGER NOT NULL, fingerprint TEXT NOT NULL,
                    customTitle TEXT, fontKey TEXT, coverPath TEXT, edgeSoftness REAL,
                    PRIMARY KEY(trackId)
                )
                """.trimIndent(),
            )
            v9.execSQL("CREATE INDEX IF NOT EXISTS index_track_overrides_fingerprint ON track_overrides(fingerprint)")
            v9.execSQL(
                """
                CREATE TABLE IF NOT EXISTS bookmarks (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, trackId INTEGER NOT NULL,
                    fingerprint TEXT NOT NULL, positionMs INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            v9.execSQL("CREATE INDEX IF NOT EXISTS index_bookmarks_trackId ON bookmarks(trackId)")
            v9.execSQL("CREATE INDEX IF NOT EXISTS index_bookmarks_fingerprint ON bookmarks(fingerprint)")
            v9.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_bookmarks_trackId_positionMs ON bookmarks(trackId, positionMs)")

            v9.execSQL(
                """
                INSERT INTO tracks VALUES (
                    7, 'Old Song', 'Artist', 'Album', 'Music', '/Music', 180000, 4000000, 'audio/mpeg',
                    100, 'content://media/7', NULL, 0, 5, 1, 'AUDIO', 0, 'MEDIASTORE', 0, NULL, NULL,
                    0, 0, 555, 'old.mp3'
                )
                """.trimIndent(),
            )
            v9.execSQL("INSERT INTO track_stats VALUES (7, '4000000|180000|old.mp3', 4, 9999, 1)")
            v9.version = 9
            v9.close()

            val migrated = Room.databaseBuilder(context, VPlayerDatabase::class.java, dbName)
                .addMigrations(VPlayerDatabase.MIGRATION_9_10)
                .allowMainThreadQueries()
                .build()
            dbToClose = migrated

            val stats = migrated.trackStatsDao().getByTrackId(7L)
            assertEquals(4, stats?.manualPlayCount)
            assertEquals(9999L, stats?.lastManualPlayedAt)
            assertTrue(stats?.hasLyrics == true)
            assertEquals(-1L, stats?.lyricsScannedDateModified)
            assertFalse(stats?.lyricsDismissed == true)

            dbFile.delete()
            Unit
        }

    @Test
    fun `incremental batched scanner detects saved, sidecar lrc, and embedded lyrics and skips unchanged files`(): Unit =
        runBlocking {
            val db = createInMemoryDb()
            val trackDao = db.trackDao()
            val lyricsDao = db.trackLyricsDao()
            val statsDao = db.trackStatsDao()

            val tSaved = trackEntity(1L, title = "Saved Lyrics Song", dateModified = 100L)
            val tLrc = trackEntity(2L, title = "Sidecar Song", fileName = "sidecar.mp3", dateModified = 100L)
            val tEmbedded = trackEntity(3L, title = "Embedded Song", dateModified = 100L)
            val tNone = trackEntity(4L, title = "No Lyrics Song", dateModified = 100L)
            trackDao.insertNewTracks(listOf(tSaved, tLrc, tEmbedded, tNone))

            // Track 1 has saved DB lyrics
            lyricsDao.upsertLyrics(TrackLyricsEntity(1L, "[00:01.00]Saved line", 500L))

            val probedIds = mutableListOf<Long>()
            val context: Context = ApplicationProvider.getApplicationContext()
            val scanner = LyricsLibraryScanner(
                contentResolver = context.contentResolver,
                trackDao = trackDao,
                trackLyricsDao = lyricsDao,
                trackStatsDao = statsDao,
                ioDispatcher = Dispatchers.IO,
                batchSize = 2,
                embeddedLyricsChecker = { track ->
                    probedIds.add(track.id)
                    track.id == 3L
                },
                sidecarLrcIndexBuilder = { _, _ ->
                    SidecarLrcIndex(
                        folderBaseNames = mapOf("/storage/emulated/0/music" to setOf("sidecar")),
                    )
                },
            )

            // First scan: only tracks 3 & 4 need embedded probing (1=saved, 2=sidecar .lrc)
            val firstSummary = scanner.scanIncremental()
            assertEquals(4, firstSummary.totalTracks)
            assertEquals(listOf(3L, 4L), probedIds.sorted())
            assertEquals(3, firstSummary.withLyricsCount)
            assertEquals(
                listOf(3L, 1L, 2L),
                statsDao.observeTracksWithLyrics(MediaType.AUDIO.name).first().map { it.id },
            )

            // Second scan with NO changes -> track 4 is skipped completely (0 new probes for track 4)
            probedIds.clear()
            val secondSummary = scanner.scanIncremental()
            assertFalse(4L in probedIds)
            assertEquals(3, secondSummary.withLyricsCount)

            // Modify track 4's dateModified -> ONLY track 4 is re-probed (plus track 3 if not dismissed)
            trackDao.updateTrackMetadata(
                id = 4L,
                title = tNone.title,
                artist = tNone.artist,
                album = tNone.album,
                folderName = tNone.folderName,
                folderPath = tNone.folderPath,
                duration = tNone.duration,
                size = tNone.size,
                mimeType = tNone.mimeType,
                dateAdded = tNone.dateAdded,
                uri = tNone.uri,
                albumArtUri = tNone.albumArtUri,
                dateModified = 999L,
                fileName = tNone.fileName,
            )
            probedIds.clear()
            scanner.scanIncremental()
            assertTrue(4L in probedIds)

            // Verify EmbeddedLyricsDetector directly on MP3 ID3v2.3 USLT frame
            val id3Bytes = buildId3v23WithUslt("[00:05.00]كلمات مضمنة")
            assertTrue(EmbeddedLyricsDetector.hasEmbeddedLyricsInStream(ByteArrayInputStream(id3Bytes)))
            assertFalse(EmbeddedLyricsDetector.hasEmbeddedLyricsInStream(ByteArrayInputStream(byteArrayOf(0, 1, 2, 3))))

            // Deleting saved lyrics sets lyricsDismissed = true so scanner won't re-add track 1
            lyricsDao.deleteLyrics(1L)
            statsDao.setHasLyrics(1L, TrackFingerprint.fromTrack(tSaved), hasLyrics = false, lyricsDismissed = true)
            scanner.scanIncremental()
            assertFalse(1L in statsDao.observeTracksWithLyrics(MediaType.AUDIO.name).first().map { it.id })

            // One-time scanner upgrade rescan re-probes unchanged missing tracks (track 4)
            // while still skipping explicitly dismissed track 1.
            probedIds.clear()
            scanner.scanIncremental(forceRescanMissing = true)
            assertTrue("Expected track 4 to be re-probed when forceRescanMissing=true", 4L in probedIds)
            assertFalse("Expected dismissed track 1 not to be re-probed", 1L in probedIds)
        }

    @Test
    fun `recently played returns last 100 unique tracks newest first and moves replayed track to top`(): Unit =
        runBlocking {
            val db = createInMemoryDb()
            val trackDao = db.trackDao()
            val statsDao = db.trackStatsDao()

            val tracks = (1L..105L).map { trackEntity(it, title = "Song $it") }
            trackDao.insertNewTracks(tracks)

            for (i in 1L..105L) {
                statsDao.recordManualPlay(i, TrackFingerprint.fromTrack(tracks[(i - 1).toInt()]), playedAtMs = i * 100L)
            }

            val initial = statsDao.observeRecentlyPlayedRows(MediaType.AUDIO.name, limit = 100).first()
            assertEquals(100, initial.size)
            assertEquals(105L, initial.first().track.id)
            assertEquals(6L, initial.last().track.id)
            assertEquals(100, initial.map { it.track.id }.toSet().size)

            // Replay older track #1 -> jumps straight to #1 with NO duplicate row
            statsDao.recordManualPlay(1L, TrackFingerprint.fromTrack(tracks[0]), playedAtMs = 999_999L)
            val afterReplay = statsDao.observeRecentlyPlayedRows(MediaType.AUDIO.name, limit = 100).first()
            assertEquals(100, afterReplay.size)
            assertEquals(1L, afterReplay.first().track.id)
            assertEquals(1, afterReplay.count { it.track.id == 1L })
            assertEquals(2, afterReplay.first().manualPlayCount)
        }

    @Test
    fun `playlists tab opens with lyrics and recently played smart playlists in Arabic and updates live`() {
        val t1 = mediaTrack(1L, title = "أغنية أولى", artist = "فنان ١")
        val t2 = mediaTrack(2L, title = "أغنية ثانية", artist = "فنان ٢")

        composeRule.setContent {
            var lyricsOpen by remember { mutableStateOf(false) }
            var recentOpen by remember { mutableStateOf(false) }
            var recentList by remember {
                mutableStateOf(
                    listOf(
                        MostPlayedTrack(t1, manualPlayCount = 2, lastManualPlayedAt = 200L),
                        MostPlayedTrack(t2, manualPlayCount = 1, lastManualPlayedAt = 100L),
                    ),
                )
            }
            var lyricsTracks by remember { mutableStateOf<List<MediaTrack>>(emptyList()) }

            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl, languageTag = "ar") {
                LibraryScreen(
                    uiState = LibraryUiState.Content(
                        selectedTab = LibraryTab.PLAYLISTS,
                        tracks = listOf(t1, t2),
                        tracksWithLyrics = lyricsTracks,
                        recentlyPlayedTracks = recentList,
                        isWithLyricsPlaylistSelected = lyricsOpen,
                        isRecentlyPlayedPlaylistSelected = recentOpen,
                        isScanningLyrics = lyricsOpen && lyricsTracks.isEmpty(),
                        allAudioTracks = listOf(t1, t2),
                    ),
                    playerState = PlayerUiState(),
                    snackbarHostState = remember { SnackbarHostState() },
                    onRequestPermission = {},
                    onRefresh = { lyricsTracks = listOf(t2) },
                    onSelectTab = {},
                    onSearchQueryChange = {},
                    onSelectSort = {},
                    onPlayTrack = { tracks, index ->
                        val played = tracks[index]
                        recentList = (listOf(MostPlayedTrack(played, manualPlayCount = 3, lastManualPlayedAt = 9_000L)) +
                            recentList.filterNot { it.track.id == played.id })
                    },
                    onOpenWithLyricsPlaylist = {
                        lyricsOpen = true
                        recentOpen = false
                    },
                    onCloseWithLyricsPlaylist = { lyricsOpen = false },
                    onOpenRecentlyPlayedPlaylist = {
                        recentOpen = true
                        lyricsOpen = false
                    },
                    onCloseRecentlyPlayedPlaylist = { recentOpen = false },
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

        // Open With Lyrics -> empty state + non-blocking scanning progress bar
        composeRule.onNodeWithTag("with_lyrics_playlist_card").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("with_lyrics_empty_state").assertIsDisplayed()
        composeRule.onNodeWithTag("with_lyrics_scan_progress").assertIsDisplayed()

        // Simulate lyrics added / discovered -> row appears live
        composeRule.onNodeWithTag("library_refresh_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("with_lyrics_row_2").assertIsDisplayed()
        composeRule.onNodeWithText("أغنية ثانية").assertIsDisplayed()

        // Return to playlists tab -> open Recently Played
        composeRule.onNodeWithTag("with_lyrics_back_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("recently_played_playlist_card").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("recently_played_row_1").assertIsDisplayed()
        composeRule.onNodeWithTag("recently_played_row_2").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        // Both rows still exist (no duplicates)
        composeRule.onNodeWithTag("recently_played_row_2").assertIsDisplayed()
        composeRule.onNodeWithTag("recently_played_row_1").assertIsDisplayed()
    }
}
