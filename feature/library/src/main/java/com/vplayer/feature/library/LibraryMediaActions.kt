package com.vplayer.feature.library

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.Settings
import androidx.activity.result.IntentSenderRequest
import com.vplayer.core.data.local.mediastore.AudioFileTitleUpdater
import com.vplayer.core.data.local.mediastore.AudioWriteRequestHelper
import com.vplayer.core.data.logging.AppErrorLog
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.data.model.MediaTrackSource
import com.vplayer.core.data.video.TrashedVideoItem
import com.vplayer.core.designsystem.R as DsR
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.ceil

sealed interface RingtoneActionResult {
    data object Success : RingtoneActionResult
    data object PermissionRequired : RingtoneActionResult
    data class Failure(val message: String) : RingtoneActionResult
}

/**
 * Result of checking whether a specific [MediaTrack] supports moving to the system Trash.
 */
enum class TrashSupport {
    SUPPORTED,
    UNSUPPORTED_SAF,
    UNSUPPORTED_LEGACY_ANDROID,
}

/**
 * Result of inspecting a SAF document provider's delete capability.
 */
data class SafDeleteCapability(
    val supportsTrash: Boolean = false,
    val supportsDelete: Boolean = true,
)

data class ResolvedMediaStoreDeleteTarget(
    val track: MediaTrack,
    val realVolumeUri: Uri,
    val volumeName: String?,
)

sealed interface MediaStoreDeletePreparation {
    /**
     * - [missingTracks]: confirmed absent from MediaStore (including pending & trashed rows) and safe to remove from Recently Deleted without a delete request.
     * - [skippedTracks]: bad/unrequestable URIs skipped after failing single-item `createDeleteRequest` (kept untouched because their file may still exist).
     * - [batchRequest]/[batchTracks]: ready single-dialog request for all valid existing targets (when non-null).
     * - [fallbackSingleRequests]: if the filtered multi-URI batch still throws (e.g., cross-volume restriction), sequential single-item requests to launch one by one.
     */
    data class Ready(
        val missingTracks: List<MediaTrack>,
        val skippedTracks: List<MediaTrack>,
        val batchTracks: List<MediaTrack>,
        val batchRequest: IntentSenderRequest?,
        val fallbackSingleRequests: List<Pair<MediaTrack, IntentSenderRequest>>,
    ) : MediaStoreDeletePreparation
}

sealed interface SingleUriDeletePreparation {
    data object AlreadyMissing : SingleUriDeletePreparation
    data class Ready(val uri: Uri, val request: IntentSenderRequest) : SingleUriDeletePreparation
    data class Failed(val uri: Uri, val error: Throwable?) : SingleUriDeletePreparation
}

data class ResolvedVideoDeleteTarget(
    val item: TrashedVideoItem,
    val realVolumeUri: Uri,
    val volumeName: String?,
)

sealed interface MediaStoreVideoDeletePreparation {
    data class Ready(
        val missingVideos: List<TrashedVideoItem>,
        val skippedVideos: List<TrashedVideoItem>,
        val batchVideos: List<TrashedVideoItem>,
        val batchRequest: IntentSenderRequest?,
        val fallbackSingleRequests: List<Pair<TrashedVideoItem, IntentSenderRequest>>,
    ) : MediaStoreVideoDeletePreparation
}

/**
 * Platform helpers for track context menu actions: share, Trash/Restore/Permanent Delete
 * (MediaStore API 30+), SAF document inspection & deletion, ringtone assignment, and formatting.
 */
object LibraryMediaActions {

    private const val TAG = "LibraryMediaActions"
    const val DAY_MS = 24L * 60L * 60L * 1_000L
    const val DEFAULT_TRASH_RETENTION_DAYS = 30
    const val DEFAULT_TRASH_RETENTION_MS = DEFAULT_TRASH_RETENTION_DAYS * DAY_MS

