package com.vplayer.core.player.engine

import java.util.Locale
import kotlin.math.pow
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
    val lastSkippedAtMs: Long = 0L,
    val isFavorite: Boolean = false,
)

/**
 * Explicit, centralized tuning parameters for [SmartShuffle].
 *
 * Adjust these values here rather than scattering magic numbers inside the algorithm.
 */
data class SmartShuffleConfig(
    /** Sliding-window cooldown (in tracks) avoiding repeats of the same known artist. */
    val artistCooldownWindow: Int = 4,
    /** Sliding-window cooldown (in tracks) avoiding repeats of the same known album. */
    val albumCooldownWindow: Int = 2,
    /** Minimum artist cooldown kept when gracefully scaling down for dominant-artist libraries. */
    val minArtistCooldownWindow: Int = 1,
    /** Minimum album cooldown kept when gracefully scaling down for dominant-album libraries. */
    val minAlbumCooldownWindow: Int = 1,
    /** Artist/album share threshold above which cooldown windows scale down automatically. */
    val dominantShareThreshold: Double = 0.25,
    /** Half-life for smooth recency delay based on `nowMs - lastPlayedAtMs` (3 days). */
    val recencyHalfLifeMs: Long = 3L * 24L * 60L * 60L * 1_000L,
    /** Maximum additive position delay for a track played right now (`age == 0`). */
    val maxRecencyPenalty: Double = 0.45,
    /** Half-life for early-skip penalty decay (conservative: 21 days / 3 weeks). */
    val skipDecayHalfLifeMs: Long = 21L * 24L * 60L * 60L * 1_000L,
    /** Additive position delay per effective (decayed) early skip. */
    val skipPenaltyPerSkip: Double = 0.08,
    /** Maximum additive position delay contributed by early skips. */
    val maxSkipPenalty: Double = 0.40,
    /** Gentle negative position nudge for favorite tracks so they surface slightly earlier. */
    val favoriteBoost: Double = 0.06,
    /** Small additive delay for tracks that appeared at the start of recent reshuffles. */
    val recentReshuffleTopPenalty: Double = 0.14,
    /** Number of leading tracks remembered from each reshuffle for cross-reshuffle variety. */
    val recentReshuffleTopCount: Int = 10,
    /** Random jitter bound around each artist's evenly spaced slot. */
    val jitterBound: Double = 0.20,
    /** Maximum outward scan distance in `findBestSwapIndex` for fast 5,000+ track performance. */
    val maxSwapSearchRadius: Int = 128,
    /** Hard upper bound on swap attempts per repair pass to guarantee termination. */
    val maxRepairIterations: Int = 20_000,
    /** Trailing tracks from the previous cycle checked for ID/artist/album conflict at wrap. */
    val cycleWrapLookback: Int = 2,
)

/**
 * Deterministic, pure Kotlin smart shuffle algorithm producing a complete permutation
 * of indices `0 until tracks.size` suitable for ExoPlayer's `DefaultShuffleOrder`.
 *
 * Rules:
 * 1. Distribute every known artist evenly across the full unified queue:
 *    - Fisher-Yates shuffle the artist's tracks.
 *    - Pick a random artist `offset` in `[0.0, 1.0)`.
 *    - Base position = `(i + offset + jitter) / n`, where `jitter` is in `[-jitterBound, jitterBound]`.
 *    - Unknown artists are treated as independent single-track buckets.
 * 2. Apply smooth, continuous scoring adjustments (no hard recent-track cutoff/clumping):
 *    - Smooth exponential recency delay from `lastPlayedAtMs` (`recencyHalfLifeMs`).
 *    - Decaying early-skip penalty from `skipCount` and `lastSkippedAtMs` (`skipDecayHalfLifeMs`).
 *    - Gentle negative nudge for favorites (`favoriteBoost`).
 *    - Lightweight cross-reshuffle top-position penalty (`recentReshuffleTopIds`).
 * 3. Sliding-window conflict repair:
 *    - Avoids repeating the same known artist within [SmartShuffleConfig.artistCooldownWindow] tracks
 *      and the same known album within [SmartShuffleConfig.albumCooldownWindow] tracks.
 *    - Gracefully scales windows down via pigeonhole capacity when an artist/album dominates.
 *    - Bounds search radius (`maxSwapSearchRadius`) and repair iterations (`maxRepairIterations`)
 *      so huge or degenerate libraries always terminate quickly with a valid permutation.
 * 4. The user-selected current track is pinned strictly at index `0`. On a new cycle without a
 *    forced current track, index `0` avoids repeating the previous cycle's last track IDs and
 *    avoids artist/album conflicts with the previous cycle's last `cycleWrapLookback` tracks.
 */
