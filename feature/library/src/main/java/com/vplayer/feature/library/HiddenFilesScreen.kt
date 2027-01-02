package com.vplayer.feature.library

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.data.video.VideoItem
import com.vplayer.core.data.video.VideoPlaybackStore
import com.vplayer.core.designsystem.R as DsR
import com.vplayer.core.designsystem.components.DottedDivider
import com.vplayer.core.designsystem.components.NothingDotGridBackground
import com.vplayer.core.designsystem.components.NothingIconButton
import com.vplayer.core.designsystem.components.NothingSurfaceCard
import com.vplayer.core.designsystem.components.VPlayerFastScroller
import com.vplayer.core.designsystem.components.VPlayerUiIcons
import com.vplayer.core.designsystem.components.formatDurationMs
import com.vplayer.core.designsystem.theme.VPlayerThemeExtras
import com.vplayer.core.designsystem.theme.resolveTrackTitleFontFamily
import kotlinx.coroutines.launch

/**
 * Stateful full-screen destination listing user-hidden audio tracks and app-hidden videos
 * so they can be restored anytime without touching device files.
 */
@Composable
fun HiddenFilesRoute(
    viewModel: LibraryViewModel,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val videoStore = remember(context) { VideoPlaybackStore.getInstance(context) }
    val hiddenTracks by viewModel.hiddenTracks.collectAsStateWithLifecycle()
    val hiddenVideos by videoStore.hiddenVideos.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        viewModel.refreshLibrary(initial = false, silent = true)
    }

    HiddenFilesScreen(
        hiddenTracks = hiddenTracks,
        hiddenVideos = hiddenVideos,
        snackbarHostState = snackbarHostState,
        listState = viewModel.hiddenFilesListState,
        onUnhideTrack = { track ->
            viewModel.unhideTrack(track.id)
            scope.launch {
                snackbarHostState.showSnackbar(
                    context.getString(DsR.string.lib_msg_track_restored),
                )
            }
        },
        onUnhideTracks = { tracks ->
            if (tracks.isNotEmpty()) {
                viewModel.unhideTracks(tracks.map { it.id })
                scope.launch {
                    val message = if (tracks.size == 1) {
                        context.getString(DsR.string.lib_msg_track_restored)
                    } else {
                        context.getString(DsR.string.hidden_files_unhide_many_fmt, tracks.size)
                    }
                    snackbarHostState.showSnackbar(message)
                }
            }
        },
        onUnhideVideo = { video ->
            videoStore.unhideVideo(video.stableKey)
            scope.launch {
                snackbarHostState.showSnackbar(
                    context.getString(DsR.string.hidden_video_restored),
                )
            }
        },
        onDismiss = onDismiss,
        modifier = modifier,
    )
}

