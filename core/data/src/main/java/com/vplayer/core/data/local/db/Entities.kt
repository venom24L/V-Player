package com.vplayer.core.data.local.db

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Junction
import androidx.room.PrimaryKey
import androidx.room.Relation
import com.vplayer.core.data.model.MediaFolder
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.data.model.MediaTrackSource
import com.vplayer.core.data.model.MediaType
import com.vplayer.core.data.model.Playlist
import java.util.Locale

/**
 * Cached MediaStore track row enabling fast, offline-first library queries on low-RAM devices.
 * User-owned fields (playCount, isFavorite, lastPlayedPosition) are strictly preserved during sync.
 */
@Entity(
    tableName = "tracks",
    indices = [
        Index(value = ["mediaType"]),
        Index(value = ["title"]),
        Index(value = ["artist"]),
        Index(value = ["folderName"]),
        Index(value = ["folderPath"]),
        Index(value = ["isFavorite"]),
        Index(value = ["playCount"]),
        Index(value = ["dateAdded"]),
        Index(value = ["isHidden"]),
        Index(value = ["source"]),
        Index(value = ["isTrashed"]),
    ],
)
data class TrackEntity(
    @PrimaryKey val id: Long,
    val title: String,
    val artist: String,
    val album: String,
    val folderName: String,
    val folderPath: String,
    val duration: Long,
    val size: Long,
    val mimeType: String,
    val dateAdded: Long,
    val uri: String,
    val albumArtUri: String?,
    val playCount: Int = 0,
    val isFavorite: Boolean = false,
    val lastPlayedPosition: Long = 0L,
    val mediaType: String = MediaType.AUDIO.name,
    @ColumnInfo(defaultValue = "0") val isHidden: Boolean = false,
    @ColumnInfo(defaultValue = "MEDIASTORE") val source: String = MediaTrackSource.MEDIASTORE.name,
    @ColumnInfo(defaultValue = "0") val isTrashed: Boolean = false,
    val trashedAtMs: Long? = null,
    val trashExpiresAtMs: Long? = null,
    @ColumnInfo(defaultValue = "0") val lastPlayedAtMs: Long = 0L,
    @ColumnInfo(defaultValue = "0") val skipCount: Int = 0,
    @ColumnInfo(defaultValue = "0") val dateModified: Long = 0L,
    @ColumnInfo(defaultValue = "''") val fileName: String = "",
)

/**
 * Persistent registry of user-hidden tracks keyed by a stable file identity
 * (`normalized relative folderPath | normalized fileName | sizeBytes`) rather than volatile
 * MediaStore `_ID` values, so hidden tracks stay hidden after rescans, OS updates, or re-indexing.
 */
@Entity(tableName = "hidden_track_keys")
data class HiddenTrackKeyEntity(
    @PrimaryKey val stableKey: String,
    val folderPath: String,
    val fileName: String,
    val sizeBytes: Long,
    val hiddenAtMs: Long = System.currentTimeMillis(),
)

/**
 * Deterministic key builder/matcher for [HiddenTrackKeyEntity].
 */
object HiddenTrackKey {
    fun normalizeFolderPath(raw: String): String =
        raw.replace('\\', '/')
            .replace(MULTI_SLASH_REGEX, "/")
            .trim()
            .trim('/')
            .lowercase(Locale.ROOT)

    fun normalizeName(raw: String): String =
        raw.trim().lowercase(Locale.ROOT)

    fun build(
        folderPath: String,
        fileName: String,
        fallbackTitle: String = "",
        sizeBytes: Long,
    ): String {
        val normPath = normalizeFolderPath(folderPath)
        val chosenName = fileName.ifBlank { fallbackTitle }
        val normName = normalizeName(chosenName)
        return "$normPath|$normName|${sizeBytes.coerceAtLeast(0L)}"
    }

    fun buildLegacy(
        folderPath: String,
        title: String,
        sizeBytes: Long,
    ): String {
        val normPath = normalizeFolderPath(folderPath)
        val normTitle = normalizeName(title)
        return "$normPath|$normTitle|${sizeBytes.coerceAtLeast(0L)}"
    }

    fun fromTrack(
        track: TrackEntity,
        hiddenAtMs: Long = System.currentTimeMillis(),
    ): HiddenTrackKeyEntity {
        val chosenName = track.fileName.ifBlank { track.title }.trim()
        return HiddenTrackKeyEntity(
            stableKey = build(
                folderPath = track.folderPath,
                fileName = track.fileName,
                fallbackTitle = track.title,
                sizeBytes = track.size,
            ),
            folderPath = track.folderPath,
            fileName = chosenName,
            sizeBytes = track.size.coerceAtLeast(0L),
            hiddenAtMs = hiddenAtMs,
        )
    }

    fun candidateKeysForTrack(track: TrackEntity): Set<String> = buildSet {
        add(
            build(
                folderPath = track.folderPath,
                fileName = track.fileName,
                fallbackTitle = track.title,
                sizeBytes = track.size,
            ),
        )
        if (track.title.isNotBlank()) {
            add(buildLegacy(track.folderPath, track.title, track.size))
        }
        val baseName = track.fileName.substringBeforeLast('.')
        if (baseName.isNotBlank()) {
            add(buildLegacy(track.folderPath, baseName, track.size))
        }
    }

