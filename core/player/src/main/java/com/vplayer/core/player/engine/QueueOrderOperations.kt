package com.vplayer.core.player.engine

import com.vplayer.core.data.model.MediaTrack

/**
 * Pure, immutable result of mutating the playback queue & effective shuffle order in place.
 * Ensures that `playNext`, `remove`, and `move` NEVER discard or rebuild the active shuffle order.
 */
data class QueueOrderState<T>(
    val items: List<T>,
    val shuffleOrder: IntArray,
    val currentIndex: Int,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is QueueOrderState<*>) return false
        return items == other.items &&
            shuffleOrder.contentEquals(other.shuffleOrder) &&
            currentIndex == other.currentIndex
    }

    override fun hashCode(): Int {
        var result = items.hashCode()
        result = 31 * result + shuffleOrder.contentHashCode()
        result = 31 * result + currentIndex
        return result
    }
}

/**
 * Pure, deterministic queue ordering helpers shared by `PlaybackService`, `Media3PlayerController`,
 * and `QueueScreen` (and directly testable on the JVM).
 *
 * Key invariants:
 * - When shuffle is enabled, `shuffleOrder` is a permutation of `0 until items.size`.
 * - Mutating operations (`playNext`, `removeAtQueueIndex`, `moveInEffectiveOrder`) strictly edit
 *   the **current effective playback order** in place — never reverting to the original order.
 * - `buildDisplayOrderFromCurrent` always puts the active track FIRST, followed by upcoming tracks
 *   in the exact order they will actually play.
 */
object QueueOrderOperations {

    /**
     * Normalizes a shuffle order to a guaranteed valid permutation of `0 until size`.
     */
    fun normalizedShuffleOrder(size: Int, shuffleOrder: List<Int>): IntArray =
        normalizedShuffleOrder(size, shuffleOrder.toIntArray())

    fun normalizedShuffleOrder(size: Int, shuffleOrder: IntArray): IntArray {
        if (size <= 0) return IntArray(0)
        val valid = shuffleOrder.size == size && isPermutation(shuffleOrder, size)
        return if (valid) shuffleOrder.copyOf() else IntArray(size) { it }
    }

    fun isPermutation(order: IntArray, size: Int): Boolean {
        if (order.size != size) return false
        val seen = BooleanArray(size)
        for (idx in order) {
            if (idx !in 0 until size || seen[idx]) return false
            seen[idx] = true
        }
        return true
    }

