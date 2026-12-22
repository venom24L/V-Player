package com.vplayer.core.data.repository

import com.vplayer.core.data.di.IoDispatcher
import com.vplayer.core.data.local.db.PlaylistDao
import com.vplayer.core.data.local.db.PlaylistEntity
import com.vplayer.core.data.local.db.PlaylistTrackCrossRef
import com.vplayer.core.data.local.db.TrackDao
import com.vplayer.core.data.local.db.TrackEntity
import com.vplayer.core.data.local.db.toDomain
import com.vplayer.core.data.local.mediastore.AudioScanResult
import com.vplayer.core.data.local.mediastore.AudioScanner
import com.vplayer.core.data.model.LibrarySyncResult
import com.vplayer.core.data.model.MediaFolder
import com.vplayer.core.data.model.MediaTrack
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
    fun observeAudioTracks(sortOption: TrackSortOption = TrackSortOption()): Flow<List<MediaTrack>>
    fun observeFolders(mediaType: MediaType = MediaType.AUDIO): Flow<List<MediaFolder>>
    fun observeTracksByFolder(
        folderPath: String,
        mediaType: MediaType = MediaType.AUDIO,
    ): Flow<List<MediaTrack>>
    fun observeTracksGroupedByFolder(
        mediaType: MediaType = MediaType.AUDIO,
    ): Flow<Map<MediaFolder, List<MediaTrack>>>
    fun observeFavoriteTracks(mediaType: MediaType = MediaType.AUDIO): Flow<List<MediaTrack>>
    fun observeMostPlayedTracks(
        limit: Int = 50,
        mediaType: MediaType = MediaType.AUDIO,
    ): Flow<List<MediaTrack>>
    fun observeRecentlyAddedTracks(
        limit: Int = 50,
        mediaType: MediaType = MediaType.AUDIO,
    ): Flow<List<MediaTrack>>
    fun searchTracks(
        query: String,
        mediaType: MediaType = MediaType.AUDIO,
    ): Flow<List<MediaTrack>>
    fun observePlaylists(): Flow<List<Playlist>>

    suspend fun refreshAudioLibrary(): LibrarySyncResult
    suspend fun ensureVideoTrackAndGetLastPosition(track: MediaTrack): Long
    suspend fun getLastPlayedPosition(trackId: Long): Long
    suspend fun updateLastPlayedPosition(trackId: Long, positionMs: Long)
    suspend fun incrementPlayCount(trackId: Long)
    suspend fun recordPlaybackProgress(trackId: Long, positionMs: Long, incrementPlayCount: Boolean)
    suspend fun setFavorite(trackId: Long, isFavorite: Boolean)
    suspend fun createPlaylist(name: String): Long
    suspend fun renamePlaylist(playlistId: Long, name: String)
    suspend fun deletePlaylist(playlistId: Long)
    suspend fun addTrackToPlaylist(playlistId: Long, trackId: Long, position: Int)
    suspend fun removeTrackFromPlaylist(playlistId: Long, trackId: Long)
}

