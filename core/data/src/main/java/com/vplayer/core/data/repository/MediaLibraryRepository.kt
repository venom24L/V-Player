package com.vplayer.core.data.repository

import android.content.ContentResolver
import android.content.Context
import com.vplayer.core.data.R as DataR
import dagger.hilt.android.qualifiers.ApplicationContext
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import com.vplayer.core.data.di.IoDispatcher
import com.vplayer.core.data.local.db.BookmarkDao
import com.vplayer.core.data.local.db.BookmarkEntity
import com.vplayer.core.data.local.db.HiddenTrackKey
import com.vplayer.core.data.local.db.PlaylistDao
import com.vplayer.core.data.local.db.PlaylistEntity
import com.vplayer.core.data.local.db.PlaylistTrackCrossRef
import com.vplayer.core.data.local.db.TrackDao
import com.vplayer.core.data.local.db.TrackEntity
import com.vplayer.core.data.local.db.TrackFingerprint
import com.vplayer.core.data.local.db.TrackLyricsDao
import com.vplayer.core.data.local.db.TrackLyricsEntity
import com.vplayer.core.data.local.db.TrackOverrideDao
import com.vplayer.core.data.local.db.TrackOverrideEntity
import com.vplayer.core.data.local.db.TrackStatsDao
import com.vplayer.core.data.local.db.toDomain
import com.vplayer.core.data.local.db.toDomainWithOverride
import com.vplayer.core.data.local.mediastore.AudioFileEditFailureKind
import com.vplayer.core.data.local.mediastore.AudioFileTitleUpdater
import com.vplayer.core.data.local.mediastore.AudioFileUpdateResult
import com.vplayer.core.data.local.mediastore.AudioScanner
import com.vplayer.core.data.local.mediastore.EmbeddedTrackArtwork
import com.vplayer.core.data.local.mediastore.IncrementalAudioScanResult
import com.vplayer.core.data.local.mediastore.SafHiddenAudioScanner
import com.vplayer.core.data.local.mediastore.SafScanResult
import com.vplayer.core.data.local.mediastore.TrackCoverStorage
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
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

sealed interface TrackCoverAction {
    data object Keep : TrackCoverAction
    data class ReplaceWithUri(val uriString: String) : TrackCoverAction
    data object Remove : TrackCoverAction
}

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

    // Track stats (manual play counts, last manual played, hasLyrics) — query limit 100, never pruned
    fun observeTrackStats(trackId: Long): Flow<com.vplayer.core.data.model.TrackStats?> =
        kotlinx.coroutines.flow.flowOf(null)
    suspend fun getTrackStats(trackId: Long): com.vplayer.core.data.model.TrackStats? = null
    fun observeTopTrackStats(limit: Int = 100): Flow<List<com.vplayer.core.data.model.TrackStats>> =
        kotlinx.coroutines.flow.flowOf(emptyList())
    fun observeTopManualPlayedTracks(
        limit: Int = 100,
        mediaType: MediaType = MediaType.AUDIO,
        includeShortAudio: Boolean = false,
        includeSystemHidden: Boolean = false,
    ): Flow<List<MediaTrack>> = kotlinx.coroutines.flow.flowOf(emptyList())
    fun observeMostPlayedWithCounts(
        limit: Int = 100,
        mediaType: MediaType = MediaType.AUDIO,
        includeShortAudio: Boolean = false,
        includeSystemHidden: Boolean = false,
    ): Flow<List<com.vplayer.core.data.model.MostPlayedTrack>> = kotlinx.coroutines.flow.flowOf(emptyList())
    fun observeTracksWithLyrics(
        mediaType: MediaType = MediaType.AUDIO,
        includeShortAudio: Boolean = false,
        includeSystemHidden: Boolean = false,
    ): Flow<List<MediaTrack>> = kotlinx.coroutines.flow.flowOf(emptyList())
    fun observeRecentlyPlayedTracks(
        limit: Int = 100,
        mediaType: MediaType = MediaType.AUDIO,
        includeShortAudio: Boolean = false,
        includeSystemHidden: Boolean = false,
    ): Flow<List<com.vplayer.core.data.model.MostPlayedTrack>> = kotlinx.coroutines.flow.flowOf(emptyList())
    suspend fun scanLibraryLyrics(
        safFolderUris: Set<String> = emptySet(),
    ): com.vplayer.core.data.local.lyrics.LyricsScanSummary =
        com.vplayer.core.data.local.lyrics.LyricsScanSummary(0, 0, 0, 0)
    suspend fun markTrackHasLyrics(
        trackId: Long,
        hasLyrics: Boolean,
        lyricsDismissed: Boolean? = null,
    ) {}
    suspend fun recordManualPlay(trackId: Long, playedAtMs: Long = System.currentTimeMillis()) {}

    // Track overrides (customTitle, fontKey, coverPath, edgeSoftness)
    fun observeAllTrackOverrides(): Flow<Map<Long, com.vplayer.core.data.model.TrackOverride>> =
        kotlinx.coroutines.flow.flowOf(emptyMap())
    fun observeTrackOverride(trackId: Long): Flow<com.vplayer.core.data.model.TrackOverride?> =
        kotlinx.coroutines.flow.flowOf(null)
    suspend fun getTrackOverride(trackId: Long): com.vplayer.core.data.model.TrackOverride? = null
    suspend fun saveTrackOverride(override: com.vplayer.core.data.model.TrackOverride) {}
    suspend fun updateTrackTitleAndFont(trackId: Long, customTitle: String?, fontKey: String?) {}
    suspend fun updateTrackVisualOverride(
        trackId: Long,
        customTitle: String?,
        fontKey: String?,
        coverAction: TrackCoverAction = TrackCoverAction.Keep,
        edgeSoftness: Float? = null,
    ): com.vplayer.core.data.model.TrackOverride? = null
    suspend fun resetTrackTitleAndFont(trackId: Long) {}
    suspend fun deleteTrackOverride(trackId: Long) {}
    val isFileEditInProgress: kotlinx.coroutines.flow.StateFlow<Boolean>
        get() = NEVER_EDITING_FLOW

    suspend fun applyTrackTitleToFile(
        track: MediaTrack,
        newTitle: String,
        fontKey: String?,
        beforeReplaceOriginal: suspend () -> Unit = {},
        onRollbackAfterPrepare: suspend () -> Unit = {},
        pickedCoverUri: String? = null,
        removeCover: Boolean = false,
        edgeSoftness: Float? = null,
        donorTrackIds: List<Long> = emptyList(),
        renameFile: Boolean = false,
        writePermissionGranted: Boolean = false,
    ): AudioFileUpdateResult = AudioFileUpdateResult.Failure(
        kind = AudioFileEditFailureKind.IO_OR_VERIFICATION_FAILED,
        message = "File editing not available",
    )

    suspend fun applyTrackLyricsToFile(
        track: MediaTrack,
        lyricsText: String,
        beforeReplaceOriginal: suspend () -> Unit = {},
        onRollbackAfterPrepare: suspend () -> Unit = {},
        donorTrackIds: List<Long> = emptyList(),
        writePermissionGranted: Boolean = false,
    ): AudioFileUpdateResult = AudioFileUpdateResult.Failure(
        kind = AudioFileEditFailureKind.IO_OR_VERIFICATION_FAILED,
        message = "File editing not available",
    )

    suspend fun retryPendingFileEditMetadata(
        track: MediaTrack,
        targetUri: String,
        pendingValues: android.content.ContentValues,
        fontKey: String?,
        coverChangedInFile: Boolean,
        removeCover: Boolean,
        edgeSoftness: Float?,
        originalDateAddedSec: Long = 0L,
        originalDateModifiedSec: Long = 0L,
        clearPending: Boolean = false,
        expectedTitle: String = "",
        expectedFileName: String = "",
        expectedSizeBytes: Long = 0L,
        backupFilePath: String? = null,
        workingFilePath: String? = null,
        beforeLastModifiedMs: Long = 0L,
        candidatePaths: List<String> = emptyList(),
        donorTrackIds: List<Long> = emptyList(),
    ): AudioFileUpdateResult = AudioFileUpdateResult.Failure(
        kind = AudioFileEditFailureKind.IO_OR_VERIFICATION_FAILED,
        message = "File editing not available",
    )

    suspend fun reconcileRenamedTrackInDb(
        oldTrackIds: List<Long>,
        newTrackId: Long,
        newUri: String? = null,
    ) {}

    suspend fun restoreFileEditBackup(
        backupFilePath: String,
        targetUri: String,
        originalFileName: String = "",
        originalTitle: String = "",
        isSafTrack: Boolean = false,
    ): Boolean = false

    fun resolveCurrentTrackId(trackId: Long): Long = trackId

    suspend fun resolveLatestTrack(track: MediaTrack): MediaTrack = track

    suspend fun resolveLatestQueue(tracks: List<MediaTrack>): List<MediaTrack> = tracks

    companion object {
        private val NEVER_EDITING_FLOW: kotlinx.coroutines.flow.StateFlow<Boolean> =
            kotlinx.coroutines.flow.MutableStateFlow(false)
    }

    // Bookmarks
    fun observeBookmarks(trackId: Long): Flow<List<com.vplayer.core.data.model.TrackBookmark>> =
        kotlinx.coroutines.flow.flowOf(emptyList())
    suspend fun getBookmarks(trackId: Long): List<com.vplayer.core.data.model.TrackBookmark> = emptyList()
    suspend fun addBookmark(trackId: Long, positionMs: Long): Long = -1L
    suspend fun saveTrackBookmark(trackId: Long, positionMs: Long): Long = -1L
    suspend fun clearTrackBookmarks(trackId: Long) {}
    suspend fun deleteBookmark(bookmarkId: Long) {}
    suspend fun deleteBookmarkAt(trackId: Long, positionMs: Long) {}
}

