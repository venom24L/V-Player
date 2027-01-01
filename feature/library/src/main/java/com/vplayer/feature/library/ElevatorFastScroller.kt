package com.vplayer.feature.library

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.vplayer.core.designsystem.components.VPlayerFastScroller

/**
 * Minimal edge pill fast scroller with no track, rail line, or arrows.
 * Delegates to the shared [VPlayerFastScroller] in `:core:designsystem`.
 */
@Composable
internal fun ElevatorFastScroller(
    listState: LazyListState,
    itemCount: Int,
    modifier: Modifier = Modifier,
) {
    VPlayerFastScroller(
        listState = listState,
        itemCount = itemCount,
        modifier = modifier,
    )
}
