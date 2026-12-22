package com.vplayer.core.player.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class SmartShuffleTest {

    private fun assertValidPermutation(order: IntArray, expectedSize: Int) {
        assertEquals("Order length must equal track count", expectedSize, order.size)
        val seen = BooleanArray(expectedSize)
        for (idx in order) {
            assertTrue("Index $idx out of bounds for size $expectedSize", idx in 0 until expectedSize)
            assertTrue("Duplicate index $idx found in shuffle order", !seen[idx])
            seen[idx] = true
        }
    }

    private fun countAdjacentConflicts(tracks: List<ShuffleTrack>, order: IntArray): Int {
        var conflicts = 0
        for (i in 1 until order.size) {
            val prev = tracks[order[i - 1]]
            val curr = tracks[order[i]]
            val prevArtist = SmartShuffle.normalizeArtistKey(prev.artist)
            val currArtist = SmartShuffle.normalizeArtistKey(curr.artist)
            val prevAlbum = SmartShuffle.normalizeAlbumKey(prev.album)
            val currAlbum = SmartShuffle.normalizeAlbumKey(curr.album)
            if ((prevArtist != null && prevArtist == currArtist) ||
                (prevAlbum != null && prevAlbum == currAlbum)
            ) {
                conflicts++
            }
        }
        return conflicts
    }

    @Test
    fun `empty list returns empty array`() {
        val result = SmartShuffle.computeOrder(emptyList(), random = Random(42))
        assertEquals(0, result.size)
    }

    @Test
    fun `single track returns index zero`() {
        val tracks = listOf(ShuffleTrack(id = 1L, artist = "Artist A", album = "Album A"))
        val result = SmartShuffle.computeOrder(tracks, random = Random(42))
        assertValidPermutation(result, 1)
        assertEquals(0, result[0])

        val withCurrent = SmartShuffle.computeOrder(
            tracks = tracks,
            currentTrackId = 1L,
            lastPlayedInPreviousCycleId = 1L,
            random = Random(42),
        )
        assertValidPermutation(withCurrent, 1)
        assertEquals(0, withCurrent[0])
    }

    @Test
    fun `single artist produces valid deterministic permutation`() {
        val tracks = (1..25).map { idx ->
            ShuffleTrack(id = idx.toLong(), artist = "Solo Artist", album = "Album ${(idx % 5) + 1}")
        }
        val orderA = SmartShuffle.computeOrder(tracks, random = Random(12345L))
        val orderB = SmartShuffle.computeOrder(tracks, random = Random(12345L))

        assertValidPermutation(orderA, tracks.size)
        assertEquals(orderA.toList(), orderB.toList())
    }

    @Test
    fun `artist owning half of playlist has valid permutation and minimal adjacency`() {
        val tracks = buildList {
            for (i in 1..50) {
                add(ShuffleTrack(id = i.toLong(), artist = "Dominant", album = "DomAlbum ${(i % 5) + 1}"))
            }
            for (i in 51..100) {
                add(ShuffleTrack(id = i.toLong(), artist = "Other ${i % 10}", album = "OtherAlbum $i"))
            }
        }

        val order = SmartShuffle.computeOrder(tracks, random = Random(2025L))
        assertValidPermutation(order, tracks.size)

        val sameArtistAdjacent = (1 until order.size).count { i ->
            tracks[order[i - 1]].artist == tracks[order[i]].artist
        }
        assertTrue(
            "Expected minimal adjacent same-artist pairs (<= 5 of 99) when dominant artist owns 50%, got $sameArtistAdjacent",
            sameArtistAdjacent <= 5,
        )
    }

    @Test
    fun `5000 tracks produces complete permutation quickly and keeps fresh before recent`() {
        val total = 5_000
        val tracks = (0 until total).map { i ->
            // Mark the last 120 tracks with increasing timestamps; top 50 must be placed last.
            val lastPlayed = if (i >= total - 120) 1_000L + i else 0L
            val skips = if (i % 17 == 0) 3 else 0
            ShuffleTrack(
                id = (i + 1).toLong(),
                artist = if (i % 20 == 0) "Unknown" else "Artist ${i % 40}",
                album = "Album ${i % 150}",
                lastPlayedAtMs = lastPlayed,
                skipCount = skips,
            )
        }

        val expectedRecentIds = tracks
            .filter { it.lastPlayedAtMs > 0L }
            .sortedByDescending { it.lastPlayedAtMs }
            .take(SmartShuffle.MAX_RECENT_COUNT)
            .map { it.id }
            .toSet()

        val startNs = System.nanoTime()
        val order = SmartShuffle.computeOrder(tracks, random = Random(777L))
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L

        assertValidPermutation(order, total)
        assertTrue("5000-track SmartShuffle took too long: ${elapsedMs}ms", elapsedMs < 2_000L)

        // All 50 most recently played tracks must occupy the final 50 positions.
        val tailIds = order.takeLast(SmartShuffle.MAX_RECENT_COUNT).map { tracks[it].id }.toSet()
        assertEquals(expectedRecentIds, tailIds)
    }

    @Test
    fun `recent partition uses min of 50 and quarter of list size`() {
        // Small list: size = 20 -> recent cap = 20 / 4 = 5 (even though 10 have been played).
        val smallTracks = (1..20).map { i ->
            ShuffleTrack(
                id = i.toLong(),
                artist = "Artist $i",
                album = "Album $i",
                lastPlayedAtMs = if (i <= 10) i * 1_000L else 0L,
            )
        }
        val smallOrder = SmartShuffle.computeOrder(smallTracks, random = Random(99L))
        assertValidPermutation(smallOrder, 20)
        val expectedSmallRecent = setOf(6L, 7L, 8L, 9L, 10L)
        assertEquals(expectedSmallRecent, smallOrder.takeLast(5).map { smallTracks[it].id }.toSet())

        // Larger list: size = 240 -> quarter = 60, cap = 50.
        val largeTracks = (1..240).map { i ->
            ShuffleTrack(
                id = i.toLong(),
                artist = "Artist $i",
                album = "Album $i",
                lastPlayedAtMs = if (i <= 80) i * 1_000L else 0L,
            )
        }
        val largeOrder = SmartShuffle.computeOrder(largeTracks, random = Random(99L))
        assertValidPermutation(largeOrder, 240)
        val expectedLargeRecent = (31L..80L).toSet()
        assertEquals(expectedLargeRecent, largeOrder.takeLast(50).map { largeTracks[it].id }.toSet())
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

        val order = SmartShuffle.computeOrder(tracks, random = Random(31415L))
        assertValidPermutation(order, tracks.size)
        // Unknown artist labels should never trigger false artist conflicts.
        assertEquals(0, countAdjacentConflicts(tracks, order))
    }

    @Test
    fun `frequently skipped tracks are delayed slightly without being removed`() {
        val tracks = (0 until 40).map { i ->
            val isHeavilySkipped = i < 10
            ShuffleTrack(
                id = (i + 1).toLong(),
                artist = "Artist $i",
                album = "Album $i",
                skipCount = if (isHeavilySkipped) 5 else 0,
            )
        }

        var skippedPosSum = 0.0
        var normalPosSum = 0.0
        val trials = 40
        for (seed in 1..trials) {
            val order = SmartShuffle.computeOrder(tracks, random = Random(seed.toLong()))
            assertValidPermutation(order, tracks.size)
            for (pos in order.indices) {
                if (tracks[order[pos]].skipCount > 0) {
                    skippedPosSum += pos
                } else {
                    normalPosSum += pos
                }
            }
        }
        val avgSkippedPos = skippedPosSum / (trials * 10)
        val avgNormalPos = normalPosSum / (trials * 30)
        assertTrue(
            "Expected skipped tracks (avg=$avgSkippedPos) to appear later than unskipped tracks (avg=$avgNormalPos)",
            avgSkippedPos > avgNormalPos,
        )
    }

    @Test
    fun `current track is pinned at index zero`() {
        val tracks = (1..30).map { i ->
            ShuffleTrack(
                id = i.toLong(),
                artist = "Artist ${i % 6}",
                album = "Album ${i % 8}",
                lastPlayedAtMs = if (i == 18) 999_999L else 0L, // Even if it's the most recent track!
            )
        }

        val order = SmartShuffle.computeOrder(
            tracks = tracks,
            currentTrackId = 18L,
            random = Random(555L),
        )
        assertValidPermutation(order, tracks.size)
        assertEquals(18L, tracks[order[0]].id)
    }

    @Test
    fun `new cycle avoids starting with previous cycle last track`() {
        val tracks = (1..12).map { i ->
            ShuffleTrack(id = i.toLong(), artist = "Artist $i", album = "Album $i")
        }

        for (seed in 1..50) {
            val previousOrder = SmartShuffle.computeOrder(tracks, random = Random(seed.toLong()))
            val lastOfPreviousId = tracks[previousOrder.last()].id
            val nextOrder = SmartShuffle.computeOrder(
                tracks = tracks,
                currentTrackId = null,
                lastPlayedInPreviousCycleId = lastOfPreviousId,
                random = Random(seed.toLong()),
            )
            assertValidPermutation(nextOrder, tracks.size)
            assertNotEquals(
                "Seed $seed started new cycle with previous cycle's last track $lastOfPreviousId",
                lastOfPreviousId,
                tracks[nextOrder[0]].id,
            )
        }
    }

    @Test
    fun `repair pass eliminates avoidable adjacent artist and album conflicts`() {
        val tracks = listOf(
            ShuffleTrack(id = 1, artist = "Alpha", album = "SameAlbum"),
            ShuffleTrack(id = 2, artist = "Beta", album = "SameAlbum"),
            ShuffleTrack(id = 3, artist = "Gamma", album = "GammaAlbum"),
            ShuffleTrack(id = 4, artist = "Delta", album = "DeltaAlbum"),
            ShuffleTrack(id = 5, artist = "Alpha", album = "Alpha2"),
            ShuffleTrack(id = 6, artist = "Epsilon", album = "EpsAlbum"),
            ShuffleTrack(id = 7, artist = "Beta", album = "Beta2"),
            ShuffleTrack(id = 8, artist = "Zeta", album = "ZetaAlbum"),
        )

        for (seed in 1..30) {
            val order = SmartShuffle.computeOrder(tracks, random = Random(seed.toLong()))
            assertValidPermutation(order, tracks.size)
            assertEquals(
                "Avoidable adjacent conflict remained for seed $seed",
                0,
                countAdjacentConflicts(tracks, order),
            )
        }
    }
}
