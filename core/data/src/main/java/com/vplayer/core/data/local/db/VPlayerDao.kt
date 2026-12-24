package com.vplayer.core.data.local.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.vplayer.core.data.model.MediaTrackSource
import kotlinx.coroutines.flow.Flow

/**
 * Reactive Room DAO for indexed tracks.
 * All reads return Flow for automatic UI updates; all writes are suspend / transactional.
 */
@Dao
interface TrackDao {

    // -------------------------------------------------------------------------
    // Sorted track lists (excluding hidden tracks and honoring user filters)
    // -------------------------------------------------------------------------

    @Query(
        """
        SELECT * FROM tracks
        WHERE mediaType = :mediaType
          AND isHidden = 0
          AND isTrashed = 0
          AND (:includeShort = 1 OR mediaType != 'AUDIO' OR duration >= 15000)
          AND (:includeSystemHidden = 1 OR source != 'SAF_HIDDEN')
        ORDER BY title COLLATE NOCASE ASC
        """,
    )
    fun observeTracksByNameAsc(
        mediaType: String,
        includeShort: Boolean = false,
        includeSystemHidden: Boolean = false,
    ): Flow<List<TrackEntity>>

    @Query(
        """
        SELECT * FROM tracks
        WHERE mediaType = :mediaType
          AND isHidden = 0
          AND isTrashed = 0
          AND (:includeShort = 1 OR mediaType != 'AUDIO' OR duration >= 15000)
          AND (:includeSystemHidden = 1 OR source != 'SAF_HIDDEN')
        ORDER BY title COLLATE NOCASE DESC
        """,
    )
    fun observeTracksByNameDesc(
        mediaType: String,
        includeShort: Boolean = false,
        includeSystemHidden: Boolean = false,
    ): Flow<List<TrackEntity>>

    @Query(
        """
        SELECT * FROM tracks
        WHERE mediaType = :mediaType
          AND isHidden = 0
          AND isTrashed = 0
          AND (:includeShort = 1 OR mediaType != 'AUDIO' OR duration >= 15000)
          AND (:includeSystemHidden = 1 OR source != 'SAF_HIDDEN')
        ORDER BY dateAdded ASC, title COLLATE NOCASE ASC
        """,
    )
    fun observeTracksByDateAsc(
        mediaType: String,
        includeShort: Boolean = false,
        includeSystemHidden: Boolean = false,
    ): Flow<List<TrackEntity>>

    @Query(
        """
        SELECT * FROM tracks
        WHERE mediaType = :mediaType
          AND isHidden = 0
          AND isTrashed = 0
          AND (:includeShort = 1 OR mediaType != 'AUDIO' OR duration >= 15000)
          AND (:includeSystemHidden = 1 OR source != 'SAF_HIDDEN')
        ORDER BY dateAdded DESC, title COLLATE NOCASE ASC
        """,
    )
    fun observeTracksByDateDesc(
        mediaType: String,
        includeShort: Boolean = false,
        includeSystemHidden: Boolean = false,
    ): Flow<List<TrackEntity>>

    @Query(
        """
        SELECT * FROM tracks
        WHERE mediaType = :mediaType
          AND isHidden = 0
          AND isTrashed = 0
          AND (:includeShort = 1 OR mediaType != 'AUDIO' OR duration >= 15000)
          AND (:includeSystemHidden = 1 OR source != 'SAF_HIDDEN')
        ORDER BY duration ASC, title COLLATE NOCASE ASC
        """,
    )
    fun observeTracksByDurationAsc(
        mediaType: String,
        includeShort: Boolean = false,
        includeSystemHidden: Boolean = false,
    ): Flow<List<TrackEntity>>

    @Query(
        """
        SELECT * FROM tracks
        WHERE mediaType = :mediaType
          AND isHidden = 0
          AND isTrashed = 0
          AND (:includeShort = 1 OR mediaType != 'AUDIO' OR duration >= 15000)
          AND (:includeSystemHidden = 1 OR source != 'SAF_HIDDEN')
        ORDER BY duration DESC, title COLLATE NOCASE ASC
        """,
    )
    fun observeTracksByDurationDesc(
        mediaType: String,
        includeShort: Boolean = false,
        includeSystemHidden: Boolean = false,
    ): Flow<List<TrackEntity>>

