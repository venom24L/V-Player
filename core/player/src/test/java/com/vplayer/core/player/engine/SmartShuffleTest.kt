package com.vplayer.core.player.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class SmartShuffleTest {

    private val fixedNowMs = 1_750_000_000_000L
    private val oneDayMs = 24L * 60L * 60L * 1_000L

    private fun assertValidPermutation(order: IntArray, expectedSize: Int) {
        assertEquals("Order length must equal track count", expectedSize, order.size)
        val seen = BooleanArray(expectedSize)
        for (idx in order) {
            assertTrue("Index $idx out of bounds for size $expectedSize", idx in 0 until expectedSize)
            assertTrue("Duplicate index $idx found in shuffle order", !seen[idx])
            seen[idx] = true
        }
    }

    private fun countWindowConflicts(
        tracks: List<ShuffleTrack>,
        order: IntArray,
        artistWindow: Int,
        albumWindow: Int,
    ): Pair<Int, Int> {
        var artistConflicts = 0
        var albumConflicts = 0
        val artistKeys = Array(tracks.size) { SmartShuffle.normalizeArtistKey(tracks[it].artist) }
        val albumKeys = Array(tracks.size) { SmartShuffle.normalizeAlbumKey(tracks[it].album) }

        for (i in order.indices) {
            val curr = order[i]
            val currArtist = artistKeys[curr]
            if (currArtist != null && artistWindow > 0) {
                for (dist in 1..artistWindow) {
                    if (i - dist < 0) break
                    if (artistKeys[order[i - dist]] == currArtist) {
                        artistConflicts++
                        break
                    }
                }
            }
            val currAlbum = albumKeys[curr]
            if (currAlbum != null && albumWindow > 0) {
                for (dist in 1..albumWindow) {
                    if (i - dist < 0) break
                    if (albumKeys[order[i - dist]] == currAlbum) {
                        albumConflicts++
                        break
                    }
                }
            }
        }
        return artistConflicts to albumConflicts
    }

    @Test
    fun `empty list returns empty array`() {
        val result = SmartShuffle.computeOrder(emptyList(), nowMs = fixedNowMs, random = Random(42))
        assertEquals(0, result.size)
    }

    @Test
    fun `single track returns index zero`() {
        val tracks = listOf(ShuffleTrack(id = 1L, artist = "Artist A", album = "Album A"))
        val result = SmartShuffle.computeOrder(tracks, nowMs = fixedNowMs, random = Random(42))
        assertValidPermutation(result, 1)
        assertEquals(0, result[0])

        val withCurrent = SmartShuffle.computeOrder(
            tracks = tracks,
            currentTrackId = 1L,
            lastPlayedInPreviousCycleId = 1L,
            previousCycleTailIds = listOf(1L),
            nowMs = fixedNowMs,
            random = Random(42),
        )
        assertValidPermutation(withCurrent, 1)
        assertEquals(0, withCurrent[0])
    }

    @Test
    fun `single artist produces valid deterministic permutation when seeded`() {
        val tracks = (1..25).map { idx ->
            ShuffleTrack(id = idx.toLong(), artist = "Solo Artist", album = "Album ${(idx % 5) + 1}")
        }
        val orderA = SmartShuffle.computeOrder(tracks, nowMs = fixedNowMs, random = Random(12345L))
        val orderB = SmartShuffle.computeOrder(tracks, nowMs = fixedNowMs, random = Random(12345L))

        assertValidPermutation(orderA, tracks.size)
        assertEquals(orderA.toList(), orderB.toList())
    }

    @Test
    fun `no artist repeat within configured sliding window when mathematically possible`() {
        // 10 artists * 4 tracks = 40 tracks (10% each, max possible artist gap >> 4).
        val tracks = (0 until 40).map { i ->
            ShuffleTrack(
                id = (i + 1).toLong(),
                artist = "Artist ${i % 10}",
                album = "Album $i",
            )
        }
        val config = SmartShuffleConfig(artistCooldownWindow = 4, albumCooldownWindow = 2)

        for (seed in 1..25) {
            val order = SmartShuffle.computeOrder(
                tracks = tracks,
                nowMs = fixedNowMs,
                config = config,
                random = Random(seed.toLong()),
            )
            assertValidPermutation(order, tracks.size)
            val (artistConflicts, _) = countWindowConflicts(tracks, order, artistWindow = 4, albumWindow = 0)
            assertEquals(
                "Expected 0 artist conflicts inside window=4 for seed=$seed, got $artistConflicts",
                0,
                artistConflicts,
            )
        }
    }

    @Test
    fun `no album repeat within configured sliding window when mathematically possible`() {
        // 8 albums * 5 tracks = 40 tracks, distinct artists so only album cooldown is stressed.
        val tracks = (0 until 40).map { i ->
            ShuffleTrack(
                id = (i + 1).toLong(),
                artist = "Artist $i",
                album = "Album ${i % 8}",
            )
        }
        val config = SmartShuffleConfig(artistCooldownWindow = 4, albumCooldownWindow = 3)

        for (seed in 1..25) {
            val order = SmartShuffle.computeOrder(
                tracks = tracks,
                nowMs = fixedNowMs,
                config = config,
                random = Random(seed.toLong()),
            )
            assertValidPermutation(order, tracks.size)
            val (_, albumConflicts) = countWindowConflicts(tracks, order, artistWindow = 0, albumWindow = 3)
            assertEquals(
                "Expected 0 album conflicts inside window=3 for seed=$seed, got $albumConflicts",
                0,
                albumConflicts,
            )
        }
    }

    @Test
    fun `dominant artist edge cases terminate quickly and scale window gracefully`() {
        val shares = listOf(50, 80, 95, 100)
        for (domCount in shares) {
            val tracks = buildList {
                for (i in 1..domCount) {
                    add(ShuffleTrack(id = i.toLong(), artist = "Dominant", album = "DomAlbum ${(i % 5) + 1}"))
                }
                for (i in (domCount + 1)..100) {
                    add(ShuffleTrack(id = i.toLong(), artist = "Other ${i % 10}", album = "OtherAlbum $i"))
                }
            }

            val startNs = System.nanoTime()
            val order = SmartShuffle.computeOrder(tracks, nowMs = fixedNowMs, random = Random(2025L + domCount))
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L

            assertValidPermutation(order, tracks.size)
            assertTrue("Dominant share $domCount% took too long: ${elapsedMs}ms", elapsedMs < 1_000L)

            if (domCount == 50) {
                val (sameArtistAdjacent, _) = countWindowConflicts(tracks, order, artistWindow = 1, albumWindow = 0)
                assertTrue(
                    "Expected minimal adjacent same-artist pairs (<= 5 of 99) when dominant artist owns 50%, got $sameArtistAdjacent",
                    sameArtistAdjacent <= 5,
                )
            }
        }
    }

    @Test
    fun `5000 tracks with heavy artist dominance completes quickly under bounded search radius`() {
        val total = 5_000
        val tracks = (0 until total).map { i ->
            val artist = when {
                i < 2_200 -> "MegaArtist" // 44% dominance
                i % 20 == 0 -> "Unknown"
                else -> "Artist ${i % 35}"
            }
            val lastPlayed = if (i % 15 == 0) fixedNowMs - (i % 7) * oneDayMs else 0L
            val skips = if (i % 17 == 0) 3 else 0
            val lastSkipped = if (skips > 0) fixedNowMs - 5 * oneDayMs else 0L
            ShuffleTrack(
                id = (i + 1).toLong(),
                artist = artist,
                album = "Album ${i % 150}",
                lastPlayedAtMs = lastPlayed,
                skipCount = skips,
                lastSkippedAtMs = lastSkipped,
                isFavorite = i % 11 == 0,
            )
        }

        val startNs = System.nanoTime()
        val order = SmartShuffle.computeOrder(tracks, nowMs = fixedNowMs, random = Random(777L))
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L

        assertValidPermutation(order, total)
        assertTrue("5000-track dominant SmartShuffle took too long: ${elapsedMs}ms", elapsedMs < 2_000L)
    }

    @Test
    fun `recently played tracks are softly distributed rather than clumped at the end`() {
        val total = 120
        val recentCount = 30
        val tracks = (0 until total).map { i ->
            // Mark 30 tracks as played very recently (1 hour ago), rest never played.
            val lastPlayed = if (i < recentCount) fixedNowMs - 3_600_000L else 0L
            ShuffleTrack(
                id = (i + 1).toLong(),
                artist = "Artist $i",
                album = "Album $i",
                lastPlayedAtMs = lastPlayed,
            )
        }

        var recentPosSum = 0.0
        var freshPosSum = 0.0
        var clumpedTrials = 0
        val trials = 40

        for (seed in 1..trials) {
            val order = SmartShuffle.computeOrder(tracks, nowMs = fixedNowMs, random = Random(seed.toLong()))
            assertValidPermutation(order, total)
            var recentInFirstHalf = 0
            var recentInLastSlice = 0
            for (pos in order.indices) {
                val isRecent = tracks[order[pos]].lastPlayedAtMs > 0L
                if (isRecent) {
                    recentPosSum += pos
                    if (pos < total / 2) recentInFirstHalf++
                    if (pos >= total - recentCount) recentInLastSlice++
                } else {
                    freshPosSum += pos
                }
            }
            if (recentInLastSlice == recentCount) clumpedTrials++
            assertTrue(
                "Seed $seed should still allow some recently played tracks before the final block (inFirstHalf=$recentInFirstHalf, inLastSlice=$recentInLastSlice)",
                recentInLastSlice < recentCount,
            )
        }

        val avgRecentPos = recentPosSum / (trials * recentCount)
        val avgFreshPos = freshPosSum / (trials * (total - recentCount))
        assertEquals("No trial should hard-clump all recent tracks at the end", 0, clumpedTrials)
        assertTrue(
            "Expected recently played tracks (avg=$avgRecentPos) to drift later than fresh tracks (avg=$avgFreshPos)",
            avgRecentPos > avgFreshPos + 10.0,
        )
    }

    @Test
    fun `older playback timestamp receives smaller recency delay than brand new play`() {
        val tracks = (0 until 60).map { i ->
            val lastPlayed = when {
                i < 15 -> fixedNowMs - 60_000L // 1 minute ago
                i < 30 -> fixedNowMs - 14L * oneDayMs // 2 weeks ago
                else -> 0L
            }
            ShuffleTrack(
                id = (i + 1).toLong(),
                artist = "Artist $i",
                album = "Album $i",
                lastPlayedAtMs = lastPlayed,
            )
        }

        var veryRecentSum = 0.0
        var oldPlayedSum = 0.0
        val trials = 40
        for (seed in 1..trials) {
            val order = SmartShuffle.computeOrder(tracks, nowMs = fixedNowMs, random = Random(seed.toLong()))
            for (pos in order.indices) {
                val id = tracks[order[pos]].id
                if (id in 1..15) veryRecentSum += pos
                if (id in 16..30) oldPlayedSum += pos
            }
        }
        val avgVeryRecent = veryRecentSum / (trials * 15)
        val avgOldPlayed = oldPlayedSum / (trials * 15)
        assertTrue(
            "Very recent plays (avg=$avgVeryRecent) must sit later than 2-week-old plays (avg=$avgOldPlayed)",
            avgVeryRecent > avgOldPlayed + 5.0,
        )
    }

    @Test
    fun `cycle boundaries avoid previous cycle last track ids and artists`() {
        // Every artist has 3 tracks so a bad swap could easily repeat the ending artist.
        val tracks = (0 until 30).map { i ->
            ShuffleTrack(
                id = (i + 1).toLong(),
                artist = "Artist ${i / 3}",
                album = "Album ${i / 2}",
            )
        }

        for (seed in 1..40) {
            val previousOrder = SmartShuffle.computeOrder(tracks, nowMs = fixedNowMs, random = Random(seed.toLong()))
            val tailIds = previousOrder.takeLast(2).map { tracks[it].id }
            val tailArtists = previousOrder.takeLast(2).map { SmartShuffle.normalizeArtistKey(tracks[it].artist) }.toSet()
            val nextOrder = SmartShuffle.computeOrder(
                tracks = tracks,
                currentTrackId = null,
                lastPlayedInPreviousCycleId = tailIds.last(),
                previousCycleTailIds = tailIds,
                nowMs = fixedNowMs,
                random = Random(seed.toLong() + 10_000L),
            )
            assertValidPermutation(nextOrder, tracks.size)
            val firstTrack = tracks[nextOrder[0]]
            assertFalse(
                "Seed $seed repeated previous cycle tail ID ${firstTrack.id} (tail=$tailIds)",
                firstTrack.id in tailIds,
            )
            assertFalse(
                "Seed $seed repeated previous cycle tail artist ${firstTrack.artist} (tailArtists=$tailArtists)",
                SmartShuffle.normalizeArtistKey(firstTrack.artist) in tailArtists,
            )
        }
    }

    @Test
    fun `consecutive reshuffles produce different orders and downweight prior top tracks`() {
        val tracks = (1..50).map { i ->
            ShuffleTrack(id = i.toLong(), artist = "Artist $i", album = "Album $i")
        }

        val distinctOrders = (1..5).map {
            SmartShuffle.computeOrder(tracks, nowMs = fixedNowMs).toList()
        }.toSet()
        assertTrue("Expected reshuffles without fixed seed to vary", distinctOrders.size > 1)

        // Downweight tracks 1..10 as having just been at the top of the previous reshuffle.
        val priorTopIds = (1L..10L).toSet()
        var topPoolPosSum = 0.0
        var otherPosSum = 0.0
        val trials = 40
        for (seed in 1..trials) {
            val order = SmartShuffle.computeOrder(
                tracks = tracks,
                recentReshuffleTopIds = priorTopIds,
                nowMs = fixedNowMs,
                random = Random(seed.toLong()),
            )
            for (pos in order.indices) {
                if (tracks[order[pos]].id in priorTopIds) {
                    topPoolPosSum += pos
                } else {
                    otherPosSum += pos
                }
            }
        }
        val avgPriorTop = topPoolPosSum / (trials * 10)
        val avgOther = otherPosSum / (trials * 40)
        assertTrue(
            "Expected recently top-placed tracks (avg=$avgPriorTop) to be downweighted vs others (avg=$avgOther)",
            avgPriorTop > avgOther + 2.0,
        )
    }

    @Test
    fun `skip penalty decays conservatively over weeks and recent skips delay tracks`() {
        val config = SmartShuffleConfig()
        val rawSkips = 4
        val freshEffective = SmartShuffle.computeEffectiveSkipCount(
            skipCount = rawSkips,
            lastSkippedAtMs = fixedNowMs - oneDayMs,
            nowMs = fixedNowMs,
            skipDecayHalfLifeMs = config.skipDecayHalfLifeMs,
        )
        val halfLifeEffective = SmartShuffle.computeEffectiveSkipCount(
            skipCount = rawSkips,
            lastSkippedAtMs = fixedNowMs - config.skipDecayHalfLifeMs,
            nowMs = fixedNowMs,
            skipDecayHalfLifeMs = config.skipDecayHalfLifeMs,
        )
        val legacyEffective = SmartShuffle.computeEffectiveSkipCount(
            skipCount = rawSkips,
            lastSkippedAtMs = 0L,
            nowMs = fixedNowMs,
            skipDecayHalfLifeMs = config.skipDecayHalfLifeMs,
        )
        assertTrue("Expected fresh skip to keep nearly full weight, got $freshEffective", freshEffective > 3.8)
        assertEquals("Expected 1 half-life to cut effective skips in half", 2.0, halfLifeEffective, 0.05)
        assertEquals("Expected legacy timestamp=0 to stay conservative", 4.0, legacyEffective, 0.001)

        val tracks = (0 until 45).map { i ->
            when {
                i < 15 -> ShuffleTrack(
                    id = (i + 1).toLong(),
                    artist = "Artist $i",
                    album = "Album $i",
                    skipCount = 5,
                    lastSkippedAtMs = fixedNowMs - 60_000L, // just skipped
                )
                i < 30 -> ShuffleTrack(
                    id = (i + 1).toLong(),
                    artist = "Artist $i",
                    album = "Album $i",
                    skipCount = 5,
                    lastSkippedAtMs = fixedNowMs - 90L * oneDayMs, // ~4+ half-lives ago
                )
                else -> ShuffleTrack(
                    id = (i + 1).toLong(),
                    artist = "Artist $i",
                    album = "Album $i",
                )
            }
        }
        var recentSkipSum = 0.0
        var oldSkipSum = 0.0
        var normalSum = 0.0
        val trials = 50
        for (seed in 1..trials) {
            val order = SmartShuffle.computeOrder(tracks, nowMs = fixedNowMs, config = config, random = Random(seed.toLong()))
            for (pos in order.indices) {
                val id = tracks[order[pos]].id
                when (id) {
                    in 1..15 -> recentSkipSum += pos
                    in 16..30 -> oldSkipSum += pos
                    else -> normalSum += pos
                }
            }
        }
        val avgRecentSkip = recentSkipSum / (trials * 15)
        val avgOldSkip = oldSkipSum / (trials * 15)
        val avgNormal = normalSum / (trials * 15)
        assertTrue(
            "Recent skips (avg=$avgRecentSkip) must appear later than unskipped tracks (avg=$avgNormal)",
            avgRecentSkip > avgNormal + 5.0,
        )
        assertTrue(
            "Recent skips (avg=$avgRecentSkip) must appear later than 90-day-old skips (avg=$avgOldSkip)",
            avgRecentSkip > avgOldSkip + 5.0,
        )
    }

    @Test
    fun `favorites receive a gentle boost without clustering or breaking cooldowns`() {
        val tracks = (0 until 50).map { i ->
            ShuffleTrack(
                id = (i + 1).toLong(),
                artist = "Artist ${i % 10}",
                album = "Album ${i % 15}",
                isFavorite = i < 10,
            )
        }
        var favSum = 0.0
        var regularSum = 0.0
        val trials = 50
        for (seed in 1..trials) {
            val order = SmartShuffle.computeOrder(tracks, nowMs = fixedNowMs, random = Random(seed.toLong()))
            assertValidPermutation(order, tracks.size)
            val (artistConflicts, _) = countWindowConflicts(tracks, order, artistWindow = 4, albumWindow = 0)
            assertEquals("Favorites must not break artist cooldown window", 0, artistConflicts)
            for (pos in order.indices) {
                if (tracks[order[pos]].isFavorite) {
                    favSum += pos
                } else {
                    regularSum += pos
                }
            }
        }
        val avgFav = favSum / (trials * 10)
        val avgRegular = regularSum / (trials * 40)
        assertTrue(
            "Favorites (avg=$avgFav) should appear gently earlier than non-favorites (avg=$avgRegular)",
            avgFav < avgRegular,
        )
        assertTrue(
            "Favorites boost should stay gentle, not clump at start (avg=$avgFav)",
            avgFav > 10.0,
        )
    }

    @Test
    fun `unknown artists are treated independently without blocking or crashing`() {
        val unknownLabels = listOf("", "  ", "Unknown", "<unknown>", "unknown artist", "غير معروف", "فنان غير معروف")
        val tracks = (0 until 35).map { i ->
            ShuffleTrack(
                id = (i + 1).toLong(),
                artist = unknownLabels[i % unknownLabels.size],
                album = "Unique Album $i",
            )
        }

        val order = SmartShuffle.computeOrder(tracks, nowMs = fixedNowMs, random = Random(31415L))
        assertValidPermutation(order, tracks.size)
        val (artistConflicts, albumConflicts) = countWindowConflicts(tracks, order, artistWindow = 4, albumWindow = 2)
        assertEquals(0, artistConflicts)
        assertEquals(0, albumConflicts)
    }

    @Test
    fun `current track is pinned at index zero even when recently played and skipped`() {
        val tracks = (1..30).map { i ->
            ShuffleTrack(
                id = i.toLong(),
                artist = "Artist ${i % 6}",
                album = "Album ${i % 8}",
                lastPlayedAtMs = if (i == 18) fixedNowMs else 0L,
                skipCount = if (i == 18) 10 else 0,
                lastSkippedAtMs = if (i == 18) fixedNowMs else 0L,
            )
        }

        val order = SmartShuffle.computeOrder(
            tracks = tracks,
            currentTrackId = 18L,
            nowMs = fixedNowMs,
            random = Random(555L),
        )
        assertValidPermutation(order, tracks.size)
        assertEquals(18L, tracks[order[0]].id)
    }

    @Test
    fun `repair pass eliminates avoidable artist and album window conflicts`() {
        val tracks = listOf(
            ShuffleTrack(id = 1, artist = "Alpha", album = "SameAlbum"),
            ShuffleTrack(id = 2, artist = "Beta", album = "SameAlbum"),
            ShuffleTrack(id = 3, artist = "Gamma", album = "GammaAlbum"),
            ShuffleTrack(id = 4, artist = "Delta", album = "DeltaAlbum"),
            ShuffleTrack(id = 5, artist = "Alpha", album = "Alpha2"),
            ShuffleTrack(id = 6, artist = "Epsilon", album = "EpsAlbum"),
            ShuffleTrack(id = 7, artist = "Beta", album = "Beta2"),
            ShuffleTrack(id = 8, artist = "Zeta", album = "ZetaAlbum"),
            ShuffleTrack(id = 9, artist = "Eta", album = "EtaAlbum"),
            ShuffleTrack(id = 10, artist = "Theta", album = "ThetaAlbum"),
        )
        val config = SmartShuffleConfig(artistCooldownWindow = 4, albumCooldownWindow = 2)

        for (seed in 1..30) {
            val order = SmartShuffle.computeOrder(
                tracks = tracks,
                nowMs = fixedNowMs,
                config = config,
                random = Random(seed.toLong()),
            )
            assertValidPermutation(order, tracks.size)
            val (artistConflicts, albumConflicts) = countWindowConflicts(tracks, order, artistWindow = 4, albumWindow = 2)
            assertEquals("Avoidable artist window conflict for seed $seed", 0, artistConflicts)
            assertEquals("Avoidable album window conflict for seed $seed", 0, albumConflicts)
        }
    }
}