    /**
     * Inserts [toInsert] immediately after [currentIndex] in the **effective playback order**,
     * preserving their exact selection order even when [isShuffleEnabled] is `true`.
     *
     * Rules:
     * - Duplicate IDs within [toInsert] are collapsed (first occurrence wins).
     * - If the currently playing track is also in [toInsert], it keeps playing undisturbed and
     *   is NOT duplicated or removed.
     * - Any *other* existing occurrence of a track in [toInsert] is moved right after the current
     *   track without reshuffling the rest of the queue.
     */
    fun <T> playNext(
        items: List<T>,
        currentIndex: Int,
        isShuffleEnabled: Boolean,
        shuffleOrder: IntArray,
        toInsert: List<T>,
        idSelector: (T) -> Long,
    ): QueueOrderState<T> {
        if (toInsert.isEmpty()) {
            return QueueOrderState(
                items = items,
                shuffleOrder = if (isShuffleEnabled) normalizedShuffleOrder(items.size, shuffleOrder) else IntArray(0),
                currentIndex = currentIndex,
            )
        }

        // Deduplicate selection while preserving user order.
        val seenInsertIds = HashSet<Long>(toInsert.size)
        val uniqueToInsert = ArrayList<T>(toInsert.size)
        for (item in toInsert) {
            if (seenInsertIds.add(idSelector(item))) {
                uniqueToInsert.add(item)
            }
        }

        if (items.isEmpty()) {
            val freshOrder = if (isShuffleEnabled) IntArray(uniqueToInsert.size) { it } else IntArray(0)
            return QueueOrderState(
                items = uniqueToInsert,
                shuffleOrder = freshOrder,
                currentIndex = 0,
            )
        }

        val safeCurrentIndex = currentIndex.coerceIn(0, items.lastIndex)
        val currentItem = items[safeCurrentIndex]
        val currentId = idSelector(currentItem)

        // Do not duplicate or disturb the currently playing item itself.
        val pendingInsert = uniqueToInsert.filter { idSelector(it) != currentId }
        if (pendingInsert.isEmpty()) {
            return QueueOrderState(
                items = items,
                shuffleOrder = if (isShuffleEnabled) normalizedShuffleOrder(items.size, shuffleOrder) else IntArray(0),
                currentIndex = safeCurrentIndex,
            )
        }
        val pendingIds = pendingInsert.mapTo(HashSet(pendingInsert.size)) { idSelector(it) }

        if (!isShuffleEnabled) {
            // Sequential mode: rebuild strictly in-place by removing moved duplicates and inserting right after current.
            val beforeAndCurrent = ArrayList<T>(items.size)
            val after = ArrayList<T>(items.size)
            for (i in items.indices) {
                val item = items[i]
                val id = idSelector(item)
                if (i != safeCurrentIndex && id in pendingIds) continue
                if (i <= safeCurrentIndex) {
                    beforeAndCurrent.add(item)
                } else {
                    after.add(item)
                }
            }
            val newCurrentIndex = beforeAndCurrent.lastIndex.coerceAtLeast(0)
            val newItems = ArrayList<T>(beforeAndCurrent.size + pendingInsert.size + after.size)
            newItems.addAll(beforeAndCurrent)
            newItems.addAll(pendingInsert)
            newItems.addAll(after)
            return QueueOrderState(
                items = newItems,
                shuffleOrder = IntArray(0),
                currentIndex = newCurrentIndex,
            )
        }

        // Shuffle mode: preserve the exact effective playback sequence around currentId.
        val effectiveOrder = normalizedShuffleOrder(items.size, shuffleOrder)
        val orderedItems = effectiveOrder.map { items[it] }
        val currentEffectivePos = orderedItems.indexOfFirst { idSelector(it) == currentId }.coerceAtLeast(0)

        // Keep existing underlying indices for untouched items, remove duplicates of pendingInsert,
        // append brand-new items at the end of `newItems`, and splice their indices right after current.
        val remainingOldIndices = ArrayList<Int>(items.size)
        val oldIndexToNewIndex = IntArray(items.size) { -1 }
        val newItems = ArrayList<T>(items.size + pendingInsert.size)
        val existingById = HashMap<Long, T>(items.size)

        for (i in items.indices) {
            val item = items[i]
            val id = idSelector(item)
            existingById[id] = item
            if (i != safeCurrentIndex && id in pendingIds) {
                // Will be re-inserted right after current in the selected order.
                continue
            }
            val newIdx = newItems.size
            oldIndexToNewIndex[i] = newIdx
            newItems.add(item)
            remainingOldIndices.add(i)
        }

        val insertedNewIndices = ArrayList<Int>(pendingInsert.size)
        for (item in pendingInsert) {
            val newIdx = newItems.size
            newItems.add(item)
            insertedNewIndices.add(newIdx)
        }

        val newOrder = ArrayList<Int>(newItems.size)
        var inserted = false
        for (pos in effectiveOrder.indices) {
            val oldIdx = effectiveOrder[pos]
            val mappedNewIdx = oldIndexToNewIndex[oldIdx]
            if (mappedNewIdx >= 0) {
                newOrder.add(mappedNewIdx)
            }
            if (pos == currentEffectivePos) {
                newOrder.addAll(insertedNewIndices)
                inserted = true
            }
        }
        if (!inserted) {
            newOrder.addAll(insertedNewIndices)
        }

        val newCurrentIndex = oldIndexToNewIndex[safeCurrentIndex].coerceAtLeast(0)
        return QueueOrderState(
            items = newItems,
            shuffleOrder = newOrder.toIntArray(),
            currentIndex = newCurrentIndex,
        )
    }

