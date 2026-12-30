package com.vplayer.core.player.engine

import androidx.media3.common.MediaItem
import com.vplayer.core.data.logging.AppErrorLog
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.data.model.TrackShuffleStats
import java.security.SecureRandom
import kotlin.math.min
import kotlin.random.Random
import kotlin.random.asKotlinRandom

/**
 * Tuning parameters for the single-source-of-truth weighted random shuffle.
 */
data class WeightedShuffleConfig(
    /** Tracks strictly longer than this duration are excluded from shuffle unless opted in. */
    val longTrackThresholdMs: Long = LONG_TRACK_THRESHOLD_MS,
    /** Number of most recently played tracks that receive a smooth delay penalty. */
    val recentPlayedLimit: Int = RECENT_PLAYED_LIMIT,
    /** Gentle multiplier boosting favorite tracks. */
    val favoriteBoost: Double = 1.35,
    /** Gentle multiplier for tracks never played before (when not in last-50). */
    val neverPlayedBoost: Double = 1.20,
    /** Maximum gentle multiplier for tracks unheard for [unheardFullBoostAgeMs] or longer. */
    val unheardMaxBoost: Double = 1.35,
    /** Minimum silence duration before the unheard boost begins ramping up. */
    val unheardMinAgeMs: Long = 3L * 24L * 60L * 60L * 1_000L,
    /** Silence duration at which the unheard boost reaches [unheardMaxBoost]. */
    val unheardFullBoostAgeMs: Long = 30L * 24L * 60L * 60L * 1_000L,
    /** Weight multiplier applied to the single most recently played track (rank 0). */
    val recentMostRecentMultiplier: Double = 0.14,
    /** Weight multiplier applied to the oldest track inside the recent-[recentPlayedLimit] window. */
    val recentOldestMultiplier: Double = 0.55,
    /** Controls how steeply early skips lower a track's draw weight: `1 / (1 + k * skips)`. */
    val skipPenaltyPerSkip: Double = 0.45,
    /** Floor multiplier so heavily skipped tracks are delayed rather than permanently blocked. */
    val minSkipMultiplier: Double = 0.15,
    val minWeight: Double = 0.08,
    val maxWeight: Double = 2.50,
) {
    companion object {
        const val LONG_TRACK_THRESHOLD_MS: Long = 15L * 60L * 1_000L
        const val RECENT_PLAYED_LIMIT: Int = 50
    }
}

/**
 * Pure descriptor for weighted shuffle ordering (zero Android dependencies).
 */
data class WeightedShuffleCandidate(
    val id: Long,
    val artist: String,
    val durationMs: Long = 0L,
    val lastPlayedAtMs: Long = 0L,
    val skipCount: Int = 0,
    val isFavorite: Boolean = false,
)

/**
 * Single source of truth for shuffle ordering.
 *
 * Uses weighted random sampling without replacement with:
 * - A brand-new unseeded [Random] (backed by [SecureRandom]) on every call.
 * - Delay for the last 50 played tracks and frequently skipped tracks.
 * - Gentle boost for favorites and tracks unheard for a long time.
 * - No two consecutive tracks by the same known artist whenever possible.
 * - Exclusion of tracks longer than 15 minutes unless [includeLongTracks] is enabled.
 */
object UniformShuffle {

    const val LOG_TAG: String = "Shuffle"
    const val DEFAULT_LOG_TOP_COUNT: Int = 10
    const val LONG_TRACK_THRESHOLD_MS: Long = WeightedShuffleConfig.LONG_TRACK_THRESHOLD_MS
    const val RECENT_PLAYED_LIMIT: Int = WeightedShuffleConfig.RECENT_PLAYED_LIMIT

    private val UNKNOWN_ARTIST_TOKENS = setOf(
        "",
        "<unknown>",
        "unknown",
        "unknown artist",
        "غير معروف",
        "فنان غير معروف",
    )

    /**
     * Returns a brand-new unseeded [Random] instance (backed by [SecureRandom]).
     */
    fun freshUnseededRandom(): Random = SecureRandom().asKotlinRandom()