object SmartShuffle {

    val DEFAULT_CONFIG: SmartShuffleConfig = SmartShuffleConfig()

    const val EARLY_SKIP_THRESHOLD_MS: Long = 30_000L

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
        previousCycleTailIds: List<Long> = emptyList(),
        recentReshuffleTopIds: Set<Long> = emptySet(),
        nowMs: Long = System.currentTimeMillis(),
        config: SmartShuffleConfig = DEFAULT_CONFIG,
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

        // Resolve previous cycle's trailing track indices (oldest -> newest) for cycle-wrap avoidance.
        val effectiveTailIds = when {
            config.cycleWrapLookback <= 0 -> emptyList()
            previousCycleTailIds.isNotEmpty() -> previousCycleTailIds.takeLast(config.cycleWrapLookback)
            lastPlayedInPreviousCycleId != null -> listOf(lastPlayedInPreviousCycleId)
            else -> emptyList()
        }
        val idToIndex = if (effectiveTailIds.isNotEmpty()) {
            HashMap<Long, Int>(size).apply {
                for (i in 0 until size) {
                    putIfAbsent(tracks[i].id, i)
                }
            }
        } else {
            emptyMap()
        }
        val previousTailIndices = effectiveTailIds.mapNotNull { idToIndex[it] }
        val bannedLastTrackId = effectiveTailIds.lastOrNull() ?: lastPlayedInPreviousCycleId
        val bannedTailIdSet = if (effectiveTailIds.isNotEmpty()) effectiveTailIds.toHashSet() else emptySet()

        // 1 + 2. Unified distribution with smooth recency, decaying skips, favorites, and reshuffle memory.
        val orderedCandidates = distributeGroup(
            groupIndices = candidateIndices,
            tracks = tracks,
            artistKeys = artistKeys,
            recentReshuffleTopIds = recentReshuffleTopIds,
            nowMs = nowMs,
            config = config,
            random = random,
        )

        // Compute gracefully scaled cooldown windows based on actual artist/album concentration.
        val maxArtistCount = computeMaxKeyCount(orderedCandidates, artistKeys)
        val maxAlbumCount = computeMaxKeyCount(orderedCandidates, albumKeys)
        val effectiveArtistWindow = computeEffectiveCooldownWindow(
            maxCount = maxArtistCount,
            groupSize = orderedCandidates.size,
            configuredWindow = config.artistCooldownWindow,
            minWindow = config.minArtistCooldownWindow,
            dominantThreshold = config.dominantShareThreshold,
        )
        val effectiveAlbumWindow = computeEffectiveCooldownWindow(
            maxCount = maxAlbumCount,
            groupSize = orderedCandidates.size,
            configuredWindow = config.albumCooldownWindow,
            minWindow = config.minAlbumCooldownWindow,
            dominantThreshold = config.dominantShareThreshold,
        )

        // Leading history placed conceptually just before orderedCandidates[0]:
        // - If a current track is pinned at index 0, it sits immediately before orderedCandidates[0].
        // - Otherwise, the previous cycle's tail sits immediately before orderedCandidates[0].
        val leadingHistory = if (currentIndex != null) {
            intArrayOf(currentIndex)
        } else {
            previousTailIndices.toIntArray()
        }

        // 3. Sliding-window conflict repair with bounded search radius and iteration cap.
        repairSlidingWindowConflicts(
            group = orderedCandidates,
            leadingHistory = leadingHistory,
            artistKeys = artistKeys,
            albumKeys = albumKeys,
            artistWindow = effectiveArtistWindow,
            albumWindow = effectiveAlbumWindow,
            maxSearchRadius = config.maxSwapSearchRadius.coerceAtLeast(1),
            maxIterations = config.maxRepairIterations.coerceAtLeast(0),
        )

        // Assemble final complete permutation.
        val result = IntArray(size)
        var cursor = 0
        if (currentIndex != null) {
            result[cursor++] = currentIndex
        }
        for (idx in orderedCandidates) {
            result[cursor++] = idx
        }