    /**
     * Convenience overload for [MediaTrack] lists.
     */
    fun playNextTracks(
        queue: List<MediaTrack>,
        currentIndex: Int,
        isShuffleEnabled: Boolean,
        shuffleOrder: IntArray,
        toInsert: List<MediaTrack>,
    ): QueueOrderState<MediaTrack> = playNext(
        items = queue,
        currentIndex = currentIndex,
        isShuffleEnabled = isShuffleEnabled,
        shuffleOrder = shuffleOrder,
        toInsert = toInsert,
        idSelector = { it.id },
    )

    /**
     * Removes the item at raw queue index [removeIndex] while preserving the exact relative
     * order of all remaining items in [shuffleOrder] (never resetting to the original order).
     */
    fun <T> removeAtQueueIndex(
        items: List<T>,
        currentIndex: Int,
        isShuffleEnabled: Boolean,
        shuffleOrder: IntArray,
        removeIndex: Int,
    ): QueueOrderState<T> {
        if (removeIndex !in items.indices) {
            return QueueOrderState(
                items = items,
                shuffleOrder = if (isShuffleEnabled) normalizedShuffleOrder(items.size, shuffleOrder) else IntArray(0),
                currentIndex = currentIndex,
            )
        }

        val newItems = items.toMutableList().apply { removeAt(removeIndex) }
        val newCurrentIndex = when {
            newItems.isEmpty() -> -1
            removeIndex < currentIndex -> currentIndex - 1
            removeIndex == currentIndex -> currentIndex.coerceAtMost(newItems.lastIndex)
            else -> currentIndex
        }

        if (!isShuffleEnabled || newItems.isEmpty()) {
            return QueueOrderState(
                items = newItems,
                shuffleOrder = IntArray(0),
                currentIndex = newCurrentIndex,
            )
        }

        val effectiveOrder = normalizedShuffleOrder(items.size, shuffleOrder)
        val newOrder = IntArray(newItems.size)
        var writePos = 0
        for (oldIdx in effectiveOrder) {
            if (oldIdx == removeIndex) continue
            newOrder[writePos++] = if (oldIdx > removeIndex) oldIdx - 1 else oldIdx
        }
        return QueueOrderState(
            items = newItems,
            shuffleOrder = newOrder,
            currentIndex = newCurrentIndex,
        )
    }

    data class QueueRemovalResult<T>(
        val state: QueueOrderState<T>,
        val removedIndices: List<Int>,
        val removedActive: Boolean,
        val nextActiveIndex: Int,
    )

