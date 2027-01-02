package com.vplayer.core.data.local.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.vplayer.core.data.model.MediaTrackSource
import com.vplayer.core.data.model.MediaType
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

    @Query("SELECT id FROM tracks WHERE isHidden = 1")
    suspend fun getAllHiddenTrackIds(): List<Long>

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
                    .filter { HiddenTrackKey.entryMatchesTrack(it, track) }
                    .map { it.stableKey }
                keysToRemove.addAll(existingMatches)
                if (keysToRemove.isNotEmpty()) {
                    deleteHiddenTrackKeys(keysToRemove.toList())
                }
            }
        }
    }

    @Query(
        """
        UPDATE tracks
        SET title = :newTitle,
            fileName = :newFileName,
            size = :newSizeBytes,
            dateModified = :newDateModifiedSec,
            uri = :newUri,
            albumArtUri = :newAlbumArtUri
        WHERE id = :trackId
        """,
    )
    suspend fun updateTrackFileIdentity(
        trackId: Long,
        newTitle: String,
        newFileName: String,
        newSizeBytes: Long,
        newDateModifiedSec: Long,
        newUri: String,
        newAlbumArtUri: String?,
    )

    @Query("UPDATE track_stats SET fingerprint = :fingerprint WHERE trackId = :trackId")
    suspend fun updateStatsFingerprintByTrackId(trackId: Long, fingerprint: String)

    @Query("UPDATE bookmarks SET fingerprint = :fingerprint WHERE trackId = :trackId")
    suspend fun updateBookmarksFingerprintByTrackId(trackId: Long, fingerprint: String)

    @Query("SELECT * FROM track_overrides WHERE trackId = :trackId LIMIT 1")
    suspend fun getTrackOverrideByTrackId(trackId: Long): TrackOverrideEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTrackOverrideInternal(entry: TrackOverrideEntity)

    @Query("DELETE FROM track_overrides WHERE trackId = :trackId")
    suspend fun deleteTrackOverrideByTrackId(trackId: Long)

    @Query("SELECT * FROM track_stats WHERE trackId = :trackId LIMIT 1")
    suspend fun getTrackStatsByTrackIdInternal(trackId: Long): TrackStatsEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTrackStatsInternal(entry: TrackStatsEntity)

    @Query("DELETE FROM track_stats WHERE trackId = :trackId")
    suspend fun deleteTrackStatsByTrackIdInternal(trackId: Long)

    @Query("SELECT * FROM bookmarks WHERE trackId = :trackId")
    suspend fun getBookmarksByTrackIdInternal(trackId: Long): List<BookmarkEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertBookmarkInternal(bookmark: BookmarkEntity): Long

    @Query("DELETE FROM bookmarks WHERE trackId = :trackId")
    suspend fun deleteBookmarksByTrackIdInternal(trackId: Long)

    @Query("SELECT * FROM track_lyrics WHERE trackId = :trackId LIMIT 1")
    suspend fun getTrackLyricsByTrackIdInternal(trackId: Long): TrackLyricsEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTrackLyricsInternal(entry: TrackLyricsEntity)

    @Query("SELECT * FROM playlist_track_cross_ref WHERE trackId = :trackId")
    suspend fun getPlaylistRefsByTrackIdInternal(trackId: Long): List<PlaylistTrackCrossRef>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertPlaylistRefsInternal(refs: List<PlaylistTrackCrossRef>)

    /**
     * Atomically updates track file identity and re-computes `fingerprint` across `track_stats`,
     * `track_overrides`, and `bookmarks`, strictly preserving play counts, custom covers, edge softness,
     * bookmarks, lyrics, favorites, playback position, and playlist memberships.
     *
     * When MediaStore assigns a new `_ID` after renaming (`newTrackId > 0L && newTrackId != trackId`),
     * migrates EVERY related row to `newTrackId` before removing the old `tracks` row so zero user
     * data is lost to foreign-key cascades or orphaned rows.
     */
    @Transaction
    suspend fun applyTrackFileRenameAndMetadataUpdate(
        trackId: Long,
        newTitle: String,
        newFileName: String,
        newSizeBytes: Long,
        newDateModifiedSec: Long,
        newUri: String,
        newAlbumArtUri: String?,
        fontKey: String?,
        durationFallbackMs: Long = 0L,
        newTrackId: Long = trackId,
        clearCoverOverride: Boolean = false,
        edgeSoftnessOverride: Float? = null,
        donorTrackIds: List<Long> = emptyList(),
        clearCustomTitle: Boolean = true,
    ): String {
        val targetId = if (newTrackId > 0L) newTrackId else trackId
        val existingTrack = getTrackById(trackId)
        val existingTargetTrackInitial = if (targetId != trackId) getTrackById(targetId) else existingTrack
        val durationMs = existingTrack?.duration
            ?: existingTargetTrackInitial?.duration
            ?: durationFallbackMs
        val newFingerprint = TrackFingerprint.build(
            sizeBytes = newSizeBytes,
            durationMs = durationMs,
            fileName = newFileName,
            fallbackTitle = newTitle,
        )

        val normalizedFontKey = fontKey?.trim()?.takeIf { it.isNotEmpty() }

        if (targetId != trackId && existingTrack != null) {
            val oldStats = getTrackStatsByTrackIdInternal(trackId)
            val targetStats = getTrackStatsByTrackIdInternal(targetId)
            val oldOverride = getTrackOverrideByTrackId(trackId)
            val targetOverride = getTrackOverrideByTrackId(targetId)
            val oldLyrics = getTrackLyricsByTrackIdInternal(trackId)
            val oldBookmarks = getBookmarksByTrackIdInternal(trackId)
            val oldPlaylistRefs = getPlaylistRefsByTrackIdInternal(trackId)
            val existingTargetTrack = existingTargetTrackInitial

            val donorTracksForDate = donorTrackIds
                .filter { it > 0L && it != trackId && it != targetId }
                .distinct()
                .mapNotNull { getTrackById(it) }
            val preservedDateAdded = (
                listOfNotNull(existingTrack.dateAdded, existingTargetTrack?.dateAdded) +
                    donorTracksForDate.map { it.dateAdded }
                )
                .filter { it > 0L }
                .minOrNull() ?: existingTrack.dateAdded

            val migratedTrack = existingTrack.copy(
                id = targetId,
                title = newTitle,
                fileName = newFileName,
                size = newSizeBytes,
                dateAdded = preservedDateAdded,
                dateModified = newDateModifiedSec,
                uri = newUri,
                albumArtUri = newAlbumArtUri,
                playCount = maxOf(existingTrack.playCount, existingTargetTrack?.playCount ?: 0),
                isFavorite = existingTrack.isFavorite || (existingTargetTrack?.isFavorite == true),
                lastPlayedPosition = existingTrack.lastPlayedPosition.takeIf { it > 0L }
                    ?: existingTargetTrack?.lastPlayedPosition
                    ?: 0L,
                lastPlayedAtMs = maxOf(existingTrack.lastPlayedAtMs, existingTargetTrack?.lastPlayedAtMs ?: 0L),
                skipCount = maxOf(existingTrack.skipCount, existingTargetTrack?.skipCount ?: 0),
                isHidden = existingTrack.isHidden || (existingTargetTrack?.isHidden == true),
            )
            // Insert/update target row BEFORE deleting old row so FK cascades never lose playlists/lyrics.
            val inserted = insertNewTracks(listOf(migratedTrack))
            if (inserted.firstOrNull() == -1L) {
                updateTrackMetadata(
                    id = targetId,
                    title = migratedTrack.title,
                    artist = migratedTrack.artist,
                    album = migratedTrack.album,
                    folderName = migratedTrack.folderName,
                    folderPath = migratedTrack.folderPath,
                    duration = migratedTrack.duration,
                    size = migratedTrack.size,
                    mimeType = migratedTrack.mimeType,
                    dateAdded = migratedTrack.dateAdded,
                    uri = migratedTrack.uri,
                    albumArtUri = migratedTrack.albumArtUri,
                    dateModified = migratedTrack.dateModified,
                    fileName = migratedTrack.fileName,
                )
                if (preservedDateAdded > 0L) {
                    updateTrackDateAddedIfEarlier(targetId, preservedDateAdded)
                }
                if (migratedTrack.lastPlayedPosition > 0L) {
                    updateLastPlayedPosition(targetId, migratedTrack.lastPlayedPosition)
                }
                if (migratedTrack.isFavorite) {
                    setFavorite(targetId, true)
                }
                if (migratedTrack.isHidden) {
                    setHidden(targetId, true)
                }
                if (migratedTrack.playCount > (existingTargetTrack?.playCount ?: 0) ||
                    migratedTrack.lastPlayedAtMs > (existingTargetTrack?.lastPlayedAtMs ?: 0L) ||
                    migratedTrack.skipCount > (existingTargetTrack?.skipCount ?: 0)
                ) {
                    updateMergedPlaybackStats(
                        trackId = targetId,
                        playCount = migratedTrack.playCount,
                        lastPlayedAtMs = migratedTrack.lastPlayedAtMs,
                        skipCount = migratedTrack.skipCount,
                    )
                }
            }

            if (oldPlaylistRefs.isNotEmpty()) {
                insertPlaylistRefsInternal(
                    oldPlaylistRefs.map { it.copy(trackId = targetId) },
                )
            }
            if (oldLyrics != null) {
                upsertTrackLyricsInternal(oldLyrics.copy(trackId = targetId))
            }

            if (oldStats != null || targetStats != null) {
                val mergedHasLyrics = (oldStats?.hasLyrics == true) || (targetStats?.hasLyrics == true)
                val mergedDismissed = ((oldStats?.lyricsDismissed == true) || (targetStats?.lyricsDismissed == true)) && !mergedHasLyrics
                upsertTrackStatsInternal(
                    TrackStatsEntity(
                        trackId = targetId,
                        fingerprint = newFingerprint,
                        manualPlayCount = (oldStats?.manualPlayCount ?: 0) + (targetStats?.manualPlayCount ?: 0),
                        lastManualPlayedAt = maxOf(oldStats?.lastManualPlayedAt ?: 0L, targetStats?.lastManualPlayedAt ?: 0L),
                        hasLyrics = mergedHasLyrics,
                        lyricsScannedDateModified = maxOf(
                            oldStats?.lyricsScannedDateModified ?: -1L,
                            targetStats?.lyricsScannedDateModified ?: -1L,
                        ),
                        lyricsDismissed = mergedDismissed,
                    ),
                )
                deleteTrackStatsByTrackIdInternal(trackId)
            }

            val preservedCoverPath = if (clearCoverOverride) {
                null
            } else {
                oldOverride?.coverPath?.takeIf { it.isNotBlank() }
                    ?: targetOverride?.coverPath?.takeIf { it.isNotBlank() }
            }
            val preservedEdgeSoftness = when {
                clearCoverOverride -> edgeSoftnessOverride?.coerceIn(0f, 1f)
                edgeSoftnessOverride != null -> edgeSoftnessOverride.coerceIn(0f, 1f)
                else -> oldOverride?.edgeSoftness ?: targetOverride?.edgeSoftness
            }
            val mergedFontKey = normalizedFontKey ?: oldOverride?.fontKey ?: targetOverride?.fontKey
            val preservedCustomTitle = if (clearCustomTitle) {
                null
            } else {
                oldOverride?.customTitle ?: targetOverride?.customTitle
            }
            if (preservedCustomTitle == null && mergedFontKey == null && preservedCoverPath.isNullOrBlank() && preservedEdgeSoftness == null) {
                deleteTrackOverrideByTrackId(targetId)
            } else {
                upsertTrackOverrideInternal(
                    TrackOverrideEntity(
                        trackId = targetId,
                        fingerprint = newFingerprint,
                        customTitle = preservedCustomTitle,
                        fontKey = mergedFontKey,
                        coverPath = preservedCoverPath,
                        edgeSoftness = preservedEdgeSoftness,
                    ),
                )
            }
            deleteTrackOverrideByTrackId(trackId)

            if (oldBookmarks.isNotEmpty()) {
                for (bm in oldBookmarks) {
                    insertBookmarkInternal(
                        BookmarkEntity(
                            trackId = targetId,
                            fingerprint = newFingerprint,
                            positionMs = bm.positionMs,
                        ),
                    )
                }
                deleteBookmarksByTrackIdInternal(trackId)
            }
            updateBookmarksFingerprintByTrackId(trackId = targetId, fingerprint = newFingerprint)

            if (existingTrack.isHidden) {
                val oldKeys = HiddenTrackKey.candidateKeysForTrack(existingTrack)
                if (oldKeys.isNotEmpty()) {
                    deleteHiddenTrackKeys(oldKeys.toList())
                }
                upsertHiddenTrackKey(HiddenTrackKey.fromTrack(migratedTrack))
            }

            deleteTrackById(trackId)
            mergeDuplicateAudioRowsIntoTarget(
                keeperId = targetId,
                newFingerprint = newFingerprint,
                preserveCoverPath = preservedCoverPath,
                preserveEdgeSoftness = preservedEdgeSoftness,
                preferredFontKey = mergedFontKey,
                explicitDonorTrackIds = donorTrackIds,
                clearCustomTitle = clearCustomTitle,
            )
            return newFingerprint
        }

        val effectiveUpdateId = if (existingTrack != null) trackId else targetId
        updateTrackFileIdentity(
            trackId = effectiveUpdateId,
            newTitle = newTitle,
            newFileName = newFileName,
            newSizeBytes = newSizeBytes,
            newDateModifiedSec = newDateModifiedSec,
            newUri = newUri,
            newAlbumArtUri = newAlbumArtUri,
        )

        updateStatsFingerprintByTrackId(trackId = effectiveUpdateId, fingerprint = newFingerprint)
        updateBookmarksFingerprintByTrackId(trackId = effectiveUpdateId, fingerprint = newFingerprint)

        val existingOverride = getTrackOverrideByTrackId(effectiveUpdateId)
        val preservedCoverPath = if (clearCoverOverride) null else existingOverride?.coverPath
        val preservedEdgeSoftness = when {
            clearCoverOverride -> edgeSoftnessOverride?.coerceIn(0f, 1f)
            edgeSoftnessOverride != null -> edgeSoftnessOverride.coerceIn(0f, 1f)
            else -> existingOverride?.edgeSoftness
        }
        val preservedCustomTitle = if (clearCustomTitle) null else existingOverride?.customTitle
        if (
            preservedCustomTitle == null &&
            normalizedFontKey == null &&
            preservedCoverPath.isNullOrBlank() &&
            preservedEdgeSoftness == null
        ) {
            deleteTrackOverrideByTrackId(effectiveUpdateId)
        } else {
            upsertTrackOverrideInternal(
                TrackOverrideEntity(
                    trackId = effectiveUpdateId,
                    fingerprint = newFingerprint,
                    customTitle = preservedCustomTitle,
                    fontKey = normalizedFontKey,
                    coverPath = preservedCoverPath,
                    edgeSoftness = preservedEdgeSoftness,
                ),
            )
        }

        val hiddenSource = existingTrack ?: existingTargetTrackInitial
        if (hiddenSource != null && hiddenSource.isHidden) {
            val oldKeys = HiddenTrackKey.candidateKeysForTrack(hiddenSource)
            if (oldKeys.isNotEmpty()) {
                deleteHiddenTrackKeys(oldKeys.toList())
            }
            val updatedHiddenTrack = hiddenSource.copy(
                id = effectiveUpdateId,
                title = newTitle,
                fileName = newFileName,
                size = newSizeBytes,
                dateModified = newDateModifiedSec,
                uri = newUri,
            )
            upsertHiddenTrackKey(HiddenTrackKey.fromTrack(updatedHiddenTrack))
        }

        val allExplicitDonors = (donorTrackIds + trackId).filter { it > 0L && it != effectiveUpdateId }.distinct()
        mergeDuplicateAudioRowsIntoTarget(
            keeperId = effectiveUpdateId,
            newFingerprint = newFingerprint,
            preserveCoverPath = preservedCoverPath,
            preserveEdgeSoftness = preservedEdgeSoftness,
            preferredFontKey = normalizedFontKey,
            explicitDonorTrackIds = allExplicitDonors,
            clearCustomTitle = clearCustomTitle,
        )
        return newFingerprint
    }

    /**
     * Merges any pre-existing duplicate non-trashed MediaStore AUDIO rows in Room that point to the
     * same canonical MediaStore ID (normalizing `external_primary` vs `external`) or the same
     * normalized `(folderPath, fileName)` into [keeperId], transferring play count, favorites,
     * playback position, cover/font/edgeSoftness overrides, lyrics, bookmarks, hidden state, and
     * playlists, then deletes ONLY the duplicate Room row(s). Never touches files on disk.
     */
    @Transaction
    suspend fun mergeDuplicateAudioRowsIntoTarget(
        keeperId: Long,
        newFingerprint: String? = null,
        preserveCoverPath: String? = null,
        preserveEdgeSoftness: Float? = null,
        preferredFontKey: String? = null,
        explicitDonorTrackIds: List<Long> = emptyList(),
        clearCustomTitle: Boolean = false,
    ): Int {
        val keeper = getTrackById(keeperId) ?: return 0
        val explicitSet = explicitDonorTrackIds.filter { it > 0L && it != keeperId }.toHashSet()
        val allAudio = getTracksByTypeAndSource(
            mediaType = MediaType.AUDIO.name,
            source = MediaTrackSource.MEDIASTORE.name,
        ).filter { !it.isTrashed }
        val keeperUriKey = TrackIdentityDeduplicator.canonicalMediaStoreUriKey(keeper.uri)
        val keeperPathKey = TrackIdentityDeduplicator.normalizedFolderFileKey(keeper.folderPath, keeper.fileName)
        val duplicates = allAudio.filter { candidate ->
            if (candidate.id == keeperId) return@filter false
            if (candidate.id in explicitSet) return@filter true
            val candUriKey = TrackIdentityDeduplicator.canonicalMediaStoreUriKey(candidate.uri)
            val candPathKey = TrackIdentityDeduplicator.normalizedFolderFileKey(candidate.folderPath, candidate.fileName)
            (keeperUriKey != null && candUriKey == keeperUriKey) ||
                (keeperPathKey != null && candPathKey == keeperPathKey)
        }
        if (duplicates.isEmpty()) return 0
        return mergeDuplicatesIntoKeeperInternal(
            keeper = keeper,
            donors = duplicates,
            overrideFingerprint = newFingerprint,
            overrideCoverPath = preserveCoverPath,
            overrideEdgeSoftness = preserveEdgeSoftness,
            overrideFontKey = preferredFontKey,
            clearCustomTitle = clearCustomTitle,
        )
    }

    /**
     * Merges a single known legacy/alias [donorId] Room row into [keeperId] (strictly database-only;
     * never deletes device files).
     */
    @Transaction
    suspend fun mergeExplicitDonorTrackIntoTarget(
        keeperId: Long,
        donorId: Long,
    ): Int {
        if (keeperId <= 0L || donorId <= 0L || keeperId == donorId) return 0
        val keeper = getTrackById(keeperId) ?: return 0
        val donor = getTrackById(donorId) ?: return 0
        if (keeper.isTrashed || donor.isTrashed) return 0
        return mergeDuplicatesIntoKeeperInternal(
            keeper = keeper,
            donors = listOf(donor),
        )
    }

    /**
     * Scans all non-trashed MediaStore AUDIO rows in Room and merges/removes any duplicate records
     * pointing to the exact same canonical MediaStore URI ID or normalized `(folderPath, fileName)`.
     * Strictly database-only: never deletes any file from the device.
     */
    @Transaction
    suspend fun deduplicateMediaStoreAudioTracks(
        presentMediaStoreIds: Set<Long> = emptySet(),
    ): Int = deduplicateMediaStoreAudioTracksDetailed(presentMediaStoreIds).size

    @Transaction
    suspend fun deduplicateMediaStoreAudioTracksDetailed(
        presentMediaStoreIds: Set<Long> = emptySet(),
    ): Set<Long> {
        val allAudio = getTracksByTypeAndSource(
            mediaType = MediaType.AUDIO.name,
            source = MediaTrackSource.MEDIASTORE.name,
        ).filter { !it.isTrashed }
        if (allAudio.size <= 1) return emptySet()

        val groups = TrackIdentityDeduplicator.findDuplicateGroups(
            tracks = allAudio,
            presentMediaStoreIds = presentMediaStoreIds,
        )
        val removedIds = HashSet<Long>()
        for (group in groups) {
            mergeDuplicatesIntoKeeperInternal(
                keeper = group.keeper,
                donors = group.duplicates,
            )
            group.duplicates.forEach { removedIds.add(it.id) }
        }
        return removedIds
    }

    private suspend fun mergeDuplicatesIntoKeeperInternal(
        keeper: TrackEntity,
        donors: List<TrackEntity>,
        overrideFingerprint: String? = null,
        overrideCoverPath: String? = null,
        overrideEdgeSoftness: Float? = null,
        overrideFontKey: String? = null,
        clearCustomTitle: Boolean = false,
    ): Int {
        if (donors.isEmpty()) return 0
        val keeperId = keeper.id
        val allRows = listOf(keeper) + donors
        val mergedPlayCount = allRows.maxOf { it.playCount }
        val mergedFavorite = allRows.any { it.isFavorite }
        val mergedHidden = allRows.any { it.isHidden }
        val mergedLastPos = keeper.lastPlayedPosition.takeIf { it > 0L }
            ?: donors.firstOrNull { it.lastPlayedPosition > 0L }?.lastPlayedPosition
            ?: 0L
        val mergedLastPlayedAt = allRows.maxOf { it.lastPlayedAtMs }
        val mergedSkipCount = allRows.maxOf { it.skipCount }
        val earliestPositiveDateAdded = allRows.map { it.dateAdded }.filter { it > 0L }.minOrNull() ?: 0L

        if (earliestPositiveDateAdded > 0L && (keeper.dateAdded <= 0L || earliestPositiveDateAdded < keeper.dateAdded)) {
            updateTrackDateAddedIfEarlier(keeperId, earliestPositiveDateAdded)
        }
        if (mergedFavorite && !keeper.isFavorite) setFavorite(keeperId, true)
        if (mergedHidden && !keeper.isHidden) setHidden(keeperId, true)
        if (mergedLastPos > 0L && keeper.lastPlayedPosition == 0L) {
            updateLastPlayedPosition(keeperId, mergedLastPos)
        }
        if (mergedPlayCount > keeper.playCount ||
            mergedLastPlayedAt > keeper.lastPlayedAtMs ||
            mergedSkipCount > keeper.skipCount
        ) {
            updateMergedPlaybackStats(
                trackId = keeperId,
                playCount = mergedPlayCount,
                lastPlayedAtMs = mergedLastPlayedAt,
                skipCount = mergedSkipCount,
            )
        }

        val fp = overrideFingerprint ?: TrackFingerprint.fromTrack(keeper)
        val keeperStats = getTrackStatsByTrackIdInternal(keeperId)
        val donorStatsList = donors.mapNotNull { getTrackStatsByTrackIdInternal(it.id) }
        if (keeperStats != null || donorStatsList.isNotEmpty()) {
            val allStats = listOfNotNull(keeperStats) + donorStatsList
            val hasLyrics = allStats.any { it.hasLyrics }
            val dismissed = allStats.any { it.lyricsDismissed } && !hasLyrics
            upsertTrackStatsInternal(
                TrackStatsEntity(
                    trackId = keeperId,
                    fingerprint = fp,
                    manualPlayCount = allStats.maxOf { it.manualPlayCount },
                    lastManualPlayedAt = allStats.maxOf { it.lastManualPlayedAt },
                    hasLyrics = hasLyrics,
                    lyricsScannedDateModified = allStats.maxOf { it.lyricsScannedDateModified },
                    lyricsDismissed = dismissed,
                ),
            )
        }

        val keeperOverride = getTrackOverrideByTrackId(keeperId)
        val donorOverrides = donors.mapNotNull { getTrackOverrideByTrackId(it.id) }
        if (keeperOverride != null || donorOverrides.isNotEmpty() ||
            overrideFontKey != null || overrideCoverPath != null || overrideEdgeSoftness != null
        ) {
            val mergedCoverPath = overrideCoverPath?.takeIf { it.isNotBlank() }
                ?: keeperOverride?.coverPath?.takeIf { it.isNotBlank() }
                ?: donorOverrides.firstNotNullOfOrNull { it.coverPath?.takeIf { p -> p.isNotBlank() } }
            val mergedFontKey = overrideFontKey?.takeIf { it.isNotBlank() }
                ?: keeperOverride?.fontKey?.takeIf { it.isNotBlank() }
                ?: donorOverrides.firstNotNullOfOrNull { it.fontKey?.takeIf { f -> f.isNotBlank() } }
            val mergedSoftness = overrideEdgeSoftness?.coerceIn(0f, 1f)
                ?: keeperOverride?.edgeSoftness
                ?: donorOverrides.firstNotNullOfOrNull { it.edgeSoftness }
            val mergedCustomTitle = if (clearCustomTitle) {
                null
            } else {
                keeperOverride?.customTitle?.takeIf { it.isNotBlank() }
                    ?: donorOverrides.firstNotNullOfOrNull { it.customTitle?.takeIf { t -> t.isNotBlank() } }
            }
            if (mergedCoverPath != null || mergedFontKey != null || mergedSoftness != null || mergedCustomTitle != null) {
                upsertTrackOverrideInternal(
                    TrackOverrideEntity(
                        trackId = keeperId,
                        fingerprint = fp,
                        customTitle = mergedCustomTitle,
                        fontKey = mergedFontKey,
                        coverPath = mergedCoverPath,
                        edgeSoftness = mergedSoftness,
                    ),
                )
            }
        }

        var keeperHasLyrics = getTrackLyricsByTrackIdInternal(keeperId) != null
        for (donor in donors) {
            val refs = getPlaylistRefsByTrackIdInternal(donor.id)
            if (refs.isNotEmpty()) {
                insertPlaylistRefsInternal(refs.map { it.copy(trackId = keeperId) })
            }
            if (!keeperHasLyrics) {
                val donorLyrics = getTrackLyricsByTrackIdInternal(donor.id)
                if (donorLyrics != null) {
                    upsertTrackLyricsInternal(donorLyrics.copy(trackId = keeperId))
                    keeperHasLyrics = true
                }
            }
            val bookmarks = getBookmarksByTrackIdInternal(donor.id)
            for (bm in bookmarks) {
                insertBookmarkInternal(
                    BookmarkEntity(
                        trackId = keeperId,
                        fingerprint = fp,
                        positionMs = bm.positionMs,
                    ),
                )
            }
            deleteTrackStatsByTrackIdInternal(donor.id)
            deleteTrackOverrideByTrackId(donor.id)
            deleteBookmarksByTrackIdInternal(donor.id)
            deleteTrackById(donor.id)
        }

        if (mergedHidden) {
            upsertHiddenTrackKey(HiddenTrackKey.fromTrack(keeper.copy(isHidden = true)))
        }
        return donors.size
    }

    @Query(
        """
        UPDATE tracks
        SET playCount = :playCount,
            lastPlayedAtMs = :lastPlayedAtMs,
            skipCount = :skipCount
        WHERE id = :trackId
        """,
    )
    suspend fun updateMergedPlaybackStats(
        trackId: Long,
        playCount: Int,
        lastPlayedAtMs: Long,
        skipCount: Int,
    )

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
        val hiddenTrackIds = getAllHiddenTrackIds().toHashSet()
        val upgradedKeys = mutableListOf<HiddenTrackKeyEntity>()
        val prepared = trashedTracks.map { track ->
            val hiddenMatched = track.isHidden ||
                track.id in hiddenTrackIds ||
                HiddenTrackKey.matches(track, hiddenKeys)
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
        SELECT t.* FROM tracks t
        LEFT JOIN track_overrides o ON t.id = o.trackId
        WHERE t.mediaType = :mediaType
          AND t.isHidden = 0
          AND t.isTrashed = 0
          AND (:includeShort = 1 OR t.mediaType != 'AUDIO' OR t.duration >= 15000)
          AND (:includeSystemHidden = 1 OR t.source != 'SAF_HIDDEN')
          AND (
            t.title LIKE '%' || :escapedQuery || '%' ESCAPE '\'
            OR COALESCE(o.customTitle, '') LIKE '%' || :escapedQuery || '%' ESCAPE '\'
            OR t.artist LIKE '%' || :escapedQuery || '%' ESCAPE '\'
            OR t.folderName LIKE '%' || :escapedQuery || '%' ESCAPE '\'
          )
        ORDER BY COALESCE(NULLIF(o.customTitle, ''), t.title) COLLATE NOCASE ASC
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

    @Query("SELECT id, lastPlayedAtMs, skipCount, isFavorite FROM tracks WHERE id IN (:trackIds)")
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
            dateAdded = CASE WHEN dateAdded > 0 THEN dateAdded ELSE :dateAdded END,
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

    @Query(
        """
        UPDATE tracks
        SET dateAdded = :originalDateAdded
        WHERE id = :trackId
          AND :originalDateAdded > 0
          AND (dateAdded <= 0 OR :originalDateAdded < dateAdded)
        """,
    )
    suspend fun updateTrackDateAddedIfEarlier(trackId: Long, originalDateAdded: Long)

    @Query("SELECT id FROM tracks WHERE mediaType = :mediaType AND source = :source AND isTrashed = 0")
    suspend fun getTrackIdsByTypeAndSource(mediaType: String, source: String): List<Long>

    @Query("SELECT id FROM tracks WHERE mediaType != :mediaType OR source != :source")
    suspend fun getTrackIdsOutsideTypeAndSource(mediaType: String, source: String): List<Long>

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
        val hiddenTrackIds = getAllHiddenTrackIds().toHashSet()
        val upgradedKeys = mutableListOf<HiddenTrackKeyEntity>()
        val preparedTracks = scannedTracks.map { track ->
            val shouldBeHidden = track.isHidden ||
                track.id in hiddenTrackIds ||
                HiddenTrackKey.matches(track, hiddenKeys)
            if (shouldBeHidden) {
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
    data class ApplyIncrementalSyncResult(
        val insertedIds: Set<Long>,
        val updatedCount: Int,
        val deletedCount: Int,
    )

    @Transaction
    suspend fun applyIncrementalSync(
        newTracks: List<TrackEntity>,
        updatedTracks: List<TrackEntity>,
        deletedIds: List<Long>,
    ): ApplyIncrementalSyncResult {
        val hiddenKeys = HiddenTrackKey.normalizedKeySet(getAllHiddenTrackKeys())
        val hiddenTrackIds = getAllHiddenTrackIds().toHashSet()
        val upgradedKeys = mutableListOf<HiddenTrackKeyEntity>()
        val insertedIds = HashSet<Long>()
        var updatedCount = 0

        fun reconcileHidden(track: TrackEntity): TrackEntity {
            val shouldBeHidden = track.isHidden ||
                track.id in hiddenTrackIds ||
                HiddenTrackKey.matches(track, hiddenKeys)
            return if (shouldBeHidden) {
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
                val insertRowId = insertResults.getOrNull(index) ?: -1L
                if (insertRowId != -1L) {
                    insertedIds.add(track.id)
                } else {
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
                    updatedCount++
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
            updatedCount++
        }
        if (upgradedKeys.isNotEmpty()) {
            upsertHiddenTrackKeys(upgradedKeys)
        }
        if (deletedIds.isNotEmpty()) {
            deletedIds.chunked(SQLITE_MAX_BIND_PARAMS).forEach { chunk ->
                deleteTracksByIds(chunk)
            }
        }
        return ApplyIncrementalSyncResult(
            insertedIds = insertedIds,
            updatedCount = updatedCount,
            deletedCount = deletedIds.size,
        )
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

    @Query("SELECT trackId FROM track_lyrics")
    suspend fun getAllLyricsTrackIds(): List<Long>
}

/**
 * Room DAO for `track_stats`: tracks manual play counts, last manual play timestamp, and lyrics presence.
 * Never deletes rows outside the Top 100 — limits are enforced strictly in SELECT queries.
 */
@Dao
interface TrackStatsDao {
    @Query("SELECT * FROM track_stats WHERE trackId = :trackId LIMIT 1")
    suspend fun getByTrackId(trackId: Long): TrackStatsEntity?

    @Query("SELECT * FROM track_stats WHERE trackId = :trackId LIMIT 1")
    fun observeByTrackId(trackId: Long): Flow<TrackStatsEntity?>

    @Query("SELECT * FROM track_stats ORDER BY manualPlayCount DESC, lastManualPlayedAt DESC")
    suspend fun getAll(): List<TrackStatsEntity>

    @Query(
        """
        SELECT * FROM track_stats
        WHERE manualPlayCount > 0
        ORDER BY manualPlayCount DESC, lastManualPlayedAt DESC
        LIMIT :limit
        """,
    )
    fun observeTopStats(limit: Int = 100): Flow<List<TrackStatsEntity>>

    @Query(
        """
        SELECT t.* FROM tracks t
        INNER JOIN track_stats s ON t.id = s.trackId
        WHERE t.mediaType = :mediaType
          AND s.manualPlayCount > 0
          AND t.isHidden = 0
          AND t.isTrashed = 0
          AND (:includeShort = 1 OR t.mediaType != 'AUDIO' OR t.duration >= 15000)
          AND (:includeSystemHidden = 1 OR t.source != 'SAF_HIDDEN')
        ORDER BY s.manualPlayCount DESC, s.lastManualPlayedAt DESC, t.title COLLATE NOCASE ASC
        LIMIT :limit
        """,
    )
    fun observeTopManualPlayedTracks(
        mediaType: String,
        limit: Int = 100,
        includeShort: Boolean = false,
        includeSystemHidden: Boolean = false,
    ): Flow<List<TrackEntity>>

    @Query(
        """
        SELECT t.*, s.manualPlayCount AS manualPlayCount, s.lastManualPlayedAt AS lastManualPlayedAt
        FROM tracks t
        INNER JOIN track_stats s ON t.id = s.trackId
        WHERE t.mediaType = :mediaType
          AND s.manualPlayCount > 0
          AND t.isHidden = 0
          AND t.isTrashed = 0
          AND (:includeShort = 1 OR t.mediaType != 'AUDIO' OR t.duration >= 15000)
          AND (:includeSystemHidden = 1 OR t.source != 'SAF_HIDDEN')
        ORDER BY s.manualPlayCount DESC, s.lastManualPlayedAt DESC, t.title COLLATE NOCASE ASC
        LIMIT :limit
        """,
    )
    fun observeTopMostPlayedRows(
        mediaType: String,
        limit: Int = 100,
        includeShort: Boolean = false,
        includeSystemHidden: Boolean = false,
    ): Flow<List<MostPlayedTrackRow>>

    @Query(
        """
        SELECT t.* FROM tracks t
        INNER JOIN track_stats s ON t.id = s.trackId
        WHERE t.mediaType = :mediaType
          AND s.hasLyrics = 1
          AND t.isHidden = 0
          AND t.isTrashed = 0
          AND (:includeShort = 1 OR t.mediaType != 'AUDIO' OR t.duration >= 15000)
          AND (:includeSystemHidden = 1 OR t.source != 'SAF_HIDDEN')
        ORDER BY t.title COLLATE NOCASE ASC
        """,
    )
    fun observeTracksWithLyrics(
        mediaType: String,
        includeShort: Boolean = false,
        includeSystemHidden: Boolean = false,
    ): Flow<List<TrackEntity>>

    @Query(
        """
        SELECT t.*, s.manualPlayCount AS manualPlayCount, s.lastManualPlayedAt AS lastManualPlayedAt
        FROM tracks t
        INNER JOIN track_stats s ON t.id = s.trackId
        WHERE t.mediaType = :mediaType
          AND s.manualPlayCount > 0
          AND s.lastManualPlayedAt > 0
          AND t.isHidden = 0
          AND t.isTrashed = 0
          AND (:includeShort = 1 OR t.mediaType != 'AUDIO' OR t.duration >= 15000)
          AND (:includeSystemHidden = 1 OR t.source != 'SAF_HIDDEN')
        ORDER BY s.lastManualPlayedAt DESC, t.title COLLATE NOCASE ASC
        LIMIT :limit
        """,
    )
    fun observeRecentlyPlayedRows(
        mediaType: String,
        limit: Int = 100,
        includeShort: Boolean = false,
        includeSystemHidden: Boolean = false,
    ): Flow<List<MostPlayedTrackRow>>

    @Query("SELECT * FROM track_stats WHERE fingerprint = :fingerprint AND trackId != :excludeTrackId")
    suspend fun getByFingerprintExcluding(fingerprint: String, excludeTrackId: Long): List<TrackStatsEntity>

    @Query(
        """
        SELECT s.* FROM track_stats s
        LEFT JOIN tracks t ON t.id = s.trackId
        WHERE s.fingerprint = :fingerprint
          AND s.trackId != :excludeTrackId
          AND t.id IS NULL
        """,
    )
    suspend fun getOrphanedByFingerprint(fingerprint: String, excludeTrackId: Long): List<TrackStatsEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: TrackStatsEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertBatch(entities: List<TrackStatsEntity>)

    @Query("DELETE FROM track_stats WHERE trackId IN (:trackIds)")
    suspend fun deleteByTrackIds(trackIds: List<Long>)

    @Transaction
    suspend fun recordManualPlay(
        trackId: Long,
        fingerprint: String,
        playedAtMs: Long,
    ) {
        val existing = getByTrackId(trackId)
        val resolvedFingerprint = fingerprint.ifBlank { existing?.fingerprint.orEmpty() }
        upsert(
            TrackStatsEntity(
                trackId = trackId,
                fingerprint = resolvedFingerprint,
                manualPlayCount = (existing?.manualPlayCount ?: 0) + 1,
                lastManualPlayedAt = maxOf(existing?.lastManualPlayedAt ?: 0L, playedAtMs),
                hasLyrics = existing?.hasLyrics ?: false,
                lyricsScannedDateModified = existing?.lyricsScannedDateModified ?: -1L,
                lyricsDismissed = existing?.lyricsDismissed ?: false,
            ),
        )
    }

    @Transaction
    suspend fun setHasLyrics(
        trackId: Long,
        fingerprint: String,
        hasLyrics: Boolean,
        lyricsDismissed: Boolean? = null,
    ) {
        val existing = getByTrackId(trackId)
        val resolvedFingerprint = fingerprint.ifBlank { existing?.fingerprint.orEmpty() }
        upsert(
            TrackStatsEntity(
                trackId = trackId,
                fingerprint = resolvedFingerprint,
                manualPlayCount = existing?.manualPlayCount ?: 0,
                lastManualPlayedAt = existing?.lastManualPlayedAt ?: 0L,
                hasLyrics = hasLyrics,
                lyricsScannedDateModified = existing?.lyricsScannedDateModified ?: -1L,
                lyricsDismissed = lyricsDismissed ?: existing?.lyricsDismissed ?: false,
            ),
        )
    }

    @Transaction
    suspend fun relinkOrphanedByFingerprint(newTrackId: Long, fingerprint: String) {
        if (fingerprint.isBlank()) return
        val orphans = getOrphanedByFingerprint(fingerprint, excludeTrackId = newTrackId)
        if (orphans.isEmpty()) return
        val current = getByTrackId(newTrackId)
        val totalCount = (current?.manualPlayCount ?: 0) + orphans.sumOf { it.manualPlayCount }
        val maxPlayedAt = maxOf(
            current?.lastManualPlayedAt ?: 0L,
            orphans.maxOf { it.lastManualPlayedAt },
        )
        val anyLyrics = (current?.hasLyrics == true) || orphans.any { it.hasLyrics }
        val anyDismissed = (current?.lyricsDismissed == true) || orphans.any { it.lyricsDismissed }
        val maxScanned = maxOf(
            current?.lyricsScannedDateModified ?: -1L,
            orphans.maxOf { it.lyricsScannedDateModified },
        )
        upsert(
            TrackStatsEntity(
                trackId = newTrackId,
                fingerprint = fingerprint,
                manualPlayCount = totalCount,
                lastManualPlayedAt = maxPlayedAt,
                hasLyrics = anyLyrics,
                lyricsScannedDateModified = maxScanned,
                lyricsDismissed = anyDismissed && !anyLyrics,
            ),
        )
        deleteByTrackIds(orphans.map { it.trackId })
    }
}

/**
 * Room DAO for `track_overrides`: custom title, font key, cover path, and edge softness.
 */
@Dao
interface TrackOverrideDao {
    @Query("SELECT * FROM track_overrides WHERE trackId = :trackId LIMIT 1")
    suspend fun getByTrackId(trackId: Long): TrackOverrideEntity?

    @Query("SELECT * FROM track_overrides WHERE trackId = :trackId LIMIT 1")
    fun observeByTrackId(trackId: Long): Flow<TrackOverrideEntity?>

    @Query("SELECT * FROM track_overrides WHERE trackId IN (:trackIds)")
    suspend fun getByTrackIds(trackIds: List<Long>): List<TrackOverrideEntity>

    @Query("SELECT * FROM track_overrides")
    fun observeAll(): Flow<List<TrackOverrideEntity>>

    @Query(
        """
        SELECT o.* FROM track_overrides o
        LEFT JOIN tracks t ON t.id = o.trackId
        WHERE o.fingerprint = :fingerprint
          AND o.trackId != :excludeTrackId
          AND t.id IS NULL
        """,
    )
    suspend fun getOrphanedByFingerprint(fingerprint: String, excludeTrackId: Long): List<TrackOverrideEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: TrackOverrideEntity)

    @Query("DELETE FROM track_overrides WHERE trackId = :trackId")
    suspend fun deleteByTrackId(trackId: Long)

    @Query("SELECT coverPath FROM track_overrides WHERE coverPath IS NOT NULL AND coverPath != ''")
    suspend fun getAllCoverPaths(): List<String>

    @Query("DELETE FROM track_overrides WHERE trackId IN (:trackIds)")
    suspend fun deleteByTrackIds(trackIds: List<Long>)

    @Transaction
    suspend fun relinkOrphanedByFingerprint(newTrackId: Long, fingerprint: String) {
        if (fingerprint.isBlank()) return
        val orphans = getOrphanedByFingerprint(fingerprint, excludeTrackId = newTrackId)
        if (orphans.isEmpty()) return
        val current = getByTrackId(newTrackId)
        val merged = TrackOverrideEntity(
            trackId = newTrackId,
            fingerprint = fingerprint,
            customTitle = current?.customTitle ?: orphans.firstNotNullOfOrNull { it.customTitle },
            fontKey = current?.fontKey ?: orphans.firstNotNullOfOrNull { it.fontKey },
            coverPath = current?.coverPath ?: orphans.firstNotNullOfOrNull { it.coverPath },
            edgeSoftness = current?.edgeSoftness ?: orphans.firstNotNullOfOrNull { it.edgeSoftness },
        )
        upsert(merged)
        deleteByTrackIds(orphans.map { it.trackId })
    }
}

/**
 * Room DAO for `bookmarks`: per-track saved playback timestamps.
 */
@Dao
interface BookmarkDao {
    @Query("SELECT * FROM bookmarks WHERE trackId = :trackId ORDER BY positionMs ASC")
    fun observeByTrackId(trackId: Long): Flow<List<BookmarkEntity>>

    @Query("SELECT * FROM bookmarks WHERE trackId = :trackId ORDER BY positionMs ASC")
    suspend fun getByTrackId(trackId: Long): List<BookmarkEntity>

    @Query(
        """
        SELECT b.* FROM bookmarks b
        LEFT JOIN tracks t ON t.id = b.trackId
        WHERE b.fingerprint = :fingerprint
          AND b.trackId != :excludeTrackId
          AND t.id IS NULL
        """,
    )
    suspend fun getOrphanedByFingerprint(fingerprint: String, excludeTrackId: Long): List<BookmarkEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(bookmark: BookmarkEntity): Long

    @Query("DELETE FROM bookmarks WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM bookmarks WHERE trackId = :trackId AND positionMs = :positionMs")
    suspend fun deleteByTrackAndPosition(trackId: Long, positionMs: Long)

    @Query("DELETE FROM bookmarks WHERE trackId = :trackId")
    suspend fun deleteAllByTrackId(trackId: Long)

    @Query("DELETE FROM bookmarks WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<Long>)

    @Transaction
    suspend fun replaceTrackBookmark(
        trackId: Long,
        fingerprint: String,
        positionMs: Long,
    ): Long {
        deleteAllByTrackId(trackId)
        return insert(
            BookmarkEntity(
                trackId = trackId,
                fingerprint = fingerprint,
                positionMs = positionMs.coerceAtLeast(0L),
            ),
        )
    }

    @Transaction
    suspend fun relinkOrphanedByFingerprint(newTrackId: Long, fingerprint: String) {
        if (fingerprint.isBlank()) return
        val orphans = getOrphanedByFingerprint(fingerprint, excludeTrackId = newTrackId)
        if (orphans.isEmpty()) return
        val existingPositions = getByTrackId(newTrackId).mapTo(HashSet()) { it.positionMs }
        for (orphan in orphans) {
            if (existingPositions.add(orphan.positionMs)) {
                insert(
                    BookmarkEntity(
                        trackId = newTrackId,
                        fingerprint = fingerprint,
                        positionMs = orphan.positionMs,
                    ),
                )
            }
        }
        deleteByIds(orphans.map { it.id })
    }
}

