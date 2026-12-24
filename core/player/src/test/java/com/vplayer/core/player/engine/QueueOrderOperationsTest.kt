package com.vplayer.core.player.engine

import com.vplayer.core.data.model.MediaTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests covering:
 * - Item 1: "Play Next" inserts selected track(s) immediately after the currently playing track
 *   in exact selection order, in both sequential and shuffle modes.
 * - Item 6: Removing (`X`), drag-reordering, and "Play Next" mutate the current effective order
 *   in place without ever resetting a shuffled queue back to the original unshuffled order.
 */
class QueueOrderOperationsTest {

    private fun track(id: Long, title: String = "Track $id") = MediaTrack(
        id = id,
        title = title,
        artist = "Artist $id",
        album = "Album",
        folderName = "Music",
        folderPath = "/storage/emulated/0/Music",
        durationMs = 180_000L,
        sizeBytes = 3_000_000L,
        mimeType = "audio/mpeg",
        dateAddedSec = id,
        contentUri = "content://media/external/audio/media/$id",
        albumArtUri = null,
    )

    private fun effectiveIds(state: QueueOrderState<MediaTrack>, isShuffleEnabled: Boolean): List<Long> =
        QueueOrderOperations.buildEffectiveQueueIndices(
            size = state.items.size,
            currentIndex = state.currentIndex,
            isShuffleEnabled = isShuffleEnabled,
            shuffleOrder = state.shuffleOrder,
            rotateFromCurrent = false,
        ).map { state.items[it].id }

    private fun rotatedIdsFromCurrent(state: QueueOrderState<MediaTrack>, isShuffleEnabled: Boolean): List<Long> =
        QueueOrderOperations.buildEffectiveQueueIndices(
            size = state.items.size,
            currentIndex = state.currentIndex,
            isShuffleEnabled = isShuffleEnabled,
            shuffleOrder = state.shuffleOrder,
            rotateFromCurrent = true,
        ).map { state.items[it].id }

    // -------- Item 1: Play Next --------

    @Test
    fun `playNext in sequential mode inserts single and multiple tracks after current in selected order`() {
        val t1 = track(1)
        val t2 = track(2)
        val t3 = track(3)
        val t4 = track(4)
        val t5 = track(5)

        val result = QueueOrderOperations.playNextTracks(
            queue = listOf(t1, t2, t3),
            currentIndex = 1, // t2 is playing
            isShuffleEnabled = false,
            shuffleOrder = IntArray(0),
            toInsert = listOf(t5, t4), // user selected [5, 4]
        )

        assertEquals(listOf(1L, 2L, 5L, 4L, 3L), result.items.map { it.id })
        assertEquals(2L, result.items[result.currentIndex].id)
        assertEquals(0, result.shuffleOrder.size)
    }

    @Test
    fun `playNext in shuffle mode plays selected tracks immediately after current in exact order`() {
        val queue = listOf(track(1), track(2), track(3), track(4), track(5))
        // Effective shuffled playback order: [3, 1, 5, 2, 4]
        val shuffleOrder = intArrayOf(2, 0, 4, 1, 3)
        val currentIndex = 0 // track 1 is playing (effective position 1)

        val newA = track(10)
        val newB = track(20)
        val result = QueueOrderOperations.playNextTracks(
            queue = queue,
            currentIndex = currentIndex,
            isShuffleEnabled = true,
            shuffleOrder = shuffleOrder,
            toInsert = listOf(newB, newA), // exact requested order: 20 then 10
        )

        assertTrue(QueueOrderOperations.isPermutation(result.shuffleOrder, result.items.size))
        assertEquals(1L, result.items[result.currentIndex].id)
        // Original shuffled order around track 1 must remain intact: [3, 1, 20, 10, 5, 2, 4]
        assertEquals(listOf(3L, 1L, 20L, 10L, 5L, 2L, 4L), effectiveIds(result, isShuffleEnabled = true))
        assertEquals(listOf(1L, 20L, 10L, 5L, 2L, 4L, 3L), rotatedIdsFromCurrent(result, isShuffleEnabled = true))
    }

    @Test
    fun `playNext moves existing queued tracks after current without reshuffling or duplicating`() {
        val queue = listOf(track(1), track(2), track(3), track(4), track(5))
        // Effective shuffled order: [4, 2, 5, 1, 3]
        val shuffleOrder = intArrayOf(3, 1, 4, 0, 2)
        val currentIndex = 1 // track 2 playing

        val result = QueueOrderOperations.playNextTracks(
            queue = queue,
            currentIndex = currentIndex,
            isShuffleEnabled = true,
            shuffleOrder = shuffleOrder,
            toInsert = listOf(queue[2], queue[3]), // move track 3 and track 4 right after track 2
        )

        assertEquals(5, result.items.size)
        assertTrue(QueueOrderOperations.isPermutation(result.shuffleOrder, result.items.size))
        assertEquals(2L, result.items[result.currentIndex].id)
        assertEquals(listOf(2L, 3L, 4L, 5L, 1L), rotatedIdsFromCurrent(result, isShuffleEnabled = true))
    }

