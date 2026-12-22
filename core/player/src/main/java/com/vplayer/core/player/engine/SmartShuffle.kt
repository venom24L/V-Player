package com.vplayer.core.player.engine

import java.util.Locale
import kotlin.random.Random

/**
 * Pure Kotlin track descriptor for [SmartShuffle] (zero Android dependencies).
 */
data class ShuffleTrack(
    val id: Long,
    val artist: String,
    val album: String,
    val lastPlayedAtMs: Long = 0L,
    val skipCount: Int = 0,
)

/**
 * Deterministic, pure Kotlin smart shuffle algorithm producing a complete permutation
 * of indices `0 until tracks.size` suitable for ExoPlayer's `DefaultShuffleOrder`.
 *
 * Rules:
 * 1. Partition into two groups: "fresh" and "recently played" (up to `min(50, size / 4)`
 *    most recently played tracks with `lastPlayedAtMs > 0`). All fresh tracks precede recent tracks.
 * 2. Inside each group, evenly distribute every artist across the group's length:
 *    - Fisher-Yates shuffle the artist's tracks.
 *    - Pick a random artist `offset` in `[0.0, 1.0)`.
 *    - Track position = `(i + offset + jitter) / n`, where `jitter` is in `[-0.2, 0.2]`.
 *    - Sort the group by position (unknown artists are treated as individual single-track buckets).
 * 3. Single repair pass per group: whenever two consecutive tracks share the same known artist
 *    or album, swap the second track with the nearest suitable track inside the same group.
 * 4. Frequently skipped tracks (skipped before 30s) receive a modest positive position delay
 *    inside their group so they appear slightly later without ever being removed.
 * 5. The user-selected current track is placed strictly at index `0`. When starting a new cycle
 *    without a forced current track, the first track is guaranteed not to equal the previous
 *    cycle's last track (whenever `tracks.size > 1`).
 */
object SmartShuffle {

    const val MAX_RECENT_COUNT: Int = 50
    const val EARLY_SKIP_THRESHOLD_MS: Long = 30_000L

    private const val JITTER_BOUND: Double = 0.2
    private const val SKIP_PENALTY_PER_SKIP: Double = 0.08
    private const val MAX_SKIP_PENALTY: Double = 0.40

    private val UNKNOWN_ARTIST_TOKENS = setOf(
        "",
        "<unknown>",
        "unknown",
        "unknown artist",
        "غير معروف",
        "فنان غير معروف",
    )

    private val UNKNOWN_ALBUM_TOKENS = setOf(
        "",
        "<unknown>",
        "unknown",
        "unknown album",
        "غير معروف",
        "ألبوم غير معروف",
    )

    /**
     * Computes a full permutation of `0 until tracks.size` with no duplicates and no missing tracks.
     */
    fun computeOrder(
        tracks: List<ShuffleTrack>,
        currentTrackId: Long? = null,
        lastPlayedInPreviousCycleId: Long? = null,
        random: Random = Random.Default,
    ): IntArray {
        val size = tracks.size
        if (size == 0) return IntArray(0)
        if (size == 1) return intArrayOf(0)

        val currentIndex = if (currentTrackId != null) {
            tracks.indexOfFirst { it.id == currentTrackId }.takeIf { it >= 0 }
        } else {
            null
        }

        val candidateIndices = ArrayList<Int>(if (currentIndex != null) size - 1 else size)
        for (i in 0 until size) {
            if (i != currentIndex) {
                candidateIndices.add(i)
            }
        }

        // Precompute normalized artist/album keys once so 5,000+ tracks sort in milliseconds.
        val artistKeys = Array(size) { normalizeArtistKey(tracks[it].artist) }
        val albumKeys = Array(size) { normalizeAlbumKey(tracks[it].album) }

        // 1. Partition into "fresh" and "recently played" (min(50, totalSize / 4)).
        val recentCap = minOf(MAX_RECENT_COUNT, size / 4)
        val recentSet = HashSet<Int>(recentCap)
        if (recentCap > 0) {
            val playedCandidates = candidateIndices.filter { tracks[it].lastPlayedAtMs > 0L }
            if (playedCandidates.isNotEmpty()) {
                val sortedPlayed = playedCandidates.sortedByDescending { tracks[it].lastPlayedAtMs }
                val takeCount = minOf(recentCap, sortedPlayed.size)
                for (k in 0 until takeCount) {
                    recentSet.add(sortedPlayed[k])
                }
            }
        }

        val freshIndices = ArrayList<Int>(candidateIndices.size - recentSet.size)
        val recentIndices = ArrayList<Int>(recentSet.size)
        for (idx in candidateIndices) {
            if (idx in recentSet) {
                recentIndices.add(idx)
            } else {
                freshIndices.add(idx)
            }
        }

        // 2 + 4. Distribute artists across each group & gently delay frequently skipped tracks.
        val orderedFresh = distributeGroup(freshIndices, tracks, artistKeys, random)
        val orderedRecent = distributeGroup(recentIndices, tracks, artistKeys, random)

        // 3. Single repair pass inside each group to eliminate adjacent same-artist / same-album pairs.
        val leadIndex = currentIndex
        repairAdjacentConflicts(orderedFresh, leadIndex, artistKeys, albumKeys)
        val recentLead = orderedFresh.lastOrNull() ?: leadIndex
        repairAdjacentConflicts(orderedRecent, recentLead, artistKeys, albumKeys)

        // Assemble final complete permutation.
        val result = IntArray(size)
        var cursor = 0
        if (currentIndex != null) {
            result[cursor++] = currentIndex
        }
        for (idx in orderedFresh) {
            result[cursor++] = idx
        }
        for (idx in orderedRecent) {
            result[cursor++] = idx
        }

        // 5. On a new cycle without a forced current track, avoid repeating the previous cycle's last track first.
        if (currentIndex == null &&
            lastPlayedInPreviousCycleId != null &&
            tracks[result[0]].id == lastPlayedInPreviousCycleId
        ) {
            val firstGroupEnd = orderedFresh.size.coerceAtLeast(1)
            var swapTarget = findCycleStartSwap(
                result = result,
                searchStart = 1,
                searchEndExclusive = firstGroupEnd,
                tracks = tracks,
                bannedId = lastPlayedInPreviousCycleId,
                artistKeys = artistKeys,
                albumKeys = albumKeys,
            )
            if (swapTarget == -1) {
                swapTarget = findCycleStartSwap(
                    result = result,
                    searchStart = 1,
                    searchEndExclusive = size,
                    tracks = tracks,
                    bannedId = lastPlayedInPreviousCycleId,
                    artistKeys = artistKeys,
                    albumKeys = albumKeys,
                )
            }
            if (swapTarget != -1) {
                val tmp = result[0]
                result[0] = result[swapTarget]
                result[swapTarget] = tmp
            }
        }

        return result
    }

