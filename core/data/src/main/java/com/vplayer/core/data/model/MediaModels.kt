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
) {
    fun sortTracks(tracks: List<MediaTrack>): List<MediaTrack> {
        if (tracks.size <= 1) return tracks.toList()
        val comparator = when (sortBy) {
            TrackSortBy.NAME -> if (direction == SortDirection.ASC) {
                compareBy<MediaTrack> { it.title.lowercase() }.thenBy { it.id }
            } else {
                compareByDescending<MediaTrack> { it.title.lowercase() }.thenByDescending { it.id }
            }
            TrackSortBy.DATE_ADDED -> if (direction == SortDirection.ASC) {
                compareBy<MediaTrack> { it.dateAddedSec }
                    .thenBy { it.title.lowercase() }
                    .thenBy { it.id }
            } else {
                compareByDescending<MediaTrack> { it.dateAddedSec }
                    .thenBy { it.title.lowercase() }
                    .thenByDescending { it.id }
            }
            TrackSortBy.DURATION -> if (direction == SortDirection.ASC) {
                compareBy<MediaTrack> { it.durationMs }
                    .thenBy { it.title.lowercase() }
                    .thenBy { it.id }
            } else {
                compareByDescending<MediaTrack> { it.durationMs }
                    .thenBy { it.title.lowercase() }
                    .thenByDescending { it.id }
            }
            TrackSortBy.SIZE -> if (direction == SortDirection.ASC) {
                compareBy<MediaTrack> { it.sizeBytes }
                    .thenBy { it.title.lowercase() }
                    .thenBy { it.id }
            } else {
                compareByDescending<MediaTrack> { it.sizeBytes }
                    .thenBy { it.title.lowercase() }
                    .thenByDescending { it.id }
            }
        }
        return tracks.sortedWith(comparator)
    }

    companion object {
        fun fromStorageKeys(sortByKey: String?, sortDirectionKey: String?): TrackSortOption {
            val sortBy = TrackSortBy.entries.firstOrNull { it.name == sortByKey }
                ?: TrackSortBy.DATE_ADDED
            val direction = SortDirection.entries.firstOrNull { it.name == sortDirectionKey }
                ?: SortDirection.DESC
            return TrackSortOption(sortBy = sortBy, direction = direction)
        }
    }
}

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
    val originalTitle: String = "",
    val fontKey: String? = null,
    val coverPath: String? = null,
    val edgeSoftness: Float? = null,
)

/**
 * Lightweight projection used by SmartShuffle to avoid loading full track rows.
 */
data class TrackShuffleStats(
    val id: Long,
    val lastPlayedAtMs: Long = 0L,
    val skipCount: Int = 0,
    val isFavorite: Boolean = false,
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

/**
 * Explicit origin of a playback request passed from UI/controller layers.
 * Manual play stats only count explicit user song selections ([LIBRARY], [SEARCH], [PLAYLIST],
 * and [QUEUE]), plus Play Next items and completed user-defined repeats. Never inferred from
 * `onMediaItemTransition`.
 */
enum class PlaybackSource(val isManualCountEligible: Boolean) {
    LIBRARY(true),
    SEARCH(true),
    PLAYLIST(true),
    PLAY_ALL(false),
    SHUFFLE(false),
    QUEUE(true),
    AUTO_NEXT(false),
    REPEAT_ALL(false),
    NEXT_BUTTON(false),
    PREVIOUS_BUTTON(false),
    NOTIFICATION(false),
    HEADSET(false),
    WIDGET(false),
    RESTORE(false),
    UNKNOWN(false),
    ;

    /**
     * Explicit user taps on a specific track resume from its manually saved bookmark;
     * automatic/shuffle/repeat/transport transitions always start from zero.
     */
    val isManualResumeEligible: Boolean
        get() = when (this) {
            LIBRARY,
            SEARCH,
            PLAYLIST,
            QUEUE,
            -> true
            else -> false
        }
}

/**
 * Domain model for manual play statistics stored in `track_stats`.
 */
data class TrackStats(
    val trackId: Long,
    val fingerprint: String,
    val manualPlayCount: Int = 0,
    val lastManualPlayedAt: Long = 0L,
    val hasLyrics: Boolean = false,
)

/**
 * Domain model for per-track user visual/title overrides stored in `track_overrides`.
 */
data class TrackOverride(
    val trackId: Long,
    val fingerprint: String,
    val customTitle: String? = null,
    val fontKey: String? = null,
    val coverPath: String? = null,
    val edgeSoftness: Float? = null,
)

/**
 * Domain model for saved playback position bookmarks stored in `bookmarks`.
 */
data class TrackBookmark(
    val id: Long = 0L,
    val trackId: Long,
    val fingerprint: String,
    val positionMs: Long,
)

/**
 * Domain model pairing a visible [MediaTrack] with its manual play statistics for the
 * "Most Played" smart playlist.
 */
data class MostPlayedTrack(
    val track: MediaTrack,
    val manualPlayCount: Int,
    val lastManualPlayedAt: Long,
)