    /**
     * Normalizes artist names so unknown/blank labels never falsely block unrelated tracks.
     */
    fun normalizeArtistKey(artist: String): String {
        val cleaned = artist.trim().lowercase()
        return if (cleaned in UNKNOWN_ARTIST_TOKENS) "" else cleaned
    }

    /**
     * Returns `true` when [durationMs] exceeds the 15-minute shuffle exclusion threshold.
     */
    fun isLongTrack(
        durationMs: Long,
        thresholdMs: Long = LONG_TRACK_THRESHOLD_MS,
    ): Boolean = durationMs > thresholdMs

    /**
     * Maps the up to [limit] most recently played track IDs to rank `0` (most recent) .. `limit - 1`.
     */
    fun buildRecentRankMap(
        candidates: List<WeightedShuffleCandidate>,
        limit: Int = RECENT_PLAYED_LIMIT,
    ): Map<Long, Int> {
        if (limit <= 0 || candidates.isEmpty()) return emptyMap()
        val recent = candidates
            .asSequence()
            .filter { it.lastPlayedAtMs > 0L }
            .sortedWith(compareByDescending<WeightedShuffleCandidate> { it.lastPlayedAtMs }.thenBy { it.id })
            .take(limit)
            .toList()
        if (recent.isEmpty()) return emptyMap()
        val ranks = HashMap<Long, Int>(recent.size)
        for ((rank, item) in recent.withIndex()) {
            ranks[item.id] = rank
        }
        return ranks
    }

    /**
     * Computes a bounded positive sampling weight for [candidate].
     */
    fun computeWeight(
        candidate: WeightedShuffleCandidate,
        recentRank: Int?,
        nowMs: Long,
        config: WeightedShuffleConfig = WeightedShuffleConfig(),
    ): Double {
        var weight = 1.0

        if (recentRank != null && recentRank in 0 until config.recentPlayedLimit) {
            val fraction = if (config.recentPlayedLimit <= 1) {
                0.0
            } else {
                recentRank.toDouble() / (config.recentPlayedLimit - 1).toDouble()
            }
            val recentFactor = config.recentMostRecentMultiplier +
                (config.recentOldestMultiplier - config.recentMostRecentMultiplier) * fraction
            weight *= recentFactor
        } else if (candidate.lastPlayedAtMs <= 0L) {
            weight *= config.neverPlayedBoost
        } else {
            val ageMs = (nowMs - candidate.lastPlayedAtMs).coerceAtLeast(0L)
            if (ageMs >= config.unheardMinAgeMs && config.unheardFullBoostAgeMs > config.unheardMinAgeMs) {
                val progress = (ageMs - config.unheardMinAgeMs).toDouble() /
                    (config.unheardFullBoostAgeMs - config.unheardMinAgeMs).toDouble()
                val clampedProgress = min(1.0, progress.coerceAtLeast(0.0))
                val unheardFactor = 1.0 + (config.unheardMaxBoost - 1.0) * clampedProgress
                weight *= unheardFactor
            }
        }

        if (candidate.skipCount > 0) {
            val skipFactor = (1.0 / (1.0 + config.skipPenaltyPerSkip * candidate.skipCount))
                .coerceAtLeast(config.minSkipMultiplier)
            weight *= skipFactor
        }

        if (candidate.isFavorite) {
            weight *= config.favoriteBoost
        }

        return weight.coerceIn(config.minWeight, config.maxWeight)
    }

