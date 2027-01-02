package com.vplayer.core.data.local.mediastore

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.MediaStore
import com.vplayer.core.data.R as DataR
import com.vplayer.core.data.di.IoDispatcher
import com.vplayer.core.data.local.db.TrackEntity
import com.vplayer.core.data.logging.AppErrorLog
import com.vplayer.core.data.model.MediaTrackSource
import com.vplayer.core.data.model.MediaType
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Result returned by [AudioScanner.scanAudioTracks].
 * Keeps failure and permission-denied cases distinct so Room cache is never cleared on error.
 */
sealed interface AudioScanResult {
    data class Success(val tracks: List<TrackEntity>) : AudioScanResult
    data object PermissionDenied : AudioScanResult
    data class Failure(val message: String, val cause: Throwable? = null) : AudioScanResult
}

/**
 * Result returned by [AudioScanner.scanAudioTracksIncremental].
 */
sealed interface IncrementalAudioScanResult {
    data class Success(
        val newTracks: List<TrackEntity>,
        val updatedTracks: List<TrackEntity>,
        val deletedIds: List<Long>,
        val presentTrackIds: Set<Long>,
        val stats: IncrementalSyncStats,
        val hiddenFileNameBackfills: Map<Long, String> = emptyMap(),
    ) : IncrementalAudioScanResult

    data object PermissionDenied : IncrementalAudioScanResult
    data class Failure(val message: String, val cause: Throwable? = null) : IncrementalAudioScanResult
}

/**
 * Result returned by [AudioScanner.scanTrashedAudioTracks] on Android 11+ (API 30+).
 */
sealed interface TrashedAudioScanResult {
    data class Success(val tracks: List<TrackEntity>) : TrashedAudioScanResult
    data object UnsupportedOrDenied : TrashedAudioScanResult
    data class Failure(val message: String, val cause: Throwable? = null) : TrashedAudioScanResult
}

/**
 * Safe, IO-bound MediaStore scanner that indexes local audio files into [TrackEntity] rows.
 * - Uses per-track embedded artwork URIs (`vplayer-art://`) instead of shared MediaStore albumId
 *   URIs so songs in the same folder never show another song's cover art.
 * - Supports incremental sync so unchanged files skip ID3 tag lookups and Room UPDATE writes.
 * - Uses RELATIVE_PATH on Android 10+ (API 29+) and DATA only on older versions.
 */
@Singleton
class AudioScanner @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val contentResolver: ContentResolver,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) {
    suspend fun scanAudioTracks(includeShortAudio: Boolean = false): AudioScanResult =
        when (
            val result = scanAudioTracksIncremental(
                existingById = emptyMap(),
                includeShortAudio = includeShortAudio,
            )
        ) {
            is IncrementalAudioScanResult.Success -> AudioScanResult.Success(result.newTracks + result.updatedTracks)
            is IncrementalAudioScanResult.PermissionDenied -> AudioScanResult.PermissionDenied
            is IncrementalAudioScanResult.Failure -> AudioScanResult.Failure(result.message, result.cause)
        }

    suspend fun scanAudioTracksIncremental(
        existingById: Map<Long, TrackEntity>,
        includeShortAudio: Boolean = false,
        ignoredTrackIds: Set<Long> = emptySet(),
    ): IncrementalAudioScanResult = withContext(ioDispatcher) {
        if (!MediaPermissionHelper.hasAudioReadPermission(context)) {
            return@withContext IncrementalAudioScanResult.PermissionDenied
        }

        val startMs = SystemClock.elapsedRealtime()
        val minDurationMs = if (includeShortAudio) 0L else MIN_AUDIO_DURATION_MS
        val scannerPrefs = runCatching {
            context.getSharedPreferences(SCANNER_PREFS_NAME, Context.MODE_PRIVATE)
        }.getOrNull()
        val forceOpaqueRescan = existingById.isNotEmpty() &&
            (scannerPrefs?.getInt(KEY_METADATA_SCAN_VERSION, 0) ?: 0) < CURRENT_METADATA_SCAN_VERSION

        val collectionUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        } else {
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        }

