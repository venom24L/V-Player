package com.example

import android.Manifest
import android.app.Application
import android.app.PendingIntent
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.provider.MediaStore
import androidx.activity.result.IntentSenderRequest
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
import com.vplayer.core.data.local.mediastore.AudioScanner
import com.vplayer.core.data.local.mediastore.SafHiddenAudioScanner
import com.vplayer.core.data.logging.AppErrorLog
import com.vplayer.core.data.model.LibrarySyncResult
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.data.model.MediaTrackSource
import com.vplayer.core.data.model.MediaType
import com.vplayer.core.data.repository.LocalMediaLibraryRepository
import com.vplayer.core.designsystem.theme.VPlayerTheme
import com.vplayer.core.player.engine.AppLanguage
import com.vplayer.core.player.engine.AppPreferences
import com.vplayer.feature.library.LibraryMediaActions
import com.vplayer.feature.library.PermanentDeleteWarningDialog
import com.vplayer.feature.library.RecentlyDeletedScreen
import com.vplayer.feature.library.SettingsScreen
import com.vplayer.feature.library.SingleUriDeletePreparation
import com.vplayer.feature.library.TrashSupport
import kotlinx.coroutines.Dispatchers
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
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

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
                    VPlayerDatabase.MIGRATION_8_9,
                    VPlayerDatabase.MIGRATION_9_10,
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

    @Test
    fun `mediastore trashed files not yet in room are discovered by refresh and sync`(): Unit =
        runBlocking {
            val app: Application = ApplicationProvider.getApplicationContext()
            Shadows.shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_AUDIO)

            val expiresSec = (System.currentTimeMillis() + 20L * LibraryMediaActions.DAY_MS) / 1_000L
            val provider = FakeMediaStoreTrashProvider(
                rows = mutableListOf(
                    FakeMediaRow(
                        id = 301L,
                        displayName = "Active Song.mp3",
                        title = "Active Song",
                        artist = "Active Artist",
                        album = "Album A",
                        relativePath = "Music/",
                        durationMs = 190_000L,
                        sizeBytes = 4_200_000L,
                        isTrashed = false,
                        dateExpiresSec = 0L,
                    ),
                    FakeMediaRow(
                        id = 302L,
                        displayName = ".trashed-1735000000-Deleted Hit.mp3",
                        title = ".trashed-1735000000-Deleted Hit.mp3",
                        artist = "Trash Artist",
                        album = "Album B",
                        relativePath = "Music/",
                        durationMs = 210_000L,
                        sizeBytes = 5_100_000L,
                        isTrashed = true,
                        dateExpiresSec = expiresSec,
                    ),
                ),
            )
            registerFakeMediaProvider(provider)

            val db = Room.inMemoryDatabaseBuilder(app, VPlayerDatabase::class.java)
                .allowMainThreadQueries()
                .build()
            dbToClose = db

            val repo = createRepository(app, db)
            repo.refreshTrashedMetadata()

            val trashedFromMetadata = repo.observeTrashedTracks(MediaType.AUDIO).first()
            assertEquals(listOf(302L), trashedFromMetadata.map { it.id })
            assertEquals("Deleted Hit.mp3", trashedFromMetadata.single().title)
            assertEquals(expiresSec * 1_000L, trashedFromMetadata.single().trashExpiresAtMs)

            // Subsequent full library sync must keep both active and trashed rows properly partitioned.
            val syncResult = repo.refreshAudioLibrary()
            assertTrue(syncResult is LibrarySyncResult.Success)
            val active = repo.observeAudioTracks().first()
            val trashed = repo.observeTrashedTracks(MediaType.AUDIO).first()
            assertEquals(listOf(301L), active.map { it.id })
            assertEquals(listOf(302L), trashed.map { it.id })
        }

    @Test
    fun `concurrent library sync does not delete newly trashed track and preserves user metadata`(): Unit =
        runBlocking {
            val app: Application = ApplicationProvider.getApplicationContext()
            Shadows.shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_AUDIO)

            val expiresSec = (System.currentTimeMillis() + 29L * LibraryMediaActions.DAY_MS) / 1_000L
            val provider = FakeMediaStoreTrashProvider(
                rows = mutableListOf(
                    FakeMediaRow(
                        id = 401L,
                        displayName = "My Favorite Song.mp3",
                        title = "My Favorite Song",
                        artist = "Fav Artist",
                        album = "Fav Album",
                        relativePath = "Music/",
                        durationMs = 200_000L,
                        sizeBytes = 3_900_000L,
                        isTrashed = false,
                        dateExpiresSec = 0L,
                    ),
                ),
            )
            registerFakeMediaProvider(provider)

            val db = Room.inMemoryDatabaseBuilder(app, VPlayerDatabase::class.java)
                .allowMainThreadQueries()
                .build()
            dbToClose = db
            val repo = createRepository(app, db)

            // Initial scan indexes track 401L, user favorites it and adds to a playlist.
            repo.refreshAudioLibrary()
            repo.setFavorite(401L, true)
            repo.incrementPlayCount(401L)
            val playlistId = repo.createPlaylist("Road Mix")
            repo.addTrackToPlaylist(playlistId, 401L, 0)

            // Simulate Android moving 401L to Trash BEFORE markTrackTrashed runs, while resume/observer sync fires.
            provider.rows[0] = provider.rows[0].copy(
                displayName = ".trashed-1735000000-My Favorite Song.mp3",
                isTrashed = true,
                dateExpiresSec = expiresSec,
            )
            repo.refreshAudioLibrary()

            // Must NOT be wiped from Room; must appear in Recently Deleted with favorites & playlist intact.
            assertTrue(repo.observeAudioTracks().first().isEmpty())
            val trashed = repo.observeTrashedTracks(MediaType.AUDIO).first()
            assertEquals(listOf(401L), trashed.map { it.id })
            assertEquals("My Favorite Song", trashed.single().title)
            assertTrue(trashed.single().isFavorite)
            assertEquals(1, trashed.single().playCount)

            // Pending trash IDs are also protected even if MediaStore query doesn't include them yet.
            provider.rows.clear()
            repo.deleteTrackRecord(401L)
            val fallbackTrack = sampleTrack(
                id = 402L,
                contentUri = "content://media/external/audio/media/402",
                source = MediaTrackSource.MEDIASTORE,
            )
            db.trackDao().insertNewTracks(listOf(
                TrackEntity(
                    id = 402L,
                    title = "In-Flight Song",
                    artist = "Artist",
                    album = "Album",
                    folderName = "Music",
                    folderPath = "Music",
                    duration = 180_000L,
                    size = 3_000_000L,
                    mimeType = "audio/mpeg",
                    dateAdded = 100L,
                    uri = fallbackTrack.contentUri,
                    albumArtUri = null,
                ),
            ))
            repo.refreshAudioLibrary(pendingTrashIds = setOf(402L))
            assertTrue(db.trackDao().getTrackById(402L) != null)

            // If a track row was somehow missing before markTrackTrashed(track, ...), upsert preserves it in Trash.
            db.trackDao().deleteTrackById(402L)
            repo.markTrackTrashed(
                track = fallbackTrack,
                trashedAtMs = 1_700_000_000_000L,
                expiresAtMs = 1_702_000_000_000L,
            )
            val recoveredTrashed = repo.observeTrashedTracks(MediaType.AUDIO).first()
            assertEquals(listOf(402L), recoveredTrashed.map { it.id })
        }

    private fun createRepository(context: Context, db: VPlayerDatabase): LocalMediaLibraryRepository {
        val scanner = AudioScanner(
            context = context,
            contentResolver = context.contentResolver,
            ioDispatcher = Dispatchers.Unconfined,
        )
        val safScanner = SafHiddenAudioScanner(
            context = context,
            contentResolver = context.contentResolver,
            ioDispatcher = Dispatchers.Unconfined,
        )
        return LocalMediaLibraryRepository(
            context = context,
            trackDao = db.trackDao(),
            playlistDao = db.playlistDao(),
            trackLyricsDao = db.trackLyricsDao(),
            trackStatsDao = db.trackStatsDao(),
            trackOverrideDao = db.trackOverrideDao(),
            bookmarkDao = db.bookmarkDao(),
            audioScanner = scanner,
            safHiddenAudioScanner = safScanner,
            contentResolver = context.contentResolver,
            ioDispatcher = Dispatchers.Unconfined,
        )
    }

    @Test
    fun `prepareMediaStoreDeleteRequests preflights trashed and pending rows on real volume and removes missing`(): Unit =
        runBlocking {
            val app: Application = ApplicationProvider.getApplicationContext()
            val provider = FakeMediaStoreTrashProvider(
                rows = mutableListOf(
                    FakeMediaRow(
                        id = 1001L,
                        displayName = ".trashed-song.mp3",
                        title = "Trashed Primary",
                        artist = "A",
                        album = "B",
                        relativePath = "Music/",
                        durationMs = 120_000L,
                        sizeBytes = 2_000_000L,
                        isTrashed = true,
                        dateExpiresSec = 2_000_000_000L,
                        volumeName = MediaStore.VOLUME_EXTERNAL_PRIMARY,
                        isPending = false,
                    ),
                    FakeMediaRow(
                        id = 1002L,
                        displayName = ".pending-song.mp3",
                        title = "Pending SD Card",
                        artist = "A",
                        album = "B",
                        relativePath = "Music/",
                        durationMs = 120_000L,
                        sizeBytes = 2_000_000L,
                        isTrashed = false,
                        dateExpiresSec = 0L,
                        volumeName = "1234-5678",
                        isPending = true,
                    ),
                ),
            )
            registerFakeMediaProvider(provider)

            val trashedTrack = sampleTrack(1001L, "content://media/external/audio/media/1001", MediaTrackSource.MEDIASTORE, isTrashed = true)
            val pendingTrack = sampleTrack(1002L, "content://media/external/audio/media/1002", MediaTrackSource.MEDIASTORE, isTrashed = true)
            val missingTrack = sampleTrack(9999L, "content://media/external_primary/audio/media/9999", MediaTrackSource.MEDIASTORE, isTrashed = true)

            val requestedBatches = mutableListOf<List<Uri>>()
            val prep = LibraryMediaActions.prepareMediaStoreDeleteRequests(
                context = app,
                tracks = listOf(trashedTrack, pendingTrack, missingTrack),
                deleteRequestFactory = { _, uris ->
                    requestedBatches.add(uris)
                    dummyIntentSenderRequest(app, requestedBatches.size)
                },
            )

            // Verify pre-flight queries included both trashed and pending rows.
            assertTrue(
                provider.recordedQueryArgs.any { bundle ->
                    bundle != null &&
                        bundle.getInt(MediaStore.QUERY_ARG_MATCH_TRASHED) == MediaStore.MATCH_INCLUDE &&
                        bundle.getInt(MediaStore.QUERY_ARG_MATCH_PENDING) == MediaStore.MATCH_INCLUDE
                },
            )
            // Missing ID is separated without being sent to createDeleteRequest.
            assertEquals(listOf(9999L), prep.missingTracks.map { it.id })
            assertTrue(prep.skippedTracks.isEmpty())
            assertEquals(listOf(1001L, 1002L), prep.batchTracks.map { it.id })
            assertTrue(prep.batchRequest != null)
            assertEquals(
                listOf(
                    listOf(
                        Uri.parse("content://media/external_primary/audio/media/1001"),
                        Uri.parse("content://media/1234-5678/audio/media/1002"),
                    ),
                ),
                requestedBatches,
            )
        }

    @Test
    fun `prepareMediaStoreDeleteRequests isolates bad uri 1000132923 in batch of 25 without clearing it`(): Unit =
        runBlocking {
            val app: Application = ApplicationProvider.getApplicationContext()
            val badId = 1000132923L
            val allIds = (1000132901L..1000132925L).toList()
            val rows = allIds.map { id ->
                FakeMediaRow(
                    id = id,
                    displayName = "song_$id.mp3",
                    title = "Song $id",
                    artist = "A",
                    album = "B",
                    relativePath = "Music/",
                    durationMs = 150_000L,
                    sizeBytes = 3_000_000L,
                    isTrashed = true,
                    dateExpiresSec = 2_000_000_000L,
                    volumeName = MediaStore.VOLUME_EXTERNAL_PRIMARY,
                )
            }.toMutableList()
            registerFakeMediaProvider(FakeMediaStoreTrashProvider(rows))

            val tracks = allIds.map { id ->
                sampleTrack(
                    id = id,
                    contentUri = "content://media/external/audio/media/$id",
                    source = MediaTrackSource.MEDIASTORE,
                    isTrashed = true,
                )
            }

            var seq = 0
            val prep = LibraryMediaActions.prepareMediaStoreDeleteRequests(
                context = app,
                tracks = tracks,
                deleteRequestFactory = { _, uris ->
                    if (uris.any { it.lastPathSegment == badId.toString() }) {
                        throw IllegalArgumentException("Invalid Uri")
                    }
                    dummyIntentSenderRequest(app, ++seq)
                },
            )

            // Batch initially threw -> retried 1-by-1 -> skipped only 1000132923 -> rebuilt valid batch of 24.
            assertTrue(prep.missingTracks.isEmpty())
            assertEquals(listOf(badId), prep.skippedTracks.map { it.id })
            assertEquals(24, prep.batchTracks.size)
            assertFalse(prep.batchTracks.any { it.id == badId })
            assertTrue(prep.batchRequest != null)
            assertTrue(prep.fallbackSingleRequests.isEmpty())
        }

    @Test
    fun `prepareMediaStoreDeleteRequests falls back to sequential requests if filtered batch throws and never marks query error missing`(): Unit =
        runBlocking {
            val app: Application = ApplicationProvider.getApplicationContext()
            val provider = FakeMediaStoreTrashProvider(
                rows = mutableListOf(
                    FakeMediaRow(
                        id = 701L,
                        displayName = "song_701.mp3",
                        title = "Song 701",
                        artist = "A",
                        album = "B",
                        relativePath = "Music/",
                        durationMs = 150_000L,
                        sizeBytes = 3_000_000L,
                        isTrashed = true,
                        dateExpiresSec = 2_000_000_000L,
                        volumeName = MediaStore.VOLUME_EXTERNAL_PRIMARY,
                    ),
                    FakeMediaRow(
                        id = 702L,
                        displayName = "song_702.mp3",
                        title = "Song 702",
                        artist = "A",
                        album = "B",
                        relativePath = "Music/",
                        durationMs = 150_000L,
                        sizeBytes = 3_000_000L,
                        isTrashed = true,
                        dateExpiresSec = 2_000_000_000L,
                        volumeName = "9999-0001",
                    ),
                ),
            )
            registerFakeMediaProvider(provider)

            val track1 = sampleTrack(701L, "content://media/external/audio/media/701", MediaTrackSource.MEDIASTORE, isTrashed = true)
            val track2 = sampleTrack(702L, "content://media/external/audio/media/702", MediaTrackSource.MEDIASTORE, isTrashed = true)

            var seq = 0
            val prep = LibraryMediaActions.prepareMediaStoreDeleteRequests(
                context = app,
                tracks = listOf(track1, track2),
                deleteRequestFactory = { _, uris ->
                    if (uris.size > 1) {
                        throw IllegalArgumentException("Cross-volume batch rejected")
                    }
                    dummyIntentSenderRequest(app, ++seq)
                },
            )

            assertTrue(prep.missingTracks.isEmpty())
            assertTrue(prep.skippedTracks.isEmpty())
            assertNull(prep.batchRequest)
            assertEquals(listOf(701L, 702L), prep.fallbackSingleRequests.map { it.first.id })

            // When all MediaStore queries throw, item must NOT be marked missing (would risk clearing existing file).
            provider.throwOnQuery = RuntimeException("MediaProvider IPC error")
            val uncertainPrep = LibraryMediaActions.prepareMediaStoreDeleteRequests(
                context = app,
                tracks = listOf(track1),
                deleteRequestFactory = { _, _ -> dummyIntentSenderRequest(app, ++seq) },
            )
            assertTrue(uncertainPrep.missingTracks.isEmpty())
            assertEquals(listOf(701L), uncertainPrep.batchTracks.map { it.id })
        }

    @Test
    fun `prepareMediaStoreVideoDeleteRequest handles missing real-volume and invalid uri cleanly`(): Unit =
        runBlocking {
            val app: Application = ApplicationProvider.getApplicationContext()
            val provider = FakeMediaStoreTrashProvider(
                rows = mutableListOf(
                    FakeMediaRow(
                        id = 8801L,
                        displayName = ".trashed-clip.mp4",
                        title = "Clip",
                        artist = "",
                        album = "",
                        relativePath = "Movies/",
                        durationMs = 10_000L,
                        sizeBytes = 5_000_000L,
                        isTrashed = true,
                        dateExpiresSec = 2_000_000_000L,
                        volumeName = "ABCD-EF01",
                    ),
                ),
            )
            registerFakeMediaProvider(provider)

            val readyPrep = LibraryMediaActions.prepareMediaStoreVideoDeleteRequest(
                context = app,
                contentUri = "content://media/external/video/media/8801",
                deleteRequestFactory = { _, _ -> dummyIntentSenderRequest(app, 1) },
            )
            assertTrue(readyPrep is SingleUriDeletePreparation.Ready)
            assertEquals(
                Uri.parse("content://media/ABCD-EF01/video/media/8801"),
                (readyPrep as SingleUriDeletePreparation.Ready).uri,
            )

            val missingPrep = LibraryMediaActions.prepareMediaStoreVideoDeleteRequest(
                context = app,
                contentUri = "content://media/external/video/media/8899",
                deleteRequestFactory = { _, _ -> dummyIntentSenderRequest(app, 2) },
            )
            assertTrue(missingPrep is SingleUriDeletePreparation.AlreadyMissing)

            val failedPrep = LibraryMediaActions.prepareMediaStoreVideoDeleteRequest(
                context = app,
                contentUri = "content://media/external/video/media/8801",
                deleteRequestFactory = { _, _ -> throw IllegalArgumentException("Invalid Uri") },
            )
            assertTrue(failedPrep is SingleUriDeletePreparation.Failed)
        }

    @Test
    fun `deleteAppBackupFile refuses files outside filesDir and deletes files inside filesDir`(): Unit =
        runBlocking {
            val app: Application = ApplicationProvider.getApplicationContext()
            val outsideFile = java.io.File(app.noBackupFilesDir, "outside_song.mp3").apply {
                parentFile?.mkdirs()
                writeText("keep")
            }
            val insideDir = java.io.File(app.filesDir, "vplayer_edit_backups").apply { mkdirs() }
            val insideFile = java.io.File(insideDir, "backup_song.mp3").apply { writeText("backup") }

            val outsideTrack = sampleTrack(1L, outsideFile.absolutePath, MediaTrackSource.SAF_HIDDEN, isTrashed = true)
            val insideTrack = sampleTrack(2L, insideFile.absolutePath, MediaTrackSource.SAF_HIDDEN, isTrashed = true)

            assertFalse(LibraryMediaActions.deleteAppBackupFile(app, outsideTrack))
            assertTrue(outsideFile.exists())

            assertTrue(LibraryMediaActions.deleteAppBackupFile(app, insideTrack))
            assertFalse(insideFile.exists())
            outsideFile.delete()
        }

    @Test
    fun `hidden short audio track remains in hidden files when sync runs with includeShortAudio false`(): Unit =
        runBlocking {
            val app: Application = ApplicationProvider.getApplicationContext()
            Shadows.shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_AUDIO)

            val provider = FakeMediaStoreTrashProvider(
                rows = mutableListOf(
                    FakeMediaRow(
                        id = 701L,
                        displayName = "Full Song.mp3",
                        title = "Full Song",
                        artist = "Artist A",
                        album = "Album A",
                        relativePath = "Music/",
                        durationMs = 200_000L,
                        sizeBytes = 4_000_000L,
                        isTrashed = false,
                        dateExpiresSec = 0L,
                    ),
                    FakeMediaRow(
                        id = 702L,
                        displayName = "Short Hidden Clip.mp3",
                        title = "Short Hidden Clip",
                        artist = "Artist B",
                        album = "Album B",
                        relativePath = "Music/",
                        durationMs = 8_000L,
                        sizeBytes = 250_000L,
                        isTrashed = false,
                        dateExpiresSec = 0L,
                    ),
                ),
            )
            registerFakeMediaProvider(provider)

            val db = Room.inMemoryDatabaseBuilder(app, VPlayerDatabase::class.java)
                .allowMainThreadQueries()
                .build()
            dbToClose = db
            val repo = createRepository(app, db)

            // Initial scan with short audio enabled indexes both tracks.
            val initialSync = repo.refreshAudioLibrary(includeShortAudio = true)
            assertTrue(initialSync is LibrarySyncResult.Success)
            repo.setTrackHidden(702L, true)

            assertEquals(listOf(701L), repo.observeAudioTracks().first().map { it.id })
            assertEquals(listOf(702L), repo.observeHiddenTracks(MediaType.AUDIO).first().map { it.id })

            // Subsequent scan with includeShortAudio = false skips <15s rows in AudioScanner;
            // the hidden short track must stay in Room and remain visible in Hidden Files.
            val shortExcludedSync = repo.refreshAudioLibrary(includeShortAudio = false)
            assertTrue(shortExcludedSync is LibrarySyncResult.Success)
            assertEquals(listOf(701L), repo.observeAudioTracks().first().map { it.id })
            assertEquals(listOf(702L), repo.observeHiddenTracks(MediaType.AUDIO).first().map { it.id })

            // Re-scanning with short audio enabled keeps it hidden (not leaked to visible library).
            val fullRescan = repo.refreshAudioLibrary(includeShortAudio = true)
            assertTrue(fullRescan is LibrarySyncResult.Success)
            assertEquals(listOf(701L), repo.observeAudioTracks().first().map { it.id })
            assertEquals(listOf(702L), repo.observeHiddenTracks(MediaType.AUDIO).first().map { it.id })
        }

    private fun dummyIntentSenderRequest(context: Context, requestCode: Int): IntentSenderRequest {
        val pi = PendingIntent.getActivity(
            context,
            requestCode,
            Intent("com.vplayer.TEST_DELETE_CONFIRM"),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return IntentSenderRequest.Builder(pi.intentSender).build()
    }

    private fun registerFakeMediaProvider(provider: FakeMediaStoreTrashProvider) {
        val info = ProviderInfo().apply {
            authority = MediaStore.AUTHORITY
            exported = true
        }
        provider.attachInfo(ApplicationProvider.getApplicationContext(), info)
        ShadowContentResolver.registerProviderInternal(MediaStore.AUTHORITY, provider)
    }

    private data class FakeMediaRow(
        val id: Long,
        val displayName: String,
        val title: String,
        val artist: String,
        val album: String,
        val relativePath: String,
        val durationMs: Long,
        val sizeBytes: Long,
        val isTrashed: Boolean,
        val dateExpiresSec: Long,
        val volumeName: String = MediaStore.VOLUME_EXTERNAL_PRIMARY,
        val isPending: Boolean = false,
    )

    private class FakeMediaStoreTrashProvider(
        val rows: MutableList<FakeMediaRow>,
    ) : ContentProvider() {
        val recordedQueryArgs = mutableListOf<Bundle?>()
        var throwOnQuery: Throwable? = null

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor = query(uri, projection, null, null)

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            queryArgs: Bundle?,
            cancellationSignal: CancellationSignal?,
        ): Cursor {
            throwOnQuery?.let { throw it }
            recordedQueryArgs.add(queryArgs)
            val matchTrashed = queryArgs?.getInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_EXCLUDE)
                ?: MediaStore.MATCH_EXCLUDE
            val matchPending = queryArgs?.getInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_EXCLUDE)
                ?: MediaStore.MATCH_EXCLUDE
            val filtered = rows.filter { row ->
                val trashedOk = when (matchTrashed) {
                    MediaStore.MATCH_ONLY -> row.isTrashed
                    MediaStore.MATCH_INCLUDE -> true
                    else -> !row.isTrashed
                }
                val pendingOk = when (matchPending) {
                    MediaStore.MATCH_ONLY -> row.isPending
                    MediaStore.MATCH_INCLUDE -> true
                    else -> !row.isPending
                }
                trashedOk && pendingOk
            }
            val cols = projection ?: arrayOf(
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.VOLUME_NAME,
                MediaStore.Audio.Media.DISPLAY_NAME,
                MediaStore.Audio.Media.TITLE,
                MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.ALBUM,
                MediaStore.Audio.Media.DURATION,
                MediaStore.Audio.Media.SIZE,
                MediaStore.Audio.Media.MIME_TYPE,
                MediaStore.Audio.Media.DATE_ADDED,
                MediaStore.Audio.Media.DATE_MODIFIED,
                MediaStore.Audio.Media.DATE_EXPIRES,
                MediaStore.Audio.Media.IS_TRASHED,
                MediaStore.Audio.Media.IS_PENDING,
                MediaStore.Audio.Media.IS_MUSIC,
                MediaStore.Audio.Media.IS_RINGTONE,
                MediaStore.Audio.Media.IS_NOTIFICATION,
                MediaStore.Audio.Media.IS_ALARM,
                MediaStore.Audio.Media.RELATIVE_PATH,
            )
            val cursor = MatrixCursor(cols)
            for (row in filtered) {
                val values = Array<Any?>(cols.size) { index ->
                    when (cols[index]) {
                        MediaStore.Audio.Media._ID -> row.id
                        MediaStore.Audio.Media.VOLUME_NAME -> row.volumeName
                        MediaStore.Audio.Media.DISPLAY_NAME -> row.displayName
                        MediaStore.Audio.Media.TITLE -> row.title
                        MediaStore.Audio.Media.ARTIST -> row.artist
                        MediaStore.Audio.Media.ALBUM -> row.album
                        MediaStore.Audio.Media.DURATION -> row.durationMs
                        MediaStore.Audio.Media.SIZE -> row.sizeBytes
                        MediaStore.Audio.Media.MIME_TYPE -> "audio/mpeg"
                        MediaStore.Audio.Media.DATE_ADDED -> 1_700_000_000L
                        MediaStore.Audio.Media.DATE_MODIFIED -> 1_700_000_100L
                        MediaStore.Audio.Media.DATE_EXPIRES -> row.dateExpiresSec
                        MediaStore.Audio.Media.IS_TRASHED -> if (row.isTrashed) 1 else 0
                        MediaStore.Audio.Media.IS_PENDING -> if (row.isPending) 1 else 0
                        MediaStore.Audio.Media.IS_MUSIC -> 1
                        MediaStore.Audio.Media.IS_RINGTONE -> 0
                        MediaStore.Audio.Media.IS_NOTIFICATION -> 0
                        MediaStore.Audio.Media.IS_ALARM -> 0
                        MediaStore.Audio.Media.RELATIVE_PATH -> row.relativePath
                        else -> null
                    }
                }
                cursor.addRow(values)
            }
            return cursor
        }

        override fun getType(uri: Uri): String = "audio/mpeg"
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    }
}