    /**
     * Core weighted random permutation without replacement and with consecutive-artist avoidance.
     * Returns indices into [candidates] (length == `candidates.size`).
     */
    fun weightedShuffleIndices(
        candidates: List<WeightedShuffleCandidate>,
        avoidLeadingArtist: String? = null,
        recentPlayedIdsOverride: List<Long>? = null,
        nowMs: Long = System.currentTimeMillis(),
        random: Random = freshUnseededRandom(),
        config: WeightedShuffleConfig = WeightedShuffleConfig(),
    ): IntArray {
        val n = candidates.size
        if (n == 0) return IntArray(0)
        if (n == 1) return intArrayOf(0)

        val recentRanks = if (recentPlayedIdsOverride != null) {
            val map = HashMap<Long, Int>(min(recentPlayedIdsOverride.size, config.recentPlayedLimit))
            for (i in 0 until min(recentPlayedIdsOverride.size, config.recentPlayedLimit)) {
                map.putIfAbsent(recentPlayedIdsOverride[i], i)
            }
            map
        } else {
            buildRecentRankMap(candidates, config.recentPlayedLimit)
        }

        val weights = DoubleArray(n) { i ->
            val candidate = candidates[i]
            computeWeight(
                candidate = candidate,
                recentRank = recentRanks[candidate.id],
                nowMs = nowMs,
                config = config,
            )
        }
        val artistKeys = Array(n) { i -> normalizeArtistKey(candidates[i].artist) }
        val remaining = IntArray(n) { it }
        var remainingCount = n
        val result = IntArray(n)
        var prevArtist = avoidLeadingArtist?.let(::normalizeArtistKey).orEmpty()

        for (outPos in 0 until n) {
            // Sum weights for candidates whose artist differs from prevArtist.
            var eligibleWeightSum = 0.0
            var eligibleCount = 0
            if (prevArtist.isNotEmpty()) {
                for (r in 0 until remainingCount) {
                    val idx = remaining[r]
                    val a = artistKeys[idx]
                    if (a.isEmpty() || a != prevArtist) {
                        eligibleWeightSum += weights[idx]
                        eligibleCount++
                    }
                }
            }

            val enforceArtistSeparation = prevArtist.isNotEmpty() && eligibleCount > 0
            val totalWeight = if (enforceArtistSeparation) {
                eligibleWeightSum
            } else {
                var sum = 0.0
                for (r in 0 until remainingCount) {
                    sum += weights[remaining[r]]
                }
                sum
            }

            var chosenRemainingPos = -1
            if (totalWeight > 0.0) {
                var threshold = random.nextDouble() * totalWeight
                for (r in 0 until remainingCount) {
                    val idx = remaining[r]
                    if (enforceArtistSeparation) {
                        val a = artistKeys[idx]
                        if (a.isNotEmpty() && a == prevArtist) continue
                    }
                    chosenRemainingPos = r
                    threshold -= weights[idx]
                    if (threshold <= 0.0) {
                        break
                    }
                }
            }
            if (chosenRemainingPos < 0) {
                chosenRemainingPos = 0
            }

            val pickedIdx = remaining[chosenRemainingPos]
            result[outPos] = pickedIdx
            prevArtist = artistKeys[pickedIdx]

            // Remove picked index in O(1) by swapping with the tail of remaining[].
            remainingCount--
            remaining[chosenRemainingPos] = remaining[remainingCount]
        }

        val leadingKey = avoidLeadingArtist?.let(::normalizeArtistKey).orEmpty()
        repairConsecutiveArtists(result, artistKeys, leadingKey)
        return result
    }

    /**
     * Minimal-displacement repair pass eliminating avoidable consecutive same-artist pairs
     * (for example, when many delayed recent/skipped tracks share one artist at the tail).
     * Moves an offending item to the nearest slot where neither removal nor insertion creates
     * a new same-artist adjacency, preserving the weighted ordering as closely as possible.
     */
    private fun repairConsecutiveArtists(
        order: IntArray,
        artistKeys: Array<String>,
        leadingArtistKey: String,
    ) {
        val n = order.size
        if (n <= 1) return

        fun isConflict(a: String, b: String): Boolean = a.isNotEmpty() && b.isNotEmpty() && a == b

        repeat(2) {
            var fixedAny = false
            var moved = true
            var guard = 0
            while (moved && guard < n * 2) {
                moved = false
                guard++
                for (pos in 0 until n) {
                    val curArtist = artistKeys[order[pos]]
                    if (curArtist.isEmpty()) continue
                    val prevArtist = if (pos == 0) leadingArtistKey else artistKeys[order[pos - 1]]
                    if (!isConflict(prevArtist, curArtist)) continue

                    // Check if removing item at pos creates a conflict between its neighbors.
                    val nextArtist = if (pos + 1 < n) artistKeys[order[pos + 1]] else ""
                    if (isConflict(prevArtist, nextArtist)) continue

                    val item = order[pos]
                    var bestInsertPos = -1
                    // Search outward from pos to keep displacement as small as possible.
                    for (dist in 1 until n) {
                        val backCandidate = pos - 1 - dist
                        if (backCandidate >= 0) {
                            val left = if (backCandidate == 0) leadingArtistKey else artistKeys[order[backCandidate - 1]]
                            val right = artistKeys[order[backCandidate]]
                            if (!isConflict(left, curArtist) && !isConflict(curArtist, right)) {
                                bestInsertPos = backCandidate
                                break
                            }
                        }
                        val fwdCandidate = pos + 1 + dist
                        if (fwdCandidate <= n) {
                            val left = artistKeys[order[fwdCandidate - 1]]
                            val right = if (fwdCandidate < n) artistKeys[order[fwdCandidate]] else ""
                            if (!isConflict(left, curArtist) && !isConflict(curArtist, right)) {
                                bestInsertPos = fwdCandidate
                                break
                            }
                        }
                    }

                    if (bestInsertPos >= 0) {
                        if (bestInsertPos < pos) {
                            System.arraycopy(order, bestInsertPos, order, bestInsertPos + 1, pos - bestInsertPos)
                            order[bestInsertPos] = item
                        } else {
                            val target = bestInsertPos - 1
                            System.arraycopy(order, pos + 1, order, pos, target - pos)
                            order[target] = item
                        }
                        moved = true
                        fixedAny = true
                        break
                    }
                }
            }
            if (!fixedAny) return
        }
    }