        // 4. On a new cycle without a forced current track, ensure index 0 doesn't repeat the
        // previous cycle's last track ID(s) or conflict in artist/album with its last 1-2 tracks.
        if (currentIndex == null && (bannedLastTrackId != null || previousTailIndices.isNotEmpty())) {
            val firstIdx = result[0]
            val violatesBannedId = bannedLastTrackId != null && tracks[firstIdx].id == bannedLastTrackId
            val violatesRecentTailId = tracks[firstIdx].id in bannedTailIdSet
            val violatesTailMetadata = previousTailIndices.any { tailIdx ->
                hasConflict(tailIdx, firstIdx, artistKeys, albumKeys)
            }
            if (violatesBannedId || violatesRecentTailId || violatesTailMetadata) {
                val swapTarget = findCycleStartSwap(
                    result = result,
                    tracks = tracks,
                    bannedLastTrackId = bannedLastTrackId,
                    bannedTailIdSet = bannedTailIdSet,
                    previousTailIndices = previousTailIndices,
                    artistKeys = artistKeys,
                    albumKeys = albumKeys,
                    artistWindow = effectiveArtistWindow,
                    albumWindow = effectiveAlbumWindow,
                    maxSearchRadius = config.maxSwapSearchRadius.coerceAtLeast(1),
                )
                if (swapTarget != -1) {
                    val tmp = result[0]
                    result[0] = result[swapTarget]
                    result[swapTarget] = tmp
                }
            }
        }

