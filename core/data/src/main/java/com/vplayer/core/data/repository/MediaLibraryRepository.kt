package com.vplayer.core.data.repository

import android.content.ContentResolver
import android.content.Context
import com.vplayer.core.data.R as DataR
import dagger.hilt.android.qualifiers.ApplicationContext
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import com.vplayer.core.data.di.IoDispatcher
import com.vplayer.core.data.local.db.HiddenTrackKey
import com.vplayer.core.data.local.db.PlaylistDao
import com.vplayer.core.data.local.db.PlaylistEntity
import com.vplayer.core.data.local.db.PlaylistTrackCrossRef
import com.vplayer.core.data.local.db.TrackDao
import com.vplayer.core.data.local.db.TrackEntity
import com.vplayer.core.data.local.db.TrackLyricsDao
import com.vplayer.core.data.local.db.TrackLyricsEntity
import com.vplayer.core.data.local.db.toDomain
import com.vplayer.core.data.local.mediastore.AudioScanner
import com.vplayer.core.data.local.mediastore.IncrementalAudioScanResult
import com.vplayer.core.data.local.mediastore.SafHiddenAudioScanner
import com.vplayer.core.data.local.mediastore.SafScanResult
import com.vplayer.core.data.local.mediastore.TrashedAudioScanResult
import com.vplayer.core.data.model.LibrarySyncResult
import com.vplayer.core.data.model.MediaFolder
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.data.model.MediaTrackSource
import com.vplayer.core.data.model.MediaType
import com.vplayer.core.data.model.Playlist
import com.vplayer.core.data.model.SortDirection
import com.vplayer.core.data.model.TrackSortBy
import com.vplayer.core.data.model.TrackSortOption
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Abstraction layer shielding UI/ViewModels from MediaStore and Room implementation details.
 */
interface MediaLibraryRepository {
    fun observeAudioTracks(
        sortOption: TrackSortOption = TrackSortOption(),
        includeShortAudio: Boolean = false,
        includeSystemHidden: Boolean = false,
    ): Flow<List<MediaTrack>>

    fun observeFolders(
        mediaType: MediaType = MediaType.AUDIO,
        includeShortAudio: Boolean = false,
        includeSystemHidden: Boolean = false,
    ): Flow<List<MediaFolder>>

    fun observeTracksByFolder(
        folderPath: String,
        mediaType: MediaType = MediaType.AUDIO,
        includeShortAudio: Boolean = false,
        includeSystemHidden: Boolean = false,
    ): Flow<List<MediaTrack>>

    fun observeTracksGroupedByFolder(
        mediaType: MediaType = MediaType.AUDIO,
        includeShortAudio: Boolean = false,
        includeSystemHidden: Boolean = false,
    ): Flow<Map<MediaFolder, List<MediaTrack>>>

    fun observeFavoriteTracks(
        mediaType: MediaType = MediaType.AUDIO,
        includeShortAudio: Boolean = false,
        includeSystemHidden: Boolean = false,
    ): Flow<List<MediaTrack>>

    fun observeIsTrackFavorite(trackId: Long): Flow<Boolean> = kotlinx.coroutines.flow.flowOf(false)

    fun observeMostPlayedTracks(
        limit: Int = 50,
        mediaType: MediaType = MediaType.AUDIO,
        includeShortAudio: Boolean = false,
        includeSystemHidden: Boolean = false,
    ): Flow<List<MediaTrack>>

    fun observeRecentlyAddedTracks(
        limit: Int = 50,
        mediaType: MediaType = MediaType.AUDIO,
        includeShortAudio: Boolean = false,
        includeSystemHidden: Boolean = false,
    ): Flow<List<MediaTrack>>

    fun searchTracks(
        query: String,
        mediaType: MediaType = MediaType.AUDIO,
        includeShortAudio: Boolean = false,
        includeSystemHidden: Boolean = false,
    ): Flow<List<MediaTrack>>

    fun observeHiddenTracks(mediaType: MediaType = MediaType.AUDIO): Flow<List<MediaTrack>>
    suspend fun setTrackHidden(trackId: Long, isHidden: Boolean)
    suspend fun setTracksHidden(trackIds: List<Long>, isHidden: Boolean) {
        trackIds.forEach { setTrackHidden(it, isHidden) }
    }

