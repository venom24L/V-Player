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

    // -------- Task 1/6: Queue History Display & Centering --------

    @Test
    fun `buildDisplayOrderWithHistory keeps played tracks above active and upcoming below in shuffle mode`() {
        val queue = listOf(track(1), track(2), track(3), track(4), track(5), track(6))
        // Shuffle order: [4, 2, 6, 1, 5, 3]
        val shuffleOrder = listOf(3, 1, 5, 0, 4, 2)

        val display = QueueOrderOperations.buildDisplayOrderWithHistory(
            queue = queue,
            currentTrackId = 1L, // at display pos 3 (after played 4, 2, 6)
            isShuffleEnabled = true,
            shuffleOrder = shuffleOrder,
        )

        assertEquals(listOf(4L, 2L, 6L, 1L, 5L, 3L), display.map { it.value.id })
        assertEquals(listOf(3, 1, 5, 0, 4, 2), display.map { it.index })
    }

    @Test
    fun `buildDisplayOrderWithHistory in sequential mode keeps history above active track`() {
        val queue = listOf(track(1), track(2), track(3), track(4), track(5))

        val display = QueueOrderOperations.buildDisplayOrderWithHistory(
            queue = queue,
            currentTrackId = 4L,
            isShuffleEnabled = false,
            shuffleOrder = emptyList(),
        )

        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), display.map { it.value.id })
        assertEquals(listOf(0, 1, 2, 3, 4), display.map { it.index })
    }

    @Test
    fun `computeCenteredScrollPosition centers active item accurately and never returns negative offset`() {
        // viewport = 600px, item = 100px, extra header = 40px, active = index 10
        // desiredTop = (600 - 100)/2 = 250px
        // activeTop = 10 * 100 + 40 = 1040px
        // desiredScroll = 1040 - 250 = 790px
        // item 0 height = 140px; afterFirst = 650px -> 6 additional items (index 7), offset = 50px
        val (idx, offset) = QueueOrderOperations.computeCenteredScrollPosition(
            activeDisplayIndex = 10,
            viewportHeightPx = 600,
            itemHeightPx = 100,
            extraHeightBeforeActivePx = 40,
        )
        assertEquals(7, idx)
        assertEquals(50, offset)
        assertTrue(offset >= 0)
    }

    @Test
    fun `computeCenteredScrollPosition handles top edge, zero header, and invalid viewport safely`() {
        assertEquals(0 to 0, QueueOrderOperations.computeCenteredScrollPosition(0, 600, 100, 0))
        assertEquals(0 to 0, QueueOrderOperations.computeCenteredScrollPosition(-1, 600, 100, 0))
        // Near top: active = 1, desiredTop = 250, activeTop = 100 -> clamped to (0, 0)
        assertEquals(0 to 0, QueueOrderOperations.computeCenteredScrollPosition(1, 600, 100, 0))
        // Scroll inside item 0: active = 3, extra = 40, activeTop = 340, desiredScroll = 90 < 140
        assertEquals(0 to 90, QueueOrderOperations.computeCenteredScrollPosition(3, 600, 100, 40))
        // Invalid viewport / item dimensions fall back safely with zero offset
        assertEquals(5 to 0, QueueOrderOperations.computeCenteredScrollPosition(5, 0, 100, 40))
        assertEquals(5 to 0, QueueOrderOperations.computeCenteredScrollPosition(5, 600, 0, 40))
    }

    // -------- Task 2/6: Drag-to-Reorder Helpers --------

    @Test
    fun `buildStableDragKeys keeps unique track keys stable across reorder and deduplicates repeats`() {
        val original = listOf(track(10), track(20), track(30), track(40))
        val reordered = listOf(track(10), track(40), track(20), track(30))

        val originalKeys = QueueOrderOperations.buildStableDragKeys(original)
        val reorderedKeys = QueueOrderOperations.buildStableDragKeys(reordered)

        assertEquals(listOf("10#0", "20#0", "30#0", "40#0"), originalKeys)
        assertEquals(listOf("10#0", "40#0", "20#0", "30#0"), reorderedKeys)

        val repeated = listOf(track(5), track(7), track(5), track(5))
        assertEquals(listOf("5#0", "7#0", "5#1", "5#2"), QueueOrderOperations.buildStableDragKeys(repeated))
    }

    @Test
    fun `computeDragAutoScrollDelta scrolls near edges, stops at bounds, and returns zero in middle`() {
        // Middle band -> 0
        assertEquals(
            0f,
            QueueOrderOperations.computeDragAutoScrollDelta(
                pointerY = 300f,
                viewportTopY = 0f,
                viewportBottomY = 600f,
                edgeZonePx = 100f,
                maxStepPx = 20f,
                canScrollBackward = true,
                canScrollForward = true,
            ),
            0.001f,
        )
        // Top edge halfway -> -10f
        assertEquals(
            -10f,
            QueueOrderOperations.computeDragAutoScrollDelta(
                pointerY = 50f,
                viewportTopY = 0f,
                viewportBottomY = 600f,
                edgeZonePx = 100f,
                maxStepPx = 20f,
                canScrollBackward = true,
                canScrollForward = true,
            ),
            0.001f,
        )
        // Bottom edge beyond viewport -> clamped +20f
        assertEquals(
            20f,
            QueueOrderOperations.computeDragAutoScrollDelta(
                pointerY = 640f,
                viewportTopY = 0f,
                viewportBottomY = 600f,
                edgeZonePx = 100f,
                maxStepPx = 20f,
                canScrollBackward = true,
                canScrollForward = true,
            ),
            0.001f,
        )
        // Cannot scroll further -> 0f
        assertEquals(
            0f,
            QueueOrderOperations.computeDragAutoScrollDelta(
                pointerY = 10f,
                viewportTopY = 0f,
                viewportBottomY = 600f,
                edgeZonePx = 100f,
                maxStepPx = 20f,
                canScrollBackward = false,
                canScrollForward = true,
            ),
            0.001f,
        )
        assertEquals(
            0f,
            QueueOrderOperations.computeDragAutoScrollDelta(
                pointerY = 590f,
                viewportTopY = 0f,
                viewportBottomY = 600f,
                edgeZonePx = 100f,
                maxStepPx = 20f,
                canScrollBackward = true,
                canScrollForward = false,
            ),
            0.001f,
        )
    }

    // -------- Task 3/6: Swipe-to-Remove & Exact-Position Undo --------

    @Test
    fun `resolveNextActiveAfterRemoval advances to next effective track including wrap and empty queue`() {
        // Sequential middle: [0, 1, 2, 3], remove active 1 -> old next 2 maps to 1
        assertEquals(
            1,
            QueueOrderOperations.resolveNextActiveAfterRemoval(
                size = 4,
                currentIndex = 1,
                isShuffleEnabled = false,
                shuffleOrder = IntArray(0),
                removeIndex = 1,
            ),
        )
        // Sequential last wrap: [0, 1, 2, 3], remove active 3 -> old next 0 stays 0
        assertEquals(
            0,
            QueueOrderOperations.resolveNextActiveAfterRemoval(
                size = 4,
                currentIndex = 3,
                isShuffleEnabled = false,
                shuffleOrder = IntArray(0),
                removeIndex = 3,
            ),
        )
        // Shuffle middle: effective order [4, 1, 3, 0, 2], active = 1 (pos 1) -> next = 3 (mapped 2)
        assertEquals(
            2,
            QueueOrderOperations.resolveNextActiveAfterRemoval(
                size = 5,
                currentIndex = 1,
                isShuffleEnabled = true,
                shuffleOrder = intArrayOf(4, 1, 3, 0, 2),
                removeIndex = 1,
            ),
        )
        // Shuffle last wrap: effective order [4, 1, 3, 0, 2], active = 2 (pos 4) -> next = 4 (mapped 3)
        assertEquals(
            3,
            QueueOrderOperations.resolveNextActiveAfterRemoval(
                size = 5,
                currentIndex = 2,
                isShuffleEnabled = true,
                shuffleOrder = intArrayOf(4, 1, 3, 0, 2),
                removeIndex = 2,
            ),
        )
        // Non-active removed before current shifts current down by 1
        assertEquals(
            2,
            QueueOrderOperations.resolveNextActiveAfterRemoval(
                size = 5,
                currentIndex = 3,
                isShuffleEnabled = true,
                shuffleOrder = intArrayOf(4, 1, 3, 0, 2),
                removeIndex = 0,
            ),
        )
        // Non-active removed after current keeps current index unchanged
        assertEquals(
            1,
            QueueOrderOperations.resolveNextActiveAfterRemoval(
                size = 5,
                currentIndex = 1,
                isShuffleEnabled = true,
                shuffleOrder = intArrayOf(4, 1, 3, 0, 2),
                removeIndex = 4,
            ),
        )
        // Removing final remaining item returns -1
        assertEquals(
            -1,
            QueueOrderOperations.resolveNextActiveAfterRemoval(
                size = 1,
                currentIndex = 0,
                isShuffleEnabled = true,
                shuffleOrder = intArrayOf(0),
                removeIndex = 0,
            ),
        )
    }

    @Test
    fun `restoreItemAtPosition restores exact raw list and shuffleOrder permutation bit-for-bit`() {
        val original = listOf(track(1), track(2), track(3), track(4), track(5))
        // Effective shuffle order: [4, 1, 5, 2, 3]
        val initialShuffle = intArrayOf(3, 0, 4, 1, 2)
        val initialCurrent = 2 // track 3 playing

        // Remove track 1 (rawIndex = 0, shuffleDisplayPos = 1)
        val removed = QueueOrderOperations.removeAtQueueIndex(
            items = original,
            currentIndex = initialCurrent,
            isShuffleEnabled = true,
            shuffleOrder = initialShuffle,
            removeIndex = 0,
        )
        assertEquals(4, removed.items.size)
        assertEquals(listOf(4L, 5L, 2L, 3L), effectiveIds(removed, isShuffleEnabled = true))

        // Undo restoring track 1 back to (rawIndex = 0, shuffleDisplayPos = 1)
        val restored = QueueOrderOperations.restoreItemAtPosition(
            items = removed.items,
            currentIndex = removed.currentIndex,
            isShuffleEnabled = true,
            shuffleOrder = removed.shuffleOrder,
            item = original[0],
            rawIndex = 0,
            shuffleDisplayPos = 1,
        )
        assertEquals(original.map { it.id }, restored.items.map { it.id })
        assertTrue(initialShuffle.contentEquals(restored.shuffleOrder))
        assertEquals(initialCurrent, restored.currentIndex)
        assertEquals(listOf(4L, 1L, 5L, 2L, 3L), effectiveIds(restored, isShuffleEnabled = true))
    }

    @Test
    fun `restoreItemAtPosition handles sequential undo, active-removed undo, and empty queue`() {
        val original = listOf(track(10), track(20), track(30), track(40))

        // Sequential remove + undo at rawIndex = 2
        val seqRemoved = QueueOrderOperations.removeAtQueueIndex(
            items = original,
            currentIndex = 1,
            isShuffleEnabled = false,
            shuffleOrder = IntArray(0),
            removeIndex = 2,
        )
        val seqRestored = QueueOrderOperations.restoreItemAtPosition(
            items = seqRemoved.items,
            currentIndex = seqRemoved.currentIndex,
            isShuffleEnabled = false,
            shuffleOrder = seqRemoved.shuffleOrder,
            item = original[2],
            rawIndex = 2,
            shuffleDisplayPos = -1,
        )
        assertEquals(original.map { it.id }, seqRestored.items.map { it.id })
        assertEquals(1, seqRestored.currentIndex)
        assertEquals(0, seqRestored.shuffleOrder.size)

        // Removing active track 2 (rawIndex = 1, shuffleDisplayPos = 1) in shuffle, then undoing
        val shuffle = intArrayOf(3, 1, 0, 2) // [40, 20, 10, 30]
        val nextActive = QueueOrderOperations.resolveNextActiveAfterRemoval(
            size = 4,
            currentIndex = 1,
            isShuffleEnabled = true,
            shuffleOrder = shuffle,
            removeIndex = 1,
        )
        val afterRemoveActive = QueueOrderOperations.removeAtQueueIndex(
            items = original,
            currentIndex = 1,
            isShuffleEnabled = true,
            shuffleOrder = shuffle,
            removeIndex = 1,
        ).copy(currentIndex = nextActive)
        // Track 10 (old index 0) is now playing
        assertEquals(10L, afterRemoveActive.items[afterRemoveActive.currentIndex].id)

        val afterUndoActive = QueueOrderOperations.restoreItemAtPosition(
            items = afterRemoveActive.items,
            currentIndex = afterRemoveActive.currentIndex,
            isShuffleEnabled = true,
            shuffleOrder = afterRemoveActive.shuffleOrder,
            item = original[1],
            rawIndex = 1,
            shuffleDisplayPos = 1,
        )
        assertEquals(original.map { it.id }, afterUndoActive.items.map { it.id })
        assertTrue(shuffle.contentEquals(afterUndoActive.shuffleOrder))
        // Newly playing track 10 stays active (shifted right to raw index 0)
        assertEquals(10L, afterUndoActive.items[afterUndoActive.currentIndex].id)

        // Restoring into empty queue
        val restoredEmpty = QueueOrderOperations.restoreItemAtPosition(
            items = emptyList(),
            currentIndex = -1,
            isShuffleEnabled = true,
            shuffleOrder = IntArray(0),
            item = original[0],
            rawIndex = 0,
            shuffleDisplayPos = 0,
        )
        assertEquals(listOf(10L), restoredEmpty.items.map { it.id })
        assertEquals(0, restoredEmpty.currentIndex)
        assertTrue(intArrayOf(0).contentEquals(restoredEmpty.shuffleOrder))
    }
}
