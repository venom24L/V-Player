package com.vplayer.core.designsystem.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.vplayer.core.designsystem.R
import com.vplayer.core.designsystem.theme.LocalAnimationsEnabled
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Interactive edge pill fast scroller for any [LazyListState] container.
 * Automatically appears whenever the list has scrollable overflow (`canScrollForward || canScrollBackward`),
 * supports touch and drag scrubbing via a 48.dp handle, and handles both large multi-item lists and
 * few-tall-item pages.
 */
@Composable
fun VPlayerFastScroller(
    listState: LazyListState,
    modifier: Modifier = Modifier,
    itemCount: Int? = null,
    enabled: Boolean = true,
) {
    if (!enabled) return

    val canScroll by remember(listState) {
        derivedStateOf { listState.canScrollForward || listState.canScrollBackward }
    }
    val effectiveCount = itemCount ?: listState.layoutInfo.totalItemsCount
    if (!canScroll || effectiveCount <= 0) return

    val scope = rememberCoroutineScope()
    val listFraction by remember(listState, effectiveCount) {
        derivedStateOf {
            val layoutInfo = listState.layoutInfo
            val visibleItems = layoutInfo.visibleItemsInfo
            if (visibleItems.isEmpty() || effectiveCount <= 0) return@derivedStateOf 0f
            if (!listState.canScrollBackward) return@derivedStateOf 0f
            if (!listState.canScrollForward) return@derivedStateOf 1f

            val visibleCount = visibleItems.size.coerceAtLeast(1)
            if (effectiveCount <= visibleCount) {
                val viewportHeight = (layoutInfo.viewportEndOffset - layoutInfo.viewportStartOffset).coerceAtLeast(1)
                val totalVisibleSpan = visibleItems.sumOf { it.size }
                val maxOverflow = (totalVisibleSpan - viewportHeight).coerceAtLeast(1)
                val scrolledTop = (-visibleItems.first().offset + layoutInfo.viewportStartOffset).coerceAtLeast(0)
                (scrolledTop.toFloat() / maxOverflow.toFloat()).coerceIn(0f, 1f)
            } else {
                val maxFirstIndex = (effectiveCount - visibleCount).coerceAtLeast(1)
                val firstIndex = listState.firstVisibleItemIndex.coerceIn(0, maxFirstIndex)
                val firstItemPx = visibleItems.first().size.coerceAtLeast(1)
                val subOffset = (listState.firstVisibleItemScrollOffset.toFloat() / firstItemPx).coerceIn(0f, 1f)
                ((firstIndex + subOffset) / maxFirstIndex.toFloat()).coerceIn(0f, 1f)
            }
        }
    }

    EdgePillScrollbarOverlay(
        scrollInProgress = listState.isScrollInProgress,
        scrollFraction = listFraction,
        scrubKey = effectiveCount,
        onScrubToFraction = { clamped ->
            val layoutInfo = listState.layoutInfo
            val visibleItems = layoutInfo.visibleItemsInfo
            val visibleCount = visibleItems.size.coerceAtLeast(1)
            val maxFirstIndex = (effectiveCount - visibleCount).coerceAtLeast(0)
            scope.launch {
                if (maxFirstIndex > 0) {
                    val targetIndex = (clamped * maxFirstIndex)
                        .roundToInt()
                        .coerceIn(0, (effectiveCount - 1).coerceAtLeast(0))
                    listState.scrollToItem(targetIndex)
                } else {
                    val viewportHeight = (layoutInfo.viewportEndOffset - layoutInfo.viewportStartOffset).coerceAtLeast(1)
                    val totalVisibleSpan = visibleItems.sumOf { it.size }
                    val maxOverflow = (totalVisibleSpan - viewportHeight).coerceAtLeast(0)
                    listState.scrollToItem(0, (clamped * maxOverflow).roundToInt())
                }
            }
        },
        modifier = modifier,
    )
}

/**
 * Interactive edge pill scrollbar for any [ScrollState] (`verticalScroll(...)`) container.
 * Automatically appears whenever `scrollState.maxValue > 0` and supports touch/drag scrubbing.
 */