    /**
     * Weighted random shuffle for [MediaTrack] lists with optional >15-minute filtering and
     * consecutive-artist separation.
     */
    fun weightedShuffleTracks(
        tracks: List<MediaTrack>,
        includeLongTracks: Boolean = false,
        excludedTrackIds: Set<Long> = emptySet(),
        avoidLeadingArtist: String? = null,
        fallbackToAllIfEmpty: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
        random: Random = freshUnseededRandom(),
        config: WeightedShuffleConfig = WeightedShuffleConfig(),
    ): List<MediaTrack> {
        if (tracks.isEmpty()) return emptyList()
        val eligibleAfterCustom = if (excludedTrackIds.isEmpty()) {
            tracks
        } else {
            tracks.filter { it.id !in excludedTrackIds }
        }
        if (eligibleAfterCustom.isEmpty()) return emptyList()
        val filtered = if (includeLongTracks) {
            eligibleAfterCustom
        } else {
            val shortEnough = eligibleAfterCustom.filter { !isLongTrack(it.durationMs, config.longTrackThresholdMs) }
            if (shortEnough.isEmpty() && fallbackToAllIfEmpty) eligibleAfterCustom else shortEnough
        }
        if (filtered.size <= 1) return ArrayList(filtered)

        val candidates = filtered.map { track ->
            WeightedShuffleCandidate(
                id = track.id,
                artist = track.artist,
                durationMs = track.durationMs,
                lastPlayedAtMs = track.lastPlayedAtMs,
                skipCount = track.skipCount,
                isFavorite = track.isFavorite,
            )
        }
        val order = weightedShuffleIndices(
            candidates = candidates,
            avoidLeadingArtist = avoidLeadingArtist,
            nowMs = nowMs,
            random = random,
            config = config,
        )
        return List(order.size) { pos -> filtered[order[pos]] }
    }