    @Query(
        """
        SELECT * FROM tracks
        WHERE mediaType = :mediaType
          AND isHidden = 0
          AND isTrashed = 0
          AND (:includeShort = 1 OR mediaType != 'AUDIO' OR duration >= 15000)
          AND (:includeSystemHidden = 1 OR source != 'SAF_HIDDEN')
        ORDER BY size ASC, title COLLATE NOCASE ASC
        """,
    )
    fun observeTracksBySizeAsc(
        mediaType: String,
        includeShort: Boolean = false,
        includeSystemHidden: Boolean = false,
    ): Flow<List<TrackEntity>>

    @Query(
        """
        SELECT * FROM tracks
        WHERE mediaType = :mediaType
          AND isHidden = 0
          AND isTrashed = 0
          AND (:includeShort = 1 OR mediaType != 'AUDIO' OR duration >= 15000)
          AND (:includeSystemHidden = 1 OR source != 'SAF_HIDDEN')
        ORDER BY size DESC, title COLLATE NOCASE ASC
        """,
    )
    fun observeTracksBySizeDesc(
        mediaType: String,
        includeShort: Boolean = false,
        includeSystemHidden: Boolean = false,
    ): Flow<List<TrackEntity>>

    // -------------------------------------------------------------------------
    // Folder grouping & filtered collections
    // -------------------------------------------------------------------------

    @Query(
        """
        SELECT folderName, folderPath, COUNT(*) AS trackCount, COALESCE(SUM(duration), 0) AS totalDuration
        FROM tracks
        WHERE mediaType = :mediaType
          AND isHidden = 0
          AND isTrashed = 0
          AND (:includeShort = 1 OR mediaType != 'AUDIO' OR duration >= 15000)
          AND (:includeSystemHidden = 1 OR source != 'SAF_HIDDEN')
        GROUP BY folderPath, folderName
        ORDER BY folderName COLLATE NOCASE ASC
        """,
    )
    fun observeFolderSummaries(
        mediaType: String,
        includeShort: Boolean = false,
        includeSystemHidden: Boolean = false,
    ): Flow<List<TrackFolderSummary>>

    @Query(
        """
        SELECT * FROM tracks
        WHERE mediaType = :mediaType
          AND folderPath = :folderPath
          AND isHidden = 0
          AND isTrashed = 0
          AND (:includeShort = 1 OR mediaType != 'AUDIO' OR duration >= 15000)
          AND (:includeSystemHidden = 1 OR source != 'SAF_HIDDEN')
        ORDER BY title COLLATE NOCASE ASC
        """,
    )
    fun observeTracksByFolder(
        mediaType: String,
        folderPath: String,
        includeShort: Boolean = false,
        includeSystemHidden: Boolean = false,
    ): Flow<List<TrackEntity>>

    @Query(
        """
        SELECT * FROM tracks
        WHERE mediaType = :mediaType
          AND isFavorite = 1
          AND isHidden = 0
          AND isTrashed = 0
          AND (:includeShort = 1 OR mediaType != 'AUDIO' OR duration >= 15000)
          AND (:includeSystemHidden = 1 OR source != 'SAF_HIDDEN')
        ORDER BY title COLLATE NOCASE ASC
        """,
    )
    fun observeFavoriteTracks(
        mediaType: String,
        includeShort: Boolean = false,
        includeSystemHidden: Boolean = false,
    ): Flow<List<TrackEntity>>

    @Query(
        """
        SELECT * FROM tracks
        WHERE mediaType = :mediaType
          AND playCount > 0
          AND isHidden = 0
          AND isTrashed = 0
          AND (:includeShort = 1 OR mediaType != 'AUDIO' OR duration >= 15000)
          AND (:includeSystemHidden = 1 OR source != 'SAF_HIDDEN')
        ORDER BY playCount DESC, title COLLATE NOCASE ASC
        LIMIT :limit
        """,
    )
    fun observeMostPlayedTracks(
        mediaType: String,
        limit: Int = 50,
        includeShort: Boolean = false,
        includeSystemHidden: Boolean = false,
    ): Flow<List<TrackEntity>>