    private class PositionedTrack(
        val index: Int,
        val position: Double,
        val tieBreaker: Int,
    )

    private fun distributeGroup(
        groupIndices: List<Int>,
        tracks: List<ShuffleTrack>,
        artistKeys: Array<String?>,
        random: Random,
    ): MutableList<Int> {
        if (groupIndices.size <= 1) return groupIndices.toMutableList()

        // Group known artists into buckets; unknown-artist tracks each get their own singleton bucket.
        val buckets = ArrayList<MutableList<Int>>()
        val knownBuckets = HashMap<String, MutableList<Int>>()

        for (idx in groupIndices) {
            val artistKey = artistKeys[idx]
            if (artistKey == null) {
                buckets.add(mutableListOf(idx))
            } else {
                val bucket = knownBuckets.getOrPut(artistKey) {
                    val list = mutableListOf<Int>()
                    buckets.add(list)
                    list
                }
                bucket.add(idx)
            }
        }

        val positioned = ArrayList<PositionedTrack>(groupIndices.size)
        var tieCounter = 0

        for (bucket in buckets) {
            fisherYatesShuffle(bucket, random)
            val n = bucket.size.toDouble()
            val offset = random.nextDouble() // [0.0, 1.0)
            for (i in bucket.indices) {
                val trackIndex = bucket[i]
                val jitter = random.nextDouble(-JITTER_BOUND, JITTER_BOUND)
                val basePos = (i + offset + jitter) / n
                val skips = tracks[trackIndex].skipCount.coerceAtLeast(0)
                val skipPenalty = (skips * SKIP_PENALTY_PER_SKIP).coerceAtMost(MAX_SKIP_PENALTY)
                positioned.add(
                    PositionedTrack(
                        index = trackIndex,
                        position = basePos + skipPenalty,
                        tieBreaker = tieCounter++,
                    ),
                )
            }
        }

        positioned.sortWith(
            compareBy<PositionedTrack> { it.position }
                .thenBy { it.tieBreaker },
        )

        val result = ArrayList<Int>(positioned.size)
        for (item in positioned) {
            result.add(item.index)
        }
        return result
    }

    private fun fisherYatesShuffle(list: MutableList<Int>, random: Random) {
        for (i in list.lastIndex downTo 1) {
            val j = random.nextInt(i + 1)
            val tmp = list[i]
            list[i] = list[j]
            list[j] = tmp
        }
    }