    /**
     * Weighted random shuffle for [MediaItem] lists on the service side, enriched with Room stats.
     */
    fun weightedShuffleMediaItems(
        items: List<MediaItem>,
        statsById: Map<Long, TrackShuffleStats> = emptyMap(),
        durationsById: Map<Long, Long> = emptyMap(),
        includeLongTracks: Boolean = false,
        excludedTrackIds: Set<Long> = emptySet(),
        avoidLeadingArtist: String? = null,
        fallbackToAllIfEmpty: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
        random: Random = freshUnseededRandom(),
        config: WeightedShuffleConfig = WeightedShuffleConfig(),
    ): List<MediaItem> {
        if (items.isEmpty()) return emptyList()
        val eligibleAfterCustom = if (excludedTrackIds.isEmpty()) {
            items
        } else {
            items.filter { item ->
                val id = item.mediaId.toLongOrNull()
                id == null || id !in excludedTrackIds
            }
        }
        if (eligibleAfterCustom.isEmpty()) return emptyList()
        val filtered = if (includeLongTracks) {
            eligibleAfterCustom
        } else {
            val shortEnough = eligibleAfterCustom.filter { item ->
                val id = item.mediaId.toLongOrNull()
                val durationMs = (if (id != null) durationsById[id] else null) ?: 0L
                !isLongTrack(durationMs, config.longTrackThresholdMs)
            }
            if (shortEnough.isEmpty() && fallbackToAllIfEmpty) eligibleAfterCustom else shortEnough
        }
        if (filtered.size <= 1) return ArrayList(filtered)

        val candidates = filtered.mapIndexed { idx, item ->
            val id = item.mediaId.toLongOrNull() ?: (-1L - idx)
            val stats = statsById[id]
            WeightedShuffleCandidate(
                id = id,
                artist = item.mediaMetadata.artist?.toString().orEmpty(),
                durationMs = durationsById[id] ?: 0L,
                lastPlayedAtMs = stats?.lastPlayedAtMs ?: 0L,
                skipCount = stats?.skipCount ?: 0,
                isFavorite = stats?.isFavorite ?: false,
            )
        }
        val order = weightedShuffleIndices(
            candidates = candidates,
            avoidLeadingArtist = avoidLeadingArtist,
            nowMs = nowMs,
            random = random,
            config = config,
        )
        return List(order.size) { pos -> filtered[order[pos]] }
    }

    /**
     * Kept for pure unbiased Fisher-Yates callers/utilities.
     */
    fun <T> shuffleFisherYates(
        items: List<T>,
        random: Random = freshUnseededRandom(),
    ): List<T> {
        if (items.size <= 1) return ArrayList(items)
        val result = ArrayList(items)
        for (i in result.lastIndex downTo 1) {
            val j = random.nextInt(i + 1)
            if (i != j) {
                val tmp = result[i]
                result[i] = result[j]
                result[j] = tmp
            }
        }
        return result
    }

    /**
     * Formats the first [limit] tracks as `pos:id:title` entries for diagnostics.
     */
    fun formatTopTracks(
        tracks: List<MediaTrack>,
        limit: Int = DEFAULT_LOG_TOP_COUNT,
    ): String {
        val end = limit.coerceIn(0, tracks.size)
        if (end == 0) return ""
        return buildString {
            for (i in 0 until end) {
                if (i > 0) append(" | ")
                val track = tracks[i]
                append(i + 1)
                append(':')
                append(track.id)
                append(':')
                append(track.title)
            }
        }
    }

    /**
     * Formats the first [limit] [MediaItem]s as `pos:id:title` entries for diagnostics.
     */
    fun formatTopMediaItems(
        items: List<MediaItem>,
        limit: Int = DEFAULT_LOG_TOP_COUNT,
    ): String {
        val end = limit.coerceIn(0, items.size)
        if (end == 0) return ""
        return buildString {
            for (i in 0 until end) {
                if (i > 0) append(" | ")
                val item = items[i]
                append(i + 1)
                append(':')
                append(item.mediaId)
                append(':')
                append(item.mediaMetadata.title?.toString().orEmpty())
            }
        }
    }

    /**
     * Records the first [limit] tracks after a shuffle press into [AppErrorLog].
     */
    fun logShuffleResult(
        action: String,
        tracks: List<MediaTrack>,
        limit: Int = DEFAULT_LOG_TOP_COUNT,
    ) {
        val top = formatTopTracks(tracks, limit)
        AppErrorLog.info(
            tag = LOG_TAG,
            message = "action=$action total=${tracks.size} top${limit.coerceAtMost(tracks.size)}=[$top]",
        )
    }

    /**
     * Records the first [limit] media items after a shuffle press into [AppErrorLog].
     */
    fun logMediaItemShuffleResult(
        action: String,
        items: List<MediaItem>,
        limit: Int = DEFAULT_LOG_TOP_COUNT,
    ) {
        val top = formatTopMediaItems(items, limit)
        AppErrorLog.info(
            tag = LOG_TAG,
            message = "action=$action total=${items.size} top${limit.coerceAtMost(items.size)}=[$top]",
        )
    }
}
