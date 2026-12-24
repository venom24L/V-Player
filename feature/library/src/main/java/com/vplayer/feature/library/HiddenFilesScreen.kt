package com.vplayer.feature.library

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.designsystem.R as DsR
import com.vplayer.core.designsystem.components.DottedDivider
import com.vplayer.core.designsystem.components.NothingDotGridBackground
import com.vplayer.core.designsystem.components.NothingIconButton
import com.vplayer.core.designsystem.components.NothingSurfaceCard
import com.vplayer.core.designsystem.components.formatDurationMs
import com.vplayer.core.designsystem.theme.VPlayerThemeExtras
import kotlinx.coroutines.launch

/**
 * Stateful full-screen destination listing user-hidden tracks so they can be restored anytime.
 */
@Composable
fun HiddenFilesRoute(
    viewModel: LibraryViewModel,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val hiddenTracks by viewModel.hiddenTracks.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    HiddenFilesScreen(
        hiddenTracks = hiddenTracks,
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
        onDismiss = onDismiss,
        modifier = modifier,
    )
}

@Composable
fun HiddenFilesScreen(
    hiddenTracks: List<MediaTrack>,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
    onUnhideTrack: (MediaTrack) -> Unit,
    onDismiss: () -> Unit,
    listState: LazyListState = rememberLazyListState(),
    modifier: Modifier = Modifier,
) {
    BackHandler(onBack = onDismiss)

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
                        icon = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = stringResource(DsR.string.hidden_files_cd_back),
                        visualSize = 40.dp,
                        iconSize = 20.dp,
                        onClick = onDismiss,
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
                }

                DottedDivider(modifier = Modifier.padding(horizontal = 16.dp))

                if (hiddenTracks.isEmpty()) {
                    CenteredStateCard(
                        icon = Icons.Rounded.VisibilityOff,
                        title = stringResource(DsR.string.hidden_files_empty_title),
                        subtitle = stringResource(DsR.string.hidden_files_empty_subtitle),
                        actionLabel = null,
                        onActionClick = null,
                        testTag = "hidden_files_empty_state",
                    )
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .windowInsetsPadding(
                                WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom),
                            )
                            .testTag("hidden_files_list"),
                        contentPadding = PaddingValues(
                            start = 16.dp,
                            end = 16.dp,
                            top = 14.dp,
                            bottom = 28.dp,
                        ),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(
                            items = hiddenTracks,
                            key = { it.id },
                            contentType = { "hidden_track" },
                        ) { track ->
                            HiddenTrackRow(
                                track = track,
                                onUnhide = { onUnhideTrack(track) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HiddenTrackRow(
    track: MediaTrack,
    onUnhide: () -> Unit,
) {
    NothingSurfaceCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("hidden_track_row_${track.id}"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AlbumArtThumbnail(
                albumArtUri = track.albumArtUri,
                contentDescription = track.title,
                size = 44.dp,
                cornerRadius = 8.dp,
            )

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = track.title,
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
                        imageVector = Icons.Rounded.Visibility,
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
