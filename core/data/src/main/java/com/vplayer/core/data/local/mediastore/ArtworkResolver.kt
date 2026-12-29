package com.vplayer.core.data.local.mediastore

import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.data.model.MediaType
import java.io.File

/**
 * Snapshot of the user-selected app-wide default cover artwork stored under DataStore key
 * `default_artwork_uri`, paired with a monotonically updated [version] so Coil memory/disk
 * cache keys always invalidate immediately whenever the image changes or resets.
 */
data class DefaultArtworkConfig(
    val uri: String? = null,
    val version: Long = 0L,
) {
    val hasArtwork: Boolean
        get() = !uri.isNullOrBlank()
}

/**
 * Result of resolving a track's artwork in strict priority order:
 * 1. [CustomCover] — per-track custom cover assigned by the user.
 * 2. [FileArtwork] — embedded picture or non-shared file artwork URI.
 * 3. [DefaultCover] — user-selected default cover (`default_artwork_uri`).
 * 4. [LogoFallback] — built-in V-Player emblem.
 */
sealed interface ResolvedArtwork {
    data class CustomCover(val uri: String, val cacheKey: String) : ResolvedArtwork
    data class FileArtwork(val uri: String, val cacheKey: String) : ResolvedArtwork
    data class DefaultCover(val uri: String, val cacheKey: String) : ResolvedArtwork
    data object LogoFallback : ResolvedArtwork
}

/**
 * Single source of truth for resolving artwork URIs and cache keys across every V-Player screen
 * (Library, Artists, Albums, Folders, Playlists, Most Played, Recently Played, With Lyrics, Hidden,
 * Recently Deleted, Mini Player, Queue, Now Playing, and Glance Widget).
 *
 * Strict priority order:
 *   1. Custom track cover (`customCoverPath` / `coverPath`)
 *   2. File embedded / album artwork (`fileArtworkUri`)
 *   3. User-selected default artwork (`default_artwork_uri`)
 *   4. Built-in V-Player logo ([ResolvedArtwork.LogoFallback])
 */
object ArtworkResolver {

    const val DEFAULT_ARTWORK_PREFS_KEY = "default_artwork_uri"

    /**
     * Normalizes a raw file path or URI string into a Coil-compatible URI string.
     * Uses pure string handling (no `android.net.Uri`) so unit tests run cleanly on the JVM.
     */
    fun normalizeUri(raw: String?): String? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return when {
            trimmed.startsWith("file://") ||
                trimmed.startsWith("content://") ||
                trimmed.startsWith("${EmbeddedTrackArtwork.SCHEME}://") -> trimmed
            else -> File(trimmed).toURI().toString()
        }
    }

    /**
     * Resolves artwork for explicit URI layers using strict priority:
     * custom cover -> file art -> chosen default cover -> V-Player logo.
     */
    fun resolve(
        customCoverPath: String? = null,
        fileArtworkUri: String? = null,
        defaultArtwork: DefaultArtworkConfig = DefaultArtworkConfig(),
    ): ResolvedArtwork {
        val customUri = normalizeUri(customCoverPath)
        if (customUri != null) {
            return ResolvedArtwork.CustomCover(
                uri = customUri,
                cacheKey = "custom:$customUri",
            )
        }

        val fileUri = normalizeUri(fileArtworkUri)
            ?.takeUnless { it.startsWith(EmbeddedTrackArtwork.SHARED_ALBUM_ART_PREFIX) }
        if (fileUri != null) {
            return ResolvedArtwork.FileArtwork(
                uri = fileUri,
                cacheKey = "file:$fileUri",
            )
        }

        return resolveFallback(defaultArtwork)
    }

    /**
     * Resolves artwork directly for a [MediaTrack], preserving per-track custom cover precedence
     * and avoiding MediaStore's shared `albumart` URI for audio tracks.
     */
    fun resolveForTrack(
        track: MediaTrack,
        defaultArtwork: DefaultArtworkConfig = DefaultArtworkConfig(),
    ): ResolvedArtwork = resolveForFields(
        trackId = track.id,
        dateModifiedSec = track.dateModifiedSec,
        contentUri = track.contentUri,
        albumArtUri = track.albumArtUri,
        coverPath = track.coverPath,
        isAudio = track.mediaType == MediaType.AUDIO,
        defaultArtwork = defaultArtwork,
        sizeBytes = track.sizeBytes,
    )

    /**
     * Resolves artwork for raw track fields (useful in Queue & sheets where active track metadata
     * overlays the queued item).
     */
    fun resolveForFields(
        trackId: Long,
        dateModifiedSec: Long,
        contentUri: String,
        albumArtUri: String?,
        coverPath: String? = null,
        isAudio: Boolean = true,
        defaultArtwork: DefaultArtworkConfig = DefaultArtworkConfig(),
        sizeBytes: Long = 0L,
    ): ResolvedArtwork {
        val customUri = normalizeUri(coverPath)
        if (customUri != null) {
            return ResolvedArtwork.CustomCover(
                uri = customUri,
                cacheKey = "custom:$customUri",
            )
        }

        val fileArtUri = if (isAudio) {
            if (albumArtUri.isNullOrBlank() ||
                albumArtUri.startsWith(EmbeddedTrackArtwork.SHARED_ALBUM_ART_PREFIX)
            ) {
                EmbeddedTrackArtwork.buildUri(
                    trackId = trackId,
                    dateModifiedSec = dateModifiedSec,
                    contentUri = contentUri,
                    sizeBytes = sizeBytes,
                )
            } else {
                albumArtUri
            }
        } else {
            albumArtUri
        }

        return resolve(
            customCoverPath = null,
            fileArtworkUri = fileArtUri,
            defaultArtwork = defaultArtwork,
        )
    }

    /**
     * Returns the fallback tier when a track has no custom cover and no embedded/file artwork:
     * user-selected [ResolvedArtwork.DefaultCover] (with versioned cache key) or [ResolvedArtwork.LogoFallback].
     */
    fun resolveFallback(defaultArtwork: DefaultArtworkConfig): ResolvedArtwork {
        val defaultUri = normalizeUri(defaultArtwork.uri) ?: return ResolvedArtwork.LogoFallback
        return ResolvedArtwork.DefaultCover(
            uri = defaultUri,
            cacheKey = defaultCacheKey(defaultUri, defaultArtwork.version),
        )
    }

    /**
     * Builds a deterministic cache key for the user-selected default cover incorporating [version]
     * so replacing or resetting the image always busts Coil's memory and disk caches.
     */
    fun defaultCacheKey(normalizedUri: String, version: Long): String =
        "default:$normalizedUri@v$version"
}
