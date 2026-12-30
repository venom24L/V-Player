package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.vplayer.core.data.local.db.BookmarkEntity
import com.vplayer.core.data.local.db.PlaylistEntity
import com.vplayer.core.data.local.db.PlaylistTrackCrossRef
import com.vplayer.core.data.local.db.TrackEntity
import com.vplayer.core.data.local.db.TrackIdentityDeduplicator
import com.vplayer.core.data.local.db.TrackLyricsEntity
import com.vplayer.core.data.local.db.TrackOverrideEntity
import com.vplayer.core.data.local.db.TrackStatsEntity
import com.vplayer.core.data.local.db.VPlayerDatabase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TrackDeduplicationTest {

    private lateinit var db: VPlayerDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, VPlayerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun audioTrack(
        id: Long,
        title: String,
        folderPath: String = "Music/Pop",
        fileName: String = "LIFE.m4a",
        uri: String = "content://media/external/audio/media/$id",
        dateModified: Long = 100L,
        playCount: Int = 0,
        lastPlayedAtMs: Long = 0L,
        lastPlayedPosition: Long = 0L,
        isFavorite: Boolean = false,
        isHidden: Boolean = false,
    ) = TrackEntity(
        id = id,
        title = title,
        artist = "Artist",
        album = "Album",
        folderName = "Pop",
        folderPath = folderPath,
        fileName = fileName,
        duration = 180_000L,
        size = 1_500_000L,
        mimeType = "audio/mp4",
        dateAdded = 100L,
        uri = uri,
        albumArtUri = null,
        dateModified = dateModified,
        playCount = playCount,
        lastPlayedAtMs = lastPlayedAtMs,
        lastPlayedPosition = lastPlayedPosition,
        isFavorite = isFavorite,
        isHidden = isHidden,
    )

    @Test
    fun canonicalMediaStoreUriKeyNormalizesPrimaryAndExternalVolumes() {
        assertEquals(
            "ms:1000132441",
            TrackIdentityDeduplicator.canonicalMediaStoreUriKey(
                "content://media/external/audio/media/1000132441",
            ),
        )
        assertEquals(
            "ms:1000132441",
            TrackIdentityDeduplicator.canonicalMediaStoreUriKey(
                "content://media/external_primary/audio/media/1000132441",
            ),
        )
        assertNull(TrackIdentityDeduplicator.canonicalMediaStoreUriKey("content://com.android.providers.downloads/1"))
    }

    @Test
    fun deduplicatorGroupsTransitiveDuplicatesAndPrefersPresentMediaStoreId() {
        val oldRow = audioTrack(
            id = 100L,
            title = "LIFE",
            folderPath = "Music/Pop/",
            fileName = "LIFE.m4a",
            uri = "content://media/external/audio/media/100",
            dateModified = 100L,
            playCount = 12,
        )
        val newRow = audioTrack(
            id = 101L,
            title = "LIFE",
            folderPath = "music\\pop",
            fileName = "life.m4a",
            uri = "content://media/external_primary/audio/media/101",
            dateModified = 200L,
            playCount = 0,
        )
        val primaryDuplicate = audioTrack(
            id = 102L,
            title = "LIFE",
            folderPath = "Music/Other",
            fileName = "other.m4a",
            uri = "content://media/external/audio/media/101",
            dateModified = 150L,
        )

        val groups = TrackIdentityDeduplicator.findDuplicateGroups(
            tracks = listOf(oldRow, newRow, primaryDuplicate),
            presentMediaStoreIds = setOf(101L),
        )

        assertEquals(1, groups.size)
        assertEquals(101L, groups.first().keeper.id)
        assertEquals(setOf(100L, 102L), groups.first().duplicates.map { it.id }.toSet())
    }

    @Test
    fun roomDeduplicationMergesDuplicateRowsAndPreservesStatsCoverPositionAndPlaylists() = runTest {
        val trackDao = db.trackDao()
        val playlistDao = db.playlistDao()
        val overrideDao = db.trackOverrideDao()
        val lyricsDao = db.trackLyricsDao()
        val statsDao = db.trackStatsDao()
        val bookmarkDao = db.bookmarkDao()

        val oldTrack = audioTrack(
            id = 100L,
            title = "LIFE",
            folderPath = "Music/Pop",
            fileName = "LIFE.m4a",
            uri = "content://media/external/audio/media/100",
            dateModified = 100L,
            playCount = 7,
            lastPlayedAtMs = 5_000L,
            lastPlayedPosition = 45_000L,
            isFavorite = true,
        )
        val newTrack = audioTrack(
            id = 101L,
            title = "LIFE",
            folderPath = "Music/Pop",
            fileName = "LIFE.m4a",
            uri = "content://media/external_primary/audio/media/101",
            dateModified = 250L,
            playCount = 1,
            lastPlayedAtMs = 2_000L,
            lastPlayedPosition = 0L,
            isFavorite = false,
        )

        trackDao.insertNewTracks(listOf(oldTrack, newTrack))

        val playlistId = playlistDao.insertPlaylist(PlaylistEntity(name = "Favorites Mix"))
        playlistDao.addTrackToPlaylist(PlaylistTrackCrossRef(playlistId = playlistId, trackId = 100L, position = 0))

        overrideDao.upsert(
            TrackOverrideEntity(
                trackId = 100L,
                fingerprint = "fp-100",
                customTitle = "LIFE",
                fontKey = "mono",
                coverPath = "/data/covers/life.jpg",
                edgeSoftness = 0.25f,
            ),
        )
        lyricsDao.upsertLyrics(TrackLyricsEntity(trackId = 100L, content = "[00:01.00]Hello"))
        statsDao.upsert(
            TrackStatsEntity(
                trackId = 100L,
                fingerprint = "fp-100",
                manualPlayCount = 3,
                lastManualPlayedAt = 9_000L,
                hasLyrics = true,
            ),
        )
        bookmarkDao.insert(BookmarkEntity(trackId = 100L, fingerprint = "fp-100", positionMs = 30_000L))

        val mergedCount = trackDao.deduplicateMediaStoreAudioTracks(
            presentMediaStoreIds = setOf(101L),
        )

        assertEquals(1, mergedCount)
        assertNull(trackDao.getTrackById(100L))

        val keeper = trackDao.getTrackById(101L)
        assertNotNull(keeper)
        assertEquals(7, keeper!!.playCount)
        assertTrue(keeper.isFavorite)
        assertEquals(5_000L, keeper.lastPlayedAtMs)
        assertEquals(45_000L, keeper.lastPlayedPosition)

        val mergedOverride = overrideDao.getByTrackId(101L)
        assertNotNull(mergedOverride)
        assertEquals("/data/covers/life.jpg", mergedOverride!!.coverPath)
        assertEquals("mono", mergedOverride.fontKey)
        assertEquals(0.25f, mergedOverride.edgeSoftness ?: 0f, 0.001f)

        val mergedLyrics = lyricsDao.getLyrics(101L)
        assertEquals("[00:01.00]Hello", mergedLyrics)

        val mergedStats = statsDao.getByTrackId(101L)
        assertNotNull(mergedStats)
        assertEquals(3, mergedStats!!.manualPlayCount)
        assertEquals(9_000L, mergedStats.lastManualPlayedAt)
        assertTrue(mergedStats.hasLyrics)

        val mergedBookmarks = bookmarkDao.getByTrackId(101L)
        assertEquals(listOf(30_000L), mergedBookmarks.map { it.positionMs })

        val playlistTracks = playlistDao.observeTracksInPlaylist(playlistId).first().map { it.id }
        assertEquals(listOf(101L), playlistTracks)
    }

    @Test
    fun mergeExplicitDonorTrackIntoTargetMergesRenamedStaleRowIntoKeeperAndPreservesUserData() = runTest {
        val trackDao = db.trackDao()
        val playlistDao = db.playlistDao()

        val staleOldRow = audioTrack(
            id = 500L,
            title = "Old Song Name",
            folderPath = "Music/Pop",
            fileName = "Old Song Name.m4a",
            uri = "content://media/external/audio/media/500",
            dateModified = 100L,
            playCount = 11,
            lastPlayedAtMs = 9_000L,
            lastPlayedPosition = 62_000L,
            isFavorite = true,
        )
        val editedNewRow = audioTrack(
            id = 501L,
            title = "Renamed Song",
            folderPath = "Music/Pop",
            fileName = "Renamed Song.m4a",
            uri = "content://media/external_primary/audio/media/501",
            dateModified = 300L,
            playCount = 0,
            lastPlayedAtMs = 0L,
            lastPlayedPosition = 0L,
            isFavorite = false,
        )
        trackDao.insertNewTracks(listOf(staleOldRow, editedNewRow))

        val playlistId = playlistDao.insertPlaylist(PlaylistEntity(name = "Roadtrip"))
        playlistDao.addTrackToPlaylist(PlaylistTrackCrossRef(playlistId = playlistId, trackId = 500L, position = 0))

        val merged = trackDao.mergeExplicitDonorTrackIntoTarget(keeperId = 501L, donorId = 500L)
        assertEquals(1, merged)
        assertNull(trackDao.getTrackById(500L))
        val keeper = trackDao.getTrackById(501L)
        assertNotNull(keeper)
        assertEquals("Renamed Song", keeper!!.title)
        assertEquals(11, keeper.playCount)
        assertTrue(keeper.isFavorite)
        assertEquals(62_000L, keeper.lastPlayedPosition)
        assertEquals(listOf(501L), playlistDao.observeTracksInPlaylist(playlistId).first().map { it.id })
    }
}