    fun shareTrack(context: Context, track: MediaTrack): Boolean {
        val uri = runCatching { Uri.parse(track.contentUri) }.getOrNull() ?: return false
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = track.mimeType.ifBlank { "audio/*" }
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, track.title)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return runCatching {
            val chooser = Intent.createChooser(
                shareIntent,
                context.getString(DsR.string.lib_chooser_share_title),
            )
            context.startActivity(chooser)
            true
        }.getOrDefault(false)
    }

    fun shareTracks(context: Context, tracks: List<MediaTrack>): Boolean {
        if (tracks.isEmpty()) return false
        if (tracks.size == 1) return shareTrack(context, tracks.first())
        val uris = ArrayList(tracks.mapNotNull { runCatching { Uri.parse(it.contentUri) }.getOrNull() })
        if (uris.isEmpty()) return false
        val shareIntent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "audio/*"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return runCatching {
            val chooser = Intent.createChooser(
                shareIntent,
                context.getString(DsR.string.lib_chooser_share_title),
            )
            context.startActivity(chooser)
            true
        }.getOrDefault(false)
    }

    /**
     * Checks whether [track] can be moved to the system Trash using MediaStore.createTrashRequest.
     * - SAF-selected files (or non-MediaStore URIs) are handled separately and reported as [TrashSupport.UNSUPPORTED_SAF].
     * - Android 10 and below (API <= 29) do not provide Trash API and return [TrashSupport.UNSUPPORTED_LEGACY_ANDROID].
     */
    fun checkTrashSupport(
        track: MediaTrack,
        sdkInt: Int = Build.VERSION.SDK_INT,
    ): TrashSupport {
        if (track.source == MediaTrackSource.SAF_HIDDEN || !isMediaStoreUri(track.contentUri)) {
            return TrashSupport.UNSUPPORTED_SAF
        }
        if (sdkInt < Build.VERSION_CODES.R) {
            return TrashSupport.UNSUPPORTED_LEGACY_ANDROID
        }
        return TrashSupport.SUPPORTED
    }

    fun isMediaStoreUri(uriString: String): Boolean {
        val parsed = runCatching { Uri.parse(uriString) }.getOrNull() ?: return false
        return parsed.scheme == "content" && parsed.authority == MediaStore.AUTHORITY
    }

    /**
     * Inspects a SAF document URI's flags on Dispatchers.IO.
     * Standard Android SAF [DocumentsContract.Document] does not expose a cross-provider Trash API,
     * so [SafDeleteCapability.supportsTrash] is always false; [supportsDelete] reflects [DocumentsContract.Document.FLAG_SUPPORTS_DELETE].
     */
    suspend fun inspectSafDeleteCapability(
        context: Context,
        track: MediaTrack,
    ): SafDeleteCapability = withContext(Dispatchers.IO) {
        val uri = runCatching { Uri.parse(track.contentUri) }.getOrNull()
            ?: return@withContext SafDeleteCapability(supportsTrash = false, supportsDelete = false)
        val flags = runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(DocumentsContract.Document.COLUMN_FLAGS),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_FLAGS)
                    if (idx >= 0 && !cursor.isNull(idx)) cursor.getInt(idx) else 0
                } else {
                    0
                }
            } ?: 0
        }.getOrDefault(0)
        val canDelete = flags == 0 || (flags and DocumentsContract.Document.FLAG_SUPPORTS_DELETE) != 0
        SafDeleteCapability(supportsTrash = false, supportsDelete = canDelete)
    }

    /**
     * Builds a system confirmation request using MediaStore.createTrashRequest on Android 11+ (API 30+).
     * Pass [moveToTrash] = true to move to Trash, or false to restore from Trash.
     */
    fun createTrashRequest(
        context: Context,
        track: MediaTrack,
        moveToTrash: Boolean,
    ): IntentSenderRequest? {
        if (checkTrashSupport(track) != TrashSupport.SUPPORTED) return null
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val uri = runCatching { Uri.parse(track.contentUri) }.getOrNull() ?: return null
        return runCatching {
            val pendingIntent = MediaStore.createTrashRequest(
                context.contentResolver,
                listOf(uri),
                moveToTrash,
            )
            IntentSenderRequest.Builder(pendingIntent.intentSender).build()
        }.getOrNull()
    }

    fun createTrashRequestForTracks(
        context: Context,
        tracks: List<MediaTrack>,
        moveToTrash: Boolean,
    ): IntentSenderRequest? {
        if (tracks.isEmpty()) return null
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val uris = tracks
            .filter { checkTrashSupport(it) == TrashSupport.SUPPORTED }
            .mapNotNull { runCatching { Uri.parse(it.contentUri) }.getOrNull() }
        if (uris.isEmpty()) return null
        return runCatching {
            val pendingIntent = MediaStore.createTrashRequest(
                context.contentResolver,
                uris,
                moveToTrash,
            )
            IntentSenderRequest.Builder(pendingIntent.intentSender).build()
        }.getOrNull()
    }

    /**
     * Builds a batch MediaStore Trash/Restore request for multiple videos on Android 11+ (API 30+).
     */
    fun createTrashRequestForVideos(
        context: Context,
        videos: List<TrashedVideoItem>,
        moveToTrash: Boolean,
    ): IntentSenderRequest? {
        if (videos.isEmpty() || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val uris = videos.mapNotNull { item ->
            runCatching { Uri.parse(item.video.contentUri) }
                .getOrNull()
                ?.takeIf { it != Uri.EMPTY }
        }
        if (uris.isEmpty()) return null
        return runCatching {
            val pendingIntent = MediaStore.createTrashRequest(
                context.contentResolver,
                uris,
                moveToTrash,
            )
            IntentSenderRequest.Builder(pendingIntent.intentSender).build()
        }.getOrNull()
    }

    /**
     * Returns true when [track] points to a local file inside the app's `filesDir`
     * (such as `filesDir/vplayer_edit_backups`).
     */
    fun isAppBackupTrack(context: Context, track: MediaTrack): Boolean {
        val raw = track.contentUri.trim()
        if (raw.isBlank()) return false
        val path = when {
            raw.startsWith("file://", ignoreCase = true) -> runCatching { Uri.parse(raw).path }.getOrNull()
            raw.startsWith("content://", ignoreCase = true) -> null
            raw.startsWith("/") -> raw
            else -> null
        } ?: return false
        val file = File(path)
        return runCatching {
            val filesDirCanonical = context.filesDir.canonicalPath.trimEnd(File.separatorChar) + File.separatorChar
            val fileCanonical = file.canonicalPath
            fileCanonical.startsWith(filesDirCanonical) ||
                fileCanonical.contains("${File.separatorChar}${AudioFileTitleUpdater.BACKUP_DIR_NAME}${File.separatorChar}")
        }.getOrDefault(false)
    }

    /**
     * Deletes an app backup file located inside `filesDir` on Dispatchers.IO with detailed logging.
     */
    suspend fun deleteAppBackupFile(context: Context, track: MediaTrack): Boolean =
        withContext(Dispatchers.IO) {
            val raw = track.contentUri.trim()
            val path = when {
                raw.startsWith("file://", ignoreCase = true) -> runCatching { Uri.parse(raw).path }.getOrNull()
                raw.startsWith("/") -> raw
                else -> null
            }
            if (path.isNullOrBlank()) {
                AppErrorLog.warn(
                    tag = TAG,
                    message = "deleteAppBackupFile failed: invalid path for id=${track.id} uri='${track.contentUri}'",
                )
                return@withContext false
            }
            val file = File(path)
            val isAllowed = runCatching {
                val filesDirCanonical = context.filesDir.canonicalPath.trimEnd(File.separatorChar) + File.separatorChar
                file.canonicalPath.startsWith(filesDirCanonical)
            }.getOrDefault(false)
            if (!isAllowed) {
                AppErrorLog.warn(
                    tag = TAG,
                    message = "deleteAppBackupFile refused: path outside filesDir id=${track.id} path='${file.absolutePath}'",
                )
                return@withContext false
            }
            val existsBefore = runCatching { file.exists() }.getOrDefault(false)
            if (!existsBefore) {
                AppErrorLog.info(
                    tag = TAG,
                    message = "deleteAppBackupFile: file already absent id=${track.id} path='${file.absolutePath}'",
                )
                return@withContext true
            }
            var error: Throwable? = null
            val deleted = try {
                file.delete()
            } catch (t: Throwable) {
                error = t
                false
            }
            val existsAfter = runCatching { file.exists() }.getOrDefault(false)
            AppErrorLog.info(
                tag = TAG,
                message = "deleteAppBackupFile id=${track.id} path='${file.absolutePath}' " +
                    "existsBefore=$existsBefore deleted=$deleted existsAfter=$existsAfter" +
                    (error?.let { " error=${it.javaClass.simpleName}: ${it.message}" } ?: ""),
            )
            if (error != null) {
                AppErrorLog.warn(TAG, "deleteAppBackupFile threw for '${file.absolutePath}'", error)
            }
            deleted && !existsAfter
        }

    /**
     * Pre-flights MediaStore audio items on [Dispatchers.IO] before calling [MediaStore.createDeleteRequest]:
     * 1. Queries MediaStore for each ID with [MediaStore.QUERY_ARG_MATCH_TRASHED] = [MediaStore.MATCH_INCLUDE]
     *    and [MediaStore.QUERY_ARG_MATCH_PENDING] = [MediaStore.MATCH_INCLUDE].
     * 2. Separates confirmed-missing entries (queries succeeded with 0 matching rows) so the UI can remove
     *    them from Recently Deleted without a delete request, while never marking errored queries as missing.
     * 3. Builds real-volume URIs (`content://media/<VOLUME_NAME>/.../<id>`) for all existing rows.
     * 4. Calls batch `MediaStore.createDeleteRequest`; if the batch throws (e.g., `IllegalArgumentException`),
     *    retries each item one by one, skipping and logging any bad URI so the rest of the batch still proceeds.
     */
    suspend fun prepareMediaStoreDeleteRequests(
        context: Context,
        tracks: List<MediaTrack>,
        deleteRequestFactory: ((ContentResolver, List<Uri>) -> IntentSenderRequest)? = null,
    ): MediaStoreDeletePreparation.Ready = withContext(Dispatchers.IO) {
        if (tracks.isEmpty() || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            AppErrorLog.info(
                tag = TAG,
                message = "prepareMediaStoreDeleteRequests skipped: sdk=${Build.VERSION.SDK_INT} count=${tracks.size}",
            )
            return@withContext MediaStoreDeletePreparation.Ready(
                missingTracks = emptyList(),
                skippedTracks = emptyList(),
                batchTracks = emptyList(),
                batchRequest = null,
                fallbackSingleRequests = emptyList(),
            )
        }

        val missingTracks = ArrayList<MediaTrack>()
        val existingTargets = ArrayList<ResolvedMediaStoreDeleteTarget>()
        val preflightSkipped = ArrayList<MediaTrack>()

        for (track in tracks) {
            when (val lookup = lookupExistingMediaStoreRow(context, track.contentUri, fallbackId = track.id)) {
                is MediaStoreLookupResult.Found -> {
                    existingTargets.add(
                        ResolvedMediaStoreDeleteTarget(
                            track = track,
                            realVolumeUri = lookup.realVolumeUri,
                            volumeName = lookup.volumeName,
                        ),
                    )
                }
                is MediaStoreLookupResult.Missing -> {
                    AppErrorLog.info(
                        tag = TAG,
                        message = "Pre-flight MediaStore check MISSING -> will remove from Recently Deleted without delete request: " +
                            "id=${track.id} mediaId=${lookup.mediaId} rawUri='${track.contentUri}'",
                    )
                    missingTracks.add(track)
                }
                is MediaStoreLookupResult.Uncertain -> {
                    if (lookup.fallbackUri != null) {
                        AppErrorLog.warn(
                            tag = TAG,
                            message = "Pre-flight MediaStore check uncertain for id=${track.id} rawUri='${track.contentUri}'; " +
                                "keeping item for delete request (will NOT auto-clear)",
                            throwable = lookup.error,
                        )
                        existingTargets.add(
                            ResolvedMediaStoreDeleteTarget(
                                track = track,
                                realVolumeUri = lookup.fallbackUri,
                                volumeName = null,
                            ),
                        )
                    } else {
                        AppErrorLog.warn(
                            tag = TAG,
                            message = "Pre-flight MediaStore check invalid URI for id=${track.id} rawUri='${track.contentUri}'; skipping cleanly",
                            throwable = lookup.error,
                        )
                        preflightSkipped.add(track)
                    }
                }
            }
        }

        if (existingTargets.isEmpty()) {
            return@withContext MediaStoreDeletePreparation.Ready(
                missingTracks = missingTracks,
                skippedTracks = preflightSkipped,
                batchTracks = emptyList(),
                batchRequest = null,
                fallbackSingleRequests = emptyList(),
            )
        }

        // First attempt batch createDeleteRequest using all existing real-volume URIs.
        val batchUris = existingTargets.map { it.realVolumeUri }
        AppErrorLog.info(
            tag = TAG,
            message = "prepareMediaStoreDeleteRequests batch attempt sdk=${Build.VERSION.SDK_INT} " +
                "existing=${existingTargets.size} missing=${missingTracks.size} uris=$batchUris",
        )
        val batchResult = tryCreateDeleteRequest(context, batchUris, deleteRequestFactory)
        if (batchResult.isSuccess) {
            AppErrorLog.info(
                tag = TAG,
                message = "prepareMediaStoreDeleteRequests batch succeeded count=${existingTargets.size}",
            )
            return@withContext MediaStoreDeletePreparation.Ready(
                missingTracks = missingTracks,
                skippedTracks = preflightSkipped,
                batchTracks = existingTargets.map { it.track },
                batchRequest = batchResult.getOrThrow(),
                fallbackSingleRequests = emptyList(),
            )
        }

        val batchError = batchResult.exceptionOrNull()
        AppErrorLog.warn(
            tag = TAG,
            message = "Batch createDeleteRequest FAILED (${batchError?.javaClass?.simpleName}: ${batchError?.message}); " +
                "retrying ${existingTargets.size} URIs one by one",
            throwable = batchError,
        )

        // Retry one by one to isolate bad URIs and skip+log only those that throw.
        val validItems = ArrayList<Pair<ResolvedMediaStoreDeleteTarget, IntentSenderRequest>>(existingTargets.size)
        val skippedTracks = ArrayList<MediaTrack>(preflightSkipped)

        for (target in existingTargets) {
            val singleAttempt = tryCreateSingleDeleteRequestForTarget(
                context = context,
                rawUriString = target.track.contentUri,
                realVolumeUri = target.realVolumeUri,
                deleteRequestFactory = deleteRequestFactory,
            )
            if (singleAttempt.isSuccess) {
                val (acceptedUri, request) = singleAttempt.getOrThrow()
                validItems.add(target.copy(realVolumeUri = acceptedUri) to request)
            } else {
                val err = singleAttempt.exceptionOrNull()
                AppErrorLog.warn(
                    tag = TAG,
                    message = "Skipping bad URI after one-by-one createDeleteRequest failure: " +
                        "id=${target.track.id} title='${target.track.title}' rawUri='${target.track.contentUri}' " +
                        "realVolumeUri=${target.realVolumeUri} volume=${target.volumeName} " +
                        "error=${err?.javaClass?.simpleName}: ${err?.message}",
                    throwable = err,
                )
                skippedTracks.add(target.track)
            }
        }

        if (validItems.isEmpty()) {
            AppErrorLog.warn(
                tag = TAG,
                message = "One-by-one retry produced 0 valid delete requests (skipped=${skippedTracks.size})",
            )
            return@withContext MediaStoreDeletePreparation.Ready(
                missingTracks = missingTracks,
                skippedTracks = skippedTracks,
                batchTracks = emptyList(),
                batchRequest = null,
                fallbackSingleRequests = emptyList(),
            )
        }

        if (validItems.size == 1) {
            val (onlyTarget, onlyReq) = validItems.first()
            return@withContext MediaStoreDeletePreparation.Ready(
                missingTracks = missingTracks,
                skippedTracks = skippedTracks,
                batchTracks = listOf(onlyTarget.track),
                batchRequest = onlyReq,
                fallbackSingleRequests = emptyList(),
            )
        }

        // Try one filtered batch with only the valid URIs; if that still throws (e.g., mixed volumes),
        // fall back to sequential one-by-one IntentSender launches.
        val filteredUris = validItems.map { it.first.realVolumeUri }
        val filteredBatchResult = tryCreateDeleteRequest(context, filteredUris, deleteRequestFactory)
        if (filteredBatchResult.isSuccess) {
            AppErrorLog.info(
                tag = TAG,
                message = "Filtered batch createDeleteRequest succeeded for valid=${validItems.size} " +
                    "(skipped=${skippedTracks.size}, missing=${missingTracks.size})",
            )
            return@withContext MediaStoreDeletePreparation.Ready(
                missingTracks = missingTracks,
                skippedTracks = skippedTracks,
                batchTracks = validItems.map { it.first.track },
                batchRequest = filteredBatchResult.getOrThrow(),
                fallbackSingleRequests = emptyList(),
            )
        }

        val filteredErr = filteredBatchResult.exceptionOrNull()
        AppErrorLog.warn(
            tag = TAG,
            message = "Filtered batch createDeleteRequest still threw (${filteredErr?.javaClass?.simpleName}: ${filteredErr?.message}); " +
                "using ${validItems.size} sequential single-item delete requests",
            throwable = filteredErr,
        )
        MediaStoreDeletePreparation.Ready(
            missingTracks = missingTracks,
            skippedTracks = skippedTracks,
            batchTracks = emptyList(),
            batchRequest = null,
            fallbackSingleRequests = validItems.map { (target, req) -> target.track to req },
        )
    }

    /**
     * Pre-flights a single MediaStore video URI with `MATCH_TRASHED` + `MATCH_PENDING` included
     * and resolves its real-volume URI before calling `MediaStore.createDeleteRequest`.
     */
    suspend fun prepareMediaStoreVideoDeleteRequest(
        context: Context,
        contentUri: String,
        deleteRequestFactory: ((ContentResolver, List<Uri>) -> IntentSenderRequest)? = null,
    ): SingleUriDeletePreparation = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return@withContext SingleUriDeletePreparation.Failed(
                uri = runCatching { Uri.parse(contentUri) }.getOrElse { Uri.EMPTY },
                error = UnsupportedOperationException("Requires API 30+"),
            )
        }
        when (val lookup = lookupExistingMediaStoreRow(context, contentUri, fallbackId = -1L)) {
            is MediaStoreLookupResult.Missing -> {
                AppErrorLog.info(
                    tag = TAG,
                    message = "Video pre-flight MediaStore check MISSING mediaId=${lookup.mediaId} rawUri='$contentUri'",
                )
                SingleUriDeletePreparation.AlreadyMissing
            }
            is MediaStoreLookupResult.Found -> {
                val res = tryCreateSingleDeleteRequestForTarget(
                    context = context,
                    rawUriString = contentUri,
                    realVolumeUri = lookup.realVolumeUri,
                    deleteRequestFactory = deleteRequestFactory,
                )
                if (res.isSuccess) {
                    val (acceptedUri, req) = res.getOrThrow()
                    SingleUriDeletePreparation.Ready(uri = acceptedUri, request = req)
                } else {
                    val err = res.exceptionOrNull()
                    AppErrorLog.warn(
                        tag = TAG,
                        message = "Video createDeleteRequest FAILED realUri=${lookup.realVolumeUri}: ${err?.javaClass?.simpleName}: ${err?.message}",
                        throwable = err,
                    )
                    SingleUriDeletePreparation.Failed(uri = lookup.realVolumeUri, error = err)
                }
            }
            is MediaStoreLookupResult.Uncertain -> {
                val fallbackUri = lookup.fallbackUri ?: Uri.EMPTY
                if (fallbackUri == Uri.EMPTY) {
                    SingleUriDeletePreparation.Failed(uri = fallbackUri, error = lookup.error)
                } else {
                    val res = tryCreateSingleDeleteRequestForTarget(
                        context = context,
                        rawUriString = contentUri,
                        realVolumeUri = fallbackUri,
                        deleteRequestFactory = deleteRequestFactory,
                    )
                    if (res.isSuccess) {
                        val (acceptedUri, req) = res.getOrThrow()
                        SingleUriDeletePreparation.Ready(uri = acceptedUri, request = req)
                    } else {
                        val err = res.exceptionOrNull()
                        AppErrorLog.warn(
                            tag = TAG,
                            message = "Video createDeleteRequest FAILED uncertainUri=$fallbackUri: ${err?.javaClass?.simpleName}: ${err?.message}",
                            throwable = err,
                        )
                        SingleUriDeletePreparation.Failed(uri = fallbackUri, error = err)
                    }
                }
            }
        }
    }

    /**
     * Pre-flights multiple trashed videos on [Dispatchers.IO] before calling `MediaStore.createDeleteRequest`:
     * separates already-missing rows, attempts a single batch delete request for all existing real-volume URIs,
     * and falls back to sequential single-item requests if the batch throws (e.g., mixed storage volumes).
     */
    suspend fun prepareMediaStoreVideoDeleteRequests(
        context: Context,
        videos: List<TrashedVideoItem>,
        deleteRequestFactory: ((ContentResolver, List<Uri>) -> IntentSenderRequest)? = null,
    ): MediaStoreVideoDeletePreparation.Ready = withContext(Dispatchers.IO) {
        if (videos.isEmpty() || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return@withContext MediaStoreVideoDeletePreparation.Ready(
                missingVideos = emptyList(),
                skippedVideos = emptyList(),
                batchVideos = emptyList(),
                batchRequest = null,
                fallbackSingleRequests = emptyList(),
            )
        }

        val missingVideos = ArrayList<TrashedVideoItem>()
        val existingTargets = ArrayList<ResolvedVideoDeleteTarget>()
        val preflightSkipped = ArrayList<TrashedVideoItem>()

        for (item in videos) {
            val rawUri = item.video.contentUri
            when (val lookup = lookupExistingMediaStoreRow(context, rawUri, fallbackId = item.video.id)) {
                is MediaStoreLookupResult.Found -> {
                    existingTargets.add(
                        ResolvedVideoDeleteTarget(
                            item = item,
                            realVolumeUri = lookup.realVolumeUri,
                            volumeName = lookup.volumeName,
                        ),
                    )
                }
                is MediaStoreLookupResult.Missing -> {
                    AppErrorLog.info(
                        tag = TAG,
                        message = "Video batch pre-flight MISSING key='${item.video.stableKey}' mediaId=${lookup.mediaId}",
                    )
                    missingVideos.add(item)
                }
                is MediaStoreLookupResult.Uncertain -> {
                    if (lookup.fallbackUri != null) {
                        existingTargets.add(
                            ResolvedVideoDeleteTarget(
                                item = item,
                                realVolumeUri = lookup.fallbackUri,
                                volumeName = null,
                            ),
                        )
                    } else {
                        preflightSkipped.add(item)
                    }
                }
            }
        }

        if (existingTargets.isEmpty()) {
            return@withContext MediaStoreVideoDeletePreparation.Ready(
                missingVideos = missingVideos,
                skippedVideos = preflightSkipped,
                batchVideos = emptyList(),
                batchRequest = null,
                fallbackSingleRequests = emptyList(),
            )
        }

        val batchUris = existingTargets.map { it.realVolumeUri }
        val batchResult = tryCreateDeleteRequest(context, batchUris, deleteRequestFactory)
        if (batchResult.isSuccess) {
            return@withContext MediaStoreVideoDeletePreparation.Ready(
                missingVideos = missingVideos,
                skippedVideos = preflightSkipped,
                batchVideos = existingTargets.map { it.item },
                batchRequest = batchResult.getOrThrow(),
                fallbackSingleRequests = emptyList(),
            )
        }

        val validItems = ArrayList<Pair<ResolvedVideoDeleteTarget, IntentSenderRequest>>(existingTargets.size)
        val skippedVideos = ArrayList<TrashedVideoItem>(preflightSkipped)
        for (target in existingTargets) {
            val singleAttempt = tryCreateSingleDeleteRequestForTarget(
                context = context,
                rawUriString = target.item.video.contentUri,
                realVolumeUri = target.realVolumeUri,
                deleteRequestFactory = deleteRequestFactory,
            )
            if (singleAttempt.isSuccess) {
                val (acceptedUri, request) = singleAttempt.getOrThrow()
                validItems.add(target.copy(realVolumeUri = acceptedUri) to request)
            } else {
                skippedVideos.add(target.item)
            }
        }

        if (validItems.isEmpty()) {
            return@withContext MediaStoreVideoDeletePreparation.Ready(
                missingVideos = missingVideos,
                skippedVideos = skippedVideos,
                batchVideos = emptyList(),
                batchRequest = null,
                fallbackSingleRequests = emptyList(),
            )
        }

        if (validItems.size == 1) {
            val (onlyTarget, onlyReq) = validItems.first()
            return@withContext MediaStoreVideoDeletePreparation.Ready(
                missingVideos = missingVideos,
                skippedVideos = skippedVideos,
                batchVideos = listOf(onlyTarget.item),
                batchRequest = onlyReq,
                fallbackSingleRequests = emptyList(),
            )
        }

        val filteredBatchResult = tryCreateDeleteRequest(
            context,
            validItems.map { it.first.realVolumeUri },
            deleteRequestFactory,
        )
        if (filteredBatchResult.isSuccess) {
            return@withContext MediaStoreVideoDeletePreparation.Ready(
                missingVideos = missingVideos,
                skippedVideos = skippedVideos,
                batchVideos = validItems.map { it.first.item },
                batchRequest = filteredBatchResult.getOrThrow(),
                fallbackSingleRequests = emptyList(),
            )
        }

        MediaStoreVideoDeletePreparation.Ready(
            missingVideos = missingVideos,
            skippedVideos = skippedVideos,
            batchVideos = emptyList(),
            batchRequest = null,
            fallbackSingleRequests = validItems.map { (target, req) -> target.item to req },
        )
    }

    private sealed interface MediaStoreLookupResult {
        data class Found(val mediaId: Long, val realVolumeUri: Uri, val volumeName: String?) : MediaStoreLookupResult
        data class Missing(val mediaId: Long) : MediaStoreLookupResult
        data class Uncertain(val fallbackUri: Uri?, val error: Throwable?) : MediaStoreLookupResult
    }

    private enum class MediaStoreFamily { AUDIO, VIDEO, FILES }

    private fun detectMediaStoreFamily(uri: Uri): MediaStoreFamily {
        val segments = uri.pathSegments
        return when {
            segments.size >= 2 && segments[1] == "video" -> MediaStoreFamily.VIDEO
            segments.size >= 2 && segments[1] == "file" -> MediaStoreFamily.FILES
            else -> MediaStoreFamily.AUDIO
        }
    }

    private fun collectionUriForFamily(family: MediaStoreFamily, volumeName: String): Uri = when (family) {
        MediaStoreFamily.VIDEO -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Video.Media.getContentUri(volumeName)
        } else {
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        }
        MediaStoreFamily.FILES -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Files.getContentUri(volumeName)
        } else {
            MediaStore.Files.getContentUri("external")
        }
        MediaStoreFamily.AUDIO -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Audio.Media.getContentUri(volumeName)
        } else {
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        }
    }

    private fun lookupExistingMediaStoreRow(
        context: Context,
        rawUriString: String,
        fallbackId: Long,
    ): MediaStoreLookupResult {
        val rawUri = runCatching { Uri.parse(rawUriString) }.getOrNull()
            ?: return MediaStoreLookupResult.Uncertain(null, IllegalArgumentException("Unparseable URI: $rawUriString"))
        val mediaId = runCatching { ContentUris.parseId(rawUri) }.getOrNull()?.takeIf { it > 0L }
            ?: fallbackId.takeIf { it > 0L }
            ?: return MediaStoreLookupResult.Uncertain(rawUri, IllegalArgumentException("Missing MediaStore ID in $rawUri"))

        val family = detectMediaStoreFamily(rawUri)
        val externalCollection = collectionUriForFamily(family, MediaStore.VOLUME_EXTERNAL)
        val projection = buildList {
            add(MediaStore.MediaColumns._ID)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(MediaStore.MediaColumns.VOLUME_NAME)
            }
            add(MediaStore.MediaColumns.DISPLAY_NAME)
            @Suppress("DEPRECATION")
            add(MediaStore.MediaColumns.DATA)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                add(MediaStore.MediaColumns.IS_TRASHED)
                add(MediaStore.MediaColumns.IS_PENDING)
            }
        }.toTypedArray()

        var anyQuerySucceeded = false
        var lastError: Throwable? = null

        fun inspectCursor(cursor: Cursor?, sourceLabel: String): MediaStoreLookupResult.Found? {
            if (cursor == null) return null
            anyQuerySucceeded = true
            cursor.use { c ->
                val idIdx = c.getColumnIndex(MediaStore.MediaColumns._ID)
                val volIdx = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    c.getColumnIndex(MediaStore.MediaColumns.VOLUME_NAME)
                } else {
                    -1
                }
                val nameIdx = c.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                val trashedIdx = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    c.getColumnIndex(MediaStore.MediaColumns.IS_TRASHED)
                } else {
                    -1
                }
                val pendingIdx = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    c.getColumnIndex(MediaStore.MediaColumns.IS_PENDING)
                } else {
                    -1
                }
                while (c.moveToNext()) {
                    if (idIdx >= 0 && !c.isNull(idIdx)) {
                        val rowId = c.getLong(idIdx)
                        if (rowId > 0L && rowId != mediaId) continue
                    }
                    val reportedVolume = if (volIdx >= 0 && !c.isNull(volIdx)) {
                        c.getString(volIdx)?.trim()?.takeIf { it.isNotEmpty() && it != MediaStore.VOLUME_EXTERNAL && it != "external" }
                    } else {
                        null
                    }
                    val rawVolumeSeg = rawUri.pathSegments.firstOrNull()
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() && it != MediaStore.VOLUME_EXTERNAL && it != "external" }
                    val realVolume = reportedVolume ?: rawVolumeSeg ?: MediaStore.VOLUME_EXTERNAL_PRIMARY
                    val realUri = ContentUris.withAppendedId(collectionUriForFamily(family, realVolume), mediaId)
                    val displayName = if (nameIdx >= 0 && !c.isNull(nameIdx)) c.getString(nameIdx).orEmpty() else ""
                    val trashed = if (trashedIdx >= 0 && !c.isNull(trashedIdx)) c.getInt(trashedIdx) else -1
                    val pending = if (pendingIdx >= 0 && !c.isNull(pendingIdx)) c.getInt(pendingIdx) else -1
                    AppErrorLog.info(
                        tag = TAG,
                        message = "Pre-flight MediaStore check ($sourceLabel) FOUND id=$mediaId volume='$realVolume' " +
                            "realUri=$realUri trashed=$trashed pending=$pending name='$displayName'",
                    )
                    return MediaStoreLookupResult.Found(
                        mediaId = mediaId,
                        realVolumeUri = realUri,
                        volumeName = realVolume,
                    )
                }
            }
            return null
        }

        // 1. Query generic external collection (covers primary + SD volumes) with TRASHED & PENDING included.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val collectionArgs = Bundle().apply {
                putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.MediaColumns._ID} = ?")
                putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf(mediaId.toString()))
                putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
                putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
            }
            try {
                inspectCursor(
                    context.contentResolver.query(externalCollection, projection, collectionArgs, null),
                    "external_collection",
                )?.let { return it }
            } catch (t: Throwable) {
                lastError = t
                AppErrorLog.warn(
                    tag = TAG,
                    message = "Pre-flight collection query failed id=$mediaId collection=$externalCollection",
                    throwable = t,
                )
            }

            // 2. Query item URIs directly (primary + raw if distinct) with TRASHED & PENDING included.
            val itemArgs = Bundle().apply {
                putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
                putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
            }
            val canonicalItemUri = if (family == MediaStoreFamily.AUDIO) {
                AudioWriteRequestHelper.toCanonicalAudioUri(rawUri)
            } else {
                ContentUris.withAppendedId(collectionUriForFamily(family, MediaStore.VOLUME_EXTERNAL_PRIMARY), mediaId)
            }
            val candidateItemUris = listOf(canonicalItemUri, rawUri).distinct()
            for (itemUri in candidateItemUris) {
                try {
                    inspectCursor(
                        context.contentResolver.query(itemUri, projection, itemArgs, null),
                        "item_uri",
                    )?.let { return it }
                } catch (t: Throwable) {
                    lastError = t
                    AppErrorLog.warn(
                        tag = TAG,
                        message = "Pre-flight item query failed id=$mediaId uri=$itemUri",
                        throwable = t,
                    )
                }
            }
        } else {
            try {
                inspectCursor(
                    context.contentResolver.query(rawUri, projection, null, null, null),
                    "legacy_item",
                )?.let { return it }
            } catch (t: Throwable) {
                lastError = t
            }
        }

        return if (anyQuerySucceeded) {
            MediaStoreLookupResult.Missing(mediaId = mediaId)
        } else {
            MediaStoreLookupResult.Uncertain(
                fallbackUri = if (family == MediaStoreFamily.AUDIO) {
                    AudioWriteRequestHelper.toCanonicalAudioUri(rawUri)
                } else {
                    rawUri
                },
                error = lastError,
            )
        }
    }

    private fun tryCreateDeleteRequest(
        context: Context,
        uris: List<Uri>,
        deleteRequestFactory: ((ContentResolver, List<Uri>) -> IntentSenderRequest)? = null,
    ): Result<IntentSenderRequest> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return Result.failure(UnsupportedOperationException("createDeleteRequest requires API 30+"))
        }
        return try {
            val request = if (deleteRequestFactory != null) {
                deleteRequestFactory(context.contentResolver, uris)
            } else {
                val pi = MediaStore.createDeleteRequest(context.contentResolver, uris)
                IntentSenderRequest.Builder(pi.intentSender).build()
            }
            Result.success(request)
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    private fun tryCreateSingleDeleteRequestForTarget(
        context: Context,
        rawUriString: String,
        realVolumeUri: Uri,
        deleteRequestFactory: ((ContentResolver, List<Uri>) -> IntentSenderRequest)? = null,
    ): Result<Pair<Uri, IntentSenderRequest>> {
        val rawUri = runCatching { Uri.parse(rawUriString) }.getOrNull()
        val canonicalAudio = if (rawUri != null && detectMediaStoreFamily(rawUri) == MediaStoreFamily.AUDIO) {
            AudioWriteRequestHelper.toCanonicalAudioUri(rawUri)
        } else {
            null
        }
        val candidates = listOfNotNull(realVolumeUri, canonicalAudio, rawUri).distinct()
        var lastError: Throwable? = null
        for (candidate in candidates) {
            val attempt = tryCreateDeleteRequest(context, listOf(candidate), deleteRequestFactory)
            if (attempt.isSuccess) {
                AppErrorLog.info(TAG, "Single createDeleteRequest succeeded for uri=$candidate")
                return Result.success(candidate to attempt.getOrThrow())
            }
            val err = attempt.exceptionOrNull()
            lastError = err
            AppErrorLog.warn(
                tag = TAG,
                message = "Single createDeleteRequest failed for candidateUri=$candidate: ${err?.javaClass?.simpleName}: ${err?.message}",
                throwable = err,
            )
            if (err !is IllegalArgumentException) {
                break
            }
        }
        return Result.failure(lastError ?: IllegalStateException("createDeleteRequest failed"))
    }

    /**
     * Builds a system permanent delete confirmation request using MediaStore.createDeleteRequest on Android 11+ (API 30+).
     */
    fun createDeleteRequest(context: Context, track: MediaTrack): IntentSenderRequest? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            AppErrorLog.info(
                tag = TAG,
                message = "createDeleteRequest skipped: sdk=${Build.VERSION.SDK_INT} < 30 id=${track.id} uri='${track.contentUri}'",
            )
            return null
        }
        if (!isMediaStoreUri(track.contentUri)) {
            AppErrorLog.warn(
                tag = TAG,
                message = "createDeleteRequest skipped: non-MediaStore URI id=${track.id} uri='${track.contentUri}'",
            )
            return null
        }
        val rawUri = runCatching { Uri.parse(track.contentUri) }.getOrNull() ?: run {
            AppErrorLog.warn(TAG, "createDeleteRequest failed: unparseable URI id=${track.id} raw='${track.contentUri}'")
            return null
        }
        val canonicalUri = AudioWriteRequestHelper.toCanonicalAudioUri(rawUri)
        AppErrorLog.info(
            tag = TAG,
            message = "createDeleteRequest sdk=${Build.VERSION.SDK_INT} id=${track.id} rawUri=$rawUri canonicalUri=$canonicalUri",
        )
        return try {
            val pendingIntent = MediaStore.createDeleteRequest(context.contentResolver, listOf(canonicalUri))
            AppErrorLog.info(TAG, "createDeleteRequest succeeded for canonicalUri=$canonicalUri")
            IntentSenderRequest.Builder(pendingIntent.intentSender).build()
        } catch (t: IllegalArgumentException) {
            AppErrorLog.warn(
                tag = TAG,
                message = "createDeleteRequest IllegalArgumentException for canonicalUri=$canonicalUri; retrying with rawUri=$rawUri",
                throwable = t,
            )
            if (canonicalUri != rawUri) {
                try {
                    val fallbackPi = MediaStore.createDeleteRequest(context.contentResolver, listOf(rawUri))
                    AppErrorLog.info(TAG, "createDeleteRequest fallback succeeded for rawUri=$rawUri")
                    IntentSenderRequest.Builder(fallbackPi.intentSender).build()
                } catch (fallbackErr: Throwable) {
                    AppErrorLog.warn(
                        tag = TAG,
                        message = "createDeleteRequest fallback FAILED for rawUri=$rawUri: ${fallbackErr.javaClass.simpleName}: ${fallbackErr.message}",
                        throwable = fallbackErr,
                    )
                    null
                }
            } else {
                null
            }
        } catch (t: Throwable) {
            AppErrorLog.warn(
                tag = TAG,
                message = "createDeleteRequest FAILED for canonicalUri=$canonicalUri: ${t.javaClass.simpleName}: ${t.message}",
                throwable = t,
            )
            null
        }
    }

    /**
     * Builds a system permanent delete confirmation request for multiple MediaStore items on Android 11+ (API 30+).
     */
    fun createDeleteRequestForTracks(
        context: Context,
        tracks: List<MediaTrack>,
    ): IntentSenderRequest? {
        if (tracks.isEmpty()) return null
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            AppErrorLog.info(
                tag = TAG,
                message = "createDeleteRequestForTracks skipped: sdk=${Build.VERSION.SDK_INT} < 30 count=${tracks.size}",
            )
            return null
        }
        val rawUris = tracks
            .filter { isMediaStoreUri(it.contentUri) }
            .mapNotNull { runCatching { Uri.parse(it.contentUri) }.getOrNull() }
        if (rawUris.isEmpty()) {
            AppErrorLog.warn(TAG, "createDeleteRequestForTracks skipped: no MediaStore URIs in count=${tracks.size}")
            return null
        }
        val canonicalUris = rawUris.map(AudioWriteRequestHelper::toCanonicalAudioUri)
        AppErrorLog.info(
            tag = TAG,
            message = "createDeleteRequestForTracks sdk=${Build.VERSION.SDK_INT} count=${canonicalUris.size} " +
                "rawUris=$rawUris canonicalUris=$canonicalUris",
        )
        return try {
            val pendingIntent = MediaStore.createDeleteRequest(context.contentResolver, canonicalUris)
            AppErrorLog.info(TAG, "createDeleteRequestForTracks succeeded for count=${canonicalUris.size}")
            IntentSenderRequest.Builder(pendingIntent.intentSender).build()
        } catch (t: IllegalArgumentException) {
            AppErrorLog.warn(
                tag = TAG,
                message = "createDeleteRequestForTracks IllegalArgumentException for canonicalUris=$canonicalUris; retrying with rawUris=$rawUris",
                throwable = t,
            )
            if (canonicalUris != rawUris) {
                try {
                    val fallbackPi = MediaStore.createDeleteRequest(context.contentResolver, rawUris)
                    AppErrorLog.info(TAG, "createDeleteRequestForTracks fallback succeeded for count=${rawUris.size}")
                    IntentSenderRequest.Builder(fallbackPi.intentSender).build()
                } catch (fallbackErr: Throwable) {
                    AppErrorLog.warn(
                        tag = TAG,
                        message = "createDeleteRequestForTracks fallback FAILED for rawUris=$rawUris: ${fallbackErr.javaClass.simpleName}: ${fallbackErr.message}",
                        throwable = fallbackErr,
                    )
                    null
                }
            } else {
                null
            }
        } catch (t: Throwable) {
            AppErrorLog.warn(
                tag = TAG,
                message = "createDeleteRequestForTracks FAILED for canonicalUris=$canonicalUris: ${t.javaClass.simpleName}: ${t.message}",
                throwable = t,
            )
            null
        }
    }

    /**
     * Permanently deletes a SAF-selected document via [DocumentsContract.deleteDocument] on Dispatchers.IO.
     */
    suspend fun deleteSafDocument(context: Context, track: MediaTrack): Boolean =
        withContext(Dispatchers.IO) {
            val uri = runCatching { Uri.parse(track.contentUri) }.getOrNull() ?: run {
                AppErrorLog.warn(TAG, "deleteSafDocument failed: unparseable URI id=${track.id} raw='${track.contentUri}'")
                return@withContext false
            }
            AppErrorLog.info(TAG, "deleteSafDocument start id=${track.id} uri=$uri")
            try {
                val deleted = DocumentsContract.deleteDocument(context.contentResolver, uri)
                AppErrorLog.info(TAG, "deleteSafDocument result id=${track.id} uri=$uri deleted=$deleted")
                deleted
            } catch (t: Throwable) {
                AppErrorLog.warn(
                    tag = TAG,
                    message = "deleteSafDocument FAILED id=${track.id} uri=$uri: ${t.javaClass.simpleName}: ${t.message}",
                    throwable = t,
                )
                false
            }
        }

    /**
     * Legacy fallback permanent delete for Android 10 and below (API <= 29) executed strictly on Dispatchers.IO.
     */
    suspend fun deleteTrackLegacy(context: Context, track: MediaTrack): Boolean =
        withContext(Dispatchers.IO) {
            val rawUri = runCatching { Uri.parse(track.contentUri) }.getOrNull() ?: run {
                AppErrorLog.warn(TAG, "deleteTrackLegacy failed: unparseable URI id=${track.id} raw='${track.contentUri}'")
                return@withContext false
            }
            val uri = AudioWriteRequestHelper.toCanonicalAudioUri(rawUri)
            AppErrorLog.info(TAG, "deleteTrackLegacy start id=${track.id} rawUri=$rawUri canonicalUri=$uri")
            try {
                val rows = context.contentResolver.delete(uri, null, null)
                AppErrorLog.info(TAG, "deleteTrackLegacy result id=${track.id} uri=$uri rows=$rows")
                rows > 0
            } catch (t: Throwable) {
                AppErrorLog.warn(
                    tag = TAG,
                    message = "deleteTrackLegacy FAILED id=${track.id} uri=$uri: ${t.javaClass.simpleName}: ${t.message}",
                    throwable = t,
                )
                false
            }
        }

    /**
     * Reads [MediaStore.Audio.Media.DATE_EXPIRES] (converted from seconds to ms) for a trashed
     * MediaStore audio item on Android 11+. Returns null if unavailable.
     */
    suspend fun queryTrashExpiresAtMs(context: Context, track: MediaTrack): Long? =
        withContext(Dispatchers.IO) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return@withContext null
            val uri = runCatching { Uri.parse(track.contentUri) }.getOrNull() ?: return@withContext null
            val queryArgs = Bundle().apply {
                putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_ONLY)
            }
            runCatching {
                context.contentResolver.query(
                    uri,
                    arrayOf(MediaStore.Audio.Media.DATE_EXPIRES),
                    queryArgs,
                    null,
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(MediaStore.Audio.Media.DATE_EXPIRES)
                        if (idx >= 0 && !cursor.isNull(idx)) {
                            val seconds = cursor.getLong(idx)
                            if (seconds > 0L) seconds * 1_000L else null
                        } else {
                            null
                        }
                    } else {
                        null
                    }
                }
            }.getOrNull()
        }

    /**
     * Computes whole days remaining before a trashed item expires, clamped to >= 0.
     * Uses [expiresAtMs] when available, falling back to [trashedAtMs] + 30 days.
     */
    fun calculateRemainingDays(
        expiresAtMs: Long?,
        trashedAtMs: Long?,
        nowMs: Long = System.currentTimeMillis(),
    ): Int {
        val targetExpiresMs = when {
            expiresAtMs != null && expiresAtMs > 0L -> expiresAtMs
            trashedAtMs != null && trashedAtMs > 0L -> trashedAtMs + DEFAULT_TRASH_RETENTION_MS
            else -> return DEFAULT_TRASH_RETENTION_DAYS
        }
        val remainingMs = targetExpiresMs - nowMs
        if (remainingMs <= 0L) return 0
        return ceil(remainingMs.toDouble() / DAY_MS.toDouble()).toInt().coerceAtLeast(0)
    }

    /**
     * Assigns the given track as default ringtone after verifying WRITE_SETTINGS permission.
     */
    fun setAsRingtone(context: Context, track: MediaTrack): RingtoneActionResult {
        if (!Settings.System.canWrite(context)) {
            return RingtoneActionResult.PermissionRequired
        }
        val uri = runCatching { Uri.parse(track.contentUri) }.getOrNull()
            ?: return RingtoneActionResult.Failure(
                context.getString(DsR.string.lib_msg_ringtone_invalid_uri),
            )
        return runCatching {
            RingtoneManager.setActualDefaultRingtoneUri(
                context,
                RingtoneManager.TYPE_RINGTONE,
                uri,
            )
            RingtoneActionResult.Success
        }.getOrElse { error ->
            RingtoneActionResult.Failure(
                error.localizedMessage ?: context.getString(DsR.string.lib_msg_ringtone_failed),
            )
        }
    }

    fun openWriteSettingsScreen(context: Context): Boolean {
        val intent = Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS).apply {
            data = Uri.parse("package:${context.packageName}")
        }
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    fun formatFileSize(context: Context, bytes: Long): String {
        if (bytes <= 0L) return context.getString(DsR.string.ui_unit_kb, 0.0)
        val kb = bytes / 1024.0
        val mb = kb / 1024.0
        return if (mb >= 1.0) {
            context.getString(DsR.string.ui_unit_mb, mb)
        } else {
            context.getString(DsR.string.ui_unit_kb, kb)
        }
    }
}
