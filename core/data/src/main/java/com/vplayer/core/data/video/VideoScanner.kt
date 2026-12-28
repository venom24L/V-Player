package com.vplayer.core.data.video

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.database.Cursor
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.OpenableColumns
import com.vplayer.core.data.local.mediastore.MediaPermissionHelper
import com.vplayer.core.data.logging.AppErrorLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import kotlin.coroutines.resume

sealed interface VideoScanResult {
    data class Success(
        val videos: List<VideoItem>,
        val newGeneration: Long = 0L,
        val addedCount: Int = 0,
        val updatedCount: Int = 0,
        val deletedCount: Int = 0,
        val usedIncremental: Boolean = false,
    ) : VideoScanResult

    data object PermissionDenied : VideoScanResult
    data class Failure(val message: String, val cause: Throwable? = null) : VideoScanResult
}

data class VideoIncrementalMergeResult(
    val mergedVideos: List<VideoItem>,
    val addedCount: Int,
    val updatedCount: Int,
    val deletedCount: Int,
)

/**
 * Crash-safe MediaStore video scanner with Android 11+ (`GENERATION_MODIFIED`) incremental sync.
 * Purely read-only and completely isolated from audio MediaStore / Room tables.
 */
object VideoScanner {

    /** Testable hook around [MediaScannerConnection.scanFile]. */
    @androidx.annotation.VisibleForTesting
    var mediaScannerInvoker: (
        context: Context,
        paths: Array<String>,
        mimeTypes: Array<String>?,
        callback: (path: String?, uri: Uri?) -> Unit,
    ) -> Unit = { ctx, paths, mimeTypes, callback ->
        MediaScannerConnection.scanFile(ctx, paths, mimeTypes) { path, uri ->
            callback(path, uri)
        }
    }

    /**
     * Resolves a video's user-facing title.
     * Prefers `DISPLAY_NAME` (without extension) over `MediaStore.Video.Media.TITLE` because
     * Android MediaProvider frequently restores an old embedded MP4 container `TITLE` tag after
     * a rename while `DISPLAY_NAME` carries the new filename read by other apps.
     */
    fun resolveDisplayTitle(
        rawTitle: String?,
        rawDisplayName: String?,
        fallback: String = "Video",
    ): String {
        val displayStem = rawDisplayName.orEmpty().trim().substringBeforeLast('.', rawDisplayName.orEmpty().trim()).trim()
        val titleTrimmed = rawTitle.orEmpty().trim()
        return displayStem.ifBlank { titleTrimmed }.ifBlank { fallback }
    }

    suspend fun scanVideos(
        context: Context,
        store: VideoPlaybackStore? = null,
    ): VideoScanResult =
        syncVideosIncremental(
            context = context,
            existingVideos = emptyList(),
            lastGeneration = 0L,
            store = store,
        )

