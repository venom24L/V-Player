package com.vplayer.feature.player

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vplayer.core.designsystem.R as DsR
import com.vplayer.core.designsystem.components.DottedDivider
import com.vplayer.core.designsystem.components.NothingIconButton
import com.vplayer.core.designsystem.components.NothingPillTab
import com.vplayer.core.designsystem.components.NothingPillTabActiveStyle
import com.vplayer.core.designsystem.components.NothingStatusDot
import com.vplayer.core.designsystem.components.formatDurationMs
import com.vplayer.core.designsystem.theme.LocalAnimationsEnabled
import com.vplayer.core.designsystem.theme.VPlayerMonoDetailStyle
import com.vplayer.core.designsystem.theme.VPlayerMotion
import com.vplayer.core.designsystem.theme.VPlayerThemeExtras
import kotlinx.coroutines.delay

private const val AUTO_SCROLL_RESUME_DELAY_MS = 3_000L

/**
 * Nothing OS synchronized lyrics BottomSheet:
 * - Active line: large crisp white text with a small Nothing red dot beside it.
 * - Previous & upcoming lines: muted (#4D4D4D).
 * - Smooth auto-scroll centered in the viewport; pauses automatically for 3 seconds on user scroll.
 * - Tap any synced line to seek immediately.
 * - Monospace empty state with SAF manual `.lrc` picker and folder access buttons.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LyricsSheet(
    lyrics: List<LyricLine>,
    isLoading: Boolean,
    currentPositionMs: Long,
    errorMessage: String? = null,
    onSeekTo: (Long) -> Unit,
    onPickManualLrc: () -> Unit,
    onGrantFolderAccess: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val listState = rememberLazyListState()
    val animationsEnabled = LocalAnimationsEnabled.current

    var autoScrollPaused by remember { mutableStateOf(false) }
    var lastUserScrollToken by remember { mutableLongStateOf(0L) }

    val hasSyncedLines = remember(lyrics) { lyrics.any { it.isSynced } }
    val activeIndex = remember(lyrics, currentPositionMs, hasSyncedLines) {
        if (!hasSyncedLines) {
            -1
        } else {
            lyrics.indexOfLast { line -> line.isSynced && line.timeMs <= currentPositionMs }
        }
    }

    // Resume auto-scroll exactly 3 seconds after the user's most recent manual scroll.
    LaunchedEffect(lastUserScrollToken) {
        if (lastUserScrollToken > 0L) {
            autoScrollPaused = true
            delay(AUTO_SCROLL_RESUME_DELAY_MS)
            autoScrollPaused = false
        }
    }

    // Detect real user drag/fling scroll via NestedScrollSource.UserInput (never triggered by programmatic auto-scroll).
    val userScrollDetector = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y != 0f) {
                    lastUserScrollToken = System.nanoTime()
                }
                return Offset.Zero
            }
        }
    }

    // Smoothly center the currently active line inside the visible viewport.
    LaunchedEffect(activeIndex, autoScrollPaused, lyrics.size, animationsEnabled) {
        if (!autoScrollPaused && activeIndex in lyrics.indices) {
            val viewportHeight = listState.layoutInfo.viewportSize.height
            val estimatedHalfItem = listState.layoutInfo.visibleItemsInfo
                .firstOrNull { it.index == activeIndex }
                ?.size
                ?.div(2)
                ?: 48
            val centerOffset = if (viewportHeight > 0) {
                -(viewportHeight / 2) + estimatedHalfItem
            } else {
                0
            }
            if (animationsEnabled) {
                listState.animateScrollToItem(index = activeIndex, scrollOffset = centerOffset)
            } else {
                listState.scrollToItem(index = activeIndex, scrollOffset = centerOffset)
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 320.dp, max = 540.dp)
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp)
                .testTag("lyrics_sheet"),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Header with quick SAF pickers (manual .lrc file & persistent folder access)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(DsR.string.lyrics_title),
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    if (autoScrollPaused && hasSyncedLines) {
                        Text(
                            text = stringResource(DsR.string.lyrics_auto_scroll_paused),
                            style = VPlayerMonoDetailStyle.copy(
                                textDirection = TextDirection.ContentOrRtl,
                            ),
                            color = VPlayerThemeExtras.colors.textMuted,
                            modifier = Modifier.testTag("lyrics_scroll_paused_label"),
                        )
                    }
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    NothingIconButton(
                        icon = Icons.Rounded.CreateNewFolder,
                        contentDescription = stringResource(DsR.string.lyrics_cd_grant_folder),
                        visualSize = 40.dp,
                        iconSize = 18.dp,
                        onClick = onGrantFolderAccess,
                        testTag = "lyrics_header_grant_folder",
                    )
                    NothingIconButton(
                        icon = Icons.Rounded.Description,
                        contentDescription = stringResource(DsR.string.lyrics_cd_pick_manual),
                        visualSize = 40.dp,
                        iconSize = 18.dp,
                        onClick = onPickManualLrc,
                        testTag = "lyrics_header_pick_manual",
                    )
                }
            }

            DottedDivider()

            if (!errorMessage.isNullOrBlank()) {
                Text(
                    text = errorMessage,
                    style = VPlayerMonoDetailStyle.copy(
                        textDirection = TextDirection.ContentOrRtl,
                    ),
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            when {
                isLoading -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(220.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            CircularProgressIndicator(
                                color = MaterialTheme.colorScheme.onBackground,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(26.dp),
                            )
                            Text(
                                text = stringResource(DsR.string.lyrics_loading),
                                style = VPlayerMonoDetailStyle.copy(
                                    textDirection = TextDirection.ContentOrRtl,
                                ),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                lyrics.isEmpty() -> {
                    EmptyLyricsState(
                        onPickManualLrc = onPickManualLrc,
                        onGrantFolderAccess = onGrantFolderAccess,
                    )
                }

                else -> {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .nestedScroll(userScrollDetector)
                            .testTag("lyrics_lazy_column"),
                        contentPadding = PaddingValues(vertical = 80.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        itemsIndexed(
                            items = lyrics,
                            key = { index, line -> "${line.timeMs}_$index" },
                        ) { index, line ->
                            val isActive = index == activeIndex
                            LyricLineRow(
                                line = line,
                                isActive = isActive,
                                onClick = {
                                    if (line.isSynced) {
                                        lastUserScrollToken = 0L
                                        autoScrollPaused = false
                                        onSeekTo(line.timeMs)
                                    }
                                },
                                testTag = "lyric_line_$index",
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LyricLineRow(
    line: LyricLine,
    isActive: Boolean,
    onClick: () -> Unit,
    testTag: String,
) {
    val animationsEnabled = LocalAnimationsEnabled.current
    val activeColor = MaterialTheme.colorScheme.onBackground
    val inactiveColor = VPlayerThemeExtras.colors.textMuted
    val lineColor by animateColorAsState(
        targetValue = if (isActive) activeColor else inactiveColor,
        animationSpec = VPlayerMotion.stateColorSpec(animationsEnabled),
        label = "lyric_line_color",
    )
    val lineAlphaState = animateFloatAsState(
        targetValue = if (isActive) 1f else 0.72f,
        animationSpec = VPlayerMotion.stateFloatSpec(animationsEnabled),
        label = "lyric_line_alpha",
    )
    val dotRevealState = animateFloatAsState(
        targetValue = if (isActive) 1f else 0f,
        animationSpec = VPlayerMotion.stateFloatSpec(animationsEnabled),
        label = "lyric_active_dot",
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer { alpha = lineAlphaState.value }
            .clip(RoundedCornerShape(10.dp))
            .clickable(enabled = line.isSynced, role = Role.Button, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 6.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (isActive) {
            NothingStatusDot(
                isActive = true,
                contentDescription = stringResource(DsR.string.lyrics_active_dot_cd),
                size = 8.dp,
                modifier = Modifier.graphicsLayer {
                    val p = dotRevealState.value
                    alpha = p
                    val s = 0.6f + 0.4f * p
                    scaleX = s
                    scaleY = s
                },
            )
            Spacer(modifier = Modifier.width(10.dp))
        }

        Text(
            text = line.text,
            style = if (isActive) {
                MaterialTheme.typography.headlineSmall.copy(
                    fontSize = 21.sp,
                    lineHeight = 30.sp,
                    fontWeight = FontWeight.Bold,
                    textDirection = TextDirection.ContentOrRtl,
                )
            } else {
                MaterialTheme.typography.bodyLarge.copy(
                    fontSize = 16.sp,
                    lineHeight = 24.sp,
                    textDirection = TextDirection.ContentOrRtl,
                )
            },
            color = lineColor,
            modifier = Modifier.weight(1f),
        )

        if (isActive && line.isSynced) {
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = formatDurationMs(line.timeMs),
                style = VPlayerMonoDetailStyle,
                color = inactiveColor,
            )
        }
    }
}

@Composable
private fun EmptyLyricsState(
    onPickManualLrc: () -> Unit,
    onGrantFolderAccess: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 20.dp)
            .testTag("lyrics_empty_state"),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            color = MaterialTheme.colorScheme.background,
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.MusicNote,
                    contentDescription = stringResource(DsR.string.lyrics_empty_title),
                    tint = VPlayerThemeExtras.colors.textMuted,
                    modifier = Modifier.size(30.dp),
                )
                Text(
                    text = stringResource(DsR.string.lyrics_empty_title),
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontSize = 14.sp,
                        textDirection = TextDirection.ContentOrRtl,
                    ),
                    color = MaterialTheme.colorScheme.onBackground,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = stringResource(DsR.string.lyrics_empty_subtitle),
                    style = VPlayerMonoDetailStyle.copy(
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        textDirection = TextDirection.ContentOrRtl,
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )

                Spacer(modifier = Modifier.height(4.dp))

                NothingPillTab(
                    label = stringResource(DsR.string.lyrics_pick_manual_button),
                    isSelected = true,
                    activeStyle = NothingPillTabActiveStyle.FILLED_WHITE,
                    onClick = onPickManualLrc,
                    testTag = "lyrics_pick_manual_button",
                )

                NothingPillTab(
                    label = stringResource(DsR.string.lyrics_grant_folder_button),
                    isSelected = true,
                    activeStyle = NothingPillTabActiveStyle.RED_OUTLINE,
                    onClick = onGrantFolderAccess,
                    testTag = "lyrics_grant_folder_button",
                )
            }
        }
    }
}
