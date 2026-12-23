package com.vplayer.core.data.model

/**
 * Distinguishes local audio from future local video files so :core:data and :core:player
 * can expand to video playback without restructuring modules or database schemas.
 */
enum class MediaType {
    AUDIO,
    VIDEO,
}

/**
 * Origin of an indexed track row so MediaStore reconciliation and SAF hidden-folder scanning
 * never overwrite or delete each other's rows.
 */
enum class MediaTrackSource {
    MEDIASTORE,
    SAF_HIDDEN,
}

/**
 * Supported sort fields for local track queries.
 */
enum class TrackSortBy {
    NAME,
    DATE_ADDED,
    DURATION,
    SIZE,
}

/**
 * Sort direction applied alongside [TrackSortBy].
 */
enum class SortDirection {
    ASC,
    DESC,
}

/**
 * Combined sort configuration passed to Room-backed Flows.
 */
data class TrackSortOption(
    val sortBy: TrackSortBy = TrackSortBy.DATE_ADDED,
    val direction: SortDirection = SortDirection.DESC,
)

/**
 * Domain model representing a single local media item indexed in Room.
 */
data class MediaTrack(
    val id: Long,
    val title: String,
    val artist: String,
    val album: String,
    val folderName: String,
    val folderPath: String,
    val durationMs: Long,
    val sizeBytes: Long,
    val mimeType: String,
    val dateAddedSec: Long,
    val contentUri: String,
    val albumArtUri: String?,
    val dateModifiedSec: Long = 0L,
    val playCount: Int = 0,
    val isFavorite: Boolean = false,
    val lastPlayedPositionMs: Long = 0L,
    val mediaType: MediaType = MediaType.AUDIO,
    val isHidden: Boolean = false,
    val source: MediaTrackSource = MediaTrackSource.MEDIASTORE,
    val isTrashed: Boolean = false,
    val trashedAtMs: Long? = null,
    val trashExpiresAtMs: Long? = null,
    val lastPlayedAtMs: Long = 0L,
    val skipCount: Int = 0,
)

/**
 * Lightweight projection used by SmartShuffle to avoid loading full track rows.
 */
data class TrackShuffleStats(
    val id: Long,
    val lastPlayedAtMs: Long = 0L,
    val skipCount: Int = 0,
)

/**
 * Domain projection representing a folder grouping local media tracks.
 */
data class MediaFolder(
    val name: String,
    val path: String,
    val trackCount: Int,
    val totalDurationMs: Long = 0L,
)

/**
 * Domain model representing a user-authored local playlist stored in Room.
 */
data class Playlist(
    val id: Long,
    val name: String,
    val createdAtMs: Long,
    val trackCount: Int = 0,
)

/**
 * Sealed outcome returned when syncing device MediaStore files into Room.
 * Guarantees callers can handle permission denial or errors gracefully without data loss.
 */
sealed interface LibrarySyncResult {
    data class Success(val syncedTrackCount: Int) : LibrarySyncResult
    data object PermissionDenied : LibrarySyncResult
    data class Error(val message: String, val cause: Throwable? = null) : LibrarySyncResult
}