    /**
     * Removes every item whose ID is in [removeIds] while preserving the exact relative
     * effective playback order of all remaining items.
     *
     * When the active track itself is removed and items remain, [nextActiveIndex] points to the
     * next surviving item in the effective playback order (wrapping around if needed).
     * When all items are removed, [nextActiveIndex] is `-1`.
     */
    fun <T> removeByIds(
        items: List<T>,
        currentIndex: Int,
        isShuffleEnabled: Boolean,
        shuffleOrder: IntArray,
        removeIds: Set<Long>,
        idSelector: (T) -> Long,
    ): QueueRemovalResult<T> {
        if (items.isEmpty() || removeIds.isEmpty()) {
            return QueueRemovalResult(
                state = QueueOrderState(
                    items = items,
                    shuffleOrder = if (isShuffleEnabled) normalizedShuffleOrder(items.size, shuffleOrder) else IntArray(0),
                    currentIndex = currentIndex,
                ),
                removedIndices = emptyList(),
                removedActive = false,
                nextActiveIndex = currentIndex,
            )
        }

        val removedIndices = ArrayList<Int>()
        val oldToNew = IntArray(items.size) { -1 }
        val newItems = ArrayList<T>(items.size)
        for (i in items.indices) {
            if (idSelector(items[i]) in removeIds) {
                removedIndices.add(i)
            } else {
                oldToNew[i] = newItems.size
                newItems.add(items[i])
            }
        }

        if (removedIndices.isEmpty()) {
            return QueueRemovalResult(
                state = QueueOrderState(
                    items = items,
                    shuffleOrder = if (isShuffleEnabled) normalizedShuffleOrder(items.size, shuffleOrder) else IntArray(0),
                    currentIndex = currentIndex,
                ),
                removedIndices = emptyList(),
                removedActive = false,
                nextActiveIndex = currentIndex,
            )
        }

        val removedActive = currentIndex in items.indices && oldToNew[currentIndex] < 0
        if (newItems.isEmpty()) {
            return QueueRemovalResult(
                state = QueueOrderState(
                    items = emptyList(),
                    shuffleOrder = IntArray(0),
                    currentIndex = -1,
                ),
                removedIndices = removedIndices,
                removedActive = removedActive,
                nextActiveIndex = -1,
            )
        }

        val effectiveOldOrder = if (isShuffleEnabled) {
            normalizedShuffleOrder(items.size, shuffleOrder)
        } else {
            IntArray(items.size) { it }
        }

        val nextActiveIndex = if (!removedActive && currentIndex in items.indices) {
            oldToNew[currentIndex]
        } else if (currentIndex in items.indices) {
            val activeEffPos = effectiveOldOrder.indexOf(currentIndex).coerceAtLeast(0)
            var found = -1
            for (step in 1 until effectiveOldOrder.size) {
                val candidateOld = effectiveOldOrder[(activeEffPos + step) % effectiveOldOrder.size]
                val mapped = oldToNew[candidateOld]
                if (mapped >= 0) {
                    found = mapped
                    break
                }
            }
            if (found >= 0) found else 0
        } else {
            0
        }

        val newShuffleOrder = if (isShuffleEnabled) {
            val updated = IntArray(newItems.size)
            var writePos = 0
            for (oldIdx in effectiveOldOrder) {
                val mapped = oldToNew[oldIdx]
                if (mapped >= 0) {
                    updated[writePos++] = mapped
                }
            }
            updated
        } else {
            IntArray(0)
        }

        return QueueRemovalResult(
            state = QueueOrderState(
                items = newItems,
                shuffleOrder = newShuffleOrder,
                currentIndex = nextActiveIndex,
            ),
            removedIndices = removedIndices,
            removedActive = removedActive,
            nextActiveIndex = nextActiveIndex,
        )
    }

    /**
     * Moves an item from [fromDisplayPos] to [toDisplayPos] inside the **current effective order**
     * (wrapping around from the currently playing track if [rotateFromCurrent] is `true`).
     *
     * When shuffle is enabled, `items` itself is NOT rebuilt — only `shuffleOrder` is updated
     * in place so all remaining shuffled items stay in their exact order!
     */
    fun <T> moveInEffectiveOrder(
        items: List<T>,
        currentIndex: Int,
        isShuffleEnabled: Boolean,
        shuffleOrder: IntArray,
        fromDisplayPos: Int,
        toDisplayPos: Int,
        rotateFromCurrent: Boolean = false,
    ): QueueOrderState<T> {
        if (items.size <= 1 ||
            fromDisplayPos == toDisplayPos ||
            fromDisplayPos !in items.indices ||
            toDisplayPos !in items.indices
        ) {
            return QueueOrderState(
                items = items,
                shuffleOrder = if (isShuffleEnabled) normalizedShuffleOrder(items.size, shuffleOrder) else IntArray(0),
                currentIndex = currentIndex,
            )
        }

        if (!isShuffleEnabled) {
            val effectiveIndices = buildEffectiveQueueIndices(
                size = items.size,
                currentIndex = currentIndex,
                isShuffleEnabled = false,
                shuffleOrder = IntArray(0),
                rotateFromCurrent = rotateFromCurrent,
            )
            val fromReal = effectiveIndices[fromDisplayPos]
            val toReal = effectiveIndices[toDisplayPos]
            val updated = items.toMutableList().apply {
                val moved = removeAt(fromReal)
                add(toReal, moved)
            }
            val newCurrentIndex = when {
                currentIndex == fromReal -> toReal
                fromReal < currentIndex && toReal >= currentIndex -> currentIndex - 1
                fromReal > currentIndex && toReal <= currentIndex -> currentIndex + 1
                else -> currentIndex
            }
            return QueueOrderState(
                items = updated,
                shuffleOrder = IntArray(0),
                currentIndex = newCurrentIndex,
            )
        }

        val normalized = normalizedShuffleOrder(items.size, shuffleOrder).toMutableList()
        if (rotateFromCurrent && currentIndex in items.indices) {
            val currentPos = normalized.indexOf(currentIndex).coerceAtLeast(0)
            val rotated = ArrayList<Int>(normalized.size)
            for (i in normalized.indices) {
                rotated.add(normalized[(currentPos + i) % normalized.size])
            }
            val moved = rotated.removeAt(fromDisplayPos)
            rotated.add(toDisplayPos, moved)
            return QueueOrderState(
                items = items,
                shuffleOrder = rotated.toIntArray(),
                currentIndex = currentIndex,
            )
        }

        val moved = normalized.removeAt(fromDisplayPos)
        normalized.add(toDisplayPos, moved)
        return QueueOrderState(
            items = items,
            shuffleOrder = normalized.toIntArray(),
            currentIndex = currentIndex,
        )
    }