@Singleton
class LocalMediaLibraryRepository @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val trackDao: TrackDao,
    private val playlistDao: PlaylistDao,
    private val trackLyricsDao: TrackLyricsDao,
    private val trackStatsDao: TrackStatsDao,
    private val trackOverrideDao: TrackOverrideDao,
    private val bookmarkDao: BookmarkDao,
    private val audioScanner: AudioScanner,
    private val safHiddenAudioScanner: SafHiddenAudioScanner,
    private val contentResolver: ContentResolver,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    private val audioFileTitleUpdater: AudioFileTitleUpdater?,
) : MediaLibraryRepository {

    constructor(
        context: Context,
        trackDao: TrackDao,
        playlistDao: PlaylistDao,
        trackLyricsDao: TrackLyricsDao,
        trackStatsDao: TrackStatsDao,
        trackOverrideDao: TrackOverrideDao,
        bookmarkDao: BookmarkDao,
        audioScanner: AudioScanner,
        safHiddenAudioScanner: SafHiddenAudioScanner,
        contentResolver: ContentResolver,
        ioDispatcher: CoroutineDispatcher,
    ) : this(
        context = context,
        trackDao = trackDao,
        playlistDao = playlistDao,
        trackLyricsDao = trackLyricsDao,
        trackStatsDao = trackStatsDao,
        trackOverrideDao = trackOverrideDao,
        bookmarkDao = bookmarkDao,
        audioScanner = audioScanner,
        safHiddenAudioScanner = safHiddenAudioScanner,
        contentResolver = contentResolver,
        ioDispatcher = ioDispatcher,
        audioFileTitleUpdater = null,
    )

    private val librarySyncAndEditMutex = Mutex()
    private val activeEditCount = java.util.concurrent.atomic.AtomicInteger(0)
    private val _isFileEditInProgress = kotlinx.coroutines.flow.MutableStateFlow(false)
    override val isFileEditInProgress: kotlinx.coroutines.flow.StateFlow<Boolean> = _isFileEditInProgress

    private val activeEditTrackIds = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()
    private val recentEditExpiryByTrackId = java.util.concurrent.ConcurrentHashMap<Long, Long>()
    private val renamedTrackIdMap = java.util.concurrent.ConcurrentHashMap<Long, Long>()
    private val renamedTrackSnapshotByNewId = java.util.concurrent.ConcurrentHashMap<Long, MediaTrack>()

    override fun resolveCurrentTrackId(trackId: Long): Long {
        var current = trackId
        val visited = HashSet<Long>(4)
        while (visited.add(current)) {
            val next = renamedTrackIdMap[current] ?: break
            if (next <= 0L || next == current) break
            current = next
        }
        return current
    }

    override suspend fun resolveLatestTrack(track: MediaTrack): MediaTrack =
        withContext(ioDispatcher) {
            val targetId = resolveCurrentTrackId(track.id)
            if (targetId == track.id) return@withContext track
            val fromDb = runCatching { getTracksByIds(listOf(targetId)).firstOrNull() }.getOrNull()
            fromDb ?: renamedTrackSnapshotByNewId[targetId] ?: track
        }

    override suspend fun resolveLatestQueue(tracks: List<MediaTrack>): List<MediaTrack> =
        withContext(ioDispatcher) {
            if (tracks.isEmpty()) return@withContext tracks
            val remappedIds = tracks.map { resolveCurrentTrackId(it.id) }
            val changedIds = remappedIds.filterIndexed { index, newId -> newId != tracks[index].id }.distinct()
            if (changedIds.isEmpty()) return@withContext tracks
            val freshById = runCatching { getTracksByIds(changedIds) }
                .getOrDefault(emptyList())
                .associateBy { it.id }
            tracks.mapIndexed { index, item ->
                val targetId = remappedIds[index]
                if (targetId == item.id) {
                    item
                } else {
                    freshById[targetId] ?: renamedTrackSnapshotByNewId[targetId] ?: item
                }
            }
        }

    override suspend fun restoreFileEditBackup(
        backupFilePath: String,
        targetUri: String,
        originalFileName: String,
        originalTitle: String,
        isSafTrack: Boolean,
    ): Boolean = withContext(ioDispatcher) {
        val updater = audioFileTitleUpdater ?: return@withContext false
        updater.restoreBackupToUri(
            backupFilePath = backupFilePath,
            targetUriString = targetUri,
            originalFileName = originalFileName,
            originalTitle = originalTitle,
            isSafTrack = isSafTrack,
        )
    }

    private fun currentProtectedEditIds(nowMs: Long = System.currentTimeMillis()): Set<Long> {
        val protectedIds = HashSet<Long>(activeEditTrackIds)
        val it = recentEditExpiryByTrackId.entries.iterator()
        while (it.hasNext()) {
            val entry = it.next()
            if (entry.value > nowMs) {
                protectedIds.add(entry.key)
            } else {
                it.remove()
            }
        }
        return protectedIds
    }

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
            .withOverrides()
            .let { flow ->
                if (sortOption.sortBy == TrackSortBy.NAME) {
                    flow.map { list ->
                        if (sortOption.direction == SortDirection.ASC) {
                            list.sortedBy { it.title.lowercase() }
                        } else {
                            list.sortedByDescending { it.title.lowercase() }
                        }
                    }
                } else {
                    flow
                }
            }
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
            .withOverrides()
            .flowOn(ioDispatcher)

    override fun observeTracksGroupedByFolder(
        mediaType: MediaType,
        includeShortAudio: Boolean,
        includeSystemHidden: Boolean,
    ): Flow<Map<MediaFolder, List<MediaTrack>>> =
        trackDao.observeTracksByNameAsc(mediaType.name, includeShortAudio, includeSystemHidden)
            .withOverrides()
            .map { domainTracks ->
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
            .withOverrides()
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
            .withOverrides()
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
            .withOverrides()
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
                .withOverrides()
                .map { list -> list.sortedBy { it.title.lowercase() } }
                .flowOn(ioDispatcher)
        }
        val escaped = escapeLikeQuery(trimmed)
        return trackDao.searchTracks(
            escapedQuery = escaped,
            mediaType = mediaType.name,
            includeShort = includeShortAudio,
            includeSystemHidden = includeSystemHidden,
        )
            .withOverrides()
            .flowOn(ioDispatcher)
    }

    override fun observeHiddenTracks(mediaType: MediaType): Flow<List<MediaTrack>> =
        trackDao.observeHiddenTracks(mediaType.name)
            .withOverrides()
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
            .withOverrides()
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
            if (activeEditCount.get() > 0) {
                com.vplayer.core.data.logging.AppErrorLog.info(
                    tag = "LibrarySync",
                    message = "Skipped LibrarySync while a file edit is in progress",
                )
                return@withContext LibrarySyncResult.Success(syncedTrackCount = 0)
            }
            librarySyncAndEditMutex.withLock {
                if (activeEditCount.get() > 0) {
                    com.vplayer.core.data.logging.AppErrorLog.info(
                        tag = "LibrarySync",
                        message = "Skipped LibrarySync while a file edit is in progress",
                    )
                    return@withLock LibrarySyncResult.Success(syncedTrackCount = 0)
                }
                val existingRows = runCatching {
                    trackDao.getTracksByTypeAndSource(
                        mediaType = MediaType.AUDIO.name,
                        source = MediaTrackSource.MEDIASTORE.name,
                    )
                }.getOrDefault(emptyList())
                val existingById = existingRows.associateBy { it.id }
                val nonAudioTrackIds = runCatching {
                    trackDao.getTrackIdsOutsideTypeAndSource(
                        mediaType = MediaType.AUDIO.name,
                        source = MediaTrackSource.MEDIASTORE.name,
                    ).toHashSet()
                }.getOrDefault(emptySet())
                val preSupersededOldIds = renamedTrackIdMap.keys.filterTo(HashSet()) { oldId ->
                    val targetId = resolveCurrentTrackId(oldId)
                    targetId != oldId && targetId in existingById
                }
                val ignoredTrackIds = if (nonAudioTrackIds.isEmpty() && preSupersededOldIds.isEmpty()) {
                    emptySet()
                } else {
                    HashSet<Long>(nonAudioTrackIds.size + preSupersededOldIds.size).apply {
                        addAll(nonAudioTrackIds)
                        addAll(preSupersededOldIds)
                    }
                }

                when (
                    val scanResult = audioScanner.scanAudioTracksIncremental(
                        existingById = existingById,
                        includeShortAudio = includeShortAudio,
                        ignoredTrackIds = ignoredTrackIds,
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
                            val activeEditIds = currentProtectedEditIds()

                            // Old MediaStore IDs whose migrated successor is already present in MediaStore
                            // must never be re-inserted or kept alive alongside the edited target row.
                            val supersededOldIdToKeeper = HashMap<Long, Long>()
                            for ((oldId, _) in renamedTrackIdMap.entries) {
                                val resolvedTargetId = resolveCurrentTrackId(oldId)
                                if (resolvedTargetId != oldId && resolvedTargetId in scanResult.presentTrackIds) {
                                    supersededOldIdToKeeper[oldId] = resolvedTargetId
                                }
                            }
                            val nonSupersededNewTracks = if (supersededOldIdToKeeper.isEmpty()) {
                                scanResult.newTracks
                            } else {
                                scanResult.newTracks.filter { it.id !in supersededOldIdToKeeper }
                            }
                            // Any candidate new track that collides with a present existing Room row on canonical
                            // URI or normalized (folderPath, fileName) and would be immediately dropped by
                            // TrackIdentityDeduplicator must not be inserted+deleted every sync as added=1.
                            val redundantNewIds = if (nonSupersededNewTracks.isEmpty()) {
                                emptySet()
                            } else {
                                val existingActivePresent = existingRows.filter {
                                    !it.isTrashed && it.id in scanResult.presentTrackIds
                                }
                                val existingUriKeys = existingActivePresent.mapNotNullTo(HashSet()) {
                                    com.vplayer.core.data.local.db.TrackIdentityDeduplicator.canonicalMediaStoreUriKey(it.uri)
                                }
                                val existingPathKeys = existingActivePresent.mapNotNullTo(HashSet()) {
                                    com.vplayer.core.data.local.db.TrackIdentityDeduplicator.normalizedFolderFileKey(
                                        it.folderPath,
                                        it.fileName,
                                    )
                                }
                                val blockedIds = HashSet<Long>()
                                val remainingNew = ArrayList<TrackEntity>(nonSupersededNewTracks.size)
                                for (cand in nonSupersededNewTracks) {
                                    val uriKey = com.vplayer.core.data.local.db.TrackIdentityDeduplicator.canonicalMediaStoreUriKey(cand.uri)
                                    val pathKey = com.vplayer.core.data.local.db.TrackIdentityDeduplicator.normalizedFolderFileKey(
                                        cand.folderPath,
                                        cand.fileName,
                                    )
                                    if ((uriKey != null && uriKey in existingUriKeys) ||
                                        (pathKey != null && pathKey in existingPathKeys)
                                    ) {
                                        blockedIds.add(cand.id)
                                    } else {
                                        remainingNew.add(cand)
                                    }
                                }
                                if (remainingNew.size > 1) {
                                    val groups = com.vplayer.core.data.local.db.TrackIdentityDeduplicator.findDuplicateGroups(
                                        tracks = remainingNew,
                                        presentMediaStoreIds = scanResult.presentTrackIds,
                                    )
                                    groups.flatMap { it.duplicates }.forEach { blockedIds.add(it.id) }
                                }
                                blockedIds
                            }
                            val filteredNewTracks = if (redundantNewIds.isEmpty()) {
                                nonSupersededNewTracks
                            } else {
                                nonSupersededNewTracks.filter { it.id !in redundantNewIds }
                            }
                            val filteredUpdatedTracks = if (supersededOldIdToKeeper.isEmpty()) {
                                scanResult.updatedTracks
                            } else {
                                scanResult.updatedTracks.filter { it.id !in supersededOldIdToKeeper }
                            }
                            val safeDeletedIds = scanResult.deletedIds.filter { deletedId ->
                                if (deletedId in supersededOldIdToKeeper) {
                                    // Will be merged into keeper via mergeExplicitDonorTrackIntoTarget below
                                    // so user data is preserved before removing the stale Room row.
                                    return@filter false
                                }
                                val existingRow = existingById[deletedId]
                                if (!includeShortAudio &&
                                    existingRow != null &&
                                    existingRow.duration < AudioScanner.MIN_AUDIO_DURATION_MS
                                ) {
                                    // The query excluded DURATION < MIN_AUDIO_DURATION_MS, so absence
                                    // from the cursor does not mean the file was deleted on disk.
                                    // Keeping the row preserves hidden status, favorites, stats, and lyrics.
                                    return@filter false
                                }
                                val keepForEdit = deletedId in activeEditIds
                                if (keepForEdit) {
                                    com.vplayer.core.data.logging.AppErrorLog.info(
                                        tag = "LibrarySync",
                                        message = "Skipped deletion of trackId=$deletedId during active/recent file edit",
                                    )
                                }
                                deletedId !in scannedTrashedIds && deletedId !in pendingTrashIds && !keepForEdit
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
                            val applyResult = if (filteredNewTracks.isNotEmpty() ||
                                filteredUpdatedTracks.isNotEmpty() ||
                                safeDeletedIds.isNotEmpty()
                            ) {
                                val syncResult = trackDao.applyIncrementalSync(
                                    newTracks = filteredNewTracks,
                                    updatedTracks = filteredUpdatedTracks,
                                    deletedIds = safeDeletedIds,
                                )
                                relinkUserDataForTracks(filteredNewTracks)
                                relinkUserDataForTracks(filteredUpdatedTracks)
                                syncResult
                            } else {
                                null
                            }
                            var aliasMergedCount = 0
                            for ((oldId, keeperId) in supersededOldIdToKeeper) {
                                aliasMergedCount += runCatching {
                                    trackDao.mergeExplicitDonorTrackIntoTarget(
                                        keeperId = keeperId,
                                        donorId = oldId,
                                    )
                                }.getOrDefault(0)
                            }
                            val dedupRemovedIds = runCatching {
                                trackDao.deduplicateMediaStoreAudioTracksDetailed(
                                    presentMediaStoreIds = scanResult.presentTrackIds,
                                )
                            }.getOrDefault(emptySet())
                            val dedupRemoved = aliasMergedCount + dedupRemovedIds.size
                            if (dedupRemoved > 0) {
                                com.vplayer.core.data.logging.AppErrorLog.info(
                                    tag = "LibrarySync",
                                    message = "Cleaned $dedupRemoved duplicate Room audio record(s) (no device files deleted)",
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
                            val actualAddedCount = applyResult?.insertedIds?.count { it !in dedupRemovedIds } ?: 0
                            val actualStats = scanResult.stats.copy(
                                addedCount = actualAddedCount,
                                updatedCount = applyResult?.updatedCount ?: 0,
                                deletedCount = applyResult?.deletedCount ?: 0,
                            )
                            com.vplayer.core.data.logging.AppErrorLog.info(
                                tag = "LibrarySync",
                                message = actualStats.toLogMessage(),
                            )
                            LibrarySyncResult.Success(syncedTrackCount = actualStats.scannedCount)
                        } catch (throwable: Throwable) {
                            LibrarySyncResult.Error(
                                message = throwable.localizedMessage ?: context.getString(DataR.string.error_db_sync_failed),
                                cause = throwable,
                            )
                        }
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
                            relinkUserDataForTracks(scanResult.tracks)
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
            .withOverrides()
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
                val overridesById = trackOverrideDao.getByTrackIds(chunk).associateBy { it.trackId }
                trackDao.getTracksByIds(chunk).forEach { entity ->
                    byId[entity.id] = entity.toDomainWithOverride(overridesById[entity.id])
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
            val cleaned = content.removePrefix("\uFEFF")
            trackLyricsDao.upsertLyrics(
                TrackLyricsEntity(
                    trackId = trackId,
                    content = cleaned,
                    updatedAtMs = System.currentTimeMillis(),
                ),
            )
            val fingerprint = trackDao.getTrackById(trackId)?.let(TrackFingerprint::fromTrack).orEmpty()
            trackStatsDao.setHasLyrics(
                trackId = trackId,
                fingerprint = fingerprint,
                hasLyrics = cleaned.isNotBlank(),
                lyricsDismissed = if (cleaned.isNotBlank()) false else null,
            )
        }

    override suspend fun deleteTrackLyrics(trackId: Long) =
        withContext(ioDispatcher) {
            trackLyricsDao.deleteLyrics(trackId)
            val fingerprint = trackDao.getTrackById(trackId)?.let(TrackFingerprint::fromTrack).orEmpty()
            trackStatsDao.setHasLyrics(
                trackId = trackId,
                fingerprint = fingerprint,
                hasLyrics = false,
                lyricsDismissed = true,
            )
        }

    override fun observeTrackStats(trackId: Long): Flow<com.vplayer.core.data.model.TrackStats?> =
        trackStatsDao.observeByTrackId(trackId)
            .map { it?.toDomain() }
            .flowOn(ioDispatcher)

    override suspend fun getTrackStats(trackId: Long): com.vplayer.core.data.model.TrackStats? =
        withContext(ioDispatcher) {
            trackStatsDao.getByTrackId(trackId)?.toDomain()
        }

    override fun observeTopTrackStats(limit: Int): Flow<List<com.vplayer.core.data.model.TrackStats>> =
        trackStatsDao.observeTopStats(limit = limit.coerceAtLeast(1))
            .map { list -> list.map { it.toDomain() } }
            .flowOn(ioDispatcher)

    override fun observeTopManualPlayedTracks(
        limit: Int,
        mediaType: MediaType,
        includeShortAudio: Boolean,
        includeSystemHidden: Boolean,
    ): Flow<List<MediaTrack>> =
        trackStatsDao.observeTopManualPlayedTracks(
            mediaType = mediaType.name,
            limit = limit.coerceAtLeast(1),
            includeShort = includeShortAudio,
            includeSystemHidden = includeSystemHidden,
        )
            .withOverrides()
            .flowOn(ioDispatcher)

    override fun observeMostPlayedWithCounts(
        limit: Int,
        mediaType: MediaType,
        includeShortAudio: Boolean,
        includeSystemHidden: Boolean,
    ): Flow<List<com.vplayer.core.data.model.MostPlayedTrack>> =
        trackStatsDao.observeTopMostPlayedRows(
            mediaType = mediaType.name,
            limit = limit.coerceAtLeast(1),
            includeShort = includeShortAudio,
            includeSystemHidden = includeSystemHidden,
        )
            .withMostPlayedOverrides()
            .flowOn(ioDispatcher)

    override fun observeTracksWithLyrics(
        mediaType: MediaType,
        includeShortAudio: Boolean,
        includeSystemHidden: Boolean,
    ): Flow<List<MediaTrack>> =
        trackStatsDao.observeTracksWithLyrics(
            mediaType = mediaType.name,
            includeShort = includeShortAudio,
            includeSystemHidden = includeSystemHidden,
        )
            .withOverrides()
            .flowOn(ioDispatcher)

    override fun observeRecentlyPlayedTracks(
        limit: Int,
        mediaType: MediaType,
        includeShortAudio: Boolean,
        includeSystemHidden: Boolean,
    ): Flow<List<com.vplayer.core.data.model.MostPlayedTrack>> =
        trackStatsDao.observeRecentlyPlayedRows(
            mediaType = mediaType.name,
            limit = limit.coerceAtLeast(1),
            includeShort = includeShortAudio,
            includeSystemHidden = includeSystemHidden,
        )
            .withMostPlayedOverrides()
            .flowOn(ioDispatcher)

    override suspend fun scanLibraryLyrics(
        safFolderUris: Set<String>,
    ): com.vplayer.core.data.local.lyrics.LyricsScanSummary {
        val prefs = withContext(ioDispatcher) {
            context.getSharedPreferences(LYRICS_SCANNER_PREFS_NAME, Context.MODE_PRIVATE)
        }
        val storedVersion = prefs.getInt(KEY_LYRICS_SCANNER_VERSION, 0)
        val forceRescanMissing = storedVersion < CURRENT_LYRICS_SCANNER_VERSION
        val summary = com.vplayer.core.data.local.lyrics.LyricsLibraryScanner(
            contentResolver = contentResolver,
            trackDao = trackDao,
            trackLyricsDao = trackLyricsDao,
            trackStatsDao = trackStatsDao,
            ioDispatcher = ioDispatcher,
        ).scanIncremental(
            safFolderUris = safFolderUris,
            forceRescanMissing = forceRescanMissing,
        )
        if (forceRescanMissing) {
            withContext(ioDispatcher) {
                prefs.edit().putInt(KEY_LYRICS_SCANNER_VERSION, CURRENT_LYRICS_SCANNER_VERSION).apply()
            }
        }
        return summary
    }

    override suspend fun markTrackHasLyrics(
        trackId: Long,
        hasLyrics: Boolean,
        lyricsDismissed: Boolean?,
    ) = withContext(ioDispatcher) {
        val fingerprint = trackDao.getTrackById(trackId)?.let(TrackFingerprint::fromTrack).orEmpty()
        trackStatsDao.setHasLyrics(
            trackId = trackId,
            fingerprint = fingerprint,
            hasLyrics = hasLyrics,
            lyricsDismissed = lyricsDismissed,
        )
    }

    override suspend fun recordManualPlay(trackId: Long, playedAtMs: Long) =
        withContext(ioDispatcher) {
            val fingerprint = trackDao.getTrackById(trackId)?.let(TrackFingerprint::fromTrack).orEmpty()
            trackStatsDao.recordManualPlay(
                trackId = trackId,
                fingerprint = fingerprint,
                playedAtMs = playedAtMs,
            )
        }

    override fun observeAllTrackOverrides(): Flow<Map<Long, com.vplayer.core.data.model.TrackOverride>> =
        trackOverrideDao.observeAll()
            .map { list -> list.associate { it.trackId to it.toDomain() } }
            .distinctUntilChanged()
            .flowOn(ioDispatcher)

    override fun observeTrackOverride(trackId: Long): Flow<com.vplayer.core.data.model.TrackOverride?> =
        trackOverrideDao.observeByTrackId(trackId)
            .map { it?.toDomain() }
            .flowOn(ioDispatcher)

    override suspend fun getTrackOverride(trackId: Long): com.vplayer.core.data.model.TrackOverride? =
        withContext(ioDispatcher) {
            trackOverrideDao.getByTrackId(trackId)?.toDomain()
        }

    override suspend fun saveTrackOverride(override: com.vplayer.core.data.model.TrackOverride) =
        withContext(ioDispatcher) {
            val resolvedFingerprint = override.fingerprint.ifBlank {
                trackDao.getTrackById(override.trackId)?.let(TrackFingerprint::fromTrack).orEmpty()
            }
            trackOverrideDao.upsert(
                TrackOverrideEntity(
                    trackId = override.trackId,
                    fingerprint = resolvedFingerprint,
                    customTitle = override.customTitle,
                    fontKey = override.fontKey,
                    coverPath = override.coverPath,
                    edgeSoftness = override.edgeSoftness,
                ),
            )
        }

    override suspend fun updateTrackTitleAndFont(
        trackId: Long,
        customTitle: String?,
        fontKey: String?,
    ) = withContext(ioDispatcher) {
        val existing = trackOverrideDao.getByTrackId(trackId)
        val trackEntity = trackDao.getTrackById(trackId)
        val originalTitle = trackEntity?.title.orEmpty()
        val normalizedTitle = customTitle
            ?.trim()
            ?.takeIf { it.isNotEmpty() && (originalTitle.isEmpty() || it != originalTitle) }
        val normalizedFontKey = fontKey?.trim()?.takeIf { it.isNotEmpty() }
        val preservedCoverPath = existing?.coverPath
        val preservedEdgeSoftness = existing?.edgeSoftness

        if (
            normalizedTitle == null &&
            normalizedFontKey == null &&
            preservedCoverPath.isNullOrBlank() &&
            preservedEdgeSoftness == null
        ) {
            trackOverrideDao.deleteByTrackId(trackId)
        } else {
            val resolvedFingerprint = existing?.fingerprint?.ifBlank { null }
                ?: trackEntity?.let(TrackFingerprint::fromTrack).orEmpty()
            trackOverrideDao.upsert(
                TrackOverrideEntity(
                    trackId = trackId,
                    fingerprint = resolvedFingerprint,
                    customTitle = normalizedTitle,
                    fontKey = normalizedFontKey,
                    coverPath = preservedCoverPath,
                    edgeSoftness = preservedEdgeSoftness,
                ),
            )
        }
    }

    override suspend fun updateTrackVisualOverride(
        trackId: Long,
        customTitle: String?,
        fontKey: String?,
        coverAction: TrackCoverAction,
        edgeSoftness: Float?,
    ): com.vplayer.core.data.model.TrackOverride? = withContext(ioDispatcher) {
        val existing = trackOverrideDao.getByTrackId(trackId)
        val trackEntity = trackDao.getTrackById(trackId)
        val originalTitle = trackEntity?.title.orEmpty()
        val normalizedTitle = customTitle
            ?.trim()
            ?.takeIf { it.isNotEmpty() && (originalTitle.isEmpty() || it != originalTitle) }
        val normalizedFontKey = fontKey?.trim()?.takeIf { it.isNotEmpty() }

        val resolvedCoverPath: String? = when (coverAction) {
            TrackCoverAction.Keep -> existing?.coverPath?.trim()?.takeIf { it.isNotEmpty() }
            TrackCoverAction.Remove -> null
            is TrackCoverAction.ReplaceWithUri -> {
                val parsedUri = runCatching { Uri.parse(coverAction.uriString) }.getOrNull()
                val copiedPath = parsedUri?.let {
                    TrackCoverStorage.copyAndDownscale(
                        context = context,
                        trackId = trackId,
                        sourceUri = it,
                    )
                }
                copiedPath ?: existing?.coverPath?.trim()?.takeIf { it.isNotEmpty() }
            }
        }

        val resolvedEdgeSoftness: Float? = when (coverAction) {
            TrackCoverAction.Remove -> null
            else -> (edgeSoftness ?: existing?.edgeSoftness)?.coerceIn(0f, 1f)?.takeIf { it > 0.005f }
        }

        val savedEntity: TrackOverrideEntity? = if (
            normalizedTitle == null &&
            normalizedFontKey == null &&
            resolvedCoverPath == null &&
            resolvedEdgeSoftness == null
        ) {
            trackOverrideDao.deleteByTrackId(trackId)
            null
        } else {
            val resolvedFingerprint = existing?.fingerprint?.ifBlank { null }
                ?: trackEntity?.let(TrackFingerprint::fromTrack).orEmpty()
            val entity = TrackOverrideEntity(
                trackId = trackId,
                fingerprint = resolvedFingerprint,
                customTitle = normalizedTitle,
                fontKey = normalizedFontKey,
                coverPath = resolvedCoverPath,
                edgeSoftness = resolvedEdgeSoftness,
            )
            trackOverrideDao.upsert(entity)
            entity
        }

        if (coverAction != TrackCoverAction.Keep) {
            val referenced = trackOverrideDao.getAllCoverPaths().toSet()
            TrackCoverStorage.deleteUnusedCoverFiles(context = context, referencedPaths = referenced)
        }

        savedEntity?.toDomain()
    }

    override suspend fun resetTrackTitleAndFont(trackId: Long) =
        updateTrackTitleAndFont(trackId = trackId, customTitle = null, fontKey = null)

    override suspend fun deleteTrackOverride(trackId: Long) =
        withContext(ioDispatcher) {
            trackOverrideDao.deleteByTrackId(trackId)
            val referenced = trackOverrideDao.getAllCoverPaths().toSet()
            TrackCoverStorage.deleteUnusedCoverFiles(context = context, referencedPaths = referenced)
            Unit
        }

    override suspend fun reconcileRenamedTrackInDb(
        oldTrackIds: List<Long>,
        newTrackId: Long,
        newUri: String?,
    ): Unit = withContext(ioDispatcher) {
        if (newTrackId <= 0L) return@withContext
        val donors = oldTrackIds.filter { it > 0L && it != newTrackId }.distinct()
        if (donors.isEmpty()) return@withContext
        librarySyncAndEditMutex.withLock {
            for (donorId in donors) {
                renamedTrackIdMap[donorId] = newTrackId
                recentEditExpiryByTrackId.remove(donorId)
                trackDao.mergeExplicitDonorTrackIntoTarget(
                    keeperId = newTrackId,
                    donorId = donorId,
                )
            }
            if (!newUri.isNullOrBlank()) {
                val refreshed = trackDao.getTrackById(newTrackId)?.toDomain()
                if (refreshed != null) {
                    renamedTrackSnapshotByNewId[newTrackId] = refreshed.copy(contentUri = newUri)
                }
            }
        }
    }

    override suspend fun applyTrackTitleToFile(
        track: MediaTrack,
        newTitle: String,
        fontKey: String?,
        beforeReplaceOriginal: suspend () -> Unit,
        onRollbackAfterPrepare: suspend () -> Unit,
        pickedCoverUri: String?,
        removeCover: Boolean,
        edgeSoftness: Float?,
        donorTrackIds: List<Long>,
        renameFile: Boolean,
        writePermissionGranted: Boolean,
    ): AudioFileUpdateResult = withContext(ioDispatcher) {
        val updater = audioFileTitleUpdater
            ?: return@withContext AudioFileUpdateResult.Failure(
                kind = AudioFileEditFailureKind.IO_OR_VERIFICATION_FAILED,
                message = "AudioFileTitleUpdater unavailable",
            )
        val cleanDonors = donorTrackIds.filter { it > 0L && it != track.id }.distinct()

        // Mark edit in progress BEFORE decoding cover images or running I/O so any concurrent
        // ON_RESUME / MediaStoreChangeObserver sync pauses immediately.
        activeEditCount.incrementAndGet()
        _isFileEditInProgress.value = true
        activeEditTrackIds.add(track.id)
        activeEditTrackIds.addAll(cleanDonors)
        var migratedTrackId = track.id
        var editMigratedToNewId = false
        try {
            val coverEdit: com.vplayer.core.data.local.mediastore.AudioCoverEdit = when {
                removeCover -> com.vplayer.core.data.local.mediastore.AudioCoverEdit.Remove
                !pickedCoverUri.isNullOrBlank() -> {
                    val parsedUri = runCatching { Uri.parse(pickedCoverUri) }.getOrNull()
                    val jpegBytes = parsedUri?.let {
                        TrackCoverStorage.encodeCoverJpegBytes(context = context, sourceUri = it)
                    }
                    if (jpegBytes == null || jpegBytes.isEmpty()) {
                        com.vplayer.core.data.logging.AppErrorLog.warn(
                            tag = "MediaLibraryRepository",
                            message = "applyTrackTitleToFile aborted before touching file: could not encode cover image '$pickedCoverUri'",
                        )
                        return@withContext AudioFileUpdateResult.Failure(
                            kind = AudioFileEditFailureKind.IO_OR_VERIFICATION_FAILED,
                            message = "Failed to decode selected cover image",
                        )
                    }
                    com.vplayer.core.data.local.mediastore.AudioCoverEdit.Replace(
                        imageBytes = jpegBytes,
                        mimeType = "image/jpeg",
                    )
                }
                else -> com.vplayer.core.data.local.mediastore.AudioCoverEdit.Keep
            }
            val coverChangedInFile = coverEdit !is com.vplayer.core.data.local.mediastore.AudioCoverEdit.Keep

            // Drain any already in-flight refreshAudioLibrary() before mutating MediaStore / Room,
            // without holding the mutex across beforeReplaceOriginal (which may trigger skipped sync).
            librarySyncAndEditMutex.withLock { }

            val result = updater.updateTitleAndFileName(
                track = track,
                requestedTitle = newTitle,
                beforeReplaceOriginal = beforeReplaceOriginal,
                onRollbackAfterPrepare = onRollbackAfterPrepare,
                coverEdit = coverEdit,
                renameFile = renameFile,
                writePermissionGranted = writePermissionGranted,
            )
            if (result is AudioFileUpdateResult.Success) {
                migratedTrackId = commitFileEditSuccessToRoom(
                    track = track,
                    result = result,
                    fontKey = fontKey,
                    coverChangedInFile = coverChangedInFile,
                    removeCover = removeCover,
                    edgeSoftness = edgeSoftness,
                    cleanDonors = cleanDonors,
                )
                val allDonorIds = (cleanDonors + track.id)
                    .filter { it > 0L && it != migratedTrackId }
                    .distinct()
                if (allDonorIds.isNotEmpty()) {
                    editMigratedToNewId = true
                }
                com.vplayer.core.data.logging.AppErrorLog.info(
                    tag = "MediaLibraryRepository",
                    message = "applyTrackTitleToFile DB updated oldTrackId=${track.id} newTrackId=$migratedTrackId " +
                        "donors=$allDonorIds title='${result.newTitle}' file='${result.newFileName}' " +
                        "coverEdit=${coverEdit.javaClass.simpleName} (stats/position/lyrics/bookmarks/playlists preserved)",
                )
            } else if (result is AudioFileUpdateResult.Failure) {
                com.vplayer.core.data.logging.AppErrorLog.warn(
                    tag = "MediaLibraryRepository",
                    message = "applyTrackTitleToFile failed trackId=${track.id} kind=${result.kind} msg=${result.message}",
                    throwable = result.cause,
                )
            }
            result
        } finally {
            val expiry = System.currentTimeMillis() + EDIT_SYNC_GRACE_MS
            val staleSourceIds = (cleanDonors + track.id)
                .filter { it > 0L && it != migratedTrackId }
                .distinct()
            if (editMigratedToNewId) {
                // Old row(s) were already merged & removed from Room; never block future sync from dropping them.
                for (oldId in staleSourceIds) {
                    recentEditExpiryByTrackId.remove(oldId)
                }
                recentEditExpiryByTrackId[migratedTrackId] = expiry
            } else {
                recentEditExpiryByTrackId[track.id] = expiry
                for (donorId in cleanDonors) {
                    recentEditExpiryByTrackId[donorId] = expiry
                }
                if (migratedTrackId != track.id) {
                    recentEditExpiryByTrackId[migratedTrackId] = expiry
                }
            }
            activeEditTrackIds.remove(track.id)
            activeEditTrackIds.removeAll(cleanDonors.toSet())
            activeEditTrackIds.remove(migratedTrackId)
            val remaining = activeEditCount.decrementAndGet().coerceAtLeast(0)
            _isFileEditInProgress.value = remaining > 0
        }
    }

    override suspend fun applyTrackLyricsToFile(
        track: MediaTrack,
        lyricsText: String,
        beforeReplaceOriginal: suspend () -> Unit,
        onRollbackAfterPrepare: suspend () -> Unit,
        donorTrackIds: List<Long>,
        writePermissionGranted: Boolean,
    ): AudioFileUpdateResult = withContext(ioDispatcher) {
        val updater = audioFileTitleUpdater
            ?: return@withContext AudioFileUpdateResult.Failure(
                kind = AudioFileEditFailureKind.IO_OR_VERIFICATION_FAILED,
                message = "AudioFileTitleUpdater unavailable",
            )
        val cleanLyrics = lyricsText.removePrefix("\uFEFF").trim()
        if (cleanLyrics.isEmpty()) {
            return@withContext AudioFileUpdateResult.Failure(
                kind = AudioFileEditFailureKind.EMPTY_NAME,
                message = "Lyrics text is blank",
            )
        }
        val cleanDonors = donorTrackIds.filter { it > 0L && it != track.id }.distinct()

        activeEditCount.incrementAndGet()
        _isFileEditInProgress.value = true
        activeEditTrackIds.add(track.id)
        activeEditTrackIds.addAll(cleanDonors)
        var migratedTrackId = track.id
        var editMigratedToNewId = false
        try {
            librarySyncAndEditMutex.withLock { }
            val result = updater.updateTitleAndFileName(
                track = track,
                requestedTitle = "",
                beforeReplaceOriginal = beforeReplaceOriginal,
                onRollbackAfterPrepare = onRollbackAfterPrepare,
                coverEdit = com.vplayer.core.data.local.mediastore.AudioCoverEdit.Keep,
                lyricsEdit = com.vplayer.core.data.local.mediastore.AudioLyricsEdit.Replace(cleanLyrics),
                renameFile = false,
                writePermissionGranted = writePermissionGranted,
            )
            if (result is AudioFileUpdateResult.Success) {
                migratedTrackId = commitFileEditSuccessToRoom(
                    track = track,
                    result = result,
                    fontKey = track.fontKey,
                    coverChangedInFile = false,
                    removeCover = false,
                    edgeSoftness = track.edgeSoftness,
                    cleanDonors = cleanDonors,
                    clearCustomTitle = false,
                )
                val allDonorIds = (cleanDonors + track.id)
                    .filter { it > 0L && it != migratedTrackId }
                    .distinct()
                if (allDonorIds.isNotEmpty()) {
                    editMigratedToNewId = true
                }
                com.vplayer.core.data.logging.AppErrorLog.info(
                    tag = "MediaLibraryRepository",
                    message = "applyTrackLyricsToFile DB updated oldTrackId=${track.id} newTrackId=$migratedTrackId " +
                        "dateAddedPreserved=${track.dateAddedSec} (lyrics embedded in-place)",
                )
            } else if (result is AudioFileUpdateResult.Failure) {
                com.vplayer.core.data.logging.AppErrorLog.warn(
                    tag = "MediaLibraryRepository",
                    message = "applyTrackLyricsToFile failed trackId=${track.id} kind=${result.kind} msg=${result.message}",
                    throwable = result.cause,
                )
            }
            result
        } finally {
            val expiry = System.currentTimeMillis() + EDIT_SYNC_GRACE_MS
            val staleSourceIds = (cleanDonors + track.id)
                .filter { it > 0L && it != migratedTrackId }
                .distinct()
            if (editMigratedToNewId) {
                for (oldId in staleSourceIds) {
                    recentEditExpiryByTrackId.remove(oldId)
                }
                recentEditExpiryByTrackId[migratedTrackId] = expiry
            } else {
                recentEditExpiryByTrackId[track.id] = expiry
                for (donorId in cleanDonors) {
                    recentEditExpiryByTrackId[donorId] = expiry
                }
                if (migratedTrackId != track.id) {
                    recentEditExpiryByTrackId[migratedTrackId] = expiry
                }
            }
            activeEditTrackIds.remove(track.id)
            activeEditTrackIds.removeAll(cleanDonors.toSet())
            activeEditTrackIds.remove(migratedTrackId)
            val remaining = activeEditCount.decrementAndGet().coerceAtLeast(0)
            _isFileEditInProgress.value = remaining > 0
        }
    }

    override suspend fun retryPendingFileEditMetadata(
        track: MediaTrack,
        targetUri: String,
        pendingValues: android.content.ContentValues,
        fontKey: String?,
        coverChangedInFile: Boolean,
        removeCover: Boolean,
        edgeSoftness: Float?,
        originalDateAddedSec: Long,
        originalDateModifiedSec: Long,
        clearPending: Boolean,
        expectedTitle: String,
        expectedFileName: String,
        expectedSizeBytes: Long,
        backupFilePath: String?,
        workingFilePath: String?,
        beforeLastModifiedMs: Long,
        candidatePaths: List<String>,
        donorTrackIds: List<Long>,
    ): AudioFileUpdateResult = withContext(ioDispatcher) {
        val updater = audioFileTitleUpdater
            ?: return@withContext AudioFileUpdateResult.Failure(
                kind = AudioFileEditFailureKind.IO_OR_VERIFICATION_FAILED,
                message = "AudioFileTitleUpdater unavailable",
            )
        val cleanDonors = donorTrackIds.filter { it > 0L && it != track.id }.distinct()

        activeEditCount.incrementAndGet()
        _isFileEditInProgress.value = true
        activeEditTrackIds.add(track.id)
        activeEditTrackIds.addAll(cleanDonors)
        var migratedTrackId = track.id
        var editMigratedToNewId = false
        try {
            librarySyncAndEditMutex.withLock { }
            val result = updater.retryPendingMetadataUpdate(
                targetUriString = targetUri,
                pendingValues = pendingValues,
                originalDateAddedSec = originalDateAddedSec,
                originalDateModifiedSec = originalDateModifiedSec,
                clearPending = clearPending,
                expectedTitle = expectedTitle,
                expectedFileName = expectedFileName,
                expectedSizeBytes = expectedSizeBytes,
                backupFilePath = backupFilePath,
                workingFilePath = workingFilePath,
                beforeLastModifiedMs = beforeLastModifiedMs,
                candidatePaths = candidatePaths,
                fallbackTrackId = track.id,
                mimeType = track.mimeType,
            )
            if (result is AudioFileUpdateResult.Success) {
                migratedTrackId = commitFileEditSuccessToRoom(
                    track = track,
                    result = result,
                    fontKey = fontKey,
                    coverChangedInFile = coverChangedInFile,
                    removeCover = removeCover,
                    edgeSoftness = edgeSoftness,
                    cleanDonors = cleanDonors,
                )
                val allDonorIds = (cleanDonors + track.id)
                    .filter { it > 0L && it != migratedTrackId }
                    .distinct()
                if (allDonorIds.isNotEmpty()) {
                    editMigratedToNewId = true
                }
                com.vplayer.core.data.logging.AppErrorLog.info(
                    tag = "MediaLibraryRepository",
                    message = "retryPendingFileEditMetadata DB updated oldTrackId=${track.id} newTrackId=$migratedTrackId " +
                        "donors=$allDonorIds title='${result.newTitle}' file='${result.newFileName}' " +
                        "dateMod=${result.newDateModifiedSec} (stats/position/lyrics/bookmarks/playlists preserved)",
                )
            } else if (result is AudioFileUpdateResult.Failure) {
                com.vplayer.core.data.logging.AppErrorLog.warn(
                    tag = "MediaLibraryRepository",
                    message = "retryPendingFileEditMetadata failed trackId=${track.id} kind=${result.kind} msg=${result.message}",
                    throwable = result.cause,
                )
            }
            result
        } finally {
            val expiry = System.currentTimeMillis() + EDIT_SYNC_GRACE_MS
            val staleSourceIds = (cleanDonors + track.id)
                .filter { it > 0L && it != migratedTrackId }
                .distinct()
            if (editMigratedToNewId) {
                for (oldId in staleSourceIds) {
                    recentEditExpiryByTrackId.remove(oldId)
                }
                recentEditExpiryByTrackId[migratedTrackId] = expiry
            } else {
                recentEditExpiryByTrackId[track.id] = expiry
                for (donorId in cleanDonors) {
                    recentEditExpiryByTrackId[donorId] = expiry
                }
                if (migratedTrackId != track.id) {
                    recentEditExpiryByTrackId[migratedTrackId] = expiry
                }
            }
            activeEditTrackIds.remove(track.id)
            activeEditTrackIds.removeAll(cleanDonors.toSet())
            activeEditTrackIds.remove(migratedTrackId)
            val remaining = activeEditCount.decrementAndGet().coerceAtLeast(0)
            _isFileEditInProgress.value = remaining > 0
        }
    }

    private suspend fun commitFileEditSuccessToRoom(
        track: MediaTrack,
        result: AudioFileUpdateResult.Success,
        fontKey: String?,
        coverChangedInFile: Boolean,
        removeCover: Boolean,
        edgeSoftness: Float?,
        cleanDonors: List<Long>,
        clearCustomTitle: Boolean = true,
    ): Long {
        val migratedTrackId = result.newTrackId.takeIf { it > 0L } ?: track.id
        val normalizedNewUri = com.vplayer.core.data.local.mediastore.AudioWriteRequestHelper
            .toCanonicalAudioUri(result.newContentUri)
            .ifBlank { result.newContentUri }
        val sizeOrTimestampChanged = result.newDateModifiedSec != track.dateModifiedSec ||
            result.newSizeBytes != track.sizeBytes
        val newAlbumArtUri = when {
            removeCover -> null
            coverChangedInFile ||
                (track.mediaType == MediaType.AUDIO) && (
                    track.albumArtUri.isNullOrBlank() ||
                        EmbeddedTrackArtwork.isEmbeddedArtUri(track.albumArtUri) ||
                        migratedTrackId != track.id ||
                        normalizedNewUri != track.contentUri ||
                        sizeOrTimestampChanged
                    ) -> EmbeddedTrackArtwork.buildUri(
                trackId = migratedTrackId,
                dateModifiedSec = result.newDateModifiedSec,
                contentUri = normalizedNewUri,
                sizeBytes = result.newSizeBytes,
            )
            else -> track.albumArtUri
        }

        EmbeddedTrackArtwork.invalidateTrack(context, track.id)
        if (migratedTrackId != track.id) {
            EmbeddedTrackArtwork.invalidateTrack(context, migratedTrackId)
        }
        for (donorId in cleanDonors) {
            EmbeddedTrackArtwork.invalidateTrack(context, donorId)
        }

        librarySyncAndEditMutex.withLock {
            trackDao.applyTrackFileRenameAndMetadataUpdate(
                trackId = track.id,
                newTitle = result.newTitle,
                newFileName = result.newFileName,
                newSizeBytes = result.newSizeBytes,
                newDateModifiedSec = result.newDateModifiedSec,
                newUri = normalizedNewUri,
                newAlbumArtUri = newAlbumArtUri,
                fontKey = fontKey,
                durationFallbackMs = track.durationMs,
                newTrackId = migratedTrackId,
                clearCoverOverride = coverChangedInFile,
                edgeSoftnessOverride = if (removeCover) null else edgeSoftness,
                donorTrackIds = cleanDonors,
                clearCustomTitle = clearCustomTitle,
            )
            if (track.dateAddedSec > 0L) {
                trackDao.updateTrackDateAddedIfEarlier(migratedTrackId, track.dateAddedSec)
            }

            val allDonorIds = (cleanDonors + track.id)
                .filter { it > 0L && it != migratedTrackId }
                .distinct()
            for (oldId in allDonorIds) {
                renamedTrackIdMap[oldId] = migratedTrackId
            }
            val refreshed = trackDao.getTrackById(migratedTrackId)?.toDomain()
            if (refreshed != null) {
                renamedTrackSnapshotByNewId[migratedTrackId] = refreshed.copy(
                    contentUri = normalizedNewUri,
                )
            }
        }

        if (coverChangedInFile) {
            val referenced = trackOverrideDao.getAllCoverPaths().toSet()
            TrackCoverStorage.deleteUnusedCoverFiles(context = context, referencedPaths = referenced)
        }

        return migratedTrackId
    }

    override fun observeBookmarks(trackId: Long): Flow<List<com.vplayer.core.data.model.TrackBookmark>> =
        bookmarkDao.observeByTrackId(trackId)
            .map { list -> list.map { it.toDomain() } }
            .flowOn(ioDispatcher)

    override suspend fun getBookmarks(trackId: Long): List<com.vplayer.core.data.model.TrackBookmark> =
        withContext(ioDispatcher) {
            bookmarkDao.getByTrackId(trackId).map { it.toDomain() }
        }

    override suspend fun addBookmark(trackId: Long, positionMs: Long): Long =
        withContext(ioDispatcher) {
            val fingerprint = trackDao.getTrackById(trackId)?.let(TrackFingerprint::fromTrack).orEmpty()
            bookmarkDao.insert(
                BookmarkEntity(
                    trackId = trackId,
                    fingerprint = fingerprint,
                    positionMs = positionMs.coerceAtLeast(0L),
                ),
            )
        }

    override suspend fun saveTrackBookmark(trackId: Long, positionMs: Long): Long =
        withContext(ioDispatcher) {
            val fingerprint = trackDao.getTrackById(trackId)?.let(TrackFingerprint::fromTrack).orEmpty()
            bookmarkDao.replaceTrackBookmark(
                trackId = trackId,
                fingerprint = fingerprint,
                positionMs = positionMs.coerceAtLeast(0L),
            )
        }

    override suspend fun clearTrackBookmarks(trackId: Long) =
        withContext(ioDispatcher) {
            bookmarkDao.deleteAllByTrackId(trackId)
        }

    override suspend fun deleteBookmark(bookmarkId: Long) =
        withContext(ioDispatcher) {
            bookmarkDao.deleteById(bookmarkId)
        }

    override suspend fun deleteBookmarkAt(trackId: Long, positionMs: Long) =
        withContext(ioDispatcher) {
            bookmarkDao.deleteByTrackAndPosition(trackId, positionMs.coerceAtLeast(0L))
        }

    private suspend fun relinkUserDataForTracks(tracks: List<TrackEntity>) {
        for (track in tracks) {
            val fp = TrackFingerprint.fromTrack(track)
            if (fp.isBlank()) continue
            trackStatsDao.relinkOrphanedByFingerprint(track.id, fp)
            trackOverrideDao.relinkOrphanedByFingerprint(track.id, fp)
            bookmarkDao.relinkOrphanedByFingerprint(track.id, fp)
        }
    }

    /**
     * Escapes SQLite LIKE wildcard characters so user input containing '%', '_', or '\'
     * behaves as literal text matching without unexpected broadening or errors.
     */
    private val allOverrideEntitiesByTrackId: Flow<Map<Long, TrackOverrideEntity>> =
        trackOverrideDao.observeAll()
            .map { rows -> rows.associateBy { it.trackId } }
            .distinctUntilChanged()

    private fun Flow<List<TrackEntity>>.withOverrides(): Flow<List<MediaTrack>> =
        combine(this, allOverrideEntitiesByTrackId) { entities, overrides ->
            if (overrides.isEmpty()) {
                entities.map { it.toDomain() }
            } else {
                entities.map { it.toDomainWithOverride(overrides[it.id]) }
            }
        }

    private fun Flow<List<com.vplayer.core.data.local.db.MostPlayedTrackRow>>.withMostPlayedOverrides(): Flow<List<com.vplayer.core.data.model.MostPlayedTrack>> =
        combine(this, allOverrideEntitiesByTrackId) { rows, overrides ->
            if (overrides.isEmpty()) {
                rows.map { it.toDomain() }
            } else {
                rows.map { it.toDomainWithOverride(overrides[it.track.id]) }
            }
        }

    private fun escapeLikeQuery(raw: String): String =
        raw
            .replace("\\", "\\\\")
            .replace("%", "\\%")
            .replace("_", "\\_")

    private companion object {
        const val LYRICS_SCANNER_PREFS_NAME = "vplayer_lyrics_scanner_prefs"
        const val KEY_LYRICS_SCANNER_VERSION = "lyrics_scanner_version"
        const val CURRENT_LYRICS_SCANNER_VERSION = 2
        const val EDIT_SYNC_GRACE_MS = 10_000L
    }
}