    fun observeTrashedTracks(mediaType: MediaType = MediaType.AUDIO): Flow<List<MediaTrack>>
    suspend fun markTrackTrashed(trackId: Long, trashedAtMs: Long, expiresAtMs: Long?)
    suspend fun markTrackTrashed(track: MediaTrack, trashedAtMs: Long, expiresAtMs: Long?) {
        markTrackTrashed(track.id, trashedAtMs, expiresAtMs)
    }
    suspend fun restoreTrashedTrack(trackId: Long)
    suspend fun deleteTrackRecord(trackId: Long)
    suspend fun refreshTrashedMetadata() {}

    fun observePlaylists(): Flow<List<Playlist>>
    fun observePlaylistTracks(playlistId: Long): Flow<List<MediaTrack>> = kotlinx.coroutines.flow.flowOf(emptyList())

    suspend fun refreshAudioLibrary(
        includeShortAudio: Boolean = false,
        pendingTrashIds: Set<Long> = emptySet(),
    ): LibrarySyncResult
    suspend fun refreshSafHiddenAudio(treeUris: Set<String>): LibrarySyncResult
    suspend fun refreshCachedVideoTracks() {}
    suspend fun ensureVideoTrackAndGetLastPosition(track: MediaTrack): Long
    suspend fun getLastPlayedPosition(trackId: Long): Long
    suspend fun updateLastPlayedPosition(trackId: Long, positionMs: Long)
    suspend fun incrementPlayCount(trackId: Long)
    suspend fun recordTrackPlayed(trackId: Long, playedAtMs: Long = System.currentTimeMillis()) {
        incrementPlayCount(trackId)
    }
    suspend fun incrementSkipCount(trackId: Long) {}
    suspend fun getTrackShuffleStats(trackIds: List<Long>): Map<Long, com.vplayer.core.data.model.TrackShuffleStats> =
        emptyMap()
    suspend fun recordPlaybackProgress(trackId: Long, positionMs: Long, incrementPlayCount: Boolean)
    suspend fun setFavorite(trackId: Long, isFavorite: Boolean)
    suspend fun setFavorites(trackIds: List<Long>, isFavorite: Boolean) {
        trackIds.forEach { setFavorite(it, isFavorite) }
    }
    suspend fun createPlaylist(name: String): Long
    suspend fun renamePlaylist(playlistId: Long, name: String)
    suspend fun deletePlaylist(playlistId: Long)
    suspend fun deletePlaylists(playlistIds: List<Long>) {
        playlistIds.forEach { deletePlaylist(it) }
    }
    suspend fun addTrackToPlaylist(playlistId: Long, trackId: Long, position: Int)
    suspend fun addTracksToPlaylist(playlistId: Long, trackIds: List<Long>, startPosition: Int) {
        trackIds.forEachIndexed { offset, trackId ->
            addTrackToPlaylist(playlistId, trackId, startPosition + offset)
        }
    }
    suspend fun removeTrackFromPlaylist(playlistId: Long, trackId: Long)
    suspend fun getTracksByIds(trackIds: List<Long>): List<MediaTrack> = emptyList()

    suspend fun getTrackLyrics(trackId: Long): String? = null
    suspend fun saveTrackLyrics(trackId: Long, content: String) {}
    suspend fun deleteTrackLyrics(trackId: Long) {}
}