    private fun repairAdjacentConflicts(
        group: MutableList<Int>,
        leadingTrackIndex: Int?,
        artistKeys: Array<String?>,
        albumKeys: Array<String?>,
    ) {
        val n = group.size
        if (n <= 1) return

        // Handle boundary between leadingTrackIndex (current track or previous group's tail) and group[0].
        if (leadingTrackIndex != null && hasConflict(leadingTrackIndex, group[0], artistKeys, albumKeys)) {
            val swapIdx = findBestSwapIndex(
                group = group,
                targetIndex = 0,
                prevTrackIndex = leadingTrackIndex,
                leadingTrackIndex = leadingTrackIndex,
                artistKeys = artistKeys,
                albumKeys = albumKeys,
            )
            if (swapIdx != -1) {
                val tmp = group[0]
                group[0] = group[swapIdx]
                group[swapIdx] = tmp
            }
        }

        // Single forward repair pass over consecutive pairs inside the same group.
        for (i in 1 until n) {
            val prev = group[i - 1]
            val curr = group[i]
            if (hasConflict(prev, curr, artistKeys, albumKeys)) {
                val swapIdx = findBestSwapIndex(
                    group = group,
                    targetIndex = i,
                    prevTrackIndex = prev,
                    leadingTrackIndex = leadingTrackIndex,
                    artistKeys = artistKeys,
                    albumKeys = albumKeys,
                )
                if (swapIdx != -1) {
                    val tmp = group[i]
                    group[i] = group[swapIdx]
                    group[swapIdx] = tmp
                }
            }
        }
    }

    private fun findBestSwapIndex(
        group: List<Int>,
        targetIndex: Int,
        prevTrackIndex: Int,
        leadingTrackIndex: Int?,
        artistKeys: Array<String?>,
        albumKeys: Array<String?>,
    ): Int {
        val n = group.size
        val curr = group[targetIndex]
        val next = if (targetIndex + 1 < n) group[targetIndex + 1] else null
        var forwardFallbackIndex = -1
        val maxDistance = maxOf(n - 1 - targetIndex, targetIndex - 2).coerceAtLeast(0)

        // Scan outward by distance for the nearest suitable track inside the same group.
        for (dist in 1..maxDistance) {
            val forward = targetIndex + dist
            if (forward < n) {
                val candidate = group[forward]
                if (!hasConflict(prevTrackIndex, candidate, artistKeys, albumKeys)) {
                    if (forwardFallbackIndex == -1) {
                        forwardFallbackIndex = forward
                    }
                    val okAtTargetNext = (forward == targetIndex + 1) ||
                        next == null ||
                        !hasConflict(candidate, next, artistKeys, albumKeys)
                    val okAtCandidatePrev = (forward == targetIndex + 1) ||
                        !hasConflict(group[forward - 1], curr, artistKeys, albumKeys)
                    val okAtCandidateNext = (forward + 1 >= n) ||
                        !hasConflict(curr, group[forward + 1], artistKeys, albumKeys)

                    if (okAtTargetNext && okAtCandidatePrev && okAtCandidateNext) {
                        return forward
                    }
                }
            }

            // Skip targetIndex - 1 because swapping adjacent elements doesn't separate them.
            val backward = targetIndex - dist
            if (dist >= 2 && backward >= 0) {
                val candidate = group[backward]
                val okAtTargetPrev = !hasConflict(prevTrackIndex, candidate, artistKeys, albumKeys)
                val okAtTargetNext = next == null ||
                    !hasConflict(candidate, next, artistKeys, albumKeys)
                val jPrev = if (backward > 0) group[backward - 1] else leadingTrackIndex
                val okAtCandidatePrev = jPrev == null ||
                    !hasConflict(jPrev, curr, artistKeys, albumKeys)
                val okAtCandidateNext = !hasConflict(curr, group[backward + 1], artistKeys, albumKeys)

                if (okAtTargetPrev && okAtTargetNext && okAtCandidatePrev && okAtCandidateNext) {
                    return backward
                }
            }
        }

        return forwardFallbackIndex
    }

    private fun findCycleStartSwap(
        result: IntArray,
        searchStart: Int,
        searchEndExclusive: Int,
        tracks: List<ShuffleTrack>,
        bannedId: Long,
        artistKeys: Array<String?>,
        albumKeys: Array<String?>,
    ): Int {
        val afterFirst = if (result.size > 1) result[1] else null
        var fallback = -1
        for (i in searchStart until searchEndExclusive) {
            val candidate = result[i]
            if (tracks[candidate].id == bannedId) continue
            if (fallback == -1) fallback = i
            if (afterFirst == null || !hasConflict(candidate, afterFirst, artistKeys, albumKeys)) {
                return i
            }
        }
        return fallback
    }

    internal fun hasConflict(
        firstIndex: Int,
        secondIndex: Int,
        artistKeys: Array<String?>,
        albumKeys: Array<String?>,
    ): Boolean {
        val a1 = artistKeys[firstIndex]
        val a2 = artistKeys[secondIndex]
        if (a1 != null && a1 == a2) return true

        val b1 = albumKeys[firstIndex]
        val b2 = albumKeys[secondIndex]
        if (b1 != null && b1 == b2) return true

        return false
    }

    internal fun normalizeArtistKey(artist: String): String? {
        val normalized = artist.trim().lowercase(Locale.ROOT)
        return if (normalized in UNKNOWN_ARTIST_TOKENS) null else normalized
    }

    internal fun normalizeAlbumKey(album: String): String? {
        val normalized = album.trim().lowercase(Locale.ROOT)
        return if (normalized in UNKNOWN_ALBUM_TOKENS) null else normalized
    }
}