        return result
    }

    /**
     * Computes effective decayed skip count given `nowMs` and `skipDecayHalfLifeMs`.
     * When `lastSkippedAtMs <= 0L`, keeps the raw skip count conservatively until a real timestamp is recorded.
     */
    internal fun computeEffectiveSkipCount(
        skipCount: Int,
        lastSkippedAtMs: Long,
        nowMs: Long,
        skipDecayHalfLifeMs: Long,
    ): Double {
        val safeSkips = skipCount.coerceAtLeast(0)
        if (safeSkips == 0) return 0.0
        if (lastSkippedAtMs <= 0L || skipDecayHalfLifeMs <= 0L) {
            return safeSkips.toDouble()
        }
        val ageMs = (nowMs - lastSkippedAtMs).coerceAtLeast(0L)
        val decayFactor = 0.5.pow(ageMs.toDouble() / skipDecayHalfLifeMs.toDouble())
        return safeSkips * decayFactor
    }

    /**
     * Computes smooth exponential recency penalty in `[0.0, maxRecencyPenalty]`.
     */
    internal fun computeRecencyPenalty(
        lastPlayedAtMs: Long,
        nowMs: Long,
        recencyHalfLifeMs: Long,
        maxRecencyPenalty: Double,
    ): Double {
        if (lastPlayedAtMs <= 0L || recencyHalfLifeMs <= 0L || maxRecencyPenalty <= 0.0) {
            return 0.0
        }
        val ageMs = (nowMs - lastPlayedAtMs).coerceAtLeast(0L)
        return maxRecencyPenalty * 0.5.pow(ageMs.toDouble() / recencyHalfLifeMs.toDouble())
    }

    internal fun computeEffectiveCooldownWindow(
        maxCount: Int,
        groupSize: Int,
        configuredWindow: Int,
        minWindow: Int,
        dominantThreshold: Double,
    ): Int {
        val target = configuredWindow.coerceAtLeast(0)
        if (target == 0 || groupSize <= 1 || maxCount <= 1) return target
        val othersCount = (groupSize - maxCount).coerceAtLeast(0)
        if (othersCount == 0) return 0
        val pigeonholeMax = othersCount / (maxCount - 1)
        val safeMin = minWindow.coerceAtLeast(0).coerceAtMost(target)
        if (pigeonholeMax == 0) return 0
        val cappedByCapacity = minOf(target, pigeonholeMax)
        val share = maxCount.toDouble() / groupSize.toDouble()
        val effectiveTarget = if (share >= dominantThreshold) {
            minOf(cappedByCapacity, maxOf(safeMin, target - 1))
        } else {
            cappedByCapacity
        }
        return effectiveTarget.coerceIn(safeMin, target)
    }

    private fun computeMaxKeyCount(indices: List<Int>, keys: Array<String?>): Int {
        if (indices.isEmpty()) return 0
        val counts = HashMap<String, Int>()
        var maxCount = 0
        for (idx in indices) {
            val key = keys[idx] ?: continue
            val updated = (counts[key] ?: 0) + 1
            counts[key] = updated
            if (updated > maxCount) {
                maxCount = updated
            }
        }
        return maxCount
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
        recentReshuffleTopIds: Set<Long>,
        nowMs: Long,
        config: SmartShuffleConfig,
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
                val track = tracks[trackIndex]
                val jitter = if (config.jitterBound > 0.0) {
                    random.nextDouble(-config.jitterBound, config.jitterBound)
                } else {
                    0.0
                }
                val basePos = (i + offset + jitter) / n
                val recencyPenalty = computeRecencyPenalty(
                    lastPlayedAtMs = track.lastPlayedAtMs,
                    nowMs = nowMs,
                    recencyHalfLifeMs = config.recencyHalfLifeMs,
                    maxRecencyPenalty = config.maxRecencyPenalty,
                )
                val effectiveSkips = computeEffectiveSkipCount(
                    skipCount = track.skipCount,
                    lastSkippedAtMs = track.lastSkippedAtMs,
                    nowMs = nowMs,
                    skipDecayHalfLifeMs = config.skipDecayHalfLifeMs,
                )
                val skipPenalty = (effectiveSkips * config.skipPenaltyPerSkip)
                    .coerceAtMost(config.maxSkipPenalty)
                val favoriteAdjustment = if (track.isFavorite) -config.favoriteBoost else 0.0
                val reshufflePenalty = if (track.id in recentReshuffleTopIds) {
                    config.recentReshuffleTopPenalty
                } else {
                    0.0
                }
                positioned.add(
                    PositionedTrack(
                        index = trackIndex,
                        position = basePos + recencyPenalty + skipPenalty + reshufflePenalty + favoriteAdjustment,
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

    /**
     * Sliding-window repair pass over `group`.
     *
     * At each position `i`, if `group[i]` violates the artist/album cooldown window looking back at
     * previously placed items (including `leadingHistory` before index 0), searches outward up to
     * `maxSearchRadius` for a swap that satisfies the window cleanly. If a full-window swap isn't
     * possible (e.g. heavy artist dominance), gracefully falls back to a reduced window so the
     * algorithm always terminates quickly with maximal spacing.
     */
    private fun repairSlidingWindowConflicts(
        group: MutableList<Int>,
        leadingHistory: IntArray,
        artistKeys: Array<String?>,
        albumKeys: Array<String?>,
        artistWindow: Int,
        albumWindow: Int,
        maxSearchRadius: Int,
        maxIterations: Int,
    ) {
        val n = group.size
        if (n <= 1 || (artistWindow <= 0 && albumWindow <= 0) || maxIterations <= 0) return

        var iterations = 0
        var remainingConflicts = 0
        for (i in 0 until n) {
            if (iterations >= maxIterations) break
            val curr = group[i]
            if (!hasWindowConflictBefore(
                    group = group,
                    leadingHistory = leadingHistory,
                    position = i,
                    candidateIndex = curr,
                    artistKeys = artistKeys,
                    albumKeys = albumKeys,
                    artistWindow = artistWindow,
                    albumWindow = albumWindow,
                )
            ) {
                continue
            }

            iterations++
            val swapIdx = findBestSwapIndex(
                group = group,
                leadingHistory = leadingHistory,
                targetIndex = i,
                artistKeys = artistKeys,
                albumKeys = albumKeys,
                artistWindow = artistWindow,
                albumWindow = albumWindow,
                maxSearchRadius = maxSearchRadius,
            )
            if (swapIdx != -1) {
                val tmp = group[i]
                group[i] = group[swapIdx]
                group[swapIdx] = tmp
            } else {
                remainingConflicts++
            }
        }

        // Bounded second reverse pass resolves tail deadlocks where the earlier twin had more swap room.
        if (remainingConflicts > 0 || hasAnyWindowConflict(group, leadingHistory, artistKeys, albumKeys, artistWindow, albumWindow)) {
            for (i in n - 1 downTo 0) {
                if (iterations >= maxIterations) break
                val curr = group[i]
                if (!hasWindowConflictBefore(
                        group = group,
                        leadingHistory = leadingHistory,
                        position = i,
                        candidateIndex = curr,
                        artistKeys = artistKeys,
                        albumKeys = albumKeys,
                        artistWindow = artistWindow,
                        albumWindow = albumWindow,
                    )
                ) {
                    continue
                }

                iterations++
                val swapIdx = findStrictCleanSwapIndex(
                    group = group,
                    leadingHistory = leadingHistory,
                    targetIndex = i,
                    artistKeys = artistKeys,
                    albumKeys = albumKeys,
                    artistWindow = artistWindow,
                    albumWindow = albumWindow,
                    maxSearchRadius = maxSearchRadius,
                )
                if (swapIdx != -1) {
                    val tmp = group[i]
                    group[i] = group[swapIdx]
                    group[swapIdx] = tmp
                }
            }
        }
    }

    private fun hasAnyWindowConflict(
        group: List<Int>,
        leadingHistory: IntArray,
        artistKeys: Array<String?>,
        albumKeys: Array<String?>,
        artistWindow: Int,
        albumWindow: Int,
    ): Boolean {
        for (i in group.indices) {
            if (hasWindowConflictBefore(
                    group = group,
                    leadingHistory = leadingHistory,
                    position = i,
                    candidateIndex = group[i],
                    artistKeys = artistKeys,
                    albumKeys = albumKeys,
                    artistWindow = artistWindow,
                    albumWindow = albumWindow,
                )
            ) {
                return true
            }
        }
        return false
    }

    private fun findStrictCleanSwapIndex(
        group: List<Int>,
        leadingHistory: IntArray,
        targetIndex: Int,
        artistKeys: Array<String?>,
        albumKeys: Array<String?>,
        artistWindow: Int,
        albumWindow: Int,
        maxSearchRadius: Int,
    ): Int {
        val n = group.size
        val curr = group[targetIndex]
        val maxPossibleDist = maxOf(n - 1 - targetIndex, targetIndex).coerceAtMost(maxSearchRadius.coerceAtLeast(1))
        for (dist in 1..maxPossibleDist) {
            val forward = targetIndex + dist
            if (forward < n) {
                val candidate = group[forward]
                val okTarget = !hasWindowConflictAroundAfterSwap(
                    group = group,
                    leadingHistory = leadingHistory,
                    swapPos = targetIndex,
                    replacedPos = forward,
                    incomingAtSwap = candidate,
                    incomingAtReplaced = curr,
                    artistKeys = artistKeys,
                    albumKeys = albumKeys,
                    artistWindow = artistWindow,
                    albumWindow = albumWindow,
                )
                val okSwap = okTarget && !hasWindowConflictAroundAfterSwap(
                    group = group,
                    leadingHistory = leadingHistory,
                    swapPos = forward,
                    replacedPos = targetIndex,
                    incomingAtSwap = curr,
                    incomingAtReplaced = candidate,
                    artistKeys = artistKeys,
                    albumKeys = albumKeys,
                    artistWindow = artistWindow,
                    albumWindow = albumWindow,
                )
                if (okSwap) return forward
            }

            val backward = targetIndex - dist
            if (backward >= 0) {
                val candidate = group[backward]
                val okTarget = !hasWindowConflictAroundAfterSwap(
                    group = group,
                    leadingHistory = leadingHistory,
                    swapPos = targetIndex,
                    replacedPos = backward,
                    incomingAtSwap = candidate,
                    incomingAtReplaced = curr,
                    artistKeys = artistKeys,
                    albumKeys = albumKeys,
                    artistWindow = artistWindow,
                    albumWindow = albumWindow,
                )
                val okSwap = okTarget && !hasWindowConflictAroundAfterSwap(
                    group = group,
                    leadingHistory = leadingHistory,
                    swapPos = backward,
                    replacedPos = targetIndex,
                    incomingAtSwap = curr,
                    incomingAtReplaced = candidate,
                    artistKeys = artistKeys,
                    albumKeys = albumKeys,
                    artistWindow = artistWindow,
                    albumWindow = albumWindow,
                )
                if (okSwap) return backward
            }
        }
        return -1
    }

    private fun findBestSwapIndex(
        group: List<Int>,
        leadingHistory: IntArray,
        targetIndex: Int,
        artistKeys: Array<String?>,
        albumKeys: Array<String?>,
        artistWindow: Int,
        albumWindow: Int,
        maxSearchRadius: Int,
    ): Int {
        val n = group.size
        val curr = group[targetIndex]
        val maxWindow = maxOf(artistWindow, albumWindow)
        val radius = maxSearchRadius.coerceAtLeast(1)

        // Track best fallback candidates in decreasing preference order:
        // 1. Exact full-window clean swap (both targetIndex and swapIdx satisfied) -> return immediately.
        // 2. Forward candidate clean within full window at targetIndex (may be repaired later at swapIdx).
        // 3. Forward candidate clean with degraded window (strictly better spacing than current).
        var cleanForwardFallback = -1
        var relaxedForwardFallback = -1
        var bestRelaxedScore = Int.MIN_VALUE

        val maxPossibleDist = maxOf(n - 1 - targetIndex, targetIndex).coerceAtMost(radius)
        val currentArtistDist = nearestConflictDistanceBefore(
            group = group,
            leadingHistory = leadingHistory,
            position = targetIndex,
            candidateIndex = curr,
            keys = artistKeys,
            window = artistWindow,
        )
        val currentAlbumDist = nearestConflictDistanceBefore(
            group = group,
            leadingHistory = leadingHistory,
            position = targetIndex,
            candidateIndex = curr,
            keys = albumKeys,
            window = albumWindow,
        )

        for (dist in 1..maxPossibleDist) {
            val forward = targetIndex + dist
            if (forward < n) {
                val candidate = group[forward]
                val targetClean = !hasWindowConflictBefore(
                    group = group,
                    leadingHistory = leadingHistory,
                    position = targetIndex,
                    candidateIndex = candidate,
                    artistKeys = artistKeys,
                    albumKeys = albumKeys,
                    artistWindow = artistWindow,
                    albumWindow = albumWindow,
                )
                if (targetClean) {
                    if (cleanForwardFallback == -1) {
                        cleanForwardFallback = forward
                    }
                    val okWithFutureAtTarget = !hasWindowConflictInForwardSlice(
                        group = group,
                        startExclusive = targetIndex,
                        endExclusive = (targetIndex + maxWindow + 1).coerceAtMost(n),
                        skipIndex = forward,
                        candidateIndex = candidate,
                        artistKeys = artistKeys,
                        albumKeys = albumKeys,
                        artistWindow = artistWindow,
                        albumWindow = albumWindow,
                    )
                    val okAtSwapPos = !hasWindowConflictAroundAfterSwap(
                        group = group,
                        leadingHistory = leadingHistory,
                        swapPos = forward,
                        replacedPos = targetIndex,
                        incomingAtSwap = curr,
                        incomingAtReplaced = candidate,
                        artistKeys = artistKeys,
                        albumKeys = albumKeys,
                        artistWindow = artistWindow,
                        albumWindow = albumWindow,
                    )
                    if (okWithFutureAtTarget && okAtSwapPos) {
                        return forward
                    }
                } else if (dist >= 1) {
                    val candArtistDist = nearestConflictDistanceBefore(
                        group = group,
                        leadingHistory = leadingHistory,
                        position = targetIndex,
                        candidateIndex = candidate,
                        keys = artistKeys,
                        window = artistWindow,
                    )
                    val candAlbumDist = nearestConflictDistanceBefore(
                        group = group,
                        leadingHistory = leadingHistory,
                        position = targetIndex,
                        candidateIndex = candidate,
                        keys = albumKeys,
                        window = albumWindow,
                    )
                    // Strongly prioritize artist spacing over album spacing when degrading.
                    val score = candArtistDist * 10 + candAlbumDist
                    val currScore = currentArtistDist * 10 + currentAlbumDist
                    if (score > currScore && score > bestRelaxedScore) {
                        bestRelaxedScore = score
                        relaxedForwardFallback = forward
                    }
                }
            }

            // Backward swaps only make sense outside immediate distance 1 and when both positions stay clean.
            val backward = targetIndex - dist
            if (dist >= 2 && backward >= 0) {
                val candidate = group[backward]
                val targetClean = !hasWindowConflictBefore(
                    group = group,
                    leadingHistory = leadingHistory,
                    position = targetIndex,
                    candidateIndex = candidate,
                    artistKeys = artistKeys,
                    albumKeys = albumKeys,
                    artistWindow = artistWindow,
                    albumWindow = albumWindow,
                    overrideIndex = backward,
                    overrideValue = curr,
                )
                if (!targetClean) continue
                val okAtBackward = !hasWindowConflictAroundAfterSwap(
                    group = group,
                    leadingHistory = leadingHistory,
                    swapPos = backward,
                    replacedPos = targetIndex,
                    incomingAtSwap = curr,
                    incomingAtReplaced = candidate,
                    artistKeys = artistKeys,
                    albumKeys = albumKeys,
                    artistWindow = artistWindow,
                    albumWindow = albumWindow,
                )
                if (okAtBackward) {
                    return backward
                }
            }
        }

        return if (cleanForwardFallback != -1) cleanForwardFallback else relaxedForwardFallback
    }

    private fun findCycleStartSwap(
        result: IntArray,
        tracks: List<ShuffleTrack>,
        bannedLastTrackId: Long?,
        bannedTailIdSet: Set<Long>,
        previousTailIndices: List<Int>,
        artistKeys: Array<String?>,
        albumKeys: Array<String?>,
        artistWindow: Int,
        albumWindow: Int,
        maxSearchRadius: Int,
    ): Int {
        val n = result.size
        if (n <= 1) return -1
        val scanEnd = (1 + maxSearchRadius.coerceAtLeast(1)).coerceAtMost(n)
        val firstReplaced = result[0]

        // Prefer a candidate satisfying all ID, artist/album tail, and local sliding-window checks.
        var metadataCleanFallback = -1
        var lastIdSafeFallback = -1
        for (i in 1 until scanEnd) {
            val candidate = result[i]
            val candidateId = tracks[candidate].id
            if (bannedLastTrackId != null && candidateId == bannedLastTrackId) continue
            if (lastIdSafeFallback == -1) lastIdSafeFallback = i

            val tailIdOk = candidateId !in bannedTailIdSet
            val tailMetaOk = previousTailIndices.none { tailIdx ->
                hasConflict(tailIdx, candidate, artistKeys, albumKeys)
            }
            if (tailIdOk && tailMetaOk) {
                if (metadataCleanFallback == -1) metadataCleanFallback = i
                val forwardOk = !hasWindowConflictInArrayAfterSwap(
                    result = result,
                    pos = 0,
                    incoming = candidate,
                    swappedPos = i,
                    swappedIncoming = firstReplaced,
                    artistKeys = artistKeys,
                    albumKeys = albumKeys,
                    artistWindow = artistWindow,
                    albumWindow = albumWindow,
                )
                val destOk = !hasWindowConflictInArrayAfterSwap(
                    result = result,
                    pos = i,
                    incoming = firstReplaced,
                    swappedPos = 0,
                    swappedIncoming = candidate,
                    artistKeys = artistKeys,
                    albumKeys = albumKeys,
                    artistWindow = artistWindow,
                    albumWindow = albumWindow,
                )
                if (forwardOk && destOk) {
                    return i
                }
            }
        }

        // If nothing in the bounded radius satisfied tail metadata, scan remainder only for a clean start.
        if (metadataCleanFallback == -1 && scanEnd < n) {
            for (i in scanEnd until n) {
                val candidate = result[i]
                val candidateId = tracks[candidate].id
                if (bannedLastTrackId != null && candidateId == bannedLastTrackId) continue
                if (lastIdSafeFallback == -1) lastIdSafeFallback = i
                val tailIdOk = candidateId !in bannedTailIdSet
                val tailMetaOk = previousTailIndices.none { tailIdx ->
                    hasConflict(tailIdx, candidate, artistKeys, albumKeys)
                }
                if (tailIdOk && tailMetaOk) {
                    return i
                }
            }
        }

        return if (metadataCleanFallback != -1) metadataCleanFallback else lastIdSafeFallback
    }

    private fun elementBefore(
        group: List<Int>,
        leadingHistory: IntArray,
        virtualIndex: Int,
        overrideIndex: Int = -1,
        overrideValue: Int = -1,
    ): Int? {
        if (virtualIndex >= 0) {
            return if (virtualIndex == overrideIndex) overrideValue else group[virtualIndex]
        }
        val historyIndex = leadingHistory.size + virtualIndex
        return if (historyIndex in leadingHistory.indices) leadingHistory[historyIndex] else null
    }

    private fun hasWindowConflictBefore(
        group: List<Int>,
        leadingHistory: IntArray,
        position: Int,
        candidateIndex: Int,
        artistKeys: Array<String?>,
        albumKeys: Array<String?>,
        artistWindow: Int,
        albumWindow: Int,
        overrideIndex: Int = -1,
        overrideValue: Int = -1,
    ): Boolean {
        val candArtist = artistKeys[candidateIndex]
        if (candArtist != null && artistWindow > 0) {
            for (dist in 1..artistWindow) {
                val prev = elementBefore(group, leadingHistory, position - dist, overrideIndex, overrideValue) ?: break
                if (artistKeys[prev] == candArtist) return true
            }
        }
        val candAlbum = albumKeys[candidateIndex]
        if (candAlbum != null && albumWindow > 0) {
            for (dist in 1..albumWindow) {
                val prev = elementBefore(group, leadingHistory, position - dist, overrideIndex, overrideValue) ?: break
                if (albumKeys[prev] == candAlbum) return true
            }
        }
        return false
    }

    private fun nearestConflictDistanceBefore(
        group: List<Int>,
        leadingHistory: IntArray,
        position: Int,
        candidateIndex: Int,
        keys: Array<String?>,
        window: Int,
    ): Int {
        val candKey = keys[candidateIndex]
        if (candKey == null || window <= 0) return window + 1
        for (dist in 1..window) {
            val prev = elementBefore(group, leadingHistory, position - dist) ?: break
            if (keys[prev] == candKey) return dist
        }
        return window + 1
    }

    private fun hasWindowConflictInForwardSlice(
        group: List<Int>,
        startExclusive: Int,
        endExclusive: Int,
        skipIndex: Int,
        candidateIndex: Int,
        artistKeys: Array<String?>,
        albumKeys: Array<String?>,
        artistWindow: Int,
        albumWindow: Int,
    ): Boolean {
        val candArtist = artistKeys[candidateIndex]
        val candAlbum = albumKeys[candidateIndex]
        if (candArtist == null && candAlbum == null) return false
        for (idx in (startExclusive + 1) until endExclusive) {
            if (idx == skipIndex) continue
            val dist = idx - startExclusive
            val other = group[idx]
            if (candArtist != null && dist <= artistWindow && artistKeys[other] == candArtist) return true
            if (candAlbum != null && dist <= albumWindow && albumKeys[other] == candAlbum) return true
        }
        return false
    }

    private fun hasWindowConflictAroundAfterSwap(
        group: List<Int>,
        leadingHistory: IntArray,
        swapPos: Int,
        replacedPos: Int,
        incomingAtSwap: Int,
        incomingAtReplaced: Int,
        artistKeys: Array<String?>,
        albumKeys: Array<String?>,
        artistWindow: Int,
        albumWindow: Int,
    ): Boolean {
        val candArtist = artistKeys[incomingAtSwap]
        val candAlbum = albumKeys[incomingAtSwap]
        if (candArtist == null && candAlbum == null) return false
        val n = group.size
        val maxWindow = maxOf(artistWindow, albumWindow)
        for (dist in 1..maxWindow) {
            val prev = elementBefore(
                group = group,
                leadingHistory = leadingHistory,
                virtualIndex = swapPos - dist,
                overrideIndex = replacedPos,
                overrideValue = incomingAtReplaced,
            )
            if (prev != null) {
                if (candArtist != null && dist <= artistWindow && artistKeys[prev] == candArtist) return true
                if (candAlbum != null && dist <= albumWindow && albumKeys[prev] == candAlbum) return true
            }
            val nextIdx = swapPos + dist
            if (nextIdx < n) {
                val next = if (nextIdx == replacedPos) incomingAtReplaced else group[nextIdx]
                if (candArtist != null && dist <= artistWindow && artistKeys[next] == candArtist) return true
                if (candAlbum != null && dist <= albumWindow && albumKeys[next] == candAlbum) return true
            }
        }
        return false
    }

    private fun hasWindowConflictInArrayAfterSwap(
        result: IntArray,
        pos: Int,
        incoming: Int,
        swappedPos: Int,
        swappedIncoming: Int,
        artistKeys: Array<String?>,
        albumKeys: Array<String?>,
        artistWindow: Int,
        albumWindow: Int,
    ): Boolean {
        val candArtist = artistKeys[incoming]
        val candAlbum = albumKeys[incoming]
        if (candArtist == null && candAlbum == null) return false
        val n = result.size
        val maxWindow = maxOf(artistWindow, albumWindow)
        for (dist in 1..maxWindow) {
            val prevIdx = pos - dist
            if (prevIdx >= 0) {
                val prev = if (prevIdx == swappedPos) swappedIncoming else result[prevIdx]
                if (candArtist != null && dist <= artistWindow && artistKeys[prev] == candArtist) return true
                if (candAlbum != null && dist <= albumWindow && albumKeys[prev] == candAlbum) return true
            }
            val nextIdx = pos + dist
            if (nextIdx < n) {
                val next = if (nextIdx == swappedPos) swappedIncoming else result[nextIdx]
                if (candArtist != null && dist <= artistWindow && artistKeys[next] == candArtist) return true
                if (candAlbum != null && dist <= albumWindow && albumKeys[next] == candAlbum) return true
            }
        }
        return false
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