@Singleton
class LocalMediaLibraryRepository @Inject constructor(
    private val trackDao: TrackDao,
    private val playlistDao: PlaylistDao,
    private val audioScanner: AudioScanner,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : MediaLibraryRepository {

    override fun observeAudioTracks(sortOption: TrackSortOption): Flow<List<MediaTrack>> {
        val type = MediaType.AUDIO.name
        val source = when (sortOption.sortBy) {
            TrackSortBy.NAME -> if (sortOption.direction == SortDirection.ASC) {
                trackDao.observeTracksByNameAsc(type)
            } else {
                trackDao.observeTracksByNameDesc(type)
            }

            TrackSortBy.DATE_ADDED -> if (sortOption.direction == SortDirection.ASC) {
                trackDao.observeTracksByDateAsc(type)
            } else {
                trackDao.observeTracksByDateDesc(type)
            }

            TrackSortBy.DURATION -> if (sortOption.direction == SortDirection.ASC) {
                trackDao.observeTracksByDurationAsc(type)
            } else {
                trackDao.observeTracksByDurationDesc(type)
            }

            TrackSortBy.SIZE -> if (sortOption.direction == SortDirection.ASC) {
                trackDao.observeTracksBySizeAsc(type)
            } else {
                trackDao.observeTracksBySizeDesc(type)
            }
        }
        return source
            .map { entities -> entities.map { it.toDomain() } }
            .flowOn(ioDispatcher)
    }

    override fun observeFolders(mediaType: MediaType): Flow<List<MediaFolder>> =
        trackDao.observeFolderSummaries(mediaType.name)
            .map { rows -> rows.map { it.toDomain() } }
            .flowOn(ioDispatcher)

    override fun observeTracksByFolder(
        folderPath: String,
        mediaType: MediaType,
    ): Flow<List<MediaTrack>> =
        trackDao.observeTracksByFolder(mediaType.name, folderPath)
            .map { entities -> entities.map { it.toDomain() } }
            .flowOn(ioDispatcher)

    override fun observeTracksGroupedByFolder(
        mediaType: MediaType,
    ): Flow<Map<MediaFolder, List<MediaTrack>>> =
        trackDao.observeTracksByNameAsc(mediaType.name)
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

    override fun observeFavoriteTracks(mediaType: MediaType): Flow<List<MediaTrack>> =
        trackDao.observeFavoriteTracks(mediaType.name)
            .map { entities -> entities.map { it.toDomain() } }
            .flowOn(ioDispatcher)

    override fun observeMostPlayedTracks(
        limit: Int,
        mediaType: MediaType,
    ): Flow<List<MediaTrack>> =
        trackDao.observeMostPlayedTracks(mediaType.name, limit.coerceAtLeast(1))
            .map { entities -> entities.map { it.toDomain() } }
            .flowOn(ioDispatcher)

    override fun observeRecentlyAddedTracks(
        limit: Int,
        mediaType: MediaType,
    ): Flow<List<MediaTrack>> =
        trackDao.observeRecentlyAddedTracks(mediaType.name, limit.coerceAtLeast(1))
            .map { entities -> entities.map { it.toDomain() } }
            .flowOn(ioDispatcher)

    override fun searchTracks(
        query: String,
        mediaType: MediaType,
    ): Flow<List<MediaTrack>> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            return trackDao.observeTracksByNameAsc(mediaType.name)
                .map { entities -> entities.map { it.toDomain() } }
                .flowOn(ioDispatcher)
        }
        val escaped = escapeLikeQuery(trimmed)
        return trackDao.searchTracks(escaped, mediaType.name)
            .map { entities -> entities.map { it.toDomain() } }
            .flowOn(ioDispatcher)
    }

    override fun observePlaylists(): Flow<List<Playlist>> =
        playlistDao.observePlaylistsWithTracks()
            .map { rows -> rows.map { it.toDomain() } }
            .flowOn(ioDispatcher)

    override suspend fun refreshAudioLibrary(): LibrarySyncResult = withContext(ioDispatcher) {
        when (val scanResult = audioScanner.scanAudioTracks()) {
            is AudioScanResult.PermissionDenied -> {
                // Permission denied: leave cached Room database untouched.
                LibrarySyncResult.PermissionDenied
            }

            is AudioScanResult.Failure -> {
                // Scan failed: leave cached Room database untouched.
                LibrarySyncResult.Error(
                    message = scanResult.message,
                    cause = scanResult.cause,
                )
            }

            is AudioScanResult.Success -> {
                try {
                    trackDao.syncTracksPreservingUserData(
                        mediaType = MediaType.AUDIO.name,
                        scannedTracks = scanResult.tracks,
                    )
                    LibrarySyncResult.Success(syncedTrackCount = scanResult.tracks.size)
                } catch (throwable: Throwable) {
                    LibrarySyncResult.Error(
                        message = throwable.localizedMessage ?: "تعذّرت مزامنة قاعدة البيانات المحلية",
                        cause = throwable,
                    )
                }
            }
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

    override suspend fun deletePlaylist(playlistId: Long) = withContext(ioDispatcher) {
        playlistDao.deletePlaylistById(playlistId)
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

    override suspend fun removeTrackFromPlaylist(playlistId: Long, trackId: Long) =
        withContext(ioDispatcher) {
            playlistDao.removeTrackFromPlaylist(playlistId, trackId)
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