@Composable
fun HiddenFilesScreen(
    hiddenTracks: List<MediaTrack>,
    hiddenVideos: List<VideoItem> = emptyList(),
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
    onUnhideTrack: (MediaTrack) -> Unit,
    onUnhideTracks: (List<MediaTrack>) -> Unit = { tracks -> tracks.forEach(onUnhideTrack) },
    onUnhideVideo: (VideoItem) -> Unit = {},
    onDismiss: () -> Unit,
    listState: LazyListState = rememberLazyListState(),
    modifier: Modifier = Modifier,
) {
    var selectedIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    val haptic = LocalHapticFeedback.current

    LaunchedEffect(hiddenTracks) {
        val visibleIds = hiddenTracks.mapTo(HashSet(hiddenTracks.size)) { it.id }
        val pruned = selectedIds.filterTo(HashSet()) { it in visibleIds }
        if (pruned.size != selectedIds.size) {
            selectedIds = pruned
        }
    }

    val selectedTracks = remember(hiddenTracks, selectedIds) {
        hiddenTracks.filter { it.id in selectedIds }
    }
    val allSelected = hiddenTracks.isNotEmpty() && selectedTracks.size == hiddenTracks.size
    val isCompletelyEmpty = hiddenTracks.isEmpty() && hiddenVideos.isEmpty()

    BackHandler {
        if (selectedIds.isNotEmpty()) {
            selectedIds = emptySet()
        } else {
            onDismiss()
        }
    }

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .testTag("hidden_files_screen"),
        containerColor = Color.Transparent,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { _ ->
        Box(modifier = Modifier.fillMaxSize()) {
            NothingDotGridBackground(modifier = Modifier.fillMaxSize())

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(
                        WindowInsets.safeDrawing.only(
                            WindowInsetsSides.Top + WindowInsetsSides.Horizontal,
                        ),
                    ),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    NothingIconButton(
                        painter = painterResource(VPlayerUiIcons.Back),
                        contentDescription = stringResource(DsR.string.hidden_files_cd_back),
                        visualSize = 40.dp,
                        iconSize = 20.dp,
                        onClick = {
                            if (selectedIds.isNotEmpty()) {
                                selectedIds = emptySet()
                            } else {
                                onDismiss()
                            }
                        },
                        testTag = "hidden_files_back_button",
                    )
                    Text(
                        text = stringResource(DsR.string.hidden_files_title),
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onBackground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (hiddenTracks.isNotEmpty()) {
                        NothingIconButton(
                            painter = painterResource(if (allSelected) VPlayerUiIcons.Deselect else VPlayerUiIcons.SelectAll),
                            contentDescription = stringResource(
                                if (allSelected) DsR.string.lib_deselect_all else DsR.string.lib_select_all,
                            ),
                            isActive = allSelected,
                            visualSize = 40.dp,
                            iconSize = 20.dp,
                            onClick = {
                                selectedIds = if (allSelected) {
                                    emptySet()
                                } else {
                                    hiddenTracks.mapTo(HashSet(hiddenTracks.size)) { it.id }
                                }
                            },
                            testTag = "hidden_files_select_all_button",
                        )
                    }
                }

                if (selectedTracks.isNotEmpty()) {
                    Surface(
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)),
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp)
                            .testTag("hidden_files_selection_bar"),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 4.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IconButton(
                                onClick = { selectedIds = emptySet() },
                                modifier = Modifier.testTag("hidden_files_selection_clear_button"),
                            ) {
                                Icon(
                                    painter = painterResource(VPlayerUiIcons.Close),
                                    contentDescription = stringResource(DsR.string.lib_cd_clear_selection),
                                    tint = MaterialTheme.colorScheme.onBackground,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            Text(
                                text = stringResource(DsR.string.lib_selected_count_fmt, selectedTracks.size),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onBackground,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            IconButton(
                                onClick = {
                                    selectedIds = if (allSelected) {
                                        emptySet()
                                    } else {
                                        hiddenTracks.mapTo(HashSet(hiddenTracks.size)) { it.id }
                                    }
                                },
                                modifier = Modifier.testTag("hidden_files_selection_toggle_all_button"),
                            ) {
                                Icon(
                                    painter = painterResource(
                                        if (allSelected) VPlayerUiIcons.Deselect else VPlayerUiIcons.SelectAll,
                                    ),
                                    contentDescription = stringResource(
                                        if (allSelected) DsR.string.lib_deselect_all else DsR.string.lib_select_all,
                                    ),
                                    tint = MaterialTheme.colorScheme.onBackground,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            Surface(
                                onClick = {
                                    val chosen = selectedTracks
                                    selectedIds = emptySet()
                                    onUnhideTracks(chosen)
                                },
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.background,
                                border = BorderStroke(1.dp, VPlayerThemeExtras.colors.accentRed),
                                modifier = Modifier
                                    .padding(end = 6.dp)
                                    .heightIn(min = 48.dp)
                                    .testTag("hidden_files_batch_unhide_button"),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Icon(
                                        painter = painterResource(VPlayerUiIcons.Visible),
                                        contentDescription = null,
                                        tint = VPlayerThemeExtras.colors.accentRed,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Text(
                                        text = stringResource(
                                            DsR.string.hidden_files_unhide_selected_fmt,
                                            selectedTracks.size,
                                        ),
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.onBackground,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                }

                DottedDivider(modifier = Modifier.padding(horizontal = 16.dp))

                if (isCompletelyEmpty) {
                    CenteredStateCard(
                        iconPainter = painterResource(VPlayerUiIcons.Hidden),
                        title = stringResource(DsR.string.hidden_files_empty_title),
                        subtitle = stringResource(DsR.string.hidden_files_empty_subtitle),
                        actionLabel = null,
                        onActionClick = null,
                        testTag = "hidden_files_empty_state",
                    )
                } else {
                    val selectionMode = selectedIds.isNotEmpty()
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .windowInsetsPadding(
                                WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom),
                            ),
                    ) {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier
                                .fillMaxSize()
                                .testTag("hidden_files_list"),
                        contentPadding = PaddingValues(
                            start = 16.dp,
                            end = 16.dp,
                            top = 14.dp,
                            bottom = 28.dp,
                        ),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (hiddenTracks.isNotEmpty()) {
                            item(key = "hidden_section_audio_header") {
                                Text(
                                    text = stringResource(DsR.string.hidden_section_audio),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier
                                        .padding(top = 2.dp, bottom = 2.dp)
                                        .testTag("hidden_section_audio_header"),
                                )
                            }
                            items(
                                items = hiddenTracks,
                                key = { "audio_${it.id}" },
                                contentType = { "hidden_track" },
                            ) { track ->
                                val isSelected = track.id in selectedIds
                                HiddenTrackRow(
                                    track = track,
                                    selectionMode = selectionMode,
                                    isSelected = isSelected,
                                    onToggleSelect = {
                                        selectedIds = if (isSelected) {
                                            selectedIds - track.id
                                        } else {
                                            selectedIds + track.id
                                        }
                                    },
                                    onLongClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        selectedIds = selectedIds + track.id
                                    },
                                    onUnhide = { onUnhideTrack(track) },
                                )
                            }
                        }

                        if (hiddenVideos.isNotEmpty()) {
                            item(key = "hidden_section_video_header") {
                                Text(
                                    text = stringResource(DsR.string.hidden_section_video),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier
                                        .padding(top = if (hiddenTracks.isNotEmpty()) 10.dp else 2.dp, bottom = 2.dp)
                                        .testTag("hidden_section_video_header"),
                                )
                            }
                            items(
                                items = hiddenVideos,
                                key = { "video_${it.stableKey}" },
                                contentType = { "hidden_video" },
                            ) { video ->
                                HiddenVideoRow(
                                    video = video,
                                    onUnhide = { onUnhideVideo(video) },
                                )
                            }
                        }
                    }
                        VPlayerFastScroller(
                            listState = listState,
                            modifier = Modifier.align(Alignment.CenterEnd),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HiddenVideoRow(
    video: VideoItem,
    onUnhide: () -> Unit,
) {
    NothingSurfaceCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("hidden_video_row_${video.id}"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .width(72.dp)
                    .aspectRatio(16f / 9f)
                    .clip(MaterialTheme.shapes.small),
            ) {
                VideoThumbnail(
                    video = video,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = video.title,
                    style = MaterialTheme.typography.titleSmall.copy(
                        textDirection = TextDirection.ContentOrRtl,
                    ),
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (video.folderName.isNotBlank()) {
                        Text(
                            text = video.folderName,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }
                    Text(
                        text = formatDurationMs(video.durationMs),
                        style = VPlayerThemeExtras.textStyles.duration,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }

            Surface(
                onClick = onUnhide,
                shape = CircleShape,
                color = MaterialTheme.colorScheme.background,
                border = BorderStroke(1.dp, VPlayerThemeExtras.colors.accentRed),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("hidden_video_unhide_${video.id}"),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        painter = painterResource(VPlayerUiIcons.Visible),
                        contentDescription = null,
                        tint = VPlayerThemeExtras.colors.accentRed,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = stringResource(DsR.string.hidden_files_unhide),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onBackground,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HiddenTrackRow(
    track: MediaTrack,
    selectionMode: Boolean,
    isSelected: Boolean,
    onToggleSelect: () -> Unit,
    onLongClick: () -> Unit,
    onUnhide: () -> Unit,
) {
    NothingSurfaceCard(
        borderColor = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = { if (selectionMode) onToggleSelect() },
                onLongClick = onLongClick,
            )
            .testTag("hidden_track_row_${track.id}"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (selectionMode) {
                SelectableCheckBadge(
                    isSelected = isSelected,
                    contentDescription = stringResource(
                        if (isSelected) DsR.string.lib_deselect_all else DsR.string.lib_select_all,
                    ),
                    modifier = Modifier.testTag("hidden_select_badge_${track.id}"),
                )
            }

            val isHearts = VPlayerThemeExtras.ornamentStyle == com.vplayer.core.designsystem.theme.VPlayerOrnamentStyle.HEARTS
            AlbumArtThumbnail(
                albumArtUri = track.albumArtUri,
                customCoverPath = track.coverPath,
                contentDescription = track.title,
                size = 44.dp,
                cornerRadius = if (isHearts) null else 8.dp,
            )

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                val defaultTitleFont = MaterialTheme.typography.titleSmall.fontFamily ?: androidx.compose.ui.text.font.FontFamily.Default
                Text(
                    text = track.title,
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontFamily = resolveTrackTitleFontFamily(track.fontKey, defaultTitleFont),
                        textDirection = TextDirection.ContentOrRtl,
                    ),
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = track.artist,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Text(
                        text = formatDurationMs(track.durationMs),
                        style = VPlayerThemeExtras.textStyles.duration,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }

            Surface(
                onClick = onUnhide,
                shape = CircleShape,
                color = MaterialTheme.colorScheme.background,
                border = BorderStroke(1.dp, VPlayerThemeExtras.colors.accentRed),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("hidden_unhide_${track.id}"),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        painter = painterResource(VPlayerUiIcons.Visible),
                        contentDescription = null,
                        tint = VPlayerThemeExtras.colors.accentRed,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = stringResource(DsR.string.hidden_files_unhide),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onBackground,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}