    @Test
    fun `playNext ignores currently playing track and deduplicates selection`() {
        val queue = listOf(track(1), track(2), track(3), track(4))
        val shuffleOrder = intArrayOf(3, 1, 0, 2) // [4, 2, 1, 3]
        val currentIndex = 1 // track 2 playing

        val result = QueueOrderOperations.playNextTracks(
            queue = queue,
            currentIndex = currentIndex,
            isShuffleEnabled = true,
            shuffleOrder = shuffleOrder,
            toInsert = listOf(track(2), track(99), track(99), track(2), track(88)),
        )

        assertEquals(6, result.items.size)
        assertTrue(QueueOrderOperations.isPermutation(result.shuffleOrder, result.items.size))
        assertEquals(2L, result.items[result.currentIndex].id)
        assertEquals(listOf(4L, 2L, 99L, 88L, 1L, 3L), effectiveIds(result, isShuffleEnabled = true))
    }

    @Test
    fun `playNext into empty queue initializes queue in selection order`() {
        val t7 = track(7)
        val t3 = track(3)
        val result = QueueOrderOperations.playNextTracks(
            queue = emptyList(),
            currentIndex = -1,
            isShuffleEnabled = true,
            shuffleOrder = IntArray(0),
            toInsert = listOf(t7, t3, t7),
        )

        assertEquals(listOf(7L, 3L), result.items.map { it.id })
        assertEquals(0, result.currentIndex)
        assertEquals(listOf(7L, 3L), effectiveIds(result, isShuffleEnabled = true))
    }

    // -------- Item 6: In-place Queue Mutation under Shuffle --------

    @Test
    fun `removeAtQueueIndex under shuffle preserves exact remaining shuffled order`() {
        val queue = listOf(track(1), track(2), track(3), track(4), track(5))
        // Effective shuffled order: [5, 2, 4, 1, 3]
        val shuffleOrder = intArrayOf(4, 1, 3, 0, 2)
        val currentIndex = 1 // track 2 playing

        // Remove track 4 (raw index 3)
        val result = QueueOrderOperations.removeAtQueueIndex(
            items = queue,
            currentIndex = currentIndex,
            isShuffleEnabled = true,
            shuffleOrder = shuffleOrder,
            removeIndex = 3,
        )

        assertEquals(4, result.items.size)
        assertTrue(QueueOrderOperations.isPermutation(result.shuffleOrder, result.items.size))
        assertEquals(2L, result.items[result.currentIndex].id)
        // Must NOT revert to [1, 2, 3, 5] — must stay [5, 2, 1, 3]
        assertEquals(listOf(5L, 2L, 1L, 3L), effectiveIds(result, isShuffleEnabled = true))
    }

    @Test
    fun `removeAtQueueIndex before currentIndex shifts currentIndex accurately under shuffle`() {
        val queue = listOf(track(1), track(2), track(3), track(4))
        // Effective shuffled order: [3, 4, 1, 2]
        val shuffleOrder = intArrayOf(2, 3, 0, 1)
        val currentIndex = 2 // track 3 playing

        // Remove track 1 (raw index 0 < currentIndex)
        val result = QueueOrderOperations.removeAtQueueIndex(
            items = queue,
            currentIndex = currentIndex,
            isShuffleEnabled = true,
            shuffleOrder = shuffleOrder,
            removeIndex = 0,
        )

        assertEquals(3, result.items.size)
        assertEquals(1, result.currentIndex)
        assertEquals(3L, result.items[result.currentIndex].id)
        assertEquals(listOf(3L, 4L, 2L), effectiveIds(result, isShuffleEnabled = true))
    }