    @Query(
        """
        SELECT * FROM tracks
        WHERE mediaType = :mediaType
          AND isHidden = 0
          AND isTrashed = 0
          AND (:includeShort = 1 OR mediaType != 'AUDIO' OR duration >= 15000)
          AND (:includeSystemHidden = 1 OR source != 'SAF_HIDDEN')
        ORDER BY dateAdded DESC, title COLLATE NOCASE ASC
        LIMIT :limit
        """,
    )
    fun observeRecentlyAddedTracks(
        mediaType: String,
        limit: Int = 50,
        includeShort: Boolean = false,
        includeSystemHidden: Boolean = false,
    ): Flow<List<TrackEntity>>

    // -------------------------------------------------------------------------
    // User-hidden tracks management
    // -------------------------------------------------------------------------

    @Query(
        """
        SELECT * FROM tracks
        WHERE mediaType = :mediaType AND isHidden = 1 AND isTrashed = 0
        ORDER BY title COLLATE NOCASE ASC
        """,
    )
    fun observeHiddenTracks(mediaType: String): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks WHERE id = :trackId LIMIT 1")
    suspend fun getTrackById(trackId: Long): TrackEntity?

    @Query("SELECT * FROM tracks WHERE id IN (:trackIds) AND isTrashed = 0 AND isHidden = 0")
    suspend fun getTracksByIds(trackIds: List<Long>): List<TrackEntity>

    @Query("UPDATE tracks SET isHidden = :isHidden WHERE id = :trackId")
    suspend fun setHidden(trackId: Long, isHidden: Boolean)