    /**
     * Returns the raw queue indices in actual playback order.
     * When [rotateFromCurrent] is `true`, the currently playing index is placed at position `0`,
     * followed immediately by upcoming items in the exact order they will play.
     */
    fun buildEffectiveQueueIndices(
        size: Int,
        currentIndex: Int,
        isShuffleEnabled: Boolean,
        shuffleOrder: IntArray,
        rotateFromCurrent: Boolean = true,
    ): List<Int> {
        if (size <= 0) return emptyList()
        val baseOrder = if (isShuffleEnabled && isPermutation(shuffleOrder, size)) {
            shuffleOrder
        } else {
            IntArray(size) { it }
        }
        if (!rotateFromCurrent || currentIndex !in 0 until size) {
            return baseOrder.toList()
        }
        val activePos = baseOrder.indexOf(currentIndex)
        if (activePos <= 0) return baseOrder.toList()

        val rotated = ArrayList<Int>(size)
        for (i in 0 until size) {
            rotated.add(baseOrder[(activePos + i) % size])
        }
        return rotated
    }

    /**
     * UI helper returning `IndexedValue(realQueueIndex, track)` starting from [currentTrackId]
     * followed by upcoming tracks in the actual playback order.
     */
    fun buildDisplayOrderFromCurrent(
        queue: List<MediaTrack>,
        currentTrackId: Long?,
        isShuffleEnabled: Boolean,
        shuffleOrder: List<Int>,
    ): List<IndexedValue<MediaTrack>> {
        if (queue.isEmpty()) return emptyList()
        val currentRealIndex = currentTrackId?.let { id ->
            queue.indexOfFirst { it.id == id }
        } ?: -1
        val orderIndices = buildEffectiveQueueIndices(
            size = queue.size,
            currentIndex = currentRealIndex,
            isShuffleEnabled = isShuffleEnabled,
            shuffleOrder = shuffleOrder.toIntArray(),
            rotateFromCurrent = currentRealIndex >= 0,
        )
        return orderIndices.map { realIndex -> IndexedValue(realIndex, queue[realIndex]) }
    }

