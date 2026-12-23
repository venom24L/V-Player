package com.vplayer.feature.library

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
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
import com.vplayer.core.designsystem.R as DsR
import com.vplayer.core.designsystem.theme.LocalAnimationsEnabled
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Minimal edge pill fast scroller with no track, rail line, or arrows.
 * Appears while scrolling or dragging, fades out 1 second after scrolling stops,
 * exposes a 48.dp touch target strictly when visible, and sits flush at the edge
 * so it never covers song titles. Uses GPU translationY for zero-relayout scrolling.
 */
@Composable
internal fun ElevatorFastScroller(
    listState: LazyListState,
    itemCount: Int,
    modifier: Modifier = Modifier,
) {
    val canScroll by remember(listState) {
        derivedStateOf { listState.canScrollForward || listState.canScrollBackward }
    }
    if (!canScroll || itemCount <= 1) return

    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val animationsEnabled = LocalAnimationsEnabled.current

    var isDragging by remember { mutableStateOf(false) }
    var isVisible by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    var trackHeightPx by remember { mutableFloatStateOf(0f) }

    val scrollInProgress = listState.isScrollInProgress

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

    val listFraction by remember(listState, itemCount) {
        derivedStateOf {
            val layoutInfo = listState.layoutInfo
            val visibleCount = layoutInfo.visibleItemsInfo.size.coerceAtLeast(1)
            val maxFirstIndex = (itemCount - visibleCount).coerceAtLeast(1)
            val firstIndex = listState.firstVisibleItemIndex.coerceIn(0, maxFirstIndex)
            val avgItemPx = layoutInfo.visibleItemsInfo
                .firstOrNull()
                ?.size
                ?.coerceAtLeast(1)
                ?: 1
            val subOffset = (listState.firstVisibleItemScrollOffset.toFloat() / avgItemPx).coerceIn(0f, 1f)
            ((firstIndex + subOffset) / maxFirstIndex.toFloat()).coerceIn(0f, 1f)
        }
    }

    val effectiveFraction = if (isDragging) dragFraction else listFraction
    val handleHeightDp = 44.dp
    val handleHeightPx = remember(density) { with(density) { handleHeightDp.toPx() } }

    fun jumpToFraction(fraction: Float) {
        val clamped = fraction.coerceIn(0f, 1f)
        dragFraction = clamped
        val layoutInfo = listState.layoutInfo
        val visibleCount = layoutInfo.visibleItemsInfo.size.coerceAtLeast(1)
        val maxFirstIndex = (itemCount - visibleCount).coerceAtLeast(0)
        val targetIndex = (clamped * maxFirstIndex).roundToInt().coerceIn(0, (itemCount - 1).coerceAtLeast(0))
        scope.launch {
            listState.scrollToItem(targetIndex)
        }
    }

    val handleCd = stringResource(DsR.string.lib_cd_fast_scroll_handle)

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
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .width(48.dp)
                    .onSizeChanged { trackHeightPx = it.height.toFloat() }
                    .pointerInput(itemCount) {
                        detectTapGestures { offset ->
                            val usable = (trackHeightPx - handleHeightPx).coerceAtLeast(1f)
                            val fraction = ((offset.y - handleHeightPx / 2f) / usable).coerceIn(0f, 1f)
                            isVisible = true
                            jumpToFraction(fraction)
                        }
                    }
                    .pointerInput(itemCount) {
                        detectVerticalDragGestures(
                            onDragStart = { startOffset ->
                                isDragging = true
                                isVisible = true
                                val usable = (trackHeightPx - handleHeightPx).coerceAtLeast(1f)
                                val fraction = ((startOffset.y - handleHeightPx / 2f) / usable).coerceIn(0f, 1f)
                                jumpToFraction(fraction)
                            },
                            onDragEnd = { isDragging = false },
                            onDragCancel = { isDragging = false },
                            onVerticalDrag = { change, _ ->
                                change.consume()
                                val usable = (trackHeightPx - handleHeightPx).coerceAtLeast(1f)
                                val fraction = ((change.position.y - handleHeightPx / 2f) / usable).coerceIn(0f, 1f)
                                jumpToFraction(fraction)
                            },
                        )
                    }
                    .semantics { contentDescription = handleCd }
                    .testTag("fast_scroller_thumb"),
                contentAlignment = Alignment.TopEnd,
            ) {
                Box(
                    modifier = Modifier
                        .padding(end = 2.dp)
                        .graphicsLayer {
                            val usable = (trackHeightPx - handleHeightPx).coerceAtLeast(0f)
                            translationY = effectiveFraction * usable
                        }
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

private const val AUTO_HIDE_DELAY_MS = 1_000L
