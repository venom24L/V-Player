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
    fun normalizeFolderPath(raw: String): String {
        val sanitized = raw.replace('\\', '/')
            .replace(MULTI_SLASH_REGEX, "/")
            .trim()
        val stripped = sanitized.replaceFirst(STORAGE_EMULATED_PREFIX_REGEX, "")
        return stripped.trim('/').lowercase(Locale.ROOT)
    }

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

    /**
     * Size-resilient path+file key that survives external media players (e.g. Lark Player)
     * modifying ID3 tags, embedding album artwork, or rewriting file timestamps.
     */
    fun buildPathFileKey(folderPath: String, name: String): String {
        val normPath = normalizeFolderPath(folderPath)
        val normName = normalizeName(name)
        return "pf:$normPath|$normName"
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
        // 1. Exact size keys (for legacy and exact size matching)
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

        // 2. Size-resilient path+name keys (protects against tag changes/embedded art from external players)
        val normPath = normalizeFolderPath(track.folderPath)
        val chosenName = track.fileName.ifBlank { track.title }
        val normName = normalizeName(chosenName)
        if (normPath.isNotEmpty() && normName.isNotEmpty()) {
            add("pf:$normPath|$normName")
            val base = normName.substringBeforeLast('.')
            if (base.isNotEmpty()) {
                add("pf:$normPath|$base")
            }
        }
        if (track.title.isNotBlank()) {
            val normTitle = normalizeName(track.title)
            if (normPath.isNotEmpty() && normTitle.isNotEmpty()) {
                add("pf:$normPath|$normTitle")
            }
        }
    }

    fun normalizedKeySet(entries: List<HiddenTrackKeyEntity>): Set<String> =
        entries.flatMapTo(HashSet(entries.size * 4)) { entry ->
            buildSet {
                add(entry.stableKey)
                add(
                    build(
                        folderPath = entry.folderPath,
                        fileName = entry.fileName,
                        sizeBytes = entry.sizeBytes,
                    ),
                )
                val normPath = normalizeFolderPath(entry.folderPath)
                val normName = normalizeName(entry.fileName)
                if (normPath.isNotEmpty() && normName.isNotEmpty()) {
                    add("pf:$normPath|$normName")
                    val base = normName.substringBeforeLast('.')
                    if (base.isNotEmpty()) {
                        add("pf:$normPath|$base")
                    }
                }
            }
        }

    fun matches(track: TrackEntity, storedKeys: Set<String>): Boolean {
        if (storedKeys.isEmpty()) return false
        return candidateKeysForTrack(track).any { it in storedKeys }
    }

    fun entryMatchesTrack(entry: HiddenTrackKeyEntity, track: TrackEntity): Boolean {
        if (entry.stableKey in candidateKeysForTrack(track)) return true
        val entryNormPath = normalizeFolderPath(entry.folderPath)
        val trackNormPath = normalizeFolderPath(track.folderPath)
        if (entryNormPath != trackNormPath) return false

        val entryName = normalizeName(entry.fileName)
        val trackFile = normalizeName(track.fileName)
        val trackTitle = normalizeName(track.title)

        if (entryName.isNotEmpty()) {
            if (trackFile.isNotEmpty() && entryName == trackFile) return true
            if (trackTitle.isNotEmpty() && entryName == trackTitle) return true
            val entryBase = entryName.substringBeforeLast('.')
            val trackBase = trackFile.substringBeforeLast('.')
            if (entryBase.isNotEmpty() && (entryBase == trackBase || entryBase == trackTitle)) return true
        }
        return false
    }

    private val MULTI_SLASH_REGEX = Regex("/+")
    private val STORAGE_EMULATED_PREFIX_REGEX = Regex(
        """^(?:/storage/emulated/\d+|/storage/[^/]+|/sdcard)/+""",
        RegexOption.IGNORE_CASE,
    )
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
    val resolvedArtUri = com.vplayer.core.data.local.mediastore.EmbeddedTrackArtwork.resolveArtUri(
        trackId = id,
        dateModifiedSec = dateModified,
        contentUri = uri,
        albumArtUri = albumArtUri,
        isAudio = resolvedType == MediaType.AUDIO,
        sizeBytes = size,
    )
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
        originalTitle = title,
    )
}

fun TrackEntity.toDomainWithOverride(override: TrackOverrideEntity?): MediaTrack {
    val base = toDomain()
    if (override == null) return base
    val resolvedCustomTitle = override.customTitle?.trim()?.takeIf { it.isNotEmpty() }
    val resolvedFontKey = override.fontKey?.trim()?.takeIf { it.isNotEmpty() }
    val resolvedCoverPath = override.coverPath?.trim()?.takeIf { it.isNotEmpty() }
    val resolvedEdgeSoftness = override.edgeSoftness?.coerceIn(0f, 1f)
    if (
        resolvedCustomTitle == null &&
        resolvedFontKey == null &&
        resolvedCoverPath == null &&
        resolvedEdgeSoftness == null
    ) {
        return base
    }
    val resolvedArtUri = if (resolvedCoverPath != null) {
        android.net.Uri.fromFile(java.io.File(resolvedCoverPath)).toString()
    } else {
        base.albumArtUri
    }
    return base.copy(
        title = resolvedCustomTitle ?: base.title,
        originalTitle = base.title,
        fontKey = resolvedFontKey,
        albumArtUri = resolvedArtUri,
        coverPath = resolvedCoverPath,
        edgeSoftness = resolvedEdgeSoftness,
    )
}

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

