package com.vplayer.feature.library

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.vplayer.core.designsystem.R as DsR
import com.vplayer.core.designsystem.theme.LocalAnimationsEnabled
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Elevator-style vertical fast scroller (Up arrow, draggable handle, Down arrow) that appears
 * strictly while scrolling or dragging and auto-hides shortly after scrolling stops.
 * Designed for instant jumping across large libraries with zero per-frame relayout.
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
        animationSpec = tween(durationMillis = if (animationsEnabled) 220 else 0),
        label = "elevator_scroller_alpha",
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
    val handleHeightDp = 42.dp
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

    val upCd = stringResource(DsR.string.lib_cd_fast_scroll_up)
    val downCd = stringResource(DsR.string.lib_cd_fast_scroll_down)
    val handleCd = stringResource(DsR.string.lib_cd_fast_scroll_handle)

    Box(
        modifier = modifier
            .fillMaxHeight()
            .padding(vertical = 12.dp, horizontal = 2.dp)
            .width(40.dp)
            .graphicsLayer { this.alpha = alpha }
            .testTag("fast_scroller"),
        contentAlignment = Alignment.Center,
    ) {
        if (alpha > 0.01f) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.7f)),
                tonalElevation = 0.dp,
                shadowElevation = 0.dp,
                modifier = Modifier
                    .fillMaxHeight()
                    .width(26.dp),
            ) {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    // Up arrow (scroll to top)
                    Box(
                        modifier = Modifier
                            .size(width = 26.dp, height = 30.dp)
                            .clip(RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp))
                            .semantics { contentDescription = upCd }
                            .clickable(role = Role.Button) {
                                scope.launch { listState.scrollToItem(0) }
                            }
                            .testTag("fast_scroller_up"),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.KeyboardArrowUp,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onBackground,
                            modifier = Modifier.size(18.dp),
                        )
                    }

                    // Draggable track & elevator handle
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .width(26.dp)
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
                        contentAlignment = Alignment.TopCenter,
                    ) {
                        // Subtle center rail line
                        Box(
                            modifier = Modifier
                                .fillMaxHeight()
                                .padding(vertical = 4.dp)
                                .width(2.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)),
                        )

                        val usable = (trackHeightPx - handleHeightPx).coerceAtLeast(0f)
                        val offsetY = (effectiveFraction * usable).roundToInt()

                        Box(
                            modifier = Modifier
                                .offset { IntOffset(x = 0, y = offsetY) }
                                .size(
                                    width = if (isDragging) 12.dp else 8.dp,
                                    height = handleHeightDp,
                                )
                                .clip(CircleShape)
                                .background(
                                    if (isDragging) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onBackground.copy(alpha = 0.78f)
                                    },
                                ),
                        )
                    }

                    // Down arrow (scroll to bottom)
                    Box(
                        modifier = Modifier
                            .size(width = 26.dp, height = 30.dp)
                            .clip(RoundedCornerShape(bottomStart = 14.dp, bottomEnd = 14.dp))
                            .semantics { contentDescription = downCd }
                            .clickable(role = Role.Button) {
                                scope.launch {
                                    listState.scrollToItem((itemCount - 1).coerceAtLeast(0))
                                }
                            }
                            .testTag("fast_scroller_down"),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.KeyboardArrowDown,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onBackground,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
    }
}

private const val AUTO_HIDE_DELAY_MS = 1_400L
