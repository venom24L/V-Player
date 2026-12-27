package com.vplayer.core.data.video

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.database.Cursor
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.OpenableColumns
import com.vplayer.core.data.local.mediastore.MediaPermissionHelper
import com.vplayer.core.data.logging.AppErrorLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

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

    suspend fun scanVideos(context: Context): VideoScanResult =
        syncVideosIncremental(
            context = context,
            existingVideos = emptyList(),
            lastGeneration = 0L,
        )

    /**
     * Incrementally syncs device videos:
     * - On Android 11+ (API 30+) when [existingVideos] is non-empty and [lastGeneration] > 0:
     *   1. Queries `_ID` only to detect deleted items quickly.
     *   2. Queries full metadata ONLY for rows where `GENERATION_MODIFIED > lastGeneration`
     *      (plus any newly visible IDs missing from [existingVideos]).
     *   3. Merges changes into [existingVideos] without re-reading unchanged videos.
     * - Falls back cleanly to a guarded full query on API < 30 or first scan.
     */
    suspend fun syncVideosIncremental(
        context: Context,
        existingVideos: List<VideoItem>,
        lastGeneration: Long,
    ): VideoScanResult = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext ?: context
        if (!MediaPermissionHelper.hasVideoReadPermission(appContext)) {
            return@withContext VideoScanResult.PermissionDenied
        }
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
                val merge = mergeIncrementalVideos(
                    existing = existingVideos,
                    changedOrAdded = changedByGen + extraMissing,
                    presentIds = presentIds,
                )
                val maxGen = maxOf(
                    lastGeneration,
                    currentMediaStoreGeneration(appContext),
                    merge.mergedVideos.maxOfOrNull { it.generationModified } ?: 0L,
                )
                VideoScanResult.Success(
                    videos = merge.mergedVideos,
                    newGeneration = maxGen,
                    addedCount = merge.addedCount,
                    updatedCount = merge.updatedCount,
                    deletedCount = merge.deletedCount,
                    usedIncremental = true,
                )
            } else {
                val full = queryVideos(resolver, collection)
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
                    mergedMap[oldItem.id] = updated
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

        val sortOrder = "${MediaStore.Video.Media.DATE_ADDED} DESC, ${MediaStore.Video.Media.DATE_MODIFIED} DESC"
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
                    val resolvedTitle = rawTitle.ifBlank {
                        rawDisplayName.substringBeforeLast('.', rawDisplayName)
                    }.ifBlank { "Video" }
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
                .thenByDescending { it.dateModifiedSec }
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
    ): VideoItem = withContext(Dispatchers.IO) {
        var displayName: String? = null
        var sizeBytes = 0L
        var durationMs = 0L
        var mimeType = runCatching { context.contentResolver.getType(uri) }.getOrNull() ?: "video/*"

        runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(
                    OpenableColumns.DISPLAY_NAME,
                    OpenableColumns.SIZE,
                    MediaStore.Video.Media.DURATION,
                    MediaStore.Video.Media.MIME_TYPE,
                ),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    val durIdx = cursor.getColumnIndex(MediaStore.Video.Media.DURATION)
                    val mimeIdx = cursor.getColumnIndex(MediaStore.Video.Media.MIME_TYPE)
                    if (nameIdx >= 0 && !cursor.isNull(nameIdx)) displayName = cursor.getString(nameIdx)
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) sizeBytes = cursor.getLong(sizeIdx).coerceAtLeast(0L)
                    if (durIdx >= 0 && !cursor.isNull(durIdx)) durationMs = cursor.getLong(durIdx).coerceAtLeast(0L)
                    if (mimeIdx >= 0 && !cursor.isNull(mimeIdx)) {
                        mimeType = cursor.getString(mimeIdx).orEmpty().ifBlank { mimeType }
                    }
                }
            }
        }

        if (durationMs <= 0L) {
            durationMs = runCatching {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(context, uri)
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                        ?.toLongOrNull()
                        ?.coerceAtLeast(0L) ?: 0L
                } finally {
                    runCatching { retriever.release() }
                }
            }.getOrDefault(0L)
        }

        val cleanDisplayName = displayName?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment ?: fallbackTitle
        val cleanTitle = cleanDisplayName.substringBeforeLast('.', cleanDisplayName).ifBlank { fallbackTitle }
        VideoItem(
            id = runCatching { ContentUris.parseId(uri) }.getOrDefault(uri.toString().hashCode().toLong()),
            title = cleanTitle,
            displayName = cleanDisplayName,
            contentUri = uri.toString(),
            folderName = "",
            folderPath = "",
            durationMs = durationMs,
            sizeBytes = sizeBytes,
            mimeType = mimeType,
            dateAddedSec = 0L,
            dateModifiedSec = 0L,
        )
    }
}