/**
 * Deterministic fingerprint (`sizeBytes|durationMs|normalized fileName`) used to re-link
 * [TrackStatsEntity], [TrackOverrideEntity], and [BookmarkEntity] rows if MediaStore assigns
 * a new `_ID` after re-indexing.
 */
object TrackFingerprint {
    fun build(
        sizeBytes: Long,
        durationMs: Long,
        fileName: String,
        fallbackTitle: String = "",
    ): String {
        val chosenName = fileName.ifBlank { fallbackTitle }.trim().lowercase(Locale.ROOT)
        return "${sizeBytes.coerceAtLeast(0L)}|${durationMs.coerceAtLeast(0L)}|$chosenName"
    }

    fun fromTrack(track: TrackEntity): String = build(
        sizeBytes = track.size,
        durationMs = track.duration,
        fileName = track.fileName,
        fallbackTitle = track.title,
    )

    fun fromDomain(track: MediaTrack, fileName: String = ""): String = build(
        sizeBytes = track.sizeBytes,
        durationMs = track.durationMs,
        fileName = fileName,
        fallbackTitle = track.title,
    )
}

/**
 * Per-track manual play statistics and lyrics presence flag.
 * Intentionally has NO cascading foreign key on `tracks.id` so stats survive MediaStore ID changes
 * and can be re-linked via [fingerprint]. Never pruned beyond Top 100 on disk — limits apply only
 * in queries.
 */
@Entity(
    tableName = "track_stats",
    indices = [
        Index(value = ["fingerprint"]),
        Index(value = ["manualPlayCount", "lastManualPlayedAt"]),
        Index(value = ["hasLyrics"]),
        Index(value = ["lastManualPlayedAt"]),
    ],
)
data class TrackStatsEntity(
    @PrimaryKey val trackId: Long,
    val fingerprint: String,
    @ColumnInfo(defaultValue = "0") val manualPlayCount: Int = 0,
    @ColumnInfo(defaultValue = "0") val lastManualPlayedAt: Long = 0L,
    @ColumnInfo(defaultValue = "0") val hasLyrics: Boolean = false,
    @ColumnInfo(defaultValue = "-1") val lyricsScannedDateModified: Long = -1L,
    @ColumnInfo(defaultValue = "0") val lyricsDismissed: Boolean = false,
)

/**
 * Per-track user overrides (custom title, font, cover image path, edge softness).
 * Intentionally has NO cascading foreign key on `tracks.id` so overrides survive re-indexing
 * and can be re-linked via [fingerprint].
 */
@Entity(
    tableName = "track_overrides",
    indices = [
        Index(value = ["fingerprint"]),
    ],
)
data class TrackOverrideEntity(
    @PrimaryKey val trackId: Long,
    val fingerprint: String,
    val customTitle: String? = null,
    val fontKey: String? = null,
    val coverPath: String? = null,
    val edgeSoftness: Float? = null,
)

/**
 * Per-track position bookmarks.
 * Intentionally has NO cascading foreign key on `tracks.id` so bookmarks survive re-indexing
 * and can be re-linked via [fingerprint].
 */
@Entity(
    tableName = "bookmarks",
    indices = [
        Index(value = ["trackId"]),
        Index(value = ["fingerprint"]),
        Index(value = ["trackId", "positionMs"], unique = true),
    ],
)
data class BookmarkEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val trackId: Long,
    val fingerprint: String,
    val positionMs: Long,
)

fun TrackStatsEntity.toDomain(): com.vplayer.core.data.model.TrackStats =
    com.vplayer.core.data.model.TrackStats(
        trackId = trackId,
        fingerprint = fingerprint,
        manualPlayCount = manualPlayCount,
        lastManualPlayedAt = lastManualPlayedAt,
        hasLyrics = hasLyrics,
    )

fun TrackOverrideEntity.toDomain(): com.vplayer.core.data.model.TrackOverride =
    com.vplayer.core.data.model.TrackOverride(
        trackId = trackId,
        fingerprint = fingerprint,
        customTitle = customTitle,
        fontKey = fontKey,
        coverPath = coverPath,
        edgeSoftness = edgeSoftness,
    )

fun BookmarkEntity.toDomain(): com.vplayer.core.data.model.TrackBookmark =
    com.vplayer.core.data.model.TrackBookmark(
        id = id,
        trackId = trackId,
        fingerprint = fingerprint,
        positionMs = positionMs,
    )

/**
 * SQL join projection pairing a [TrackEntity] with its `track_stats` manual play count
 * and timestamp for reactive "Most Played" smart playlist queries.
 */
data class MostPlayedTrackRow(
    @Embedded val track: TrackEntity,
    val manualPlayCount: Int,
    val lastManualPlayedAt: Long,
)

fun MostPlayedTrackRow.toDomain(): com.vplayer.core.data.model.MostPlayedTrack =
    com.vplayer.core.data.model.MostPlayedTrack(
        track = track.toDomain(),
        manualPlayCount = manualPlayCount,
        lastManualPlayedAt = lastManualPlayedAt,
    )

fun MostPlayedTrackRow.toDomainWithOverride(override: TrackOverrideEntity?): com.vplayer.core.data.model.MostPlayedTrack =
    com.vplayer.core.data.model.MostPlayedTrack(
        track = track.toDomainWithOverride(override),
        manualPlayCount = manualPlayCount,
        lastManualPlayedAt = lastManualPlayedAt,
    )
