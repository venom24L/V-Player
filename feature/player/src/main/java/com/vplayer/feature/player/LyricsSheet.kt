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
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vplayer.core.designsystem.R as DsR
import com.vplayer.core.designsystem.components.ConfirmDeleteDialog
import com.vplayer.core.designsystem.components.DottedDivider
import com.vplayer.core.designsystem.components.NothingIconButton
import com.vplayer.core.designsystem.components.NothingPillTab
import com.vplayer.core.designsystem.components.NothingPillTabActiveStyle
import com.vplayer.core.designsystem.components.NothingStatusDot
import com.vplayer.core.designsystem.components.VPlayerFastScroller
import com.vplayer.core.designsystem.components.VPlayerUiIcons
import com.vplayer.core.designsystem.components.formatDurationMs
import com.vplayer.core.designsystem.theme.LocalAnimationsEnabled
import com.vplayer.core.designsystem.theme.VPlayerMotion
import com.vplayer.core.designsystem.theme.VPlayerThemeExtras
import com.vplayer.core.designsystem.theme.VPlayerThemeStyle
import kotlinx.coroutines.delay

private const val AUTO_SCROLL_RESUME_DELAY_MS = 3_000L

/**
 * Simplified Nothing OS lyrics BottomSheet:
 * - Empty state: strictly two buttons — "Upload file" (.lrc / .txt UTF-8) and "Paste lyrics".
 * - Synced lyrics (timestamps detected): highlights active line with red dot, auto-scrolls smoothly
 *   (pauses 3s on manual drag), and tap-to-seek.
 * - Plain lyrics (no timestamps): clean, high-contrast manual-scroll text honoring UTF-8 & Arabic RTL.
 * - Saved lyrics can be edited or deleted directly from the sheet header.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LyricsSheet(
    lyrics: List<LyricLine>,
    rawLyricsText: String = "",
    isLoading: Boolean,
    currentPositionMs: Long,
    errorMessage: String? = null,
    trackTitle: String? = null,
    onSeekTo: (Long) -> Unit,
    onUploadFile: () -> Unit,
    onSaveLyrics: (String) -> Unit,
    onDeleteLyrics: () -> Unit,
    onClearError: () -> Unit = {},
    onDismiss: () -> Unit,
    isPlaying: Boolean = true,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val listState = rememberLazyListState()
    val animationsEnabled = LocalAnimationsEnabled.current

    var autoScrollPaused by remember { mutableStateOf(false) }
    var lastUserScrollToken by remember { mutableLongStateOf(0L) }
    var showEditorDialog by remember { mutableStateOf(false) }
    var isEditingExisting by remember { mutableStateOf(false) }
    var showDeleteConfirmDialog by remember { mutableStateOf(false) }

    val hasLyrics = lyrics.isNotEmpty()
    val hasSyncedLines = remember(lyrics) { lyrics.any { it.isSynced } }
    val activeIndex = remember(lyrics, currentPositionMs, hasSyncedLines) {
        if (!hasSyncedLines) {
            -1
        } else {
            lyrics.indexOfLast { line -> line.isSynced && line.timeMs <= currentPositionMs }
        }
    }

    // Resume auto-scroll 3 seconds after the user's most recent manual scroll (synced mode only).
    LaunchedEffect(lastUserScrollToken, hasSyncedLines) {
        if (hasSyncedLines && lastUserScrollToken > 0L) {
            autoScrollPaused = true
            delay(AUTO_SCROLL_RESUME_DELAY_MS)
            autoScrollPaused = false
        }
    }

    // Detect real user drag/fling scroll via NestedScrollSource.UserInput.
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

    // Smoothly center the currently active line inside the visible viewport when synced.
    LaunchedEffect(activeIndex, autoScrollPaused, hasSyncedLines, lyrics.size, animationsEnabled) {
        if (hasSyncedLines && !autoScrollPaused && activeIndex in lyrics.indices) {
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
        shape = MaterialTheme.shapes.extraLarge,
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 320.dp, max = 560.dp)
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp)
                .testTag("lyrics_sheet"),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Clean header: shows Edit & Delete only when lyrics exist.
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(DsR.string.lyrics_title),
                        style = MaterialTheme.typography.headlineSmall.copy(
                            textDirection = TextDirection.ContentOrRtl,
                        ),
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    if (autoScrollPaused && hasSyncedLines) {
                        Text(
                            text = stringResource(DsR.string.lyrics_auto_scroll_paused),
                            style = VPlayerThemeExtras.textStyles.monoDetail.copy(
                                textDirection = TextDirection.ContentOrRtl,
                            ),
                            color = VPlayerThemeExtras.colors.textMuted,
                            modifier = Modifier.testTag("lyrics_scroll_paused_label"),
                        )
                    }
                }

                if (hasLyrics && !isLoading) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        NothingIconButton(
                            painter = painterResource(VPlayerUiIcons.Edit),
                            contentDescription = stringResource(DsR.string.lyrics_cd_edit),
                            visualSize = 40.dp,
                            iconSize = 18.dp,
                            onClick = {
                                onClearError()
                                isEditingExisting = true
                                showEditorDialog = true
                            },
                            testTag = "lyrics_edit_button",
                        )
                        NothingIconButton(
                            painter = painterResource(VPlayerUiIcons.Trash),
                            contentDescription = stringResource(DsR.string.lyrics_cd_delete),
                            visualSize = 40.dp,
                            iconSize = 18.dp,
                            onClick = {
                                onClearError()
                                showDeleteConfirmDialog = true
                            },
                            testTag = "lyrics_delete_button",
                        )
                    }
                }
            }

            DottedDivider()

            if (!errorMessage.isNullOrBlank()) {
                Text(
                    text = errorMessage,
                    style = VPlayerThemeExtras.textStyles.monoDetail.copy(
                        textDirection = TextDirection.ContentOrRtl,
                    ),
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("lyrics_error_message"),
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
                                style = VPlayerThemeExtras.textStyles.monoDetail.copy(
                                    textDirection = TextDirection.ContentOrRtl,
                                ),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                !hasLyrics -> {
                    EmptyLyricsState(
                        onUploadFile = {
                            onClearError()
                            onUploadFile()
                        },
                        onPasteLyrics = {
                            onClearError()
                            isEditingExisting = false
                            showEditorDialog = true
                        },
                    )
                }

                else -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false),
                    ) {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(
                                    if (hasSyncedLines) {
                                        Modifier.nestedScroll(userScrollDetector)
                                    } else {
                                        Modifier
                                    },
                                )
                                .testTag("lyrics_lazy_column"),
                        contentPadding = if (hasSyncedLines) {
                            PaddingValues(vertical = 80.dp)
                        } else {
                            PaddingValues(vertical = 12.dp)
                        },
                        verticalArrangement = Arrangement.spacedBy(if (hasSyncedLines) 14.dp else 10.dp),
                    ) {
                        itemsIndexed(
                            items = lyrics,
                            key = { index, line -> "${line.timeMs}_$index" },
                        ) { index, line ->
                            if (hasSyncedLines) {
                                val isActive = index == activeIndex
                                SyncedLyricLineRow(
                                    line = line,
                                    isActive = isActive,
                                    isPlaying = isPlaying,
                                    onClick = {
                                        if (line.isSynced) {
                                            lastUserScrollToken = 0L
                                            autoScrollPaused = false
                                            onSeekTo(line.timeMs)
                                        }
                                    },
                                    testTag = "lyric_line_$index",
                                )
                            } else {
                                PlainLyricLineRow(
                                    text = line.text,
                                    testTag = "lyric_line_$index",
                                )
                            }
                        }
                    }
                        VPlayerFastScroller(
                            listState = listState,
                            itemCount = lyrics.size,
                            modifier = Modifier.align(Alignment.CenterEnd),
                        )
                    }
                }
            }
        }
    }

    if (showEditorDialog) {
        val initialText = if (isEditingExisting) {
            rawLyricsText.ifBlank { lyrics.joinToString("\n") { it.text } }
        } else {
            ""
        }
        LyricsEditorDialog(
            title = stringResource(
                if (isEditingExisting) {
                    DsR.string.lyrics_editor_title_edit
                } else {
                    DsR.string.lyrics_editor_title_paste
                },
            ),
            initialText = initialText,
            onSave = { updatedText ->
                showEditorDialog = false
                lastUserScrollToken = 0L
                autoScrollPaused = false
                onSaveLyrics(updatedText)
            },
            onDismiss = { showEditorDialog = false },
        )
    }

    if (showDeleteConfirmDialog) {
        val message = if (!trackTitle.isNullOrBlank()) {
            stringResource(DsR.string.lyrics_delete_dialog_message_track, trackTitle)
        } else {
            stringResource(DsR.string.lyrics_delete_dialog_message)
        }
        ConfirmDeleteDialog(
            title = stringResource(DsR.string.lyrics_delete_dialog_title),
            message = message,
            confirmLabel = stringResource(DsR.string.ui_delete),
            cancelLabel = stringResource(DsR.string.ui_cancel),
            dialogTestTag = "lyrics_delete_confirm_dialog",
            confirmTestTag = "lyrics_delete_confirm_button",
            cancelTestTag = "lyrics_delete_cancel_button",
            onConfirm = {
                showDeleteConfirmDialog = false
                onDeleteLyrics()
            },
            onDismiss = { showDeleteConfirmDialog = false },
        )
    }
}

@Composable
private fun SyncedLyricLineRow(
    line: LyricLine,
    isActive: Boolean,
    isPlaying: Boolean,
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

    val isVelvet = VPlayerThemeExtras.themeStyle == VPlayerThemeStyle.VELVET_DUSK
    if (isVelvet) {
        val primaryColor = MaterialTheme.colorScheme.primary
        val activeColor = MaterialTheme.colorScheme.onBackground
        val inactiveColor = VPlayerThemeExtras.colors.textMuted
        val lineColor by animateColorAsState(
            targetValue = if (isActive) activeColor else inactiveColor,
            animationSpec = VPlayerMotion.stateColorSpec(animationsEnabled),
            label = "velvet_lyric_color",
        )
        val lineAlphaState = animateFloatAsState(
            targetValue = if (isActive) 1f else 0.56f,
            animationSpec = VPlayerMotion.stateFloatSpec(animationsEnabled),
            label = "velvet_lyric_alpha",
        )
        val scaleState = animateFloatAsState(
            targetValue = if (isActive) 1.0f else 0.94f,
            animationSpec = VPlayerMotion.stateFloatSpec(animationsEnabled),
            label = "velvet_lyric_scale",
        )
        val glowShape = RoundedCornerShape(24.dp)

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .graphicsLayer {
                    alpha = lineAlphaState.value
                    scaleX = scaleState.value
                    scaleY = scaleState.value
                }
                .then(
                    if (isActive) {
                        Modifier
                            .clip(glowShape)
                            .drawBehind {
                                drawRect(
                                    brush = Brush.radialGradient(
                                        colors = listOf(
                                            primaryColor.copy(alpha = 0.28f),
                                            primaryColor.copy(alpha = 0.12f),
                                            Color.Transparent,
                                        ),
                                        center = Offset(size.width / 2f, size.height / 2f),
                                        radius = (size.width * 0.62f).coerceAtLeast(1f),
                                    ),
                                )
                            }
                            .background(primaryColor.copy(alpha = 0.14f))
                            .border(
                                width = 1.dp,
                                color = primaryColor.copy(alpha = 0.42f),
                                shape = glowShape,
                            )
                    } else {
                        Modifier.clip(glowShape)
                    },
                )
                .clickable(enabled = line.isSynced, role = Role.Button, onClick = onClick)
                .padding(
                    horizontal = if (isActive) 20.dp else 12.dp,
                    vertical = if (isActive) 14.dp else 6.dp,
                )
                .testTag(testTag),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = line.text,
                    style = if (isActive) {
                        MaterialTheme.typography.headlineMedium.copy(
                            fontWeight = FontWeight.Bold,
                            lineHeight = 36.sp,
                            textDirection = TextDirection.ContentOrRtl,
                        )
                    } else {
                        MaterialTheme.typography.bodyLarge.copy(
                            textDirection = TextDirection.ContentOrRtl,
                        )
                    },
                    color = lineColor,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (isActive && line.isSynced) {
                    Text(
                        text = formatDurationMs(line.timeMs),
                        style = VPlayerThemeExtras.textStyles.monoDetail,
                        color = primaryColor.copy(alpha = 0.85f),
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
        return
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer { alpha = lineAlphaState.value }
            .clip(MaterialTheme.shapes.small)
            .clickable(enabled = line.isSynced, role = Role.Button, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 6.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (isActive) {
            NothingStatusDot(
                isActive = true,
                pulseWhenActive = isPlaying,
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
                    fontWeight = FontWeight.Bold,
                    textDirection = TextDirection.ContentOrRtl,
                )
            } else {
                MaterialTheme.typography.bodyLarge.copy(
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
                style = VPlayerThemeExtras.textStyles.monoDetail,
                color = inactiveColor,
            )
        }
    }
}

@Composable
private fun PlainLyricLineRow(
    text: String,
    testTag: String,
) {
    val isVelvet = VPlayerThemeExtras.themeStyle == VPlayerThemeStyle.VELVET_DUSK
    Text(
        text = text,
        style = MaterialTheme.typography.bodyLarge.copy(
            lineHeight = if (isVelvet) 28.sp else 24.sp,
            textDirection = TextDirection.ContentOrRtl,
        ),
        color = MaterialTheme.colorScheme.onBackground,
        textAlign = if (isVelvet) TextAlign.Center else TextAlign.Unspecified,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = if (isVelvet) 12.dp else 4.dp, vertical = if (isVelvet) 4.dp else 2.dp)
            .testTag(testTag),
    )
}

@Composable
private fun EmptyLyricsState(
    onUploadFile: () -> Unit,
    onPasteLyrics: () -> Unit,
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
            shape = MaterialTheme.shapes.medium,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.10f))
                        .border(
                            1.dp,
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.28f),
                            CircleShape,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = painterResource(VPlayerUiIcons.MusicNote),
                        contentDescription = stringResource(DsR.string.lyrics_empty_title),
                        tint = VPlayerThemeExtras.colors.readableAccentOnSurface,
                        modifier = Modifier.size(26.dp),
                    )
                }
                Text(
                    text = stringResource(DsR.string.lyrics_empty_title),
                    style = MaterialTheme.typography.labelLarge.copy(
                        textDirection = TextDirection.ContentOrRtl,
                    ),
                    color = MaterialTheme.colorScheme.onBackground,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = stringResource(DsR.string.lyrics_empty_subtitle),
                    style = VPlayerThemeExtras.textStyles.duration.copy(
                        textDirection = TextDirection.ContentOrRtl,
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )

                Spacer(modifier = Modifier.height(4.dp))

                NothingPillTab(
                    label = stringResource(DsR.string.lyrics_upload_file_button),
                    isSelected = true,
                    activeStyle = NothingPillTabActiveStyle.FILLED_WHITE,
                    onClick = onUploadFile,
                    testTag = "lyrics_upload_file_button",
                )

                NothingPillTab(
                    label = stringResource(DsR.string.lyrics_paste_button),
                    isSelected = true,
                    activeStyle = NothingPillTabActiveStyle.RED_OUTLINE,
                    onClick = onPasteLyrics,
                    testTag = "lyrics_paste_button",
                )
            }
        }
    }
}

@Composable
private fun LyricsEditorDialog(
    title: String,
    initialText: String,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var draft by remember(initialText) { mutableStateOf(initialText) }
    val canSave = draft.trim().isNotEmpty()

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        title = {
            Text(
                text = title,
                style = MaterialTheme.typography.headlineSmall.copy(
                    textDirection = TextDirection.ContentOrRtl,
                ),
                color = MaterialTheme.colorScheme.onBackground,
            )
        },
        text = {
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                placeholder = {
                    Text(
                        text = stringResource(DsR.string.lyrics_editor_hint),
                        style = MaterialTheme.typography.bodySmall.copy(
                            textDirection = TextDirection.ContentOrRtl,
                        ),
                        color = VPlayerThemeExtras.colors.textMuted,
                    )
                },
                textStyle = MaterialTheme.typography.bodyMedium.copy(
                    textDirection = TextDirection.ContentOrRtl,
                ),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = MaterialTheme.colorScheme.onBackground,
                    unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                    focusedTextColor = MaterialTheme.colorScheme.onBackground,
                    unfocusedTextColor = MaterialTheme.colorScheme.onBackground,
                    cursorColor = MaterialTheme.colorScheme.primary,
                ),
                minLines = 6,
                maxLines = 12,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 160.dp, max = 320.dp)
                    .testTag("lyrics_editor_input"),
            )
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(draft) },
                enabled = canSave,
                modifier = Modifier.testTag("lyrics_editor_save_button"),
            ) {
                Text(
                    text = stringResource(DsR.string.ui_save),
                    color = if (canSave) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        VPlayerThemeExtras.colors.textMuted
                    },
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("lyrics_editor_cancel_button"),
            ) {
                Text(
                    text = stringResource(DsR.string.ui_cancel),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
    )
}
