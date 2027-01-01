package com.vplayer.feature.video

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.vplayer.core.data.video.VideoItem
import com.vplayer.core.data.video.VideoThumbnailLoader
import com.vplayer.core.data.video.formatVideoFileSize
import com.vplayer.core.designsystem.R as DsR
import com.vplayer.core.designsystem.components.DottedDivider
import com.vplayer.core.designsystem.components.NothingSurfaceCard
import com.vplayer.core.designsystem.components.VPlayerFastScroller
import com.vplayer.core.designsystem.components.VPlayerUiIcons
import com.vplayer.core.designsystem.components.formatDurationMs
import com.vplayer.core.designsystem.theme.VPlayerThemeExtras

/**
 * Modal bottom sheet opened when the user swipes UP inside [VideoPlayerRoute].
 * Lists device videos so the user can jump directly to another clip without leaving the player.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VideoPlayerPlaylistSheet(
    videos: List<VideoItem>,
    currentVideoKey: String,
    onSelectVideo: (VideoItem) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = MaterialTheme.shapes.extraLarge,
        containerColor = MaterialTheme.colorScheme.surface,
        modifier = Modifier.testTag("video_player_list_sheet"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(bottom = 16.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(DsR.string.video_list_sheet_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = stringResource(DsR.string.video_folder_count_fmt, videos.size),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            DottedDivider(modifier = Modifier.padding(horizontal = 20.dp))

            if (videos.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 180.dp)
                        .padding(24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(DsR.string.video_empty_title),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                val listState = rememberLazyListState()
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp),
                ) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("video_player_sheet_list"),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                    items(videos, key = { it.stableKey }) { video ->
                        val isCurrent = video.stableKey == currentVideoKey
                        NothingSurfaceCard(
                            borderColor = if (isCurrent) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.outline
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelectVideo(video) }
                                .testTag("video_sheet_item_${video.id}"),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .width(88.dp)
                                        .aspectRatio(16f / 9f)
                                        .clip(MaterialTheme.shapes.small)
                                        .background(MaterialTheme.colorScheme.surfaceVariant),
                                ) {
                                    VideoSheetThumbnail(
                                        video = video,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                    Surface(
                                        color = Color.Black.copy(alpha = 0.78f),
                                        shape = MaterialTheme.shapes.extraSmall,
                                        modifier = Modifier
                                            .align(Alignment.BottomEnd)
                                            .padding(4.dp),
                                    ) {
                                        Text(
                                            text = formatDurationMs(video.durationMs),
                                            style = VPlayerThemeExtras.textStyles.duration.copy(
                                                textDirection = TextDirection.Ltr,
                                            ),
                                            color = Color.White,
                                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                                        )
                                    }
                                }
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(3.dp),
                                ) {
                                    Text(
                                        text = video.title,
                                        style = MaterialTheme.typography.titleSmall.copy(
                                            textDirection = TextDirection.ContentOrRtl,
                                        ),
                                        color = if (isCurrent) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurface
                                        },
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        if (isCurrent) {
                                            Surface(
                                                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
                                                shape = CircleShape,
                                                border = BorderStroke(
                                                    1.dp,
                                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.55f),
                                                ),
                                            ) {
                                                Text(
                                                    text = stringResource(DsR.string.video_list_now_playing),
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.primary,
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                                )
                                            }
                                        }
                                        if (video.folderName.isNotBlank()) {
                                            Text(
                                                text = video.folderName,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                    VPlayerFastScroller(
                        listState = listState,
                        itemCount = videos.size,
                        modifier = Modifier.align(Alignment.CenterEnd),
                    )
                }
            }
        }
    }
}

@Composable
private fun VideoSheetThumbnail(
    video: VideoItem,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var bitmap by remember(video.stableKey) {
        mutableStateOf<Bitmap?>(VideoThumbnailLoader.getCached(video.stableKey))
    }

    LaunchedEffect(video.stableKey) {
        if (bitmap == null || bitmap?.isRecycled == true) {
            bitmap = VideoThumbnailLoader.loadThumbnail(context, video)
        }
    }

    val currentBitmap = bitmap
    val imageBitmap = remember(currentBitmap) {
        if (currentBitmap != null && !currentBitmap.isRecycled) {
            runCatching { currentBitmap.asImageBitmap() }.getOrNull()
        } else {
            null
        }
    }
    if (imageBitmap != null && currentBitmap != null && !currentBitmap.isRecycled) {
        Image(
            bitmap = imageBitmap,
            contentDescription = video.title,
            contentScale = ContentScale.Crop,
            modifier = modifier,
        )
    } else {
        Box(
            modifier = modifier.background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painterResource(VPlayerUiIcons.Videocam),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

/**
 * Dialog for editing video title / filename cleanly via MediaStore (matching audio's Edit Info option).
 */