    fun normalizedKeySet(entries: List<HiddenTrackKeyEntity>): Set<String> =
        entries.flatMapTo(HashSet(entries.size * 2)) { entry ->
            buildSet {
                add(entry.stableKey)
                add(
                    build(
                        folderPath = entry.folderPath,
                        fileName = entry.fileName,
                        sizeBytes = entry.sizeBytes,
                    ),
                )
            }
        }

    fun matches(track: TrackEntity, storedKeys: Set<String>): Boolean {
        if (storedKeys.isEmpty()) return false
        return candidateKeysForTrack(track).any { it in storedKeys }
    }

    private val MULTI_SLASH_REGEX = Regex("/+")
}

/**
 * User-created local playlist stored in Room.
 */
@Entity(tableName = "playlists")
data class PlaylistEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val name: String,
    val createdAtMs: Long = System.currentTimeMillis(),
)

/**
 * Many-to-Many join table linking playlists and indexed tracks.
 * Deleting either side cascades cleanly without leaving orphaned references.
 */
@Entity(
    tableName = "playlist_track_cross_ref",
    primaryKeys = ["playlistId", "trackId"],
    foreignKeys = [
        ForeignKey(
            entity = PlaylistEntity::class,
            parentColumns = ["id"],
            childColumns = ["playlistId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = TrackEntity::class,
            parentColumns = ["id"],
            childColumns = ["trackId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["trackId"])],
)
data class PlaylistTrackCrossRef(
    val playlistId: Long,
    val trackId: Long,
    val position: Int = 0,
)

/**
 * Per-track saved lyrics (synced LRC or plain UTF-8 text) stored inside the app's local DB.
 * Kept in a dedicated table so track library queries never load large lyrics text blobs on low-RAM devices.
 */
@Entity(
    tableName = "track_lyrics",
    foreignKeys = [
        ForeignKey(
            entity = TrackEntity::class,
            parentColumns = ["id"],
            childColumns = ["trackId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class TrackLyricsEntity(
    @PrimaryKey val trackId: Long,
    val content: String,
    val updatedAtMs: Long = System.currentTimeMillis(),
)

/**
 * Room relation projection returning a playlist along with its tracks.
 */
data class PlaylistWithTracks(
    @Embedded val playlist: PlaylistEntity,
    @Relation(
        parentColumn = "id",
        entityColumn = "id",
        associateBy = Junction(
            value = PlaylistTrackCrossRef::class,
            parentColumn = "playlistId",
            entityColumn = "trackId",
        ),
    )
    val tracks: List<TrackEntity>,
)

/**
 * SQL aggregate projection returning folder grouping summary directly from Room.
 */
data class TrackFolderSummary(
    val folderName: String,
    val folderPath: String,
    val trackCount: Int,
    val totalDuration: Long,
)

fun TrackEntity.toDomain(): MediaTrack {
    val resolvedType = runCatching { MediaType.valueOf(mediaType) }.getOrDefault(MediaType.AUDIO)
    val resolvedArtUri = if (resolvedType == MediaType.AUDIO) {
        if (albumArtUri.isNullOrBlank() || albumArtUri.startsWith(SHARED_ALBUM_ART_PREFIX)) {
            com.vplayer.core.data.local.mediastore.EmbeddedTrackArtwork.buildUri(
                trackId = id,
                dateModifiedSec = dateModified,
                contentUri = uri,
            )
        } else {
            albumArtUri
        }
    } else {
        albumArtUri
    }
    return MediaTrack(
        id = id,
        title = title,
        artist = artist,
        album = album,
        folderName = folderName,
        folderPath = folderPath,
        durationMs = duration,
        sizeBytes = size,
        mimeType = mimeType,
        dateAddedSec = dateAdded,
        contentUri = uri,
        albumArtUri = resolvedArtUri,
        dateModifiedSec = dateModified,
        playCount = playCount,
        isFavorite = isFavorite,
        lastPlayedPositionMs = lastPlayedPosition,
        mediaType = resolvedType,
        isHidden = isHidden,
        source = runCatching { MediaTrackSource.valueOf(source) }.getOrDefault(MediaTrackSource.MEDIASTORE),
        isTrashed = isTrashed,
        trashedAtMs = trashedAtMs,
        trashExpiresAtMs = trashExpiresAtMs,
        lastPlayedAtMs = lastPlayedAtMs,
        skipCount = skipCount,
    )
}

private const val SHARED_ALBUM_ART_PREFIX = "content://media/external/audio/albumart"

fun TrackFolderSummary.toDomain(): MediaFolder = MediaFolder(
    name = folderName,
    path = folderPath,
    trackCount = trackCount,
    totalDurationMs = totalDuration,
)

fun PlaylistWithTracks.toDomain(): Playlist = Playlist(
    id = playlist.id,
    name = playlist.name,
    createdAtMs = playlist.createdAtMs,
    trackCount = tracks.count { !it.isTrashed },
)