        val folderColumn = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Audio.Media.RELATIVE_PATH
        } else {
            @Suppress("DEPRECATION")
            MediaStore.Audio.Media.DATA
        }

        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.MIME_TYPE,
            MediaStore.Audio.Media.DATE_ADDED,
            MediaStore.Audio.Media.DATE_MODIFIED,
            folderColumn,
        )

        val selection = if (includeShortAudio) {
            "${MediaStore.Audio.Media.IS_MUSIC} != 0"
        } else {
            "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND ${MediaStore.Audio.Media.DURATION} >= ?"
        }
        val selectionArgs = if (includeShortAudio) null else arrayOf(minDurationMs.toString())
        val sortOrder = "${MediaStore.Audio.Media.DATE_ADDED} DESC"

        try {
            val newTracks = mutableListOf<TrackEntity>()
            val updatedTracks = mutableListOf<TrackEntity>()
            val fingerprints = mutableListOf<MediaStoreTrackFingerprint>()
            val seenScanIds = HashSet<Long>()
            val seenPathKeyToTrackId = HashMap<String, Long>()
            val hiddenFileNameBackfills = HashMap<Long, String>()
            var metadataReadsCount = 0

            val cursor = contentResolver.query(
                collectionUri,
                projection,
                selection,
                selectionArgs,
                sortOrder,
            ) ?: return@withContext IncrementalAudioScanResult.Failure(
                message = context.getString(DataR.string.error_mediastore_unavailable),
            )

            cursor.use { c ->
                val idIdx = c.getColumnIndex(MediaStore.Audio.Media._ID)
                val displayNameIdx = c.getColumnIndex(MediaStore.Audio.Media.DISPLAY_NAME)
                val titleIdx = c.getColumnIndex(MediaStore.Audio.Media.TITLE)
                val artistIdx = c.getColumnIndex(MediaStore.Audio.Media.ARTIST)
                val albumIdx = c.getColumnIndex(MediaStore.Audio.Media.ALBUM)
                val durationIdx = c.getColumnIndex(MediaStore.Audio.Media.DURATION)
                val sizeIdx = c.getColumnIndex(MediaStore.Audio.Media.SIZE)
                val mimeTypeIdx = c.getColumnIndex(MediaStore.Audio.Media.MIME_TYPE)
                val dateAddedIdx = c.getColumnIndex(MediaStore.Audio.Media.DATE_ADDED)
                val dateModifiedIdx = c.getColumnIndex(MediaStore.Audio.Media.DATE_MODIFIED)
                val folderColIdx = c.getColumnIndex(folderColumn)

                if (idIdx < 0 || durationIdx < 0) {
                    return@withContext IncrementalAudioScanResult.Failure(
                        message = context.getString(DataR.string.error_mediastore_columns_missing),
                    )
                }

                val unknownTitle = context.getString(DataR.string.fallback_unknown_title)
                val unknownArtist = context.getString(DataR.string.fallback_unknown_artist)

                while (c.moveToNext()) {
                    // Guard each row individually so a corrupted tag never aborts the whole scan.
                    runCatching {
                        val id = c.getLong(idIdx)
                        val duration = if (!c.isNull(durationIdx)) {
                            c.getLong(durationIdx).coerceAtLeast(0L)
                        } else {
                            0L
                        }
                        if (id <= 0L || (!includeShortAudio && duration < minDurationMs)) return@runCatching
                        if (id in ignoredTrackIds) return@runCatching
                        if (!seenScanIds.add(id)) {
                            AppErrorLog.warn("AudioScanner", "Skipped duplicate MediaStore row id=$id")
                            return@runCatching
                        }

                        val size = if (sizeIdx >= 0 && !c.isNull(sizeIdx)) c.getLong(sizeIdx).coerceAtLeast(0L) else 0L
                        val mimeType = sanitizeText(
                            raw = safeString(c, mimeTypeIdx),
                            fallback = DEFAULT_MIME_TYPE,
                            maxLength = 64,
                        )
                        val dateAdded = if (dateAddedIdx >= 0 && !c.isNull(dateAddedIdx)) {
                            c.getLong(dateAddedIdx).coerceAtLeast(0L)
                        } else {
                            0L
                        }
                        val dateModified = if (dateModifiedIdx >= 0 && !c.isNull(dateModifiedIdx)) {
                            c.getLong(dateModifiedIdx).coerceAtLeast(0L)
                        } else {
                            0L
                        }

                        val rawFolder = safeString(c, folderColIdx)
                        val folderPath = extractFolderPath(rawFolder)
                        val rawDisplayNamePreview = sanitizeText(
                            raw = safeString(c, displayNameIdx),
                            fallback = "",
                            maxLength = MAX_TITLE_LENGTH,
                        )
                        val existing = existingById[id]
                        val pathKey = com.vplayer.core.data.local.db.TrackIdentityDeduplicator
                            .normalizedFolderFileKey(folderPath, rawDisplayNamePreview)
                        if (pathKey != null) {
                            val previousId = seenPathKeyToTrackId[pathKey]
                            if (previousId != null) {
                                val previousIsExisting = existingById.containsKey(previousId)
                                val currentIsExisting = existing != null
                                if (!previousIsExisting && currentIsExisting) {
                                    fingerprints.removeAll { it.id == previousId }
                                    newTracks.removeAll { it.id == previousId }
                                    updatedTracks.removeAll { it.id == previousId }
                                    hiddenFileNameBackfills.remove(previousId)
                                    seenPathKeyToTrackId[pathKey] = id
                                    AppErrorLog.warn(
                                        "AudioScanner",
                                        "Replaced duplicate new MediaStore path id=$previousId with existing id=$id key='$pathKey'",
                                    )
                                } else {
                                    AppErrorLog.warn(
                                        "AudioScanner",
                                        "Skipped duplicate MediaStore path id=$id key='$pathKey'",
                                    )
                                    return@runCatching
                                }
                            } else {
                                seenPathKeyToTrackId[pathKey] = id
                            }
                        }
                        val contentUriObj = ContentUris.withAppendedId(collectionUri, id)
                        val contentUri = contentUriObj.toString()

                        val fingerprint = MediaStoreTrackFingerprint(
                            id = id,
                            duration = duration,
                            size = size,
                            dateAdded = dateAdded,
                            dateModified = dateModified,
                            mimeType = mimeType,
                            folderPath = folderPath,
                            contentUri = contentUri,
                        )
                        fingerprints.add(fingerprint)
                        val rawDisplayName = rawDisplayNamePreview
                        // Skip full tag decoding and Room UPDATE for unchanged files.
                        if (existing != null &&
                            !IncrementalLibrarySync.needsFullRead(existing, fingerprint, forceOpaqueRescan)
                        ) {
                            if (existing.isHidden && existing.fileName.isBlank() && rawDisplayName.isNotBlank()) {
                                hiddenFileNameBackfills[id] = rawDisplayName
                            }
                            return@runCatching
                        }

                        metadataReadsCount++
                        val displayName = rawDisplayName.substringBeforeLast('.')
                        val rawTitle = safeString(c, titleIdx)
                        val rawArtist = safeString(c, artistIdx)
                        val rawAlbum = safeString(c, albumIdx)

                        val artistNeedsLookup = rawArtist != MediaStore.UNKNOWN_STRING &&
                            rawArtist.isNotBlank() &&
                            AudioTagEncodingFixer.needsRawTagLookup(rawArtist)
                        val albumNeedsLookup = rawAlbum != MediaStore.UNKNOWN_STRING &&
                            rawAlbum.isNotBlank() &&
                            AudioTagEncodingFixer.needsRawTagLookup(rawAlbum)
                        val titleNeedsLookup = AudioTagEncodingFixer.isLikelyOpaqueTitle(
                            rawTitle = rawTitle,
                            fileDisplayName = rawDisplayName,
                        )

                        val rawEmbedded = if (titleNeedsLookup || artistNeedsLookup || albumNeedsLookup) {
                            AudioTagEncodingFixer.readEmbeddedTags(
                                context = context,
                                contentResolver = contentResolver,
                                uri = contentUriObj,
                                fileDisplayName = rawDisplayName,
                            )
                        } else {
                            null
                        }

                        val title = AudioTagEncodingFixer.resolveCleanTag(
                            mediaStoreValue = rawTitle,
                            rawId3Value = rawEmbedded?.title,
                            fallback = displayName.ifBlank { unknownTitle },
                            maxLength = MAX_TITLE_LENGTH,
                            fileDisplayName = rawDisplayName,
                        )

                        val artist = if (rawArtist == MediaStore.UNKNOWN_STRING) {
                            rawEmbedded?.artist?.takeUnless { AudioTagEncodingFixer.isUnreadableTag(it) }
                                ?.let { AudioTagEncodingFixer.repairMojibake(it).take(MAX_METADATA_LENGTH).trim() }
                                ?.takeIf { it.isNotEmpty() }
                                ?: unknownArtist
                        } else {
                            AudioTagEncodingFixer.resolveCleanTag(
                                mediaStoreValue = rawArtist,
                                rawId3Value = rawEmbedded?.artist,
                                fallback = unknownArtist,
                                maxLength = MAX_METADATA_LENGTH,
                                unknownSentinel = MediaStore.UNKNOWN_STRING,
                            )
                        }

                        val album = if (rawAlbum == MediaStore.UNKNOWN_STRING) {
                            rawEmbedded?.album?.takeUnless { AudioTagEncodingFixer.isUnreadableTag(it) }
                                ?.let { AudioTagEncodingFixer.repairMojibake(it).take(MAX_METADATA_LENGTH).trim() }
                                .orEmpty()
                        } else {
                            AudioTagEncodingFixer.resolveCleanTag(
                                mediaStoreValue = rawAlbum,
                                rawId3Value = rawEmbedded?.album,
                                fallback = "",
                                maxLength = MAX_METADATA_LENGTH,
                                unknownSentinel = MediaStore.UNKNOWN_STRING,
                            )
                        }

                        val folderName = extractFolderName(folderPath)
                        val embeddedArtUri = EmbeddedTrackArtwork.buildUri(
                            trackId = id,
                            dateModifiedSec = dateModified,
                            contentUri = contentUri,
                            sizeBytes = size,
                        )

                        val entity = TrackEntity(
                            id = id,
                            title = title,
                            artist = artist,
                            album = album,
                            folderName = folderName,
                            folderPath = folderPath,
                            duration = duration,
                            size = size,
                            mimeType = mimeType,
                            dateAdded = dateAdded,
                            uri = contentUri,
                            albumArtUri = embeddedArtUri,
                            mediaType = MediaType.AUDIO.name,
                            source = MediaTrackSource.MEDIASTORE.name,
                            dateModified = dateModified,
                            fileName = rawDisplayName,
                            isHidden = existing?.isHidden ?: false,
                            isFavorite = existing?.isFavorite ?: false,
                            playCount = existing?.playCount ?: 0,
                            lastPlayedPosition = existing?.lastPlayedPosition ?: 0L,
                            lastPlayedAtMs = existing?.lastPlayedAtMs ?: 0L,
                            skipCount = existing?.skipCount ?: 0,
                            isTrashed = existing?.isTrashed ?: false,
                            trashedAtMs = existing?.trashedAtMs,
                            trashExpiresAtMs = existing?.trashExpiresAtMs,
                        )
                        if (existing == null) {
                            newTracks.add(entity)
                        } else {
                            updatedTracks.add(entity)
                        }
                    }
                }
            }

            val plan = IncrementalLibrarySync.computePlan(
                existingById = existingById,
                scannedFingerprints = fingerprints,
                forceOpaqueRescan = forceOpaqueRescan,
            )
            if (forceOpaqueRescan) {
                scannerPrefs?.edit()?.putInt(KEY_METADATA_SCAN_VERSION, CURRENT_METADATA_SCAN_VERSION)?.apply()
            }
            val presentIds = fingerprints.mapTo(HashSet(fingerprints.size)) { it.id }
            val durationMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(0L)
            val stats = IncrementalSyncStats(
                durationMs = durationMs,
                scannedCount = fingerprints.size,
                metadataReadsCount = metadataReadsCount,
                addedCount = newTracks.size,
                updatedCount = updatedTracks.size,
                deletedCount = plan.deletedIds.size,
                unchangedCount = plan.unchangedIds.size,
            )

            IncrementalAudioScanResult.Success(
                newTracks = newTracks,
                updatedTracks = updatedTracks,
                deletedIds = plan.deletedIds,
                presentTrackIds = presentIds,
                stats = stats,
                hiddenFileNameBackfills = hiddenFileNameBackfills,
            )
        } catch (securityException: SecurityException) {
            AppErrorLog.warn("AudioScanner", "SecurityException querying MediaStore", securityException)
            IncrementalAudioScanResult.PermissionDenied
        } catch (throwable: Throwable) {
            AppErrorLog.record("AudioScanner", "Unexpected AudioScanner failure", throwable)
            IncrementalAudioScanResult.Failure(
                message = throwable.localizedMessage ?: context.getString(DataR.string.error_audio_scan_unexpected),
                cause = throwable,
            )
        }
    }

    /**
     * Queries Android MediaStore's system Trash ([MediaStore.QUERY_ARG_MATCH_TRASHED] = [MediaStore.MATCH_ONLY])
     * on Android 11+ (API 30+) so externally trashed items, pre-existing trashed items, and items
     * trashed concurrently with an incremental library sync are all accurately surfaced.
     */
    suspend fun scanTrashedAudioTracks(
        existingById: Map<Long, TrackEntity> = emptyMap(),
        nowMs: Long = System.currentTimeMillis(),
    ): TrashedAudioScanResult = withContext(ioDispatcher) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R ||
            !MediaPermissionHelper.hasAudioReadPermission(context)
        ) {
            return@withContext TrashedAudioScanResult.UnsupportedOrDenied
        }

        val collectionUri = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val folderColumn = MediaStore.Audio.Media.RELATIVE_PATH
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.MIME_TYPE,
            MediaStore.Audio.Media.DATE_ADDED,
            MediaStore.Audio.Media.DATE_MODIFIED,
            MediaStore.Audio.Media.DATE_EXPIRES,
            MediaStore.Audio.Media.IS_TRASHED,
            MediaStore.Audio.Media.IS_MUSIC,
            MediaStore.Audio.Media.IS_RINGTONE,
            MediaStore.Audio.Media.IS_NOTIFICATION,
            MediaStore.Audio.Media.IS_ALARM,
            folderColumn,
        )
        val queryArgs = Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_ONLY)
        }

        try {
            val cursor = contentResolver.query(
                collectionUri,
                projection,
                queryArgs,
                null,
            ) ?: return@withContext TrashedAudioScanResult.Failure(
                message = context.getString(DataR.string.error_mediastore_unavailable),
            )

            val trashedTracks = mutableListOf<TrackEntity>()
            cursor.use { c ->
                val idIdx = c.getColumnIndex(MediaStore.Audio.Media._ID)
                if (idIdx < 0) {
                    return@withContext TrashedAudioScanResult.Failure(
                        message = context.getString(DataR.string.error_mediastore_columns_missing),
                    )
                }
                val displayNameIdx = c.getColumnIndex(MediaStore.Audio.Media.DISPLAY_NAME)
                val titleIdx = c.getColumnIndex(MediaStore.Audio.Media.TITLE)
                val artistIdx = c.getColumnIndex(MediaStore.Audio.Media.ARTIST)
                val albumIdx = c.getColumnIndex(MediaStore.Audio.Media.ALBUM)
                val durationIdx = c.getColumnIndex(MediaStore.Audio.Media.DURATION)
                val sizeIdx = c.getColumnIndex(MediaStore.Audio.Media.SIZE)
                val mimeTypeIdx = c.getColumnIndex(MediaStore.Audio.Media.MIME_TYPE)
                val dateAddedIdx = c.getColumnIndex(MediaStore.Audio.Media.DATE_ADDED)
                val dateModifiedIdx = c.getColumnIndex(MediaStore.Audio.Media.DATE_MODIFIED)
                val dateExpiresIdx = c.getColumnIndex(MediaStore.Audio.Media.DATE_EXPIRES)
                val isTrashedIdx = c.getColumnIndex(MediaStore.Audio.Media.IS_TRASHED)
                val isMusicIdx = c.getColumnIndex(MediaStore.Audio.Media.IS_MUSIC)
                val isRingtoneIdx = c.getColumnIndex(MediaStore.Audio.Media.IS_RINGTONE)
                val isNotificationIdx = c.getColumnIndex(MediaStore.Audio.Media.IS_NOTIFICATION)
                val isAlarmIdx = c.getColumnIndex(MediaStore.Audio.Media.IS_ALARM)
                val folderColIdx = c.getColumnIndex(folderColumn)

                val unknownTitle = context.getString(DataR.string.fallback_unknown_title)
                val unknownArtist = context.getString(DataR.string.fallback_unknown_artist)

                while (c.moveToNext()) {
                    runCatching {
                        val id = c.getLong(idIdx)
                        if (id <= 0L) return@runCatching
                        if (isTrashedIdx >= 0 && !c.isNull(isTrashedIdx) && c.getInt(isTrashedIdx) != 1) {
                            return@runCatching
                        }

                        val existing = existingById[id]
                        val duration = if (durationIdx >= 0 && !c.isNull(durationIdx)) {
                            c.getLong(durationIdx).coerceAtLeast(0L)
                        } else {
                            existing?.duration ?: 0L
                        }
                        val isMusic = if (isMusicIdx >= 0 && !c.isNull(isMusicIdx)) c.getInt(isMusicIdx) != 0 else true
                        val isRingtone = isRingtoneIdx >= 0 && !c.isNull(isRingtoneIdx) && c.getInt(isRingtoneIdx) != 0
                        val isNotification = isNotificationIdx >= 0 && !c.isNull(isNotificationIdx) && c.getInt(isNotificationIdx) != 0
                        val isAlarm = isAlarmIdx >= 0 && !c.isNull(isAlarmIdx) && c.getInt(isAlarmIdx) != 0
                        val isUserAudio = existing != null ||
                            isMusic ||
                            (!isRingtone && !isNotification && !isAlarm && duration > 0L)
                        if (!isUserAudio) return@runCatching

                        val expiresSec = if (dateExpiresIdx >= 0 && !c.isNull(dateExpiresIdx)) {
                            c.getLong(dateExpiresIdx).coerceAtLeast(0L)
                        } else {
                            0L
                        }
                        val expiresAtMs = if (expiresSec > 0L) expiresSec * 1_000L else existing?.trashExpiresAtMs
                        val resolvedExpiresMs = expiresAtMs ?: (nowMs + DEFAULT_TRASH_RETENTION_MS)
                        val resolvedTrashedAtMs = existing?.trashedAtMs ?: if (expiresSec > 0L) {
                            (resolvedExpiresMs - DEFAULT_TRASH_RETENTION_MS).coerceIn(0L, nowMs)
                        } else {
                            nowMs
                        }

                        if (existing != null) {
                            val existingNeedsTagFix = AudioTagEncodingFixer.isLikelyOpaqueTitle(
                                rawTitle = existing.title,
                                fileDisplayName = existing.fileName,
                            )
                            val updatedExisting = if (existingNeedsTagFix) {
                                val contentUriObj = ContentUris.withAppendedId(collectionUri, id)
                                val cleanDisplayName = existing.fileName.ifBlank {
                                    stripTrashedPrefix(
                                        sanitizeText(safeString(c, displayNameIdx), fallback = "", maxLength = MAX_TITLE_LENGTH),
                                    )
                                }
                                val rawEmbedded = AudioTagEncodingFixer.readEmbeddedTags(
                                    context = context,
                                    contentResolver = contentResolver,
                                    uri = contentUriObj,
                                    fileDisplayName = cleanDisplayName,
                                )
                                val nextTitle = AudioTagEncodingFixer.resolveCleanTag(
                                    mediaStoreValue = existing.title,
                                    rawId3Value = rawEmbedded?.title,
                                    fallback = cleanDisplayName.substringBeforeLast('.').ifBlank { existing.title },
                                    maxLength = MAX_TITLE_LENGTH,
                                    fileDisplayName = cleanDisplayName,
                                )
                                val nextArtist = rawEmbedded?.artist?.takeUnless { AudioTagEncodingFixer.isUnreadableTag(it) }
                                    ?.let { AudioTagEncodingFixer.repairMojibake(it).take(MAX_METADATA_LENGTH).trim() }
                                    ?.takeIf { it.isNotEmpty() && existing.artist == unknownArtist }
                                    ?: existing.artist
                                val nextAlbum = rawEmbedded?.album?.takeUnless { AudioTagEncodingFixer.isUnreadableTag(it) }
                                    ?.let { AudioTagEncodingFixer.repairMojibake(it).take(MAX_METADATA_LENGTH).trim() }
                                    ?.takeIf { it.isNotEmpty() && existing.album.isBlank() }
                                    ?: existing.album
                                existing.copy(
                                    title = nextTitle,
                                    artist = nextArtist,
                                    album = nextAlbum,
                                    fileName = cleanDisplayName,
                                    isTrashed = true,
                                    trashedAtMs = resolvedTrashedAtMs,
                                    trashExpiresAtMs = resolvedExpiresMs,
                                )
                            } else {
                                existing.copy(
                                    isTrashed = true,
                                    trashedAtMs = resolvedTrashedAtMs,
                                    trashExpiresAtMs = resolvedExpiresMs,
                                )
                            }
                            trashedTracks.add(updatedExisting)
                            return@runCatching
                        }

                        val size = if (sizeIdx >= 0 && !c.isNull(sizeIdx)) c.getLong(sizeIdx).coerceAtLeast(0L) else 0L
                        val mimeType = sanitizeText(
                            raw = safeString(c, mimeTypeIdx),
                            fallback = DEFAULT_MIME_TYPE,
                            maxLength = 64,
                        )
                        val dateAdded = if (dateAddedIdx >= 0 && !c.isNull(dateAddedIdx)) {
                            c.getLong(dateAddedIdx).coerceAtLeast(0L)
                        } else {
                            0L
                        }
                        val dateModified = if (dateModifiedIdx >= 0 && !c.isNull(dateModifiedIdx)) {
                            c.getLong(dateModifiedIdx).coerceAtLeast(0L)
                        } else {
                            0L
                        }
                        val folderPath = extractFolderPath(safeString(c, folderColIdx))
                        val contentUriObj = ContentUris.withAppendedId(collectionUri, id)
                        val contentUri = contentUriObj.toString()

                        val cleanDisplayName = stripTrashedPrefix(
                            sanitizeText(
                                raw = safeString(c, displayNameIdx),
                                fallback = "",
                                maxLength = MAX_TITLE_LENGTH,
                            ),
                        )
                        val baseDisplayName = cleanDisplayName.substringBeforeLast('.')
                        val rawTitle = stripTrashedPrefix(safeString(c, titleIdx))
                        val rawArtist = safeString(c, artistIdx)
                        val rawAlbum = safeString(c, albumIdx)

                        val artistNeedsLookup = rawArtist != MediaStore.UNKNOWN_STRING &&
                            rawArtist.isNotBlank() &&
                            AudioTagEncodingFixer.needsRawTagLookup(rawArtist)
                        val albumNeedsLookup = rawAlbum != MediaStore.UNKNOWN_STRING &&
                            rawAlbum.isNotBlank() &&
                            AudioTagEncodingFixer.needsRawTagLookup(rawAlbum)
                        val titleNeedsLookup = AudioTagEncodingFixer.isLikelyOpaqueTitle(
                            rawTitle = rawTitle,
                            fileDisplayName = cleanDisplayName,
                        )

                        val rawEmbedded = if (titleNeedsLookup || artistNeedsLookup || albumNeedsLookup) {
                            AudioTagEncodingFixer.readEmbeddedTags(
                                context = context,
                                contentResolver = contentResolver,
                                uri = contentUriObj,
                                fileDisplayName = cleanDisplayName,
                            )
                        } else {
                            null
                        }

                        val title = AudioTagEncodingFixer.resolveCleanTag(
                            mediaStoreValue = rawTitle,
                            rawId3Value = rawEmbedded?.title,
                            fallback = baseDisplayName.ifBlank { unknownTitle },
                            maxLength = MAX_TITLE_LENGTH,
                            fileDisplayName = cleanDisplayName,
                        )
                        val artist = if (rawArtist == MediaStore.UNKNOWN_STRING) {
                            rawEmbedded?.artist?.takeUnless { AudioTagEncodingFixer.isUnreadableTag(it) }
                                ?.let { AudioTagEncodingFixer.repairMojibake(it).take(MAX_METADATA_LENGTH).trim() }
                                ?.takeIf { it.isNotEmpty() }
                                ?: unknownArtist
                        } else {
                            AudioTagEncodingFixer.resolveCleanTag(
                                mediaStoreValue = rawArtist,
                                rawId3Value = rawEmbedded?.artist,
                                fallback = unknownArtist,
                                maxLength = MAX_METADATA_LENGTH,
                                unknownSentinel = MediaStore.UNKNOWN_STRING,
                            )
                        }
                        val album = if (rawAlbum == MediaStore.UNKNOWN_STRING) {
                            rawEmbedded?.album?.takeUnless { AudioTagEncodingFixer.isUnreadableTag(it) }
                                ?.let { AudioTagEncodingFixer.repairMojibake(it).take(MAX_METADATA_LENGTH).trim() }
                                .orEmpty()
                        } else {
                            AudioTagEncodingFixer.resolveCleanTag(
                                mediaStoreValue = rawAlbum,
                                rawId3Value = rawEmbedded?.album,
                                fallback = "",
                                maxLength = MAX_METADATA_LENGTH,
                                unknownSentinel = MediaStore.UNKNOWN_STRING,
                            )
                        }
                        val folderName = extractFolderName(folderPath)
                        val embeddedArtUri = EmbeddedTrackArtwork.buildUri(
                            trackId = id,
                            dateModifiedSec = dateModified,
                            contentUri = contentUri,
                            sizeBytes = size,
                        )

                        trashedTracks.add(
                            TrackEntity(
                                id = id,
                                title = title,
                                artist = artist,
                                album = album,
                                folderName = folderName,
                                folderPath = folderPath,
                                duration = duration,
                                size = size,
                                mimeType = mimeType,
                                dateAdded = dateAdded,
                                uri = contentUri,
                                albumArtUri = embeddedArtUri,
                                mediaType = MediaType.AUDIO.name,
                                source = MediaTrackSource.MEDIASTORE.name,
                                isTrashed = true,
                                trashedAtMs = resolvedTrashedAtMs,
                                trashExpiresAtMs = resolvedExpiresMs,
                                dateModified = dateModified,
                                fileName = cleanDisplayName,
                            ),
                        )
                    }
                }
            }
            TrashedAudioScanResult.Success(trashedTracks)
        } catch (securityException: SecurityException) {
            AppErrorLog.warn("AudioScanner", "SecurityException querying MediaStore trash", securityException)
            TrashedAudioScanResult.UnsupportedOrDenied
        } catch (throwable: Throwable) {
            AppErrorLog.record("AudioScanner", "Unexpected MediaStore trash query failure", throwable)
            TrashedAudioScanResult.Failure(
                message = throwable.localizedMessage ?: context.getString(DataR.string.error_audio_scan_unexpected),
                cause = throwable,
            )
        }
    }

    private fun safeString(cursor: android.database.Cursor, columnIndex: Int): String {
        if (columnIndex < 0 || cursor.isNull(columnIndex)) return ""
        return runCatching { cursor.getString(columnIndex).orEmpty() }.getOrDefault("")
    }

    /**
     * Strips control characters (preserving Unicode Arabic/Latin/punctuation) and caps length
     * so corrupted ID3 tags never trigger UI overflow or rendering crashes.
     */
    private fun sanitizeText(raw: String, fallback: String, maxLength: Int): String {
        val cleaned = buildString(raw.length.coerceAtMost(maxLength)) {
            for (ch in raw) {
                if (length >= maxLength) break
                val isControl = ch.code in 0x00..0x1F || ch.code == 0x7F
                if (!isControl) append(ch)
            }
        }.trim()
        return cleaned.ifBlank { fallback }
    }

    private fun extractFolderPath(rawPath: String): String {
        val sanitized = sanitizeText(rawPath, fallback = "", maxLength = MAX_PATH_LENGTH)
        if (sanitized.isBlank()) return DEFAULT_FOLDER
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            sanitized.replace('\\', '/').trimEnd('/').ifBlank { DEFAULT_FOLDER }
        } else {
            runCatching { File(sanitized).parent.orEmpty() }
                .getOrDefault("")
                .replace('\\', '/')
                .trimEnd('/')
                .ifBlank { DEFAULT_FOLDER }
        }
    }

    private fun extractFolderName(folderPath: String): String {
        val segment = folderPath.trimEnd('/').substringAfterLast('/')
        return sanitizeText(segment, fallback = DEFAULT_FOLDER, maxLength = MAX_METADATA_LENGTH)
    }

    private fun stripTrashedPrefix(raw: String): String {
        val trimmed = raw.trim()
        return TRASHED_PREFIX_REGEX.matchEntire(trimmed)?.groupValues?.getOrNull(1)?.trim() ?: trimmed
    }

    companion object {
        const val MIN_AUDIO_DURATION_MS = 15_000L
        const val DEFAULT_TRASH_RETENTION_MS = 30L * 24L * 60L * 60L * 1_000L
        private const val SCANNER_PREFS_NAME = "vplayer_scanner_prefs"
        private const val KEY_METADATA_SCAN_VERSION = "metadata_scan_version"
        private const val CURRENT_METADATA_SCAN_VERSION = 3
        private val TRASHED_PREFIX_REGEX = Regex("^\\.trashed-\\d+-(.+)$")
        private const val MAX_TITLE_LENGTH = 240
        private const val MAX_METADATA_LENGTH = 160
        private const val MAX_PATH_LENGTH = 512
        private const val DEFAULT_MIME_TYPE = "audio/*"
        private const val DEFAULT_FOLDER = "Music"
    }
}