    /**
     * UI helper returning `IndexedValue(realQueueIndex, track)` in the **unrotated** effective
     * playback order so previously played tracks appear above the current track (history),
     * followed by the active track, followed by upcoming tracks.
     */
    fun buildDisplayOrderWithHistory(
        queue: List<MediaTrack>,
        currentTrackId: Long?,
        isShuffleEnabled: Boolean,
        shuffleOrder: List<Int>,
    ): List<IndexedValue<MediaTrack>> {
        if (queue.isEmpty()) return emptyList()
        val currentRealIndex = currentTrackId?.let { id ->
            queue.indexOfFirst { it.id == id }
        } ?: -1
        val orderIndices = buildEffectiveQueueIndices(
            size = queue.size,
            currentIndex = currentRealIndex,
            isShuffleEnabled = isShuffleEnabled,
            shuffleOrder = shuffleOrder.toIntArray(),
            rotateFromCurrent = false,
        )
        return orderIndices.map { realIndex -> IndexedValue(realIndex, queue[realIndex]) }
    }

    /**
     * Computes a guaranteed non-negative `(firstVisibleItemIndex, firstVisibleItemScrollOffset)`
     * pair that positions [activeDisplayIndex] at the vertical center of a list viewport.
     */
    fun computeCenteredScrollPosition(
        activeDisplayIndex: Int,
        viewportHeightPx: Int,
        itemHeightPx: Int,
        extraHeightBeforeActivePx: Int = 0,
    ): Pair<Int, Int> {
        if (activeDisplayIndex <= 0) return 0 to 0
        if (viewportHeightPx <= 0 || itemHeightPx <= 0) return activeDisplayIndex to 0

        val desiredTopPx = ((viewportHeightPx - itemHeightPx) / 2f).coerceAtLeast(0f)
        val extra = extraHeightBeforeActivePx.coerceAtLeast(0)
        val activeTopFromStartPx = activeDisplayIndex * itemHeightPx + extra
        val desiredScrollPx = (activeTopFromStartPx - desiredTopPx).coerceAtLeast(0f)
        if (desiredScrollPx <= 0f) return 0 to 0

        val firstItemTotalHeight = itemHeightPx + extra
        return if (desiredScrollPx < firstItemTotalHeight) {
            0 to desiredScrollPx.toInt().coerceAtLeast(0)
        } else {
            val afterFirst = desiredScrollPx - firstItemTotalHeight
            val additionalItems = (afterFirst / itemHeightPx).toInt()
            val index = (1 + additionalItems).coerceAtMost(activeDisplayIndex)
            val offset = (afterFirst - additionalItems * itemHeightPx).toInt().coerceAtLeast(0)
            index to offset
        }
    }

    /**
     * Generates stable, collision-free keys for a `LazyColumn` of queue tracks.
     * Unique track IDs keep the exact same key (`"<id>#0"`) across sequential drags so
     * Compose does not dispose the dragged row and cancel the active pointer gesture.
     * Repeated track IDs receive distinct occurrence suffixes (`#0`, `#1`, ...).
     */
    fun buildStableDragKeys(tracks: List<MediaTrack>): List<String> {
        if (tracks.isEmpty()) return emptyList()
        val seenCounts = HashMap<Long, Int>(tracks.size)
        return tracks.map { track ->
            val occurrence = seenCounts[track.id] ?: 0
            seenCounts[track.id] = occurrence + 1
            "${track.id}#$occurrence"
        }
    }

    /**
     * Computes the per-frame auto-scroll delta (px) while dragging a queue item near the top or
     * bottom edge of the viewport. Returns negative values to scroll up, positive to scroll down,
     * and `0f` when inside the neutral middle band or unable to scroll in that direction.
     */
    fun computeDragAutoScrollDelta(
        pointerY: Float,
        viewportTopY: Float,
        viewportBottomY: Float,
        edgeZonePx: Float,
        maxStepPx: Float,
        canScrollBackward: Boolean,
        canScrollForward: Boolean,
    ): Float {
        if (edgeZonePx <= 0f || maxStepPx <= 0f || viewportBottomY <= viewportTopY) return 0f
        val topThreshold = viewportTopY + edgeZonePx
        val bottomThreshold = viewportBottomY - edgeZonePx
        return when {
            pointerY < topThreshold && canScrollBackward -> {
                val intensity = ((topThreshold - pointerY) / edgeZonePx).coerceIn(0f, 1f)
                -maxStepPx * intensity
            }
            pointerY > bottomThreshold && canScrollForward -> {
                val intensity = ((pointerY - bottomThreshold) / edgeZonePx).coerceIn(0f, 1f)
                maxStepPx * intensity
            }
            else -> 0f
        }
    }

