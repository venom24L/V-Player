package com.vplayer.core.data.local.db

import java.util.Locale

data class TrackDuplicateGroup(
    val keeper: TrackEntity,
    val duplicates: List<TrackEntity>,
)

/**
 * Pure Kotlin identity deduplicator for non-trashed MediaStore audio rows.
 * Normalizes `external_primary` vs `external` MediaStore URIs and `(folderPath, fileName)` keys
 * so stale rows pointing to the same physical file are merged into a single keeper row.
 */
object TrackIdentityDeduplicator {

    private val MEDIASTORE_AUDIO_ID_REGEX = Regex(
        """^content://media/[^/]+/audio/media/(\d+)(?:[?#].*)?$""",
        RegexOption.IGNORE_CASE,
    )

    fun canonicalMediaStoreUriKey(uri: String): String? {
        val trimmed = uri.trim()
        if (trimmed.isEmpty()) return null
        val match = MEDIASTORE_AUDIO_ID_REGEX.matchEntire(trimmed) ?: return null
        val id = match.groupValues.getOrNull(1)?.toLongOrNull()?.takeIf { it > 0L } ?: return null
        return "ms:$id"
    }

    fun normalizedFolderFileKey(folderPath: String, fileName: String): String? {
        val cleanFile = fileName.trim().lowercase(Locale.ROOT)
        if (cleanFile.isEmpty()) return null
        val cleanFolder = folderPath
            .trim()
            .replace('\\', '/')
            .trim('/')
            .lowercase(Locale.ROOT)
        return "path:$cleanFolder/$cleanFile"
    }

    /**
     * Groups rows that share either a canonical MediaStore audio URI ID or a normalized
     * `(folderPath, fileName)` (using union-find so transitive duplicates merge into one group).
     * Picks a deterministic keeper per group: prefers IDs currently present in MediaStore,
     * then newest `dateModified`, then highest `playCount`, then highest `id`.
     */
    fun findDuplicateGroups(
        tracks: List<TrackEntity>,
        presentMediaStoreIds: Set<Long> = emptySet(),
    ): List<TrackDuplicateGroup> {
        if (tracks.size <= 1) return emptyList()
        val parent = IntArray(tracks.size) { it }

        fun find(x: Int): Int {
            var root = x
            while (parent[root] != root) root = parent[root]
            var cur = x
            while (parent[cur] != root) {
                val next = parent[cur]
                parent[cur] = root
                cur = next
            }
            return root
        }

        fun union(a: Int, b: Int) {
            val ra = find(a)
            val rb = find(b)
            if (ra != rb) parent[rb] = ra
        }

        val firstByUriKey = HashMap<String, Int>(tracks.size)
        val firstByPathKey = HashMap<String, Int>(tracks.size)

        for (i in tracks.indices) {
            val track = tracks[i]
            val uriKey = canonicalMediaStoreUriKey(track.uri)
            if (uriKey != null) {
                val prev = firstByUriKey[uriKey]
                if (prev != null) {
                    union(prev, i)
                } else {
                    firstByUriKey[uriKey] = i
                }
            }
            val pathKey = normalizedFolderFileKey(track.folderPath, track.fileName)
            if (pathKey != null) {
                val prev = firstByPathKey[pathKey]
                if (prev != null) {
                    union(prev, i)
                } else {
                    firstByPathKey[pathKey] = i
                }
            }
        }

        val buckets = LinkedHashMap<Int, MutableList<TrackEntity>>()
        for (i in tracks.indices) {
            buckets.getOrPut(find(i)) { mutableListOf() }.add(tracks[i])
        }

        val comparator = compareByDescending<TrackEntity> { it.id in presentMediaStoreIds }
            .thenByDescending { it.dateModified }
            .thenByDescending { it.playCount }
            .thenByDescending { it.isFavorite }
            .thenByDescending { it.id }

        val groups = ArrayList<TrackDuplicateGroup>()
        for (bucket in buckets.values) {
            if (bucket.size <= 1) continue
            val sorted = bucket.sortedWith(comparator)
            groups.add(
                TrackDuplicateGroup(
                    keeper = sorted.first(),
                    duplicates = sorted.drop(1),
                ),
            )
        }
        return groups
    }
}