@Singleton
class LocalMediaLibraryRepository @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val trackDao: TrackDao,
    private val playlistDao: PlaylistDao,
    private val trackLyricsDao: TrackLyricsDao,
    private val audioScanner: AudioScanner,
    private val safHiddenAudioScanner: SafHiddenAudioScanner,
    private val contentResolver: ContentResolver,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : MediaLibraryRepository {

    override fun observeAudioTracks(
        sortOption: TrackSortOption,
        includeShortAudio: Boolean,
        includeSystemHidden: Boolean,
    ): Flow<List<MediaTrack>> {
        val type = MediaType.AUDIO.name
        val source = when (sortOption.sortBy) {
            TrackSortBy.NAME -> if (sortOption.direction == SortDirection.ASC) {
                trackDao.observeTracksByNameAsc(type, includeShortAudio, includeSystemHidden)
            } else {
                trackDao.observeTracksByNameDesc(type, includeShortAudio, includeSystemHidden)
            }

            TrackSortBy.DATE_ADDED -> if (sortOption.direction == SortDirection.ASC) {
                trackDao.observeTracksByDateAsc(type, includeShortAudio, includeSystemHidden)
            } else {
                trackDao.observeTracksByDateDesc(type, includeShortAudio, includeSystemHidden)
            }

            TrackSortBy.DURATION -> if (sortOption.direction == SortDirection.ASC) {
                trackDao.observeTracksByDurationAsc(type, includeShortAudio, includeSystemHidden)
            } else {
                trackDao.observeTracksByDurationDesc(type, includeShortAudio, includeSystemHidden)
            }

            TrackSortBy.SIZE -> if (sortOption.direction == SortDirection.ASC) {
                trackDao.observeTracksBySizeAsc(type, includeShortAudio, includeSystemHidden)
            } else {
                trackDao.observeTracksBySizeDesc(type, includeShortAudio, includeSystemHidden)
            }
        }
        return source
            .map { entities -> entities.map { it.toDomain() } }
            .flowOn(ioDispatcher)
    }

    override fun observeFolders(
        mediaType: MediaType,
        includeShortAudio: Boolean,
        includeSystemHidden: Boolean,
    ): Flow<List<MediaFolder>> =
        trackDao.observeFolderSummaries(mediaType.name, includeShortAudio, includeSystemHidden)
            .map { rows -> rows.map { it.toDomain() } }
            .flowOn(ioDispatcher)

    override fun observeTracksByFolder(
        folderPath: String,
        mediaType: MediaType,
        includeShortAudio: Boolean,
        includeSystemHidden: Boolean,
    ): Flow<List<MediaTrack>> =
        trackDao.observeTracksByFolder(
            mediaType = mediaType.name,
            folderPath = folderPath,
            includeShort = includeShortAudio,
            includeSystemHidden = includeSystemHidden,
        )
            .map { entities -> entities.map { it.toDomain() } }
            .flowOn(ioDispatcher)

    override fun observeTracksGroupedByFolder(
        mediaType: MediaType,
        includeShortAudio: Boolean,
        includeSystemHidden: Boolean,
    ): Flow<Map<MediaFolder, List<MediaTrack>>> =
        trackDao.observeTracksByNameAsc(mediaType.name, includeShortAudio, includeSystemHidden)
            .map { entities ->
                val domainTracks = entities.map { it.toDomain() }
                domainTracks
                    .groupBy { it.folderPath to it.folderName }
                    .entries
                    .sortedBy { it.key.second.lowercase() }
                    .associate { (key, items) ->
                        MediaFolder(
                            path = key.first,
                            name = key.second,
                            trackCount = items.size,
                            totalDurationMs = items.sumOf { it.durationMs },
                        ) to items
                    }
            }
            .flowOn(ioDispatcher)

    override fun observeFavoriteTracks(
        mediaType: MediaType,
        includeShortAudio: Boolean,
        includeSystemHidden: Boolean,
    ): Flow<List<MediaTrack>> =
        trackDao.observeFavoriteTracks(mediaType.name, includeShortAudio, includeSystemHidden)
            .map { entities -> entities.map { it.toDomain() } }
            .flowOn(ioDispatcher)

    override fun observeIsTrackFavorite(trackId: Long): Flow<Boolean> =
        trackDao.observeIsFavorite(trackId)
            .map { it == true }
            .flowOn(ioDispatcher)

    override fun observeMostPlayedTracks(
        limit: Int,
        mediaType: MediaType,
        includeShortAudio: Boolean,
        includeSystemHidden: Boolean,
    ): Flow<List<MediaTrack>> =
        trackDao.observeMostPlayedTracks(
            mediaType = mediaType.name,
            limit = limit.coerceAtLeast(1),
            includeShort = includeShortAudio,
            includeSystemHidden = includeSystemHidden,
        )
            .map { entities -> entities.map { it.toDomain() } }
            .flowOn(ioDispatcher)

    override fun observeRecentlyAddedTracks(
        limit: Int,
        mediaType: MediaType,
        includeShortAudio: Boolean,
        includeSystemHidden: Boolean,
    ): Flow<List<MediaTrack>> =
        trackDao.observeRecentlyAddedTracks(
            mediaType = mediaType.name,
            limit = limit.coerceAtLeast(1),
            includeShort = includeShortAudio,
            includeSystemHidden = includeSystemHidden,
        )
            .map { entities -> entities.map { it.toDomain() } }
            .flowOn(ioDispatcher)

    override fun searchTracks(
        query: String,
        mediaType: MediaType,
        includeShortAudio: Boolean,
        includeSystemHidden: Boolean,
    ): Flow<List<MediaTrack>> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            return trackDao.observeTracksByNameAsc(mediaType.name, includeShortAudio, includeSystemHidden)
                .map { entities -> entities.map { it.toDomain() } }
                .flowOn(ioDispatcher)
        }
        val escaped = escapeLikeQuery(trimmed)
        return trackDao.searchTracks(
            escapedQuery = escaped,
            mediaType = mediaType.name,
            includeShort = includeShortAudio,
            includeSystemHidden = includeSystemHidden,
        )
            .map { entities -> entities.map { it.toDomain() } }
            .flowOn(ioDispatcher)
    }

    override fun observeHiddenTracks(mediaType: MediaType): Flow<List<MediaTrack>> =
        trackDao.observeHiddenTracks(mediaType.name)
            .map { entities -> entities.map { it.toDomain() } }
            .flowOn(ioDispatcher)

    override suspend fun setTrackHidden(trackId: Long, isHidden: Boolean) = withContext(ioDispatcher) {
        trackDao.setHiddenPersistent(trackId, isHidden)
    }

    override suspend fun setTracksHidden(trackIds: List<Long>, isHidden: Boolean) = withContext(ioDispatcher) {
        trackIds.distinct().forEach { trackId ->
            trackDao.setHiddenPersistent(trackId, isHidden)
        }
    }

    override fun observeTrashedTracks(mediaType: MediaType): Flow<List<MediaTrack>> =
        trackDao.observeTrashedTracks(mediaType.name)
            .map { entities -> entities.map { it.toDomain() } }
            .flowOn(ioDispatcher)

    override suspend fun markTrackTrashed(
        trackId: Long,
        trashedAtMs: Long,
        expiresAtMs: Long?,
    ) = withContext(ioDispatcher) {
        trackDao.setTrashed(
            trackId = trackId,
            isTrashed = true,
            trashedAtMs = trashedAtMs,
            trashExpiresAtMs = expiresAtMs,
        )
    }

    override suspend fun markTrackTrashed(
        track: MediaTrack,
        trashedAtMs: Long,
        expiresAtMs: Long?,
    ) = withContext(ioDispatcher) {
        trackDao.upsertTrackAsTrashed(
            TrackEntity(
                id = track.id,
                title = track.title,
                artist = track.artist,
                album = track.album,
                folderName = track.folderName,
                folderPath = track.folderPath,
                duration = track.durationMs,
                size = track.sizeBytes,
                mimeType = track.mimeType,
                dateAdded = track.dateAddedSec,
                uri = track.contentUri,
                albumArtUri = track.albumArtUri,
                playCount = track.playCount,
                isFavorite = track.isFavorite,
                lastPlayedPosition = track.lastPlayedPositionMs,
                mediaType = track.mediaType.name,
                isHidden = track.isHidden,
                source = track.source.name,
                isTrashed = true,
                trashedAtMs = trashedAtMs,
                trashExpiresAtMs = expiresAtMs,
                lastPlayedAtMs = track.lastPlayedAtMs,
                skipCount = track.skipCount,
                dateModified = track.dateModifiedSec,
            ),
        )
    }

    override suspend fun restoreTrashedTrack(trackId: Long) = withContext(ioDispatcher) {
        trackDao.setTrashed(
            trackId = trackId,
            isTrashed = false,
            trashedAtMs = null,
            trashExpiresAtMs = null,
        )
    }

    override suspend fun deleteTrackRecord(trackId: Long) = withContext(ioDispatcher) {
        trackDao.deleteTrackById(trackId)
    }

    /**
     * On Android 11+ (API 30+), queries MediaStore's Trash ([MediaStore.QUERY_ARG_MATCH_TRASHED] =
     * [MediaStore.MATCH_ONLY]) to discover any externally trashed or previously missing trashed
     * audio files and refresh their [MediaStore.MediaColumns.DATE_EXPIRES] retention timestamps.
     * Never deletes existing Room rows on query failure or empty results so user data stays safe.
     */
    override suspend fun refreshTrashedMetadata(): Unit = withContext(ioDispatcher) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return@withContext
        val existingById = runCatching {
            trackDao.getTracksByTypeAndSource(
                mediaType = MediaType.AUDIO.name,
                source = MediaTrackSource.MEDIASTORE.name,
            )
        }.getOrDefault(emptyList()).associateBy { it.id }

        when (val trashedScan = audioScanner.scanTrashedAudioTracks(existingById = existingById)) {
            is TrashedAudioScanResult.Success -> {
                if (trashedScan.tracks.isNotEmpty()) {
                    trackDao.reconcileTrashedTracks(trashedScan.tracks)
                }
            }
            TrashedAudioScanResult.UnsupportedOrDenied,
            is TrashedAudioScanResult.Failure -> Unit
        }
    }

    override fun observePlaylists(): Flow<List<Playlist>> =
        playlistDao.observePlaylistsWithTracks()
            .map { rows -> rows.map { it.toDomain() } }
            .flowOn(ioDispatcher)

    override suspend fun refreshAudioLibrary(
        includeShortAudio: Boolean,
        pendingTrashIds: Set<Long>,
    ): LibrarySyncResult =
        withContext(ioDispatcher) {
            val existingRows = runCatching {
                trackDao.getTracksByTypeAndSource(
                    mediaType = MediaType.AUDIO.name,
                    source = MediaTrackSource.MEDIASTORE.name,
                )
            }.getOrDefault(emptyList())
            val existingById = existingRows.associateBy { it.id }

            when (
                val scanResult = audioScanner.scanAudioTracksIncremental(
                    existingById = existingById,
                    includeShortAudio = includeShortAudio,
                )
            ) {
                is IncrementalAudioScanResult.PermissionDenied -> {
                    // Permission denied: leave cached Room database untouched.
                    LibrarySyncResult.PermissionDenied
                }

                is IncrementalAudioScanResult.Failure -> {
                    // Scan failed: leave cached Room database untouched.
                    LibrarySyncResult.Error(
                        message = scanResult.message,
                        cause = scanResult.cause,
                    )
                }

                is IncrementalAudioScanResult.Success -> {
                    try {
                        val trashedScan = audioScanner.scanTrashedAudioTracks(existingById = existingById)
                        val scannedTrashedTracks = (trashedScan as? TrashedAudioScanResult.Success)?.tracks.orEmpty()
                        val scannedTrashedIds = scannedTrashedTracks.mapTo(HashSet(scannedTrashedTracks.size)) { it.id }
                        val safeDeletedIds = scanResult.deletedIds.filter { deletedId ->
                            deletedId !in scannedTrashedIds && deletedId !in pendingTrashIds
                        }

                        if (scanResult.hiddenFileNameBackfills.isNotEmpty()) {
                            val keysToUpsert = scanResult.hiddenFileNameBackfills.mapNotNull { (trackId, fileName) ->
                                val existing = existingById[trackId] ?: return@mapNotNull null
                                trackDao.updateTrackFileName(trackId, fileName)
                                HiddenTrackKey.fromTrack(existing.copy(fileName = fileName))
                            }
                            if (keysToUpsert.isNotEmpty()) {
                                trackDao.upsertHiddenTrackKeys(keysToUpsert)
                            }
                        }
                        if (scanResult.newTracks.isNotEmpty() ||
                            scanResult.updatedTracks.isNotEmpty() ||
                            safeDeletedIds.isNotEmpty()
                        ) {
                            trackDao.applyIncrementalSync(
                                newTracks = scanResult.newTracks,
                                updatedTracks = scanResult.updatedTracks,
                                deletedIds = safeDeletedIds,
                            )
                        }
                        if (scannedTrashedTracks.isNotEmpty()) {
                            trackDao.reconcileTrashedTracks(scannedTrashedTracks)
                        }
                        // If a previously trashed track was restored externally via the system app,
                        // normal MediaStore queries return it again — clear isTrashed while keeping user data.
                        val trashedIds = existingRows
                            .filter { it.isTrashed }
                            .mapTo(HashSet()) { it.id }
                        if (trashedIds.isNotEmpty()) {
                            for (id in trashedIds) {
                                if (id in scanResult.presentTrackIds &&
                                    id !in scannedTrashedIds &&
                                    id !in pendingTrashIds
                                ) {
                                    trackDao.setTrashed(
                                        trackId = id,
                                        isTrashed = false,
                                        trashedAtMs = null,
                                        trashExpiresAtMs = null,
                                    )
                                }
                            }
                        }
                        com.vplayer.core.data.logging.AppErrorLog.info(
                            tag = "LibrarySync",
                            message = scanResult.stats.toLogMessage(),
                        )
                        LibrarySyncResult.Success(syncedTrackCount = scanResult.stats.scannedCount)
                    } catch (throwable: Throwable) {
                        LibrarySyncResult.Error(
                            message = throwable.localizedMessage ?: context.getString(DataR.string.error_db_sync_failed),
                            cause = throwable,
                        )
                    }
                }
            }
        }

    override suspend fun refreshSafHiddenAudio(treeUris: Set<String>): LibrarySyncResult =
        withContext(ioDispatcher) {
            when (val scanResult = safHiddenAudioScanner.scanTreeUris(treeUris)) {
                is SafScanResult.Failure -> {
                    LibrarySyncResult.Error(
                        message = scanResult.message,
                        cause = scanResult.cause,
                    )
                }

                is SafScanResult.Success -> {
                    try {
                        if (scanResult.hadPermissionError) {
                            // Preserve previously cached SAF rows when a folder grant was revoked.
                            if (scanResult.tracks.isNotEmpty()) {
                                val insertResults = trackDao.insertNewTracks(scanResult.tracks)
                                scanResult.tracks.forEachIndexed { index, track ->
                                    if (insertResults.getOrNull(index) == -1L) {
                                        trackDao.updateTrackMetadata(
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
                                        )
                                    }
                                }
                            }
                            LibrarySyncResult.PermissionDenied
                        } else {
                            trackDao.syncTracksPreservingUserData(
                                mediaType = MediaType.AUDIO.name,
                                scannedTracks = scanResult.tracks,
                                source = MediaTrackSource.SAF_HIDDEN.name,
                            )
                            LibrarySyncResult.Success(syncedTrackCount = scanResult.tracks.size)
                        }
                    } catch (throwable: Throwable) {
                        LibrarySyncResult.Error(
                            message = throwable.localizedMessage ?: context.getString(DataR.string.error_saf_sync_failed),
                            cause = throwable,
                        )
                    }
                }
            }
        }

    /**
     * Checks already-cached VIDEO rows whose URIs are readable without requesting READ_MEDIA_VIDEO.
     * - Updates renamed title/duration/size while preserving playCount, isFavorite, and lastPlayedPosition.
     * - Never deletes rows on SecurityException or expired Photo Picker grants.
     */
    override suspend fun refreshCachedVideoTracks(): Unit = withContext(ioDispatcher) {
        val cachedVideos = trackDao.getTracksByType(MediaType.VIDEO.name)
        if (cachedVideos.isEmpty()) return@withContext

        val projection = arrayOf(
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.TITLE,
            MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.SIZE,
        )

        val deletedIds = mutableListOf<Long>()
        for (video in cachedVideos) {
            val uri = runCatching { Uri.parse(video.uri) }.getOrNull() ?: continue
            val isPickerUri = uri.path?.startsWith("/picker") == true
            runCatching {
                val cursor = contentResolver.query(uri, projection, null, null, null)
                if (cursor == null) {
                    return@runCatching
                }
                cursor.use { c ->
                    if (!c.moveToFirst()) {
                        // Only remove confirmed-deleted non-picker MediaStore URIs.
                        if (!isPickerUri && uri.authority == MediaStore.AUTHORITY) {
                            deletedIds.add(video.id)
                        }
                        return@use
                    }
                    val displayNameIdx = c.getColumnIndex(MediaStore.Video.Media.DISPLAY_NAME)
                    val titleIdx = c.getColumnIndex(MediaStore.Video.Media.TITLE)
                    val durationIdx = c.getColumnIndex(MediaStore.Video.Media.DURATION)
                    val sizeIdx = c.getColumnIndex(MediaStore.Video.Media.SIZE)

                    val rawDisplayName = if (displayNameIdx >= 0 && !c.isNull(displayNameIdx)) {
                        c.getString(displayNameIdx).orEmpty().substringBeforeLast('.')
                    } else {
                        ""
                    }
                    val rawTitle = if (titleIdx >= 0 && !c.isNull(titleIdx)) {
                        c.getString(titleIdx).orEmpty()
                    } else {
                        ""
                    }
                    val nextTitle = rawTitle.ifBlank { rawDisplayName }.trim().ifBlank { video.title }
                    val nextDuration = if (durationIdx >= 0 && !c.isNull(durationIdx)) {
                        c.getLong(durationIdx).coerceAtLeast(0L)
                    } else {
                        video.duration
                    }
                    val nextSize = if (sizeIdx >= 0 && !c.isNull(sizeIdx)) {
                        c.getLong(sizeIdx).coerceAtLeast(0L)
                    } else {
                        video.size
                    }

                    if (nextTitle != video.title || nextDuration != video.duration || nextSize != video.size) {
                        trackDao.updateTrackMetadata(
                            id = video.id,
                            title = nextTitle,
                            artist = video.artist,
                            album = video.album,
                            folderName = video.folderName,
                            folderPath = video.folderPath,
                            duration = nextDuration,
                            size = nextSize,
                            mimeType = video.mimeType,
                            dateAdded = video.dateAdded,
                            uri = video.uri,
                            albumArtUri = video.albumArtUri,
                            dateModified = video.dateModified,
                        )
                    }
                }
            }
        }
        if (deletedIds.isNotEmpty()) {
            trackDao.deleteTracksByIds(deletedIds)
        }
    }

    override suspend fun ensureVideoTrackAndGetLastPosition(track: MediaTrack): Long =
        withContext(ioDispatcher) {
            trackDao.insertNewTracks(
                listOf(
                    TrackEntity(
                        id = track.id,
                        title = track.title,
                        artist = track.artist,
                        album = track.album,
                        folderName = track.folderName,
                        folderPath = track.folderPath,
                        duration = track.durationMs,
                        size = track.sizeBytes,
                        mimeType = track.mimeType,
                        dateAdded = track.dateAddedSec,
                        uri = track.contentUri,
                        albumArtUri = track.albumArtUri,
                        lastPlayedPosition = 0L,
                        mediaType = MediaType.VIDEO.name,
                    ),
                ),
            )
            trackDao.getLastPlayedPosition(track.id)?.coerceAtLeast(0L) ?: 0L
        }

    override suspend fun getLastPlayedPosition(trackId: Long): Long =
        withContext(ioDispatcher) {
            trackDao.getLastPlayedPosition(trackId)?.coerceAtLeast(0L) ?: 0L
        }

    override suspend fun updateLastPlayedPosition(trackId: Long, positionMs: Long) =
        withContext(ioDispatcher) {
            trackDao.updateLastPlayedPosition(trackId, positionMs.coerceAtLeast(0L))
        }

    override suspend fun incrementPlayCount(trackId: Long) =
        withContext(ioDispatcher) {
            trackDao.incrementPlayCount(trackId)
        }

    override suspend fun recordTrackPlayed(trackId: Long, playedAtMs: Long) =
        withContext(ioDispatcher) {
            trackDao.recordTrackPlayed(trackId, playedAtMs)
        }

    override suspend fun incrementSkipCount(trackId: Long) =
        withContext(ioDispatcher) {
            trackDao.incrementSkipCount(trackId)
        }

    override suspend fun getTrackShuffleStats(
        trackIds: List<Long>,
    ): Map<Long, com.vplayer.core.data.model.TrackShuffleStats> =
        withContext(ioDispatcher) {
            if (trackIds.isEmpty()) return@withContext emptyMap()
            val result = HashMap<Long, com.vplayer.core.data.model.TrackShuffleStats>(trackIds.size)
            trackIds.chunked(900).forEach { chunk ->
                trackDao.getTrackShuffleStatsByIds(chunk).forEach { stats ->
                    result[stats.id] = stats
                }
            }
            result
        }

    override suspend fun recordPlaybackProgress(
        trackId: Long,
        positionMs: Long,
        incrementPlayCount: Boolean,
    ) = withContext(ioDispatcher) {
        trackDao.recordPlaybackProgress(
            trackId = trackId,
            positionMs = positionMs.coerceAtLeast(0L),
            incrementPlayCount = incrementPlayCount,
        )
    }

    override suspend fun setFavorite(trackId: Long, isFavorite: Boolean) =
        withContext(ioDispatcher) {
            trackDao.setFavorite(trackId, isFavorite)
        }

    override suspend fun setFavorites(trackIds: List<Long>, isFavorite: Boolean) =
        withContext(ioDispatcher) {
            trackIds.distinct().chunked(900).forEach { chunk ->
                trackDao.setFavorites(chunk, isFavorite)
            }
        }

    override suspend fun createPlaylist(name: String): Long = withContext(ioDispatcher) {
        playlistDao.insertPlaylist(PlaylistEntity(name = name.trim()))
    }

    override suspend fun renamePlaylist(playlistId: Long, name: String) =
        withContext(ioDispatcher) {
            val cleaned = name.trim()
            if (cleaned.isNotEmpty()) {
                playlistDao.renamePlaylist(playlistId, cleaned)
            }
        }

    override fun observePlaylistTracks(playlistId: Long): Flow<List<MediaTrack>> =
        playlistDao.observeTracksInPlaylist(playlistId)
            .map { entities -> entities.map { it.toDomain() } }
            .flowOn(ioDispatcher)

    override suspend fun deletePlaylist(playlistId: Long) = withContext(ioDispatcher) {
        playlistDao.deletePlaylistById(playlistId)
    }

    override suspend fun deletePlaylists(playlistIds: List<Long>) = withContext(ioDispatcher) {
        playlistIds.distinct().chunked(900).forEach { chunk ->
            playlistDao.deletePlaylistsByIds(chunk)
        }
    }

    override suspend fun addTrackToPlaylist(playlistId: Long, trackId: Long, position: Int) =
        withContext(ioDispatcher) {
            playlistDao.addTrackToPlaylist(
                PlaylistTrackCrossRef(
                    playlistId = playlistId,
                    trackId = trackId,
                    position = position,
                ),
            )
        }

    override suspend fun addTracksToPlaylist(playlistId: Long, trackIds: List<Long>, startPosition: Int) =
        withContext(ioDispatcher) {
            if (trackIds.isEmpty()) return@withContext
            val crossRefs = trackIds.distinct().mapIndexed { offset, trackId ->
                PlaylistTrackCrossRef(
                    playlistId = playlistId,
                    trackId = trackId,
                    position = startPosition + offset,
                )
            }
            crossRefs.chunked(900).forEach { chunk ->
                playlistDao.addTracksToPlaylist(chunk)
            }
        }

    override suspend fun removeTrackFromPlaylist(playlistId: Long, trackId: Long) =
        withContext(ioDispatcher) {
            playlistDao.removeTrackFromPlaylist(playlistId, trackId)
        }

    override suspend fun getTracksByIds(trackIds: List<Long>): List<MediaTrack> =
        withContext(ioDispatcher) {
            if (trackIds.isEmpty()) return@withContext emptyList()
            val byId = HashMap<Long, MediaTrack>(trackIds.size)
            trackIds.distinct().chunked(900).forEach { chunk ->
                trackDao.getTracksByIds(chunk).forEach { entity ->
                    byId[entity.id] = entity.toDomain()
                }
            }
            trackIds.mapNotNull { byId[it] }
        }

    override suspend fun getTrackLyrics(trackId: Long): String? =
        withContext(ioDispatcher) {
            trackLyricsDao.getLyrics(trackId)
        }

    override suspend fun saveTrackLyrics(trackId: Long, content: String) =
        withContext(ioDispatcher) {
            trackLyricsDao.upsertLyrics(
                TrackLyricsEntity(
                    trackId = trackId,
                    content = content.removePrefix("\uFEFF"),
                    updatedAtMs = System.currentTimeMillis(),
                ),
            )
        }

    override suspend fun deleteTrackLyrics(trackId: Long) =
        withContext(ioDispatcher) {
            trackLyricsDao.deleteLyrics(trackId)
        }

    /**
     * Escapes SQLite LIKE wildcard characters so user input containing '%', '_', or '\'
     * behaves as literal text matching without unexpected broadening or errors.
     */
    private fun escapeLikeQuery(raw: String): String =
        raw
            .replace("\\", "\\\\")
            .replace("%", "\\%")
            .replace("_", "\\_")
}