    /**
     * Resolves the post-removal index (in the shortened list of size `size - 1`) that should
     * become active when removing [removeIndex] from a queue of [size] items.
     *
     * When [removeIndex] is the currently playing item, this advances to the NEXT track in the
     * effective playback order (wrapping around if needed) so shuffle and sequential queues both
     * play the exact expected next song. Returns `-1` when removing the last remaining item.
     */
    fun resolveNextActiveAfterRemoval(
        size: Int,
        currentIndex: Int,
        isShuffleEnabled: Boolean,
        shuffleOrder: IntArray,
        removeIndex: Int,
    ): Int {
        if (size <= 1 || removeIndex !in 0 until size) {
            return if (size <= 1) -1 else currentIndex.coerceIn(0, size - 1)
        }
        val newSize = size - 1
        if (currentIndex !in 0 until size) return 0
        if (removeIndex != currentIndex) {
            return if (removeIndex < currentIndex) currentIndex - 1 else currentIndex
        }
        val effectiveOldOrder = if (isShuffleEnabled && isPermutation(shuffleOrder, size)) {
            shuffleOrder
        } else {
            IntArray(size) { it }
        }
        val activeEffPos = effectiveOldOrder.indexOf(currentIndex).coerceAtLeast(0)
        val nextOldIndex = effectiveOldOrder[(activeEffPos + 1) % size]
        val mapped = if (nextOldIndex > removeIndex) nextOldIndex - 1 else nextOldIndex
        return mapped.coerceIn(0, newSize - 1)
    }

    /**
     * Restores a previously removed queue item back to its exact original raw position
     * [rawIndex] and (when [isShuffleEnabled] is `true`) its exact original shuffle position
     * [shuffleDisplayPos] without disturbing the currently playing track or relative order of
     * any other item.
     */
    fun <T> restoreItemAtPosition(
        items: List<T>,
        currentIndex: Int,
        isShuffleEnabled: Boolean,
        shuffleOrder: IntArray,
        item: T,
        rawIndex: Int,
        shuffleDisplayPos: Int,
    ): QueueOrderState<T> {
        val insertRawIndex = rawIndex.coerceIn(0, items.size)
        val newItems = items.toMutableList().apply { add(insertRawIndex, item) }
        val newCurrentIndex = when {
            items.isEmpty() -> insertRawIndex
            currentIndex < 0 -> insertRawIndex
            insertRawIndex <= currentIndex -> (currentIndex + 1).coerceAtMost(newItems.lastIndex)
            else -> currentIndex.coerceAtMost(newItems.lastIndex)
        }
        if (!isShuffleEnabled) {
            return QueueOrderState(
                items = newItems,
                shuffleOrder = IntArray(0),
                currentIndex = newCurrentIndex,
            )
        }
        val shiftedOrder = if (items.isEmpty()) {
            ArrayList<Int>(1)
        } else {
            val baseOrder = normalizedShuffleOrder(items.size, shuffleOrder)
            ArrayList<Int>(newItems.size).apply {
                for (oldIdx in baseOrder) {
                    add(if (oldIdx >= insertRawIndex) oldIdx + 1 else oldIdx)
                }
            }
        }
        val insertShufflePos = if (shuffleDisplayPos >= 0) {
            shuffleDisplayPos.coerceIn(0, shiftedOrder.size)
        } else {
            insertRawIndex.coerceIn(0, shiftedOrder.size)
        }
        shiftedOrder.add(insertShufflePos, insertRawIndex)
        return QueueOrderState(
            items = newItems,
            shuffleOrder = shiftedOrder.toIntArray(),
            currentIndex = newCurrentIndex,
        )
    }
}
