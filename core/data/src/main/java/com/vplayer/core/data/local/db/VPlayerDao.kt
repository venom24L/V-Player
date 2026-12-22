package com.vplayer.core.data.local.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/**
 * Reactive Room DAO for indexed tracks.
 * All reads return Flow for automatic UI updates; all writes are suspend / transactional.
 */
@Dao
interface TrackDao {

    // -------------------------------------------------------------------------
    // Sorted track lists
    // -------------------------------------------------------------------------

    @Query("SELECT * FROM tracks WHERE mediaType = :mediaType ORDER BY title COLLATE NOCASE ASC")
    fun observeTracksByNameAsc(mediaType: String): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks WHERE mediaType = :mediaType ORDER BY title COLLATE NOCASE DESC")
    fun observeTracksByNameDesc(mediaType: String): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks WHERE mediaType = :mediaType ORDER BY dateAdded ASC, title COLLATE NOCASE ASC")
    fun observeTracksByDateAsc(mediaType: String): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks WHERE mediaType = :mediaType ORDER BY dateAdded DESC, title COLLATE NOCASE ASC")
    fun observeTracksByDateDesc(mediaType: String): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks WHERE mediaType = :mediaType ORDER BY duration ASC, title COLLATE NOCASE ASC")
    fun observeTracksByDurationAsc(mediaType: String): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks WHERE mediaType = :mediaType ORDER BY duration DESC, title COLLATE NOCASE ASC")
    fun observeTracksByDurationDesc(mediaType: String): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks WHERE mediaType = :mediaType ORDER BY size ASC, title COLLATE NOCASE ASC")
    fun observeTracksBySizeAsc(mediaType: String): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks WHERE mediaType = :mediaType ORDER BY size DESC, title COLLATE NOCASE ASC")
    fun observeTracksBySizeDesc(mediaType: String): Flow<List<TrackEntity>>

    // -------------------------------------------------------------------------
    // Folder grouping & filtered collections
    // -------------------------------------------------------------------------

    @Query(
        """
        SELECT folderName, folderPath, COUNT(*) AS trackCount, COALESCE(SUM(duration), 0) AS totalDuration
        FROM tracks
        WHERE mediaType = :mediaType
        GROUP BY folderPath, folderName
        ORDER BY folderName COLLATE NOCASE ASC
        """,
    )
    fun observeFolderSummaries(mediaType: String): Flow<List<TrackFolderSummary>>

    @Query(
        """
        SELECT * FROM tracks
        WHERE mediaType = :mediaType AND folderPath = :folderPath
        ORDER BY title COLLATE NOCASE ASC
        """,
    )
    fun observeTracksByFolder(mediaType: String, folderPath: String): Flow<List<TrackEntity>>

    @Query(
        """
        SELECT * FROM tracks
        WHERE mediaType = :mediaType AND isFavorite = 1
        ORDER BY title COLLATE NOCASE ASC
        """,
    )
    fun observeFavoriteTracks(mediaType: String): Flow<List<TrackEntity>>

    @Query(
        """
        SELECT * FROM tracks
        WHERE mediaType = :mediaType AND playCount > 0
        ORDER BY playCount DESC, title COLLATE NOCASE ASC
        LIMIT :limit
        """,
    )
    fun observeMostPlayedTracks(mediaType: String, limit: Int = 50): Flow<List<TrackEntity>>

    @Query(
        """
        SELECT * FROM tracks
        WHERE mediaType = :mediaType
        ORDER BY dateAdded DESC, title COLLATE NOCASE ASC
        LIMIT :limit
        """,
    )
    fun observeRecentlyAddedTracks(mediaType: String, limit: Int = 50): Flow<List<TrackEntity>>

    // -------------------------------------------------------------------------
    // Instant parameterized search across title, artist, and folderName
    // -------------------------------------------------------------------------

    @Query(
        """
        SELECT * FROM tracks
        WHERE mediaType = :mediaType
          AND (
            title LIKE '%' || :escapedQuery || '%' ESCAPE '\'
            OR artist LIKE '%' || :escapedQuery || '%' ESCAPE '\'
            OR folderName LIKE '%' || :escapedQuery || '%' ESCAPE '\'
          )
        ORDER BY title COLLATE NOCASE ASC
        """,
    )
    fun searchTracks(escapedQuery: String, mediaType: String): Flow<List<TrackEntity>>

    // -------------------------------------------------------------------------
    // Fast single-column playback & favorite updates
    // -------------------------------------------------------------------------

    @Query("SELECT lastPlayedPosition FROM tracks WHERE id = :trackId LIMIT 1")
    suspend fun getLastPlayedPosition(trackId: Long): Long?

    @Query("UPDATE tracks SET lastPlayedPosition = :positionMs WHERE id = :trackId")
    suspend fun updateLastPlayedPosition(trackId: Long, positionMs: Long)