@Composable
internal fun VideoEditInfoDialog(
    initialTitle: String,
    isMp4: Boolean,
    isSaving: Boolean,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var titleInput by remember(initialTitle) { mutableStateOf(initialTitle) }

    Dialog(
        onDismissRequest = { if (!isSaving) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = MaterialTheme.shapes.large,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .testTag("video_edit_dialog"),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = stringResource(
                        if (isMp4) DsR.string.mp4_edit_title else DsR.string.video_edit_title,
                    ),
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                if (isMp4) {
                    Text(
                        text = stringResource(DsR.string.mp4_edit_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                OutlinedTextField(
                    value = titleInput,
                    onValueChange = { titleInput = it },
                    singleLine = true,
                    label = { Text(stringResource(DsR.string.mp4_edit_name_label)) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("video_edit_input"),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = onDismiss,
                        enabled = !isSaving,
                        modifier = Modifier.testTag("video_edit_cancel_button"),
                    ) {
                        Text(
                            text = stringResource(DsR.string.ui_cancel),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(
                        onClick = { onSave(titleInput) },
                        enabled = !isSaving && titleInput.isNotBlank(),
                        modifier = Modifier.testTag("video_edit_save_button"),
                    ) {
                        Text(
                            text = stringResource(DsR.string.mp4_edit_save),
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Detailed file metadata dialog for the playing video, mirroring Audio's File Info dialog.
 */
@Composable
internal fun VideoFileInfoDialog(
    video: VideoItem,
    fallbackDurationMs: Long,
    onDismiss: () -> Unit,
) {
    val effectiveDurationMs = video.durationMs.takeIf { it > 0L } ?: fallbackDurationMs
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        modifier = Modifier.testTag("video_info_dialog"),
        title = {
            Text(
                text = stringResource(DsR.string.info_title),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onBackground,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                VideoInfoRow(
                    label = stringResource(DsR.string.info_field_title),
                    value = video.title,
                )
                if (video.displayName.isNotBlank() && video.displayName != video.title) {
                    VideoInfoRow(
                        label = stringResource(DsR.string.mp4_edit_name_label),
                        value = video.displayName,
                        monospace = true,
                    )
                }
                if (video.mimeType.isNotBlank()) {
                    VideoInfoRow(
                        label = stringResource(DsR.string.info_field_format),
                        value = video.mimeType.uppercase(),
                        monospace = true,
                    )
                }
                if (video.width > 0 && video.height > 0) {
                    VideoInfoRow(
                        label = stringResource(DsR.string.info_field_resolution),
                        value = "${video.width} × ${video.height}",
                        monospace = true,
                    )
                }
                VideoInfoRow(
                    label = stringResource(DsR.string.info_field_duration),
                    value = formatDurationMs(effectiveDurationMs),
                    monospace = true,
                )
                if (video.sizeBytes > 0L) {
                    VideoInfoRow(
                        label = stringResource(DsR.string.info_field_size),
                        value = formatVideoFileSize(video.sizeBytes),
                        monospace = true,
                    )
                }
                val location = video.folderPath.ifBlank { video.folderName }
                if (location.isNotBlank()) {
                    VideoInfoRow(
                        label = stringResource(DsR.string.info_field_path),
                        value = location,
                        monospace = true,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("video_info_close_button"),
            ) {
                Text(
                    text = stringResource(DsR.string.ui_close),
                    color = MaterialTheme.colorScheme.onBackground,
                )
            }
        },
    )
}

@Composable
private fun VideoInfoRow(
    label: String,
    value: String,
    monospace: Boolean = false,
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = if (monospace) {
                MaterialTheme.typography.bodyMedium.copy(
                    fontFamily = VPlayerThemeExtras.fonts.mono,
                    textDirection = TextDirection.ContentOrLtr,
                )
            } else {
                MaterialTheme.typography.bodyMedium.copy(
                    textDirection = TextDirection.ContentOrRtl,
                )
            },
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