    @Query("UPDATE tracks SET fileName = :fileName WHERE id = :trackId")
    suspend fun updateTrackFileName(trackId: Long, fileName: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertHiddenTrackKey(entry: HiddenTrackKeyEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertHiddenTrackKeys(entries: List<HiddenTrackKeyEntity>)

    @Query("SELECT * FROM hidden_track_keys")
    suspend fun getAllHiddenTrackKeys(): List<HiddenTrackKeyEntity>

    @Query("DELETE FROM hidden_track_keys WHERE stableKey IN (:stableKeys)")
    suspend fun deleteHiddenTrackKeys(stableKeys: List<String>)

    @Transaction
    suspend fun setHiddenPersistent(trackId: Long, isHidden: Boolean) {
        val track = getTrackById(trackId)
        setHidden(trackId, isHidden)
        if (track != null) {
            if (isHidden) {
                upsertHiddenTrackKey(HiddenTrackKey.fromTrack(track))
            } else {
                val keysToRemove = HiddenTrackKey.candidateKeysForTrack(track).toMutableSet()
                val existingMatches = getAllHiddenTrackKeys()
                    .filter { HiddenTrackKey.matches(track, setOf(it.stableKey)) }
                    .map { it.stableKey }
                keysToRemove.addAll(existingMatches)
                if (keysToRemove.isNotEmpty()) {
                    deleteHiddenTrackKeys(keysToRemove.toList())
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Recently Deleted (Trash) management — preserves favorites, playlists & counts
    // -------------------------------------------------------------------------

    @Query(
        """
        SELECT * FROM tracks
        WHERE mediaType = :mediaType AND isTrashed = 1
        ORDER BY trashedAtMs DESC, title COLLATE NOCASE ASC
        """,
    )
    fun observeTrashedTracks(mediaType: String): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks WHERE mediaType = :mediaType AND isTrashed = 1")
    suspend fun getTrashedTracksByType(mediaType: String): List<TrackEntity>

    @Query(
        """
        UPDATE tracks
        SET isTrashed = :isTrashed,
            trashedAtMs = :trashedAtMs,
            trashExpiresAtMs = :trashExpiresAtMs
        WHERE id = :trackId
        """,
    )
    suspend fun setTrashed(
        trackId: Long,
        isTrashed: Boolean,
        trashedAtMs: Long?,
        trashExpiresAtMs: Long?,
    )

    @Query("UPDATE tracks SET trashExpiresAtMs = :trashExpiresAtMs WHERE id = :trackId")
    suspend fun updateTrashExpiresAt(trackId: Long, trashExpiresAtMs: Long?)

    @Query(
        """
        UPDATE tracks
        SET isTrashed = 1,
            trashedAtMs = COALESCE(trashedAtMs, :defaultTrashedAtMs),
            trashExpiresAtMs = COALESCE(:trashExpiresAtMs, trashExpiresAtMs)
        WHERE id = :trackId
        """,
    )
    suspend fun markExistingTrashedPreservingUserData(
        trackId: Long,
        defaultTrashedAtMs: Long,
        trashExpiresAtMs: Long?,
    )

    /**
     * Reconciles MediaStore-trashed audio items into Room:
     * - Inserts missing trashed tracks (with hidden key matching) so externally trashed or
     *   pre-existing trashed items immediately appear in Recently Deleted.
     * - Marks existing tracks as trashed while preserving all user metadata (favorites, playlists,
     *   playCount, lastPlayedPosition, hidden status, and original title/fileName).
     */
    @Transaction
    suspend fun reconcileTrashedTracks(
        trashedTracks: List<TrackEntity>,
        defaultNowMs: Long = System.currentTimeMillis(),
    ) {
        if (trashedTracks.isEmpty()) return
        val hiddenKeys = HiddenTrackKey.normalizedKeySet(getAllHiddenTrackKeys())
        val upgradedKeys = mutableListOf<HiddenTrackKeyEntity>()
        val prepared = trashedTracks.map { track ->
            val hiddenMatched = track.isHidden || HiddenTrackKey.matches(track, hiddenKeys)
            if (hiddenMatched && track.fileName.isNotBlank()) {
                upgradedKeys.add(HiddenTrackKey.fromTrack(track))
            }
            track.copy(
                isHidden = hiddenMatched,
                isTrashed = true,
                trashedAtMs = track.trashedAtMs ?: defaultNowMs,
            )
        }
        val insertResults = insertNewTracks(prepared)
        prepared.forEachIndexed { index, track ->
            if (insertResults.getOrNull(index) == -1L) {
                markExistingTrashedPreservingUserData(
                    trackId = track.id,
                    defaultTrashedAtMs = track.trashedAtMs ?: defaultNowMs,
                    trashExpiresAtMs = track.trashExpiresAtMs,
                )
            }
        }
        if (upgradedKeys.isNotEmpty()) {
            upsertHiddenTrackKeys(upgradedKeys)
        }
    }

    /**
     * Ensures [track] is marked trashed even if a concurrent MediaStore sync removed the row right
     * before the system Trash result returned.
     */
    @Transaction
    suspend fun upsertTrackAsTrashed(track: TrackEntity) {
        val inserted = insertNewTracks(listOf(track))
        if (inserted.firstOrNull() == -1L) {
            setTrashed(
                trackId = track.id,
                isTrashed = true,
                trashedAtMs = track.trashedAtMs,
                trashExpiresAtMs = track.trashExpiresAtMs,
            )
        }
    }

    @Query("DELETE FROM tracks WHERE id = :trackId")
    suspend fun deleteTrackById(trackId: Long)

    // -------------------------------------------------------------------------
    // Instant parameterized search across title, artist, and folderName
    // -------------------------------------------------------------------------

    @Query(
        """
        SELECT * FROM tracks
        WHERE mediaType = :mediaType
          AND isHidden = 0
          AND isTrashed = 0
          AND (:includeShort = 1 OR mediaType != 'AUDIO' OR duration >= 15000)
          AND (:includeSystemHidden = 1 OR source != 'SAF_HIDDEN')
          AND (
            title LIKE '%' || :escapedQuery || '%' ESCAPE '\'
            OR artist LIKE '%' || :escapedQuery || '%' ESCAPE '\'
            OR folderName LIKE '%' || :escapedQuery || '%' ESCAPE '\'
          )
        ORDER BY title COLLATE NOCASE ASC
        """,
    )
    fun searchTracks(
        escapedQuery: String,
        mediaType: String,
        includeShort: Boolean = false,
        includeSystemHidden: Boolean = false,
    ): Flow<List<TrackEntity>>

    // -------------------------------------------------------------------------
    // Fast single-column playback & favorite updates
    // -------------------------------------------------------------------------

    @Query("SELECT lastPlayedPosition FROM tracks WHERE id = :trackId LIMIT 1")
    suspend fun getLastPlayedPosition(trackId: Long): Long?

    @Query("UPDATE tracks SET lastPlayedPosition = :positionMs WHERE id = :trackId")
    suspend fun updateLastPlayedPosition(trackId: Long, positionMs: Long)

    @Query("UPDATE tracks SET playCount = playCount + 1 WHERE id = :trackId")
    suspend fun incrementPlayCount(trackId: Long)

    @Query("UPDATE tracks SET playCount = playCount + 1, lastPlayedAtMs = :playedAtMs WHERE id = :trackId")
    suspend fun recordTrackPlayed(trackId: Long, playedAtMs: Long)

    @Query("UPDATE tracks SET skipCount = skipCount + 1 WHERE id = :trackId")
    suspend fun incrementSkipCount(trackId: Long)

    @Query("SELECT id, lastPlayedAtMs, skipCount FROM tracks WHERE id IN (:trackIds)")
    suspend fun getTrackShuffleStatsByIds(trackIds: List<Long>): List<com.vplayer.core.data.model.TrackShuffleStats>

    @Transaction
    suspend fun recordPlaybackProgress(trackId: Long, positionMs: Long, incrementPlayCount: Boolean) {
        updateLastPlayedPosition(trackId, positionMs.coerceAtLeast(0L))
        if (incrementPlayCount) {
            incrementPlayCount(trackId)
        }
    }

    @Query("UPDATE tracks SET isFavorite = :isFavorite WHERE id = :trackId")
    suspend fun setFavorite(trackId: Long, isFavorite: Boolean)

    @Query("UPDATE tracks SET isFavorite = :isFavorite WHERE id IN (:trackIds)")
    suspend fun setFavorites(trackIds: List<Long>, isFavorite: Boolean)

    @Query("SELECT isFavorite FROM tracks WHERE id = :trackId")
    fun observeIsFavorite(trackId: Long): Flow<Boolean?>

    // -------------------------------------------------------------------------
    // Atomic metadata-preserving MediaStore / SAF synchronization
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
            dateModified = :dateModified,
            uri = :uri,
            albumArtUri = :albumArtUri,
            fileName = CASE WHEN :fileName != '' THEN :fileName ELSE fileName END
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
        dateModified: Long = 0L,
        fileName: String = "",
    )

    @Query("SELECT id FROM tracks WHERE mediaType = :mediaType AND source = :source AND isTrashed = 0")
    suspend fun getTrackIdsByTypeAndSource(mediaType: String, source: String): List<Long>

    @Query("SELECT * FROM tracks WHERE mediaType = :mediaType AND source = :source")
    suspend fun getTracksByTypeAndSource(mediaType: String, source: String): List<TrackEntity>

    @Query("SELECT * FROM tracks WHERE mediaType = :mediaType")
    suspend fun getTracksByType(mediaType: String): List<TrackEntity>

    @Query("DELETE FROM tracks WHERE id IN (:trackIds)")
    suspend fun deleteTracksByIds(trackIds: List<Long>)

    @Query("DELETE FROM tracks WHERE mediaType = :mediaType AND source = :source AND isTrashed = 0")
    suspend fun clearTracksByTypeAndSource(mediaType: String, source: String)

    /**
     * Synchronizes scanned tracks for a single [source] inside a SINGLE Room transaction:
     * - Inserts brand-new tracks using IGNORE (never REPLACE, to protect FK cascades).
     * - Updates file metadata on existing tracks WITHOUT touching playCount, isFavorite,
     *   lastPlayedPosition, isHidden, or source.
     * - Removes only tracks of the SAME [source] no longer present (chunked for SQLite parameter limits).
     */
    @Transaction
    suspend fun syncTracksPreservingUserData(
        mediaType: String,
        scannedTracks: List<TrackEntity>,
        source: String = MediaTrackSource.MEDIASTORE.name,
    ) {
        if (scannedTracks.isEmpty()) {
            clearTracksByTypeAndSource(mediaType, source)
            return
        }

        val hiddenKeys = HiddenTrackKey.normalizedKeySet(getAllHiddenTrackKeys())
        val upgradedKeys = mutableListOf<HiddenTrackKeyEntity>()
        val preparedTracks = scannedTracks.map { track ->
            if (track.isHidden || HiddenTrackKey.matches(track, hiddenKeys)) {
                if (track.fileName.isNotBlank()) {
                    upgradedKeys.add(HiddenTrackKey.fromTrack(track))
                }
                track.copy(isHidden = true)
            } else {
                track
            }
        }

        val insertResults = insertNewTracks(preparedTracks)
        preparedTracks.forEachIndexed { index, track ->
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
                    dateModified = track.dateModified,
                    fileName = track.fileName,
                )
                if (track.isHidden) {
                    setHidden(track.id, true)
                }
            }
        }
        if (upgradedKeys.isNotEmpty()) {
            upsertHiddenTrackKeys(upgradedKeys)
        }

        val scannedIds = preparedTracks.mapTo(HashSet(preparedTracks.size)) { it.id }
        val existingIds = getTrackIdsByTypeAndSource(mediaType, source)
        val removedIds = existingIds.filter { it !in scannedIds }
        // Chunk deletions to stay safely under SQLite's 999 bound-variable limit on API 24-28.
        removedIds.chunked(SQLITE_MAX_BIND_PARAMS).forEach { chunk ->
            deleteTracksByIds(chunk)
        }
    }

    /**
     * Applies an incremental sync plan inside a single Room transaction:
     * inserts only new tracks, updates metadata only for changed tracks (preserving all user data
     * and re-applying hidden state via [hidden_track_keys] even if MediaStore assigned a new `_ID`),
     * and deletes only removed tracks. Unchanged rows are never written.
     */
    @Transaction
    suspend fun applyIncrementalSync(
        newTracks: List<TrackEntity>,
        updatedTracks: List<TrackEntity>,
        deletedIds: List<Long>,
    ) {
        val hiddenKeys = HiddenTrackKey.normalizedKeySet(getAllHiddenTrackKeys())
        val upgradedKeys = mutableListOf<HiddenTrackKeyEntity>()

        fun reconcileHidden(track: TrackEntity): TrackEntity {
            return if (track.isHidden || HiddenTrackKey.matches(track, hiddenKeys)) {
                if (track.fileName.isNotBlank()) {
                    upgradedKeys.add(HiddenTrackKey.fromTrack(track))
                }
                track.copy(isHidden = true)
            } else {
                track
            }
        }

        if (newTracks.isNotEmpty()) {
            val preparedNew = newTracks.map(::reconcileHidden)
            val insertResults = insertNewTracks(preparedNew)
            preparedNew.forEachIndexed { index, track ->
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
                        dateModified = track.dateModified,
                        fileName = track.fileName,
                    )
                    if (track.isHidden) {
                        setHidden(track.id, true)
                    }
                }
            }
        }
        for (rawTrack in updatedTracks) {
            val track = reconcileHidden(rawTrack)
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
                dateModified = track.dateModified,
                fileName = track.fileName,
            )
            if (track.isHidden) {
                setHidden(track.id, true)
            }
        }
        if (upgradedKeys.isNotEmpty()) {
            upsertHiddenTrackKeys(upgradedKeys)
        }
        if (deletedIds.isNotEmpty()) {
            deletedIds.chunked(SQLITE_MAX_BIND_PARAMS).forEach { chunk ->
                deleteTracksByIds(chunk)
            }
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

    @Query(
        """
        SELECT t.* FROM tracks t
        INNER JOIN playlist_track_cross_ref ref ON t.id = ref.trackId
        WHERE ref.playlistId = :playlistId
          AND t.isTrashed = 0
          AND t.isHidden = 0
        ORDER BY ref.position ASC, t.title COLLATE NOCASE ASC
        """,
    )
    fun observeTracksInPlaylist(playlistId: Long): Flow<List<TrackEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPlaylist(playlist: PlaylistEntity): Long

    @Query("UPDATE playlists SET name = :name WHERE id = :playlistId")
    suspend fun renamePlaylist(playlistId: Long, name: String)

    @Query("DELETE FROM playlists WHERE id = :playlistId")
    suspend fun deletePlaylistById(playlistId: Long)

    @Query("DELETE FROM playlists WHERE id IN (:playlistIds)")
    suspend fun deletePlaylistsByIds(playlistIds: List<Long>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addTrackToPlaylist(crossRef: PlaylistTrackCrossRef)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addTracksToPlaylist(crossRefs: List<PlaylistTrackCrossRef>)

    @Query("DELETE FROM playlist_track_cross_ref WHERE playlistId = :playlistId AND trackId = :trackId")
    suspend fun removeTrackFromPlaylist(playlistId: Long, trackId: Long)
}

/**
 * Room DAO for per-track saved lyrics (synced LRC or plain UTF-8 text).
 */
@Dao
interface TrackLyricsDao {
    @Query("SELECT content FROM track_lyrics WHERE trackId = :trackId LIMIT 1")
    suspend fun getLyrics(trackId: Long): String?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertLyrics(entity: TrackLyricsEntity)

    @Query("DELETE FROM track_lyrics WHERE trackId = :trackId")
    suspend fun deleteLyrics(trackId: Long)
}