    @Test
    fun `moveInEffectiveOrder under shuffle updates only shuffleOrder and keeps rotated order valid`() {
        val queue = listOf(track(1), track(2), track(3), track(4), track(5))
        // Effective shuffled order: [5, 3, 1, 4, 2]
        val shuffleOrder = intArrayOf(4, 2, 0, 3, 1)
        val currentIndex = 2 // track 3 playing -> rotated view: [3, 1, 4, 2, 5]

        // Move item at rotated display pos 3 (track 2) up to pos 1 (right after current track 3)
        val result = QueueOrderOperations.moveInEffectiveOrder(
            items = queue,
            currentIndex = currentIndex,
            isShuffleEnabled = true,
            shuffleOrder = shuffleOrder,
            fromDisplayPos = 3,
            toDisplayPos = 1,
            rotateFromCurrent = true,
        )

        // Raw items list untouched
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), result.items.map { it.id })
        assertTrue(QueueOrderOperations.isPermutation(result.shuffleOrder, result.items.size))
        assertEquals(3L, result.items[result.currentIndex].id)
        assertEquals(listOf(3L, 2L, 1L, 4L, 5L), rotatedIdsFromCurrent(result, isShuffleEnabled = true))
    }

    @Test
    fun `chained playNext, remove, and move preserve shuffle invariants without resetting`() {
        val initialQueue = listOf(track(1), track(2), track(3), track(4), track(5))
        // Effective order: [4, 2, 5, 1, 3], current = track 2 (index 1)
        val afterPlayNext = QueueOrderOperations.playNextTracks(
            queue = initialQueue,
            currentIndex = 1,
            isShuffleEnabled = true,
            shuffleOrder = intArrayOf(3, 1, 4, 0, 2),
            toInsert = listOf(track(11), track(12)),
        )
        // Rotated from track 2: [2, 11, 12, 5, 1, 3, 4]
        assertEquals(listOf(2L, 11L, 12L, 5L, 1L, 3L, 4L), rotatedIdsFromCurrent(afterPlayNext, true))

        // Remove track 5 using its raw index
        val rawIndexOf5 = afterPlayNext.items.indexOfFirst { it.id == 5L }
        val afterRemove = QueueOrderOperations.removeAtQueueIndex(
            items = afterPlayNext.items,
            currentIndex = afterPlayNext.currentIndex,
            isShuffleEnabled = true,
            shuffleOrder = afterPlayNext.shuffleOrder,
            removeIndex = rawIndexOf5,
        )
        assertTrue(QueueOrderOperations.isPermutation(afterRemove.shuffleOrder, afterRemove.items.size))
        assertEquals(listOf(2L, 11L, 12L, 1L, 3L, 4L), rotatedIdsFromCurrent(afterRemove, true))

        // Move display pos 4 (track 3) to display pos 1 (right after current track 2)
        val afterMove = QueueOrderOperations.moveInEffectiveOrder(
            items = afterRemove.items,
            currentIndex = afterRemove.currentIndex,
            isShuffleEnabled = true,
            shuffleOrder = afterRemove.shuffleOrder,
            fromDisplayPos = 4,
            toDisplayPos = 1,
            rotateFromCurrent = true,
        )
        assertTrue(QueueOrderOperations.isPermutation(afterMove.shuffleOrder, afterMove.items.size))
        assertEquals(2L, afterMove.items[afterMove.currentIndex].id)
        assertEquals(listOf(2L, 3L, 11L, 12L, 1L, 4L), rotatedIdsFromCurrent(afterMove, true))
    }

    @Test
    fun `buildDisplayOrderFromCurrent places active track first followed by actual upcoming order`() {
        val queue = listOf(track(1), track(2), track(3), track(4), track(5))
        // Shuffle order: [4, 2, 5, 1, 3]
        val shuffleOrder = listOf(3, 1, 4, 0, 2)

        val display = QueueOrderOperations.buildDisplayOrderFromCurrent(
            queue = queue,
            currentTrackId = 5L,
            isShuffleEnabled = true,
            shuffleOrder = shuffleOrder,
        )

        assertEquals(listOf(5L, 1L, 3L, 4L, 2L), display.map { it.value.id })
        // Each entry preserves its real underlying index in `queue`
        assertEquals(listOf(4, 0, 2, 3, 1), display.map { it.index })
    }

    @Test
    fun `removeByIds removes active track in shuffle mode and advances to next in effective order`() {
        val queue = listOf(track(1), track(2), track(3), track(4), track(5))
        // Effective order: [3, 1, 5, 2, 4]
        val shuffleOrder = intArrayOf(2, 0, 4, 1, 3)
        val currentIndex = 0 // track 1 is playing

        val result = QueueOrderOperations.removeByIds(
            items = queue,
            currentIndex = currentIndex,
            isShuffleEnabled = true,
            shuffleOrder = shuffleOrder,
            removeIds = setOf(1L, 5L),
            idSelector = { it.id },
        )

        assertTrue(result.removedActive)
        assertEquals(listOf(0, 4), result.removedIndices)
        // Next surviving track after 1 (skipping removed 5) is track 2
        assertEquals(2L, result.state.items[result.nextActiveIndex].id)
        assertTrue(QueueOrderOperations.isPermutation(result.state.shuffleOrder, result.state.items.size))
        assertEquals(listOf(3L, 2L, 4L), effectiveIds(result.state, isShuffleEnabled = true))
    }

    @Test
    fun `removeByIds removes non-active tracks without changing active track`() {
        val queue = listOf(track(1), track(2), track(3), track(4))
        val result = QueueOrderOperations.removeByIds(
            items = queue,
            currentIndex = 2, // track 3 playing
            isShuffleEnabled = false,
            shuffleOrder = IntArray(0),
            removeIds = setOf(1L, 4L),
            idSelector = { it.id },
        )

        assertTrue(!result.removedActive)
        assertEquals(listOf(2L, 3L), result.state.items.map { it.id })
        assertEquals(3L, result.state.items[result.nextActiveIndex].id)
    }

    @Test
    fun `removeByIds empties queue and returns invalid nextActiveIndex when all tracks removed`() {
        val queue = listOf(track(1), track(2))
        val result = QueueOrderOperations.removeByIds(
            items = queue,
            currentIndex = 0,
            isShuffleEnabled = true,
            shuffleOrder = intArrayOf(1, 0),
            removeIds = setOf(1L, 2L),
            idSelector = { it.id },
        )

        assertTrue(result.removedActive)
        assertTrue(result.state.items.isEmpty())
        assertEquals(-1, result.nextActiveIndex)
        assertEquals(0, result.state.shuffleOrder.size)
    }
}