@Composable
fun VPlayerVerticalScrollbar(
    scrollState: ScrollState,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    if (!enabled) return

    val canScroll by remember(scrollState) {
        derivedStateOf { scrollState.maxValue > 0 }
    }
    if (!canScroll) return

    val scope = rememberCoroutineScope()
    val scrollFraction by remember(scrollState) {
        derivedStateOf {
            val max = scrollState.maxValue
            if (max <= 0) 0f else (scrollState.value.toFloat() / max.toFloat()).coerceIn(0f, 1f)
        }
    }

    EdgePillScrollbarOverlay(
        scrollInProgress = scrollState.isScrollInProgress,
        scrollFraction = scrollFraction,
        scrubKey = scrollState.maxValue,
        onScrubToFraction = { clamped ->
            val max = scrollState.maxValue.coerceAtLeast(0)
            val targetPx = (clamped * max).roundToInt().coerceIn(0, max)
            scope.launch {
                scrollState.scrollTo(targetPx)
            }
        },
        modifier = modifier,
    )
}

@Composable
private fun EdgePillScrollbarOverlay(
    scrollInProgress: Boolean,
    scrollFraction: Float,
    scrubKey: Any?,
    onScrubToFraction: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val animationsEnabled = LocalAnimationsEnabled.current

    var isDragging by remember { mutableStateOf(false) }
    var isVisible by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    var trackHeightPx by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(scrollInProgress, isDragging) {
        if (scrollInProgress || isDragging) {
            isVisible = true
        } else if (isVisible) {
            delay(AUTO_HIDE_DELAY_MS)
            isVisible = false
        }
    }

    val alpha by animateFloatAsState(
        targetValue = if (isVisible) 1f else 0f,
        animationSpec = tween(durationMillis = if (animationsEnabled) 180 else 0),
        label = "pill_scroller_alpha",
    )

    val effectiveFraction = if (isDragging) dragFraction else scrollFraction
    val handleHeightDp = 44.dp
    val handleHeightPx = remember(density) { with(density) { handleHeightDp.toPx() } }

    fun jumpToFraction(fraction: Float) {
        val clamped = fraction.coerceIn(0f, 1f)
        dragFraction = clamped
        onScrubToFraction(clamped)
    }

    val handleCd = stringResource(R.string.lib_cd_fast_scroll_handle)

    Box(
        modifier = modifier
            .fillMaxHeight()
            .padding(vertical = 8.dp)
            .width(48.dp)
            .graphicsLayer { this.alpha = alpha }
            .testTag("fast_scroller"),
        contentAlignment = Alignment.TopEnd,
    ) {
        if (alpha > 0.01f) {
            val usable = (trackHeightPx - handleHeightPx).coerceAtLeast(0f)
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .width(48.dp)
                    .onSizeChanged { trackHeightPx = it.height.toFloat() },
                contentAlignment = Alignment.TopEnd,
            ) {
                // Focus the 48.dp touch target on the draggable pill handle itself so it never blocks unrelated clicks above or below it
                Box(
                    modifier = Modifier
                        .graphicsLayer {
                            translationY = effectiveFraction * usable
                        }
                        .size(width = 48.dp, height = handleHeightDp)
                        .pointerInput(scrubKey) {
                            detectVerticalDragGestures(
                                onDragStart = {
                                    isDragging = true
                                    isVisible = true
                                    dragFraction = effectiveFraction
                                },
                                onDragEnd = { isDragging = false },
                                onDragCancel = { isDragging = false },
                                onVerticalDrag = { change, dragAmount ->
                                    change.consume()
                                    val trackUsable = (trackHeightPx - handleHeightPx).coerceAtLeast(1f)
                                    val delta = dragAmount / trackUsable
                                    jumpToFraction(dragFraction + delta)
                                },
                            )
                        }
                        .semantics { contentDescription = handleCd }
                        .testTag("fast_scroller_thumb"),
                    contentAlignment = Alignment.CenterEnd,
                ) {
                    Box(
                        modifier = Modifier
                            .padding(end = 2.dp)
                            .size(
                                width = if (isDragging) 8.dp else 5.dp,
                                height = handleHeightDp,
                            )
                            .clip(CircleShape)
                            .background(
                                if (isDragging) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onBackground.copy(alpha = 0.72f)
                                },
                            ),
                    )
                }
            }
        }
    }
}

private const val AUTO_HIDE_DELAY_MS = 1_000L