    @Query("UPDATE tracks SET playCount = playCount + 1 WHERE id = :trackId")
    suspend fun incrementPlayCount(trackId: Long)

    @Transaction
    suspend fun recordPlaybackProgress(trackId: Long, positionMs: Long, incrementPlayCount: Boolean) {
        updateLastPlayedPosition(trackId, positionMs.coerceAtLeast(0L))
        if (incrementPlayCount) {
            incrementPlayCount(trackId)
        }
    }

    @Query("UPDATE tracks SET isFavorite = :isFavorite WHERE id = :trackId")
    suspend fun setFavorite(trackId: Long, isFavorite: Boolean)

    // -------------------------------------------------------------------------
    // Atomic metadata-preserving MediaStore synchronization
    // -------------------------------------------------------------------------

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertNewTracks(tracks: List<TrackEntity>): List<Long>

    @Query(
        """
        UPDATE tracks
        SET title = :title,
            artist = :artist,
            album = :album,
            folderName = :folderName,
            folderPath = :folderPath,
            duration = :duration,
            size = :size,
            mimeType = :mimeType,
            dateAdded = :dateAdded,
            uri = :uri,
            albumArtUri = :albumArtUri
        WHERE id = :id
        """,
    )
    suspend fun updateTrackMetadata(
        id: Long,
        title: String,
        artist: String,
        album: String,
        folderName: String,
        folderPath: String,
        duration: Long,
        size: Long,
        mimeType: String,
        dateAdded: Long,
        uri: String,
        albumArtUri: String?,
    )

    @Query("SELECT id FROM tracks WHERE mediaType = :mediaType")
    suspend fun getTrackIdsByType(mediaType: String): List<Long>

    @Query("DELETE FROM tracks WHERE id IN (:trackIds)")
    suspend fun deleteTracksByIds(trackIds: List<Long>)

    @Query("DELETE FROM tracks WHERE mediaType = :mediaType")
    suspend fun clearTracksByType(mediaType: String)

    /**
     * Synchronizes scanned MediaStore rows inside a SINGLE Room transaction:
     * - Inserts brand-new tracks using IGNORE (never REPLACE, to protect FK cascades).
     * - Updates file metadata on existing tracks WITHOUT touching playCount, isFavorite, or lastPlayedPosition.
     * - Removes only tracks no longer present on the device (chunked for SQLite parameter limits).
     */
    @Transaction
    suspend fun syncTracksPreservingUserData(mediaType: String, scannedTracks: List<TrackEntity>) {
        if (scannedTracks.isEmpty()) {
            clearTracksByType(mediaType)
            return
        }

        val insertResults = insertNewTracks(scannedTracks)
        scannedTracks.forEachIndexed { index, track ->
            // Room returns -1L when IGNORE skipped an existing primary key.
            if (insertResults.getOrNull(index) == -1L) {
                updateTrackMetadata(
                    id = track.id,
                    title = track.title,
                    artist = track.artist,
                    album = track.album,
                    folderName = track.folderName,
                    folderPath = track.folderPath,
                    duration = track.duration,
                    size = track.size,
                    mimeType = track.mimeType,
                    dateAdded = track.dateAdded,
                    uri = track.uri,
                    albumArtUri = track.albumArtUri,
                )
            }
        }

        val scannedIds = scannedTracks.mapTo(HashSet(scannedTracks.size)) { it.id }
        val existingIds = getTrackIdsByType(mediaType)
        val removedIds = existingIds.filter { it !in scannedIds }
        // Chunk deletions to stay safely under SQLite's 999 bound-variable limit on API 24-28.
        removedIds.chunked(SQLITE_MAX_BIND_PARAMS).forEach { chunk ->
            deleteTracksByIds(chunk)
        }
    }

    private companion object {
        const val SQLITE_MAX_BIND_PARAMS = 900
    }
}

/**
 * Reactive Room DAO for local user playlists and Many-to-Many track memberships.
 */
@Dao
interface PlaylistDao {
    @Transaction
    @Query("SELECT * FROM playlists ORDER BY createdAtMs DESC")
    fun observePlaylistsWithTracks(): Flow<List<PlaylistWithTracks>>

    @Transaction
    @Query("SELECT * FROM playlists WHERE id = :playlistId LIMIT 1")
    fun observePlaylistWithTracks(playlistId: Long): Flow<PlaylistWithTracks?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPlaylist(playlist: PlaylistEntity): Long

    @Query("UPDATE playlists SET name = :name WHERE id = :playlistId")
    suspend fun renamePlaylist(playlistId: Long, name: String)

    @Query("DELETE FROM playlists WHERE id = :playlistId")
    suspend fun deletePlaylistById(playlistId: Long)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addTrackToPlaylist(crossRef: PlaylistTrackCrossRef)

    @Query("DELETE FROM playlist_track_cross_ref WHERE playlistId = :playlistId AND trackId = :trackId")
    suspend fun removeTrackFromPlaylist(playlistId: Long, trackId: Long)
}
