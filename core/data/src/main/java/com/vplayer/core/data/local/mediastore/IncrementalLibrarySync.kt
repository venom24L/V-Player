package com.vplayer.core.data.local.mediastore

import com.vplayer.core.data.local.db.TrackEntity

/**
 * Lightweight metadata fingerprint read from MediaStore during incremental sync.
 * Allows skipping ID3 tag extraction and Room UPDATE writes for unchanged audio files.
 */
data class MediaStoreTrackFingerprint(
    val id: Long,
    val duration: Long,
    val size: Long,
    val dateAdded: Long,
    val dateModified: Long,
    val mimeType: String,
    val folderPath: String,
    val contentUri: String,
)

/**
 * Diff plan produced by [IncrementalLibrarySync.computePlan].
 */
data class IncrementalSyncPlan(
    val newItems: List<MediaStoreTrackFingerprint>,
    val changedItems: List<MediaStoreTrackFingerprint>,
    val unchangedIds: List<Long>,
    val deletedIds: List<Long>,
) {
    val itemsToRead: List<MediaStoreTrackFingerprint>
        get() = newItems + changedItems
}

/**
 * Diagnostic counters logged after each incremental library refresh.
 */
data class IncrementalSyncStats(
    val durationMs: Long,
    val scannedCount: Int,
    val metadataReadsCount: Int,
    val addedCount: Int,
    val updatedCount: Int,
    val deletedCount: Int,
    val unchangedCount: Int,
) {
    fun toLogMessage(): String =
        "durationMs=$durationMs scanned=$scannedCount read=$metadataReadsCount " +
            "added=$addedCount updated=$updatedCount deleted=$deletedCount unchanged=$unchangedCount"
}

/**
 * Pure JVM diff engine deciding which MediaStore rows are new, modified, unchanged, or deleted
 * compared with the existing Room snapshot.
 */
object IncrementalLibrarySync {

    fun needsFullRead(
        existing: TrackEntity?,
        candidate: MediaStoreTrackFingerprint,
        forceOpaqueRescan: Boolean = false,
    ): Boolean {
        if (existing == null) return true
        if (existing.dateModified != candidate.dateModified) return true
        if (existing.size != candidate.size) return true
        if (existing.duration != candidate.duration) return true
        if (existing.dateAdded <= 0L && candidate.dateAdded > 0L) return true
        if (existing.uri != candidate.contentUri) return true
        if (existing.folderPath != candidate.folderPath) return true
        if (existing.mimeType != candidate.mimeType) return true
        val artUri = existing.albumArtUri
        if (artUri.isNullOrBlank() || artUri.startsWith(LEGACY_ALBUM_ART_PREFIX)) return true
        if (needsTagRepair(existing, forceOpaqueRescan)) return true
        return false
    }

    private fun needsTagRepair(
        existing: TrackEntity,
        forceOpaqueRescan: Boolean,
    ): Boolean {
        val cleanFileStem = existing.fileName.substringBeforeLast('.').trim()
        val titleAlreadyFallback = cleanFileStem.isNotEmpty() && existing.title == cleanFileStem
        if (forceOpaqueRescan && AudioTagEncodingFixer.isLikelyOpaqueTitle(existing.title, existing.fileName)) {
            return true
        }
        if (AudioTagEncodingFixer.containsPercentEncoding(existing.title)) {
            return true
        }
        if (!titleAlreadyFallback && AudioTagEncodingFixer.needsRawTagLookup(existing.title)) {
            return true
        }
        if (AudioTagEncodingFixer.isRandomCodeOnly(existing.title) && forceOpaqueRescan) {
            return true
        }
        if (existing.artist.isNotBlank() && AudioTagEncodingFixer.looksLikeMojibake(existing.artist)) {
            return true
        }
        if (existing.album.isNotBlank() && AudioTagEncodingFixer.looksLikeMojibake(existing.album)) {
            return true
        }
        return false
    }

    fun computePlan(
        existingById: Map<Long, TrackEntity>,
        scannedFingerprints: List<MediaStoreTrackFingerprint>,
        forceOpaqueRescan: Boolean = false,
    ): IncrementalSyncPlan {
        val newItems = mutableListOf<MediaStoreTrackFingerprint>()
        val changedItems = mutableListOf<MediaStoreTrackFingerprint>()
        val unchangedIds = mutableListOf<Long>()
        val seenIds = HashSet<Long>(scannedFingerprints.size)

        for (fp in scannedFingerprints) {
            if (!seenIds.add(fp.id)) continue
            val existing = existingById[fp.id]
            when {
                existing == null -> newItems.add(fp)
                needsFullRead(existing, fp, forceOpaqueRescan) -> changedItems.add(fp)
                else -> unchangedIds.add(fp.id)
            }
        }

        val deletedIds = existingById.values
            .filter { !it.isTrashed && it.id !in seenIds }
            .map { it.id }

        return IncrementalSyncPlan(
            newItems = newItems,
            changedItems = changedItems,
            unchangedIds = unchangedIds,
            deletedIds = deletedIds,
        )
    }

    private const val LEGACY_ALBUM_ART_PREFIX = "content://media/external/audio/albumart"
}