    /**
     * Incrementally syncs device videos:
     * - On Android 11+ (API 30+) when [existingVideos] is non-empty and [lastGeneration] > 0:
     *   1. Queries `_ID` only to detect deleted items quickly.
     *   2. Queries full metadata ONLY for rows where `GENERATION_MODIFIED > lastGeneration`
     *      (plus any newly visible IDs missing from [existingVideos]).
     *   3. Merges changes into [existingVideos] without re-reading unchanged videos.
     * - Reconciles persisted rename overrides and original `dateAddedSec` timestamps from [store]
     *   so sync never reverts a renamed video title or bumps an edited video to the top.
     * - Falls back cleanly to a guarded full query on API < 30 or first scan.
     */
    suspend fun syncVideosIncremental(
        context: Context,
        existingVideos: List<VideoItem>,
        lastGeneration: Long,
        store: VideoPlaybackStore? = null,
    ): VideoScanResult = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext ?: context
        if (!MediaPermissionHelper.hasVideoReadPermission(appContext)) {
            return@withContext VideoScanResult.PermissionDenied
        }
        val playbackStore = store ?: runCatching { VideoPlaybackStore.getInstance(appContext) }.getOrNull()
        try {
            val resolver = appContext.contentResolver
            val collection = resolveVideoCollectionUri()
            val canIncremental = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                existingVideos.isNotEmpty() &&
                lastGeneration > 0L

            if (canIncremental) {
                val presentIds = queryPresentVideoIds(resolver, collection)
                val existingById = existingVideos.associateBy { it.id }
                val missingIds = presentIds.filter { it !in existingById }
                val changedByGen = queryVideos(
                    contentResolver = resolver,
                    collection = collection,
                    selection = "${MediaStore.Video.Media.GENERATION_MODIFIED} > ?",
                    selectionArgs = arrayOf(lastGeneration.toString()),
                )
                val changedIds = changedByGen.mapTo(HashSet()) { it.id }
                val extraMissingIds = missingIds.filter { it !in changedIds }
                val extraMissing = if (extraMissingIds.isNotEmpty()) {
                    queryVideosByIds(resolver, collection, extraMissingIds)
                } else {
                    emptyList()
                }
                val rawChangedOrAdded = changedByGen + extraMissing
                val reconciledChanged = playbackStore?.reconcileScannedVideos(rawChangedOrAdded) ?: rawChangedOrAdded
                val merge = mergeIncrementalVideos(
                    existing = existingVideos,
                    changedOrAdded = reconciledChanged,
                    presentIds = presentIds,
                )
                val finalVideos = sortNewestFirst(
                    playbackStore?.reconcileScannedVideos(merge.mergedVideos) ?: merge.mergedVideos,
                )
                val maxGen = maxOf(
                    lastGeneration,
                    currentMediaStoreGeneration(appContext),
                    finalVideos.maxOfOrNull { it.generationModified } ?: 0L,
                )
                VideoScanResult.Success(
                    videos = finalVideos,
                    newGeneration = maxGen,
                    addedCount = merge.addedCount,
                    updatedCount = merge.updatedCount,
                    deletedCount = merge.deletedCount,
                    usedIncremental = true,
                )
            } else {
                val fullRaw = queryVideos(resolver, collection)
                val full = sortNewestFirst(
                    playbackStore?.reconcileScannedVideos(fullRaw) ?: fullRaw,
                )
                val maxGen = maxOf(
                    currentMediaStoreGeneration(appContext),
                    full.maxOfOrNull { it.generationModified } ?: 0L,
                )
                VideoScanResult.Success(
                    videos = full,
                    newGeneration = maxGen,
                    addedCount = full.size,
                    updatedCount = 0,
                    deletedCount = 0,
                    usedIncremental = false,
                )
            }
        } catch (se: SecurityException) {
            AppErrorLog.warn("VideoScanner", "Video permission denied during scan", se)
            VideoScanResult.PermissionDenied
        } catch (t: Throwable) {
            AppErrorLog.record("VideoScanner", "Video scan failed: ${t.message}", t)
            VideoScanResult.Failure(t.message ?: "Video scan failed", t)
        }
    }

    /**
     * Pure JVM-testable merge for incremental video sync.
     * Removes deleted items, replaces changed items, inserts new items, keeps unchanged instances intact,
     * and returns the result ordered newest-first.
     */
    fun mergeIncrementalVideos(
        existing: List<VideoItem>,
        changedOrAdded: List<VideoItem>,
        presentIds: Set<Long>,
    ): VideoIncrementalMergeResult {
        val existingById = existing.associateBy { it.id }
        val changedById = changedOrAdded.associateBy { it.id }

        val mergedMap = LinkedHashMap<Long, VideoItem>(presentIds.size)
        var addedCount = 0
        var updatedCount = 0
        var deletedCount = 0

        for (oldItem in existing) {
            if (oldItem.id !in presentIds) {
                deletedCount++
            } else {
                val updated = changedById[oldItem.id]
                if (updated != null) {
                    val preservedDateAdded = listOf(oldItem.dateAddedSec, updated.dateAddedSec)
                        .filter { it > 0L }
                        .minOrNull() ?: updated.dateAddedSec
                    mergedMap[oldItem.id] = updated.copy(dateAddedSec = preservedDateAdded)
                    updatedCount++
                } else {
                    mergedMap[oldItem.id] = oldItem
                }
            }
        }

        for (candidate in changedOrAdded) {
            if (candidate.id in presentIds && candidate.id !in existingById) {
                mergedMap[candidate.id] = candidate
                addedCount++
            }
        }

        return VideoIncrementalMergeResult(
            mergedVideos = sortNewestFirst(mergedMap.values.toList()),
            addedCount = addedCount,
            updatedCount = updatedCount,
            deletedCount = deletedCount,
        )
    }

    private fun resolveVideoCollectionUri(): Uri =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching { MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL) }
                .getOrDefault(MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
        } else {
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        }

    private fun currentMediaStoreGeneration(context: Context): Long {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return 0L
        return runCatching {
            MediaStore.getGeneration(context, MediaStore.VOLUME_EXTERNAL_PRIMARY)
        }.recoverCatching {
            MediaStore.getGeneration(context, MediaStore.VOLUME_EXTERNAL)
        }.getOrDefault(0L)
    }

    private fun queryPresentVideoIds(
        contentResolver: ContentResolver,
        collection: Uri,
    ): Set<Long> {
        val ids = HashSet<Long>()
        val projection = arrayOf(MediaStore.Video.Media._ID)
        val cursor = safeQuery(contentResolver, collection, projection, null, null, null)
            ?: return ids
        cursor.use { c ->
            val idCol = c.getColumnIndex(MediaStore.Video.Media._ID)
            if (idCol < 0) return ids
            while (c.moveToNext()) {
                runCatching {
                    val id = c.getLong(idCol)
                    if (id > 0L) ids.add(id)
                }
            }
        }
        return ids
    }

    private fun queryVideosByIds(
        contentResolver: ContentResolver,
        collection: Uri,
        ids: List<Long>,
    ): List<VideoItem> {
        val out = ArrayList<VideoItem>(ids.size)
        // Chunk IN-clauses defensively to respect SQLite's bind parameter limit.
        ids.chunked(200).forEach { chunk ->
            val placeholders = chunk.joinToString(",") { "?" }
            val args = chunk.map { it.toString() }.toTypedArray()
            out.addAll(
                queryVideos(
                    contentResolver = contentResolver,
                    collection = collection,
                    selection = "${MediaStore.Video.Media._ID} IN ($placeholders)",
                    selectionArgs = args,
                ),
            )
        }
        return out
    }

    internal fun queryVideos(
        contentResolver: ContentResolver,
        collection: Uri = resolveVideoCollectionUri(),
        selection: String? = null,
        selectionArgs: Array<String>? = null,
    ): List<VideoItem> {
        val projection = buildList {
            add(MediaStore.Video.Media._ID)
            add(MediaStore.Video.Media.TITLE)
            add(MediaStore.Video.Media.DISPLAY_NAME)
            add(MediaStore.Video.Media.DURATION)
            add(MediaStore.Video.Media.SIZE)
            add(MediaStore.Video.Media.MIME_TYPE)
            add(MediaStore.Video.Media.DATE_ADDED)
            add(MediaStore.Video.Media.DATE_MODIFIED)
            add(MediaStore.Video.Media.WIDTH)
            add(MediaStore.Video.Media.HEIGHT)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                add(MediaStore.Video.Media.GENERATION_MODIFIED)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(MediaStore.Video.Media.RELATIVE_PATH)
                add(MediaStore.Video.Media.BUCKET_DISPLAY_NAME)
            } else {
                @Suppress("DEPRECATION")
                add(MediaStore.Video.Media.DATA)
            }
        }.toTypedArray()

        val sortOrder = "${MediaStore.Video.Media.DATE_ADDED} DESC, ${MediaStore.Video.Media._ID} DESC"
        val items = ArrayList<VideoItem>()

        val cursor = safeQuery(contentResolver, collection, projection, selection, selectionArgs, sortOrder)
            ?: return items

        cursor.use { c ->
            val idCol = c.getColumnIndex(MediaStore.Video.Media._ID)
            if (idCol < 0) return items
            val titleCol = c.getColumnIndex(MediaStore.Video.Media.TITLE)
            val displayNameCol = c.getColumnIndex(MediaStore.Video.Media.DISPLAY_NAME)
            val durationCol = c.getColumnIndex(MediaStore.Video.Media.DURATION)
            val sizeCol = c.getColumnIndex(MediaStore.Video.Media.SIZE)
            val mimeCol = c.getColumnIndex(MediaStore.Video.Media.MIME_TYPE)
            val dateAddedCol = c.getColumnIndex(MediaStore.Video.Media.DATE_ADDED)
            val dateModCol = c.getColumnIndex(MediaStore.Video.Media.DATE_MODIFIED)
            val widthCol = c.getColumnIndex(MediaStore.Video.Media.WIDTH)
            val heightCol = c.getColumnIndex(MediaStore.Video.Media.HEIGHT)
            val genCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                c.getColumnIndex(MediaStore.Video.Media.GENERATION_MODIFIED)
            } else {
                -1
            }
            val relPathCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                c.getColumnIndex(MediaStore.Video.Media.RELATIVE_PATH)
            } else {
                -1
            }
            val bucketCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                c.getColumnIndex(MediaStore.Video.Media.BUCKET_DISPLAY_NAME)
            } else {
                -1
            }
            @Suppress("DEPRECATION")
            val dataCol = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                c.getColumnIndex(MediaStore.Video.Media.DATA)
            } else {
                -1
            }

            while (c.moveToNext()) {
                // Guard each row individually so one corrupted/restricted entry never crashes the scan.
                runCatching {
                    val id = c.getLong(idCol)
                    if (id <= 0L) return@runCatching
                    val size = if (sizeCol >= 0 && !c.isNull(sizeCol)) c.getLong(sizeCol).coerceAtLeast(0L) else 0L
                    val rawDisplayName = safeString(c, displayNameCol)
                    val rawTitle = safeString(c, titleCol)
                    val resolvedTitle = resolveDisplayTitle(rawTitle, rawDisplayName, fallback = "Video")
                    val durationMs = if (durationCol >= 0 && !c.isNull(durationCol)) {
                        c.getLong(durationCol).coerceAtLeast(0L)
                    } else {
                        0L
                    }
                    val mimeType = safeString(c, mimeCol).ifBlank { "video/*" }
                    val dateAddedSec = if (dateAddedCol >= 0 && !c.isNull(dateAddedCol)) {
                        c.getLong(dateAddedCol).coerceAtLeast(0L)
                    } else {
                        0L
                    }
                    val dateModifiedSec = if (dateModCol >= 0 && !c.isNull(dateModCol)) {
                        c.getLong(dateModCol).coerceAtLeast(0L)
                    } else {
                        0L
                    }
                    val width = if (widthCol >= 0 && !c.isNull(widthCol)) c.getInt(widthCol).coerceAtLeast(0) else 0
                    val height = if (heightCol >= 0 && !c.isNull(heightCol)) c.getInt(heightCol).coerceAtLeast(0) else 0
                    val generation = if (genCol >= 0 && !c.isNull(genCol)) c.getLong(genCol).coerceAtLeast(0L) else 0L

                    val (folderPath, folderName) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        val rel = safeString(c, relPathCol).trim('/')
                        val bucket = safeString(c, bucketCol).trim()
                        val derivedName = bucket.ifBlank {
                            rel.substringAfterLast('/', rel).ifBlank { "Root" }
                        }
                        val derivedPath = rel.ifBlank { derivedName }
                        derivedPath to derivedName
                    } else {
                        val data = safeString(c, dataCol)
                        val parent = if (data.isNotBlank()) File(data).parentFile else null
                        val pPath = parent?.absolutePath.orEmpty().ifBlank { "Root" }
                        val pName = parent?.name.orEmpty().ifBlank { "Root" }
                        pPath to pName
                    }

                    val contentUri = ContentUris.withAppendedId(
                        MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                        id,
                    ).toString()

                    items.add(
                        VideoItem(
                            id = id,
                            title = resolvedTitle,
                            displayName = rawDisplayName.ifBlank { resolvedTitle },
                            contentUri = contentUri,
                            folderName = folderName,
                            folderPath = folderPath,
                            durationMs = durationMs,
                            sizeBytes = size,
                            mimeType = mimeType,
                            dateAddedSec = dateAddedSec,
                            dateModifiedSec = dateModifiedSec,
                            width = width,
                            height = height,
                            generationModified = generation,
                        ),
                    )
                }
            }
        }

        return sortNewestFirst(items)
    }

    private fun safeQuery(
        contentResolver: ContentResolver,
        collection: Uri,
        projection: Array<String>,
        selection: String?,
        selectionArgs: Array<String>?,
        sortOrder: String?,
    ): Cursor? {
        return try {
            contentResolver.query(collection, projection, selection, selectionArgs, sortOrder)
        } catch (se: SecurityException) {
            throw se
        } catch (e: IllegalArgumentException) {
            if (collection != MediaStore.Video.Media.EXTERNAL_CONTENT_URI) {
                contentResolver.query(
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                    projection,
                    selection,
                    selectionArgs,
                    sortOrder,
                )
            } else {
                throw e
            }
        }
    }

    private fun safeString(cursor: Cursor, colIndex: Int): String =
        if (colIndex >= 0 && !cursor.isNull(colIndex)) {
            runCatching { cursor.getString(colIndex).orEmpty() }.getOrDefault("")
        } else {
            ""
        }

    fun sortNewestFirst(videos: List<VideoItem>): List<VideoItem> =
        videos.sortedWith(
            compareByDescending<VideoItem> { it.dateAddedSec }
                .thenByDescending { it.id },
        )

    fun groupIntoFolders(videos: List<VideoItem>): List<VideoFolder> {
        val sorted = sortNewestFirst(videos)
        return sorted
            .groupBy { it.folderPath }
            .map { (path, group) ->
                VideoFolder(
                    path = path,
                    name = group.first().folderName,
                    videos = group,
                )
            }
            .sortedByDescending { it.latestVideo?.dateAddedSec ?: 0L }
    }

    fun filterVideos(videos: List<VideoItem>, query: String): List<VideoItem> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return videos
        return videos.filter { video ->
            video.title.contains(trimmed, ignoreCase = true) ||
                video.displayName.contains(trimmed, ignoreCase = true) ||
                video.folderName.contains(trimmed, ignoreCase = true)
        }
    }

    suspend fun resolveVideoMeta(
        context: Context,
        uri: Uri,
        fallbackTitle: String,
        store: VideoPlaybackStore? = null,
    ): VideoItem = withContext(Dispatchers.IO) {
        var title: String? = null
        var displayName: String? = null
        var sizeBytes = 0L
        var durationMs = 0L
        var width = 0
        var height = 0
        var folderName = ""
        var folderPath = ""
        var dateAddedSec = 0L
        var dateModifiedSec = 0L
        var mimeType = runCatching { context.contentResolver.getType(uri) }.getOrNull() ?: "video/*"

        val projection = buildList {
            add(OpenableColumns.DISPLAY_NAME)
            add(OpenableColumns.SIZE)
            add(MediaStore.Video.Media.TITLE)
            add(MediaStore.Video.Media.DURATION)
            add(MediaStore.Video.Media.MIME_TYPE)
            add(MediaStore.Video.Media.WIDTH)
            add(MediaStore.Video.Media.HEIGHT)
            add(MediaStore.Video.Media.DATE_ADDED)
            add(MediaStore.Video.Media.DATE_MODIFIED)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(MediaStore.Video.Media.RELATIVE_PATH)
                add(MediaStore.Video.Media.BUCKET_DISPLAY_NAME)
            }
        }.toTypedArray()

        runCatching {
            context.contentResolver.query(
                uri,
                projection,
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val titleIdx = cursor.getColumnIndex(MediaStore.Video.Media.TITLE)
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    val durIdx = cursor.getColumnIndex(MediaStore.Video.Media.DURATION)
                    val mimeIdx = cursor.getColumnIndex(MediaStore.Video.Media.MIME_TYPE)
                    val widthIdx = cursor.getColumnIndex(MediaStore.Video.Media.WIDTH)
                    val heightIdx = cursor.getColumnIndex(MediaStore.Video.Media.HEIGHT)
                    val addedIdx = cursor.getColumnIndex(MediaStore.Video.Media.DATE_ADDED)
                    val modIdx = cursor.getColumnIndex(MediaStore.Video.Media.DATE_MODIFIED)
                    val relIdx = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        cursor.getColumnIndex(MediaStore.Video.Media.RELATIVE_PATH)
                    } else {
                        -1
                    }
                    val bucketIdx = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        cursor.getColumnIndex(MediaStore.Video.Media.BUCKET_DISPLAY_NAME)
                    } else {
                        -1
                    }

                    if (titleIdx >= 0 && !cursor.isNull(titleIdx)) title = cursor.getString(titleIdx)
                    if (nameIdx >= 0 && !cursor.isNull(nameIdx)) displayName = cursor.getString(nameIdx)
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) sizeBytes = cursor.getLong(sizeIdx).coerceAtLeast(0L)
                    if (durIdx >= 0 && !cursor.isNull(durIdx)) durationMs = cursor.getLong(durIdx).coerceAtLeast(0L)
                    if (widthIdx >= 0 && !cursor.isNull(widthIdx)) width = cursor.getInt(widthIdx).coerceAtLeast(0)
                    if (heightIdx >= 0 && !cursor.isNull(heightIdx)) height = cursor.getInt(heightIdx).coerceAtLeast(0)
                    if (addedIdx >= 0 && !cursor.isNull(addedIdx)) dateAddedSec = cursor.getLong(addedIdx).coerceAtLeast(0L)
                    if (modIdx >= 0 && !cursor.isNull(modIdx)) dateModifiedSec = cursor.getLong(modIdx).coerceAtLeast(0L)
                    if (mimeIdx >= 0 && !cursor.isNull(mimeIdx)) {
                        mimeType = cursor.getString(mimeIdx).orEmpty().ifBlank { mimeType }
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        val rel = safeString(cursor, relIdx).trim('/')
                        val bucket = safeString(cursor, bucketIdx).trim()
                        folderName = bucket.ifBlank { rel.substringAfterLast('/', rel) }
                        folderPath = rel.ifBlank { folderName }
                    }
                }
            }
        }

        if (durationMs <= 0L) {
            durationMs = runCatching {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(context, uri)
                    if (width <= 0) {
                        width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                            ?.toIntOrNull()?.coerceAtLeast(0) ?: 0
                    }
                    if (height <= 0) {
                        height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                            ?.toIntOrNull()?.coerceAtLeast(0) ?: 0
                    }
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                        ?.toLongOrNull()
                        ?.coerceAtLeast(0L) ?: 0L
                } finally {
                    runCatching { retriever.release() }
                }
            }.getOrDefault(0L)
        }

        val cleanDisplayName = displayName?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment ?: fallbackTitle
        val cleanTitle = resolveDisplayTitle(title, cleanDisplayName, fallback = fallbackTitle)
        val rawItem = VideoItem(
            id = runCatching { ContentUris.parseId(uri) }.getOrDefault(uri.toString().hashCode().toLong()),
            title = cleanTitle,
            displayName = cleanDisplayName,
            contentUri = uri.toString(),
            folderName = folderName,
            folderPath = folderPath,
            durationMs = durationMs,
            sizeBytes = sizeBytes,
            mimeType = mimeType,
            dateAddedSec = dateAddedSec,
            dateModifiedSec = dateModifiedSec,
            width = width,
            height = height,
        )
        val playbackStore = store ?: runCatching { VideoPlaybackStore.getInstance(context) }.getOrNull()
        playbackStore?.reconcileScannedVideo(rawItem) ?: rawItem
    }

    /**
     * Queries MediaStore trashed videos (`QUERY_ARG_MATCH_TRASHED = MATCH_ONLY`) on Android 11+.
     * Never throws; returns empty list if permission is denied or API < 30.
     */
    suspend fun scanTrashedVideos(context: Context): List<TrashedVideoItem> = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return@withContext emptyList()
        val appContext = context.applicationContext ?: context
        if (!MediaPermissionHelper.hasVideoReadPermission(appContext)) return@withContext emptyList()
        val collection = resolveVideoCollectionUri()
        val projection = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.TITLE,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.MIME_TYPE,
            MediaStore.Video.Media.DATE_ADDED,
            MediaStore.Video.Media.DATE_MODIFIED,
            MediaStore.Video.Media.DATE_EXPIRES,
            MediaStore.Video.Media.WIDTH,
            MediaStore.Video.Media.HEIGHT,
            MediaStore.Video.Media.RELATIVE_PATH,
            MediaStore.Video.Media.BUCKET_DISPLAY_NAME,
        )
        val args = android.os.Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_ONLY)
            putStringArray(
                ContentResolver.QUERY_ARG_SORT_COLUMNS,
                arrayOf(MediaStore.Video.Media.DATE_EXPIRES, MediaStore.Video.Media.DATE_MODIFIED),
            )
            putInt(ContentResolver.QUERY_ARG_SORT_DIRECTION, ContentResolver.QUERY_SORT_DIRECTION_DESCENDING)
        }
        val items = ArrayList<TrashedVideoItem>()
        runCatching {
            val cursor = runCatching {
                appContext.contentResolver.query(collection, projection, args, null)
            }.recoverCatching {
                appContext.contentResolver.query(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, projection, args, null)
            }.getOrNull() ?: return@withContext emptyList()

            cursor.use { c ->
                val idCol = c.getColumnIndex(MediaStore.Video.Media._ID)
                if (idCol < 0) return@use
                val titleCol = c.getColumnIndex(MediaStore.Video.Media.TITLE)
                val displayNameCol = c.getColumnIndex(MediaStore.Video.Media.DISPLAY_NAME)
                val durationCol = c.getColumnIndex(MediaStore.Video.Media.DURATION)
                val sizeCol = c.getColumnIndex(MediaStore.Video.Media.SIZE)
                val mimeCol = c.getColumnIndex(MediaStore.Video.Media.MIME_TYPE)
                val dateAddedCol = c.getColumnIndex(MediaStore.Video.Media.DATE_ADDED)
                val dateModCol = c.getColumnIndex(MediaStore.Video.Media.DATE_MODIFIED)
                val dateExpiresCol = c.getColumnIndex(MediaStore.Video.Media.DATE_EXPIRES)
                val widthCol = c.getColumnIndex(MediaStore.Video.Media.WIDTH)
                val heightCol = c.getColumnIndex(MediaStore.Video.Media.HEIGHT)
                val relPathCol = c.getColumnIndex(MediaStore.Video.Media.RELATIVE_PATH)
                val bucketCol = c.getColumnIndex(MediaStore.Video.Media.BUCKET_DISPLAY_NAME)
                val nowMs = System.currentTimeMillis()
                val thirtyDaysMs = 30L * 24L * 60L * 60L * 1_000L

                while (c.moveToNext()) {
                    runCatching {
                        val id = c.getLong(idCol)
                        if (id <= 0L) return@runCatching
                        val rawDisplayName = safeString(c, displayNameCol)
                        val rawTitle = safeString(c, titleCol)
                        val title = resolveDisplayTitle(rawTitle, rawDisplayName, fallback = "Video")
                        val rel = safeString(c, relPathCol).trim('/')
                        val bucket = safeString(c, bucketCol).trim()
                        val folderName = bucket.ifBlank { rel.substringAfterLast('/', rel).ifBlank { "Root" } }
                        val folderPath = rel.ifBlank { folderName }
                        val expiresSec = if (dateExpiresCol >= 0 && !c.isNull(dateExpiresCol)) {
                            c.getLong(dateExpiresCol).takeIf { it > 0L }
                        } else {
                            null
                        }
                        val dateModSec = if (dateModCol >= 0 && !c.isNull(dateModCol)) {
                            c.getLong(dateModCol).coerceAtLeast(0L)
                        } else {
                            0L
                        }
                        val expiresAtMs = expiresSec?.times(1_000L)
                        val trashedAtMs = when {
                            expiresAtMs != null -> (expiresAtMs - thirtyDaysMs).coerceAtLeast(0L)
                            dateModSec > 0L -> dateModSec * 1_000L
                            else -> nowMs
                        }
                        val contentUri = ContentUris.withAppendedId(
                            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                            id,
                        ).toString()
                        items.add(
                            TrashedVideoItem(
                                video = VideoItem(
                                    id = id,
                                    title = title,
                                    displayName = rawDisplayName.ifBlank { title },
                                    contentUri = contentUri,
                                    folderName = folderName,
                                    folderPath = folderPath,
                                    durationMs = if (durationCol >= 0 && !c.isNull(durationCol)) c.getLong(durationCol).coerceAtLeast(0L) else 0L,
                                    sizeBytes = if (sizeCol >= 0 && !c.isNull(sizeCol)) c.getLong(sizeCol).coerceAtLeast(0L) else 0L,
                                    mimeType = safeString(c, mimeCol).ifBlank { "video/*" },
                                    dateAddedSec = if (dateAddedCol >= 0 && !c.isNull(dateAddedCol)) c.getLong(dateAddedCol).coerceAtLeast(0L) else 0L,
                                    dateModifiedSec = dateModSec,
                                    width = if (widthCol >= 0 && !c.isNull(widthCol)) c.getInt(widthCol).coerceAtLeast(0) else 0,
                                    height = if (heightCol >= 0 && !c.isNull(heightCol)) c.getInt(heightCol).coerceAtLeast(0) else 0,
                                ),
                                trashedAtMs = trashedAtMs,
                                expiresAtMs = expiresAtMs,
                            ),
                        )
                    }
                }
            }
        }.onFailure { t ->
            AppErrorLog.warn("VideoScanner", "scanTrashedVideos failed", t)
        }
        items.sortedByDescending { it.trashedAtMs }
    }

    /**
     * Safely updates what can be modified on a video file via MediaStore (`TITLE` and
     * collision-free `DISPLAY_NAME` preserving extension), triggers `MediaScannerConnection.scanFile`,
     * re-queries MediaStore to capture any new post-rename URI/`_ID`, preserves the original
     * `dateAddedSec`, and persists the rename override in [VideoPlaybackStore] so sync/restarts
     * never revert to an old embedded `TITLE` or jump the video to the top of the list.
     */
    suspend fun updateVideoMetadata(
        context: Context,
        video: VideoItem,
        newTitle: String,
        store: VideoPlaybackStore? = null,
    ): VideoMetadataEditResult = withContext(Dispatchers.IO) {
        val cleanTitle = newTitle.trim()
        if (cleanTitle.isEmpty()) {
            return@withContext VideoMetadataEditResult.Failure("Empty title")
        }
        val uri = runCatching { Uri.parse(video.contentUri) }.getOrNull()
            ?: return@withContext VideoMetadataEditResult.Failure("Invalid video URI")

        val appContext = context.applicationContext ?: context
        val playbackStore = store ?: runCatching { VideoPlaybackStore.getInstance(appContext) }.getOrNull()
        val preservedDateAddedSec = listOfNotNull(
            playbackStore?.getOriginalDateAddedSec(video.stableKey, video.id),
            video.dateAddedSec,
        ).filter { it > 0L }.minOrNull() ?: video.dateAddedSec

        try {
            val existingSiblings = queryVideoFolderSiblingNames(
                contentResolver = appContext.contentResolver,
                video = video,
            )
            val newDisplayName = com.vplayer.core.data.local.mediastore.AudioFileNameUtils.resolveUniqueFileName(
                desiredTitle = cleanTitle,
                currentFileName = video.displayName.ifBlank {
                    if (video.isMp4) "video.mp4" else "video"
                },
                mimeType = video.mimeType,
                existingSiblingNames = existingSiblings,
            )
            val shouldRename = !newDisplayName.equals(video.displayName, ignoreCase = false)
            val originalTimestamps = queryVideoTimestamps(appContext.contentResolver, uri)
            val targetDateAddedSec = preservedDateAddedSec.takeIf { it > 0L }
                ?: originalTimestamps.first.takeIf { it > 0L }
                ?: 0L
            val targetDateModifiedSec = originalTimestamps.second.takeIf { it > 0L }
                ?: video.dateModifiedSec.takeIf { it > 0L }
                ?: 0L

            val pathBeforeUpdate = queryVideoFilePath(appContext.contentResolver, uri)
            val primaryValues = android.content.ContentValues().apply {
                put(MediaStore.Video.Media.TITLE, cleanTitle)
                if (shouldRename) {
                    put(MediaStore.Video.Media.DISPLAY_NAME, newDisplayName)
                }
                if (targetDateAddedSec > 0L) {
                    put(MediaStore.Video.Media.DATE_ADDED, targetDateAddedSec)
                }
                if (targetDateModifiedSec > 0L) {
                    put(MediaStore.Video.Media.DATE_MODIFIED, targetDateModifiedSec)
                }
            }
            var updatedRows = try {
                appContext.contentResolver.update(uri, primaryValues, null, null)
            } catch (se: SecurityException) {
                throw se
            } catch (_: Throwable) {
                0
            }
            if (updatedRows <= 0 && (targetDateAddedSec > 0L || targetDateModifiedSec > 0L)) {
                // Some OEM MediaProviders reject explicit DATE_ADDED / DATE_MODIFIED writes.
                val fallbackValues = android.content.ContentValues().apply {
                    put(MediaStore.Video.Media.TITLE, cleanTitle)
                    if (shouldRename) {
                        put(MediaStore.Video.Media.DISPLAY_NAME, newDisplayName)
                    }
                }
                updatedRows = appContext.contentResolver.update(uri, fallbackValues, null, null)
            }
            if (updatedRows <= 0) {
                return@withContext VideoMetadataEditResult.Failure("MediaStore update returned 0 rows")
            }

            // Only scan the NEW destination path (never the old deleted path) to avoid phantom/duplicate rows.
            val pathAfterUpdate = if (shouldRename) {
                queryVideoFilePath(appContext.contentResolver, uri)
                    ?: pathBeforeUpdate?.let { oldPath ->
                        File(oldPath).parentFile?.let { File(it, newDisplayName).absolutePath }
                    }
            } else {
                null
            }
            val scannedUri = if (!pathAfterUpdate.isNullOrBlank()) {
                awaitMediaScan(
                    context = appContext,
                    paths = arrayOf(pathAfterUpdate),
                    mimeType = video.mimeType.takeIf { it.startsWith("video/") },
                    preferredPath = pathAfterUpdate,
                )
            } else {
                null
            }

            // Re-query the updated row to capture any refreshed DISPLAY_NAME / _ID / generationModified.
            val refreshedRow = requeryPostRenameVideo(
                contentResolver = appContext.contentResolver,
                scannedUri = scannedUri,
                originalUri = uri,
                folderPath = video.folderPath,
                expectedDisplayName = newDisplayName,
            )

            val effectiveDisplayName = refreshedRow?.displayName?.takeIf { it.isNotBlank() } ?: newDisplayName
            val rawUpdatedVideo = (refreshedRow ?: video).copy(
                title = cleanTitle,
                displayName = effectiveDisplayName,
                dateAddedSec = if (preservedDateAddedSec > 0L) {
                    preservedDateAddedSec
                } else {
                    refreshedRow?.dateAddedSec ?: video.dateAddedSec
                },
                dateModifiedSec = refreshedRow?.dateModifiedSec?.takeIf { it > 0L }
                    ?: targetDateModifiedSec.takeIf { it > 0L }
                    ?: (System.currentTimeMillis() / 1_000L),
            )
            val persistedVideo = playbackStore?.recordVideoMetadataEdit(
                oldVideo = video,
                updatedVideo = rawUpdatedVideo,
            ) ?: rawUpdatedVideo
            VideoMetadataEditResult.Success(persistedVideo)
        } catch (se: SecurityException) {
            val intentSender = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && se is android.app.RecoverableSecurityException) {
                se.userAction.actionIntent.intentSender
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                runCatching {
                    MediaStore.createWriteRequest(appContext.contentResolver, listOf(uri)).intentSender
                }.getOrNull()
            } else {
                null
            }
            VideoMetadataEditResult.PermissionRequired(intentSender)
        } catch (t: Throwable) {
            AppErrorLog.record("VideoScanner", "updateVideoMetadata failed for uri=$uri", t)
            VideoMetadataEditResult.Failure(t.localizedMessage ?: "Failed updating MP4 metadata")
        }
    }

    private fun queryVideoTimestamps(contentResolver: ContentResolver, uri: Uri): Pair<Long, Long> =
        runCatching {
            contentResolver.query(
                uri,
                arrayOf(MediaStore.Video.Media.DATE_ADDED, MediaStore.Video.Media.DATE_MODIFIED),
                null,
                null,
                null,
            )?.use { c ->
                if (!c.moveToFirst()) return@use 0L to 0L
                val addedIdx = c.getColumnIndex(MediaStore.Video.Media.DATE_ADDED)
                val modIdx = c.getColumnIndex(MediaStore.Video.Media.DATE_MODIFIED)
                val added = if (addedIdx >= 0 && !c.isNull(addedIdx)) c.getLong(addedIdx) else 0L
                val mod = if (modIdx >= 0 && !c.isNull(modIdx)) c.getLong(modIdx) else 0L
                added to mod
            } ?: (0L to 0L)
        }.getOrDefault(0L to 0L)

    private fun queryVideoFolderSiblingNames(
        contentResolver: ContentResolver,
        video: VideoItem,
    ): Set<String> {
        val siblings = HashSet<String>()
        val folder = video.folderPath.trim().trimEnd('/')
        if (folder.isEmpty()) return siblings
        val collection = resolveVideoCollectionUri()
        val projection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            arrayOf(MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME, MediaStore.Video.Media.RELATIVE_PATH)
        } else {
            @Suppress("DEPRECATION")
            arrayOf(MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME, MediaStore.Video.Media.DATA)
        }
        val relWithSlash = "$folder/"
        val selection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            "(${MediaStore.Video.Media.RELATIVE_PATH} = ? OR ${MediaStore.Video.Media.RELATIVE_PATH} = ?) AND ${MediaStore.Video.Media._ID} != ?"
        } else {
            @Suppress("DEPRECATION")
            "${MediaStore.Video.Media.DATA} LIKE ? AND ${MediaStore.Video.Media._ID} != ?"
        }
        val args = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            arrayOf(relWithSlash, folder, video.id.toString())
        } else {
            arrayOf("$folder/%", video.id.toString())
        }
        runCatching {
            contentResolver.query(collection, projection, selection, args, null)?.use { c ->
                val idIdx = c.getColumnIndex(MediaStore.Video.Media._ID)
                val nameIdx = c.getColumnIndex(MediaStore.Video.Media.DISPLAY_NAME)
                val relIdx = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    c.getColumnIndex(MediaStore.Video.Media.RELATIVE_PATH)
                } else {
                    -1
                }
                val dataIdx = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                    @Suppress("DEPRECATION")
                    c.getColumnIndex(MediaStore.Video.Media.DATA)
                } else {
                    -1
                }
                while (c.moveToNext()) {
                    if (idIdx >= 0 && !c.isNull(idIdx) && c.getLong(idIdx) == video.id) continue
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && relIdx >= 0 && !c.isNull(relIdx)) {
                        val rowFolder = c.getString(relIdx).orEmpty().trim().trimEnd('/')
                        if (rowFolder.isNotEmpty() && !rowFolder.equals(folder, ignoreCase = true)) continue
                    } else if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q && dataIdx >= 0 && !c.isNull(dataIdx)) {
                        val parent = c.getString(dataIdx).orEmpty().substringBeforeLast('/', "").trimEnd('/')
                        if (parent.isNotEmpty() && parent != folder) continue
                    }
                    if (nameIdx >= 0 && !c.isNull(nameIdx)) {
                        val name = c.getString(nameIdx)?.takeIf { it.isNotBlank() } ?: continue
                        if (video.displayName.isNotBlank() && name.equals(video.displayName, ignoreCase = true)) continue
                        siblings.add(name)
                    }
                }
            }
        }
        return siblings
    }

    @Suppress("DEPRECATION")
    private fun queryVideoFilePath(contentResolver: ContentResolver, uri: Uri): String? =
        runCatching {
            contentResolver.query(
                uri,
                arrayOf(MediaStore.Video.Media.DATA),
                null,
                null,
                null,
            )?.use { c ->
                val idx = c.getColumnIndex(MediaStore.Video.Media.DATA)
                if (idx >= 0 && c.moveToFirst() && !c.isNull(idx)) {
                    c.getString(idx)?.takeIf { it.isNotBlank() }
                } else {
                    null
                }
            }
        }.getOrNull()

    private suspend fun awaitMediaScan(
        context: Context,
        paths: Array<String>,
        mimeType: String?,
        preferredPath: String,
        timeoutMs: Long = 2_000L,
    ): Uri? = withTimeoutOrNull(timeoutMs) {
        suspendCancellableCoroutine { cont ->
            val remaining = java.util.concurrent.atomic.AtomicInteger(paths.size)
            var matchedUri: Uri? = null
            val mimeTypes = mimeType?.let { type -> Array(paths.size) { type } }
            runCatching {
                mediaScannerInvoker(context, paths, mimeTypes) { path, uri ->
                    if (uri != null && (path == null || path == preferredPath || matchedUri == null)) {
                        matchedUri = uri
                    }
                    if (remaining.decrementAndGet() <= 0 && cont.isActive) {
                        cont.resume(matchedUri)
                    }
                }
            }.onFailure {
                if (cont.isActive) cont.resume(null)
            }
        }
    }

    private fun requeryPostRenameVideo(
        contentResolver: ContentResolver,
        scannedUri: Uri?,
        originalUri: Uri,
        folderPath: String,
        expectedDisplayName: String,
    ): VideoItem? {
        val collection = resolveVideoCollectionUri()
        val candidateIds = buildList {
            scannedUri?.let { runCatching { ContentUris.parseId(it) }.getOrNull()?.let(::add) }
            runCatching { ContentUris.parseId(originalUri) }.getOrNull()?.let(::add)
        }.filter { it > 0L }.distinct()
        for (id in candidateIds) {
            val found = queryVideos(
                contentResolver = contentResolver,
                collection = collection,
                selection = "${MediaStore.Video.Media._ID} = ?",
                selectionArgs = arrayOf(id.toString()),
            ).firstOrNull { it.id == id }
            if (found != null) return found
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && folderPath.isNotBlank() && expectedDisplayName.isNotBlank()) {
            val relPath = if (folderPath.endsWith("/")) folderPath else "$folderPath/"
            val byName = queryVideos(
                contentResolver = contentResolver,
                collection = collection,
                selection = "${MediaStore.Video.Media.RELATIVE_PATH} = ? AND ${MediaStore.Video.Media.DISPLAY_NAME} = ?",
                selectionArgs = arrayOf(relPath, expectedDisplayName),
            ).firstOrNull { it.displayName.equals(expectedDisplayName, ignoreCase = true) }
            if (byName != null) return byName
        }
        return null
    }
}

sealed interface VideoMetadataEditResult {
    data class Success(val updatedVideo: VideoItem) : VideoMetadataEditResult
    data class PermissionRequired(val intentSender: android.content.IntentSender?) : VideoMetadataEditResult
    data class Failure(val message: String) : VideoMetadataEditResult
}
