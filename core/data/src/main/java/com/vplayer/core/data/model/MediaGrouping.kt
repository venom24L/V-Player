package com.vplayer.core.data.model

/**
 * Domain projection representing an artist grouping local media tracks.
 * When [isUnknown] is true, UI renders the localized "غير معروف" / "Unknown" label.
 */
data class MediaArtist(
    val key: String,
    val name: String,
    val isUnknown: Boolean,
    val trackCount: Int,
    val totalDurationMs: Long = 0L,
    val artworkUri: String? = null,
)

/**
 * Domain projection representing an album grouping local media tracks.
 * When [isUnknown] is true, UI renders the localized "غير معروف" / "Unknown" label.
 */
data class MediaAlbum(
    val key: String,
    val title: String,
    val isUnknown: Boolean,
    val artistLabel: String?,
    val isArtistUnknown: Boolean,
    val trackCount: Int,
    val totalDurationMs: Long = 0L,
    val artworkUri: String? = null,
)

/**
 * Pure JVM grouping and normalization utilities for Artists and Albums.
 * Ensures blank, `<unknown>`, and localized unknown tags always merge into a single
 * "غير معروف" / "Unknown" bucket sorted after known names.
 */
object MediaGrouping {
    const val UNKNOWN_GROUP_KEY = "__vplayer_unknown__"

    private val UNKNOWN_ARTIST_TOKENS = setOf(
        "<unknown>",
        "unknown",
        "unknown artist",
        "غير معروف",
        "فنان غير معروف",
        "بدون فنان",
    )

    private val UNKNOWN_ALBUM_TOKENS = setOf(
        "<unknown>",
        "unknown",
        "unknown album",
        "غير معروف",
        "ألبوم غير معروف",
        "البوم غير معروف",
        "بدون ألبوم",
        "بدون البوم",
    )

    fun isUnknownArtist(raw: String?): Boolean {
        val normalized = raw?.trim()?.lowercase().orEmpty()
        return normalized.isEmpty() || normalized in UNKNOWN_ARTIST_TOKENS
    }

    fun isUnknownAlbum(raw: String?): Boolean {
        val normalized = raw?.trim()?.lowercase().orEmpty()
        return normalized.isEmpty() || normalized in UNKNOWN_ALBUM_TOKENS
    }

    fun artistKey(raw: String?): String =
        if (isUnknownArtist(raw)) UNKNOWN_GROUP_KEY else raw!!.trim().lowercase()

    fun albumKey(raw: String?): String =
        if (isUnknownAlbum(raw)) UNKNOWN_GROUP_KEY else raw!!.trim().lowercase()

    fun groupByArtist(tracks: List<MediaTrack>): Pair<List<MediaArtist>, Map<String, List<MediaTrack>>> {
        if (tracks.isEmpty()) return emptyList<MediaArtist>() to emptyMap()

        val grouped = LinkedHashMap<String, MutableList<MediaTrack>>()
        for (track in tracks) {
            val key = artistKey(track.artist)
            grouped.getOrPut(key) { mutableListOf() }.add(track)
        }

        val summaries = grouped.entries.map { (key, items) ->
            val unknown = key == UNKNOWN_GROUP_KEY
            val displayName = if (unknown) "" else items.first().artist.trim()
            MediaArtist(
                key = key,
                name = displayName,
                isUnknown = unknown,
                trackCount = items.size,
                totalDurationMs = items.sumOf { it.durationMs.coerceAtLeast(0L) },
                artworkUri = items.firstOrNull { !it.albumArtUri.isNullOrBlank() }?.albumArtUri,
            )
        }.sortedWith(
            compareBy<MediaArtist> { it.isUnknown }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name },
        )

        return summaries to grouped
    }

    fun groupByAlbum(tracks: List<MediaTrack>): Pair<List<MediaAlbum>, Map<String, List<MediaTrack>>> {
        if (tracks.isEmpty()) return emptyList<MediaAlbum>() to emptyMap()

        val grouped = LinkedHashMap<String, MutableList<MediaTrack>>()
        for (track in tracks) {
            val key = albumKey(track.album)
            grouped.getOrPut(key) { mutableListOf() }.add(track)
        }

        val summaries = grouped.entries.map { (key, items) ->
            val unknown = key == UNKNOWN_GROUP_KEY
            val displayTitle = if (unknown) "" else items.first().album.trim()
            val distinctArtistKeys = items.mapTo(HashSet()) { artistKey(it.artist) }
            val singleKnownArtist = if (distinctArtistKeys.size == 1 && !distinctArtistKeys.contains(UNKNOWN_GROUP_KEY)) {
                items.first().artist.trim()
            } else {
                null
            }
            val singleUnknownArtist = distinctArtistKeys.size == 1 && distinctArtistKeys.contains(UNKNOWN_GROUP_KEY)

            MediaAlbum(
                key = key,
                title = displayTitle,
                isUnknown = unknown,
                artistLabel = singleKnownArtist,
                isArtistUnknown = singleUnknownArtist,
                trackCount = items.size,
                totalDurationMs = items.sumOf { it.durationMs.coerceAtLeast(0L) },
                artworkUri = items.firstOrNull { !it.albumArtUri.isNullOrBlank() }?.albumArtUri,
            )
        }.sortedWith(
            compareBy<MediaAlbum> { it.isUnknown }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.title },
        )

        return summaries to grouped
    }
}
