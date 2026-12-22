package com.vplayer.feature.player

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vplayer.core.designsystem.R as DsR
import com.vplayer.core.player.model.RepeatModeState

/**
 * Stateful entry composable connecting [PlayerViewModel], lifecycle visibility hooks,
 * and Storage Access Framework (SAF) launchers to [NowPlayingScreen].
 */
@Composable
fun PlayerRoute(
    viewModel: PlayerViewModel,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val uiState = viewModel.uiState.collectAsStateWithLifecycle().value

    BackHandler(onBack = onDismiss)

    LifecycleResumeEffect(viewModel) {
        viewModel.setUiVisible(true)
        onPauseOrDispose { viewModel.setUiVisible(false) }
    }

    val manualLrcLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            viewModel.onManualLrcPicked(uri)
        }
    }

    val folderAccessLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { treeUri ->
        if (treeUri != null) {
            viewModel.onLyricsFolderGranted(treeUri)
        }
    }

    NowPlayingScreen(
        uiState = uiState,
        onDismiss = onDismiss,
        onSeekTo = viewModel::seekTo,
        onSeekForward15s = viewModel::seekForward15s,
        onSeekBackward15s = viewModel::seekBackward15s,
        onTogglePlayPause = viewModel::togglePlayPause,
        onSkipNext = viewModel::skipToNext,
        onSkipPrevious = viewModel::skipToPrevious,
        onToggleShuffle = viewModel::toggleShuffle,
        onCycleRepeat = {
            val next = when (uiState.playerState.repeatMode) {
                RepeatModeState.OFF -> RepeatModeState.ALL
                RepeatModeState.ALL -> RepeatModeState.ONE
                RepeatModeState.ONE -> RepeatModeState.OFF
            }
            viewModel.setRepeatMode(next)
        },
        onSelectSpeed = viewModel::setPlaybackSpeed,
        onToggleHalftone = viewModel::toggleHalftoneFilter,
        onToggleFavorite = viewModel::toggleFavorite,
        onShareTrack = { track ->
            val uri = runCatching { Uri.parse(track.contentUri) }.getOrNull() ?: return@NowPlayingScreen
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = track.mimeType.ifBlank { "audio/*" }
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, track.title)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            runCatching {
                context.startActivity(
                    Intent.createChooser(
                        shareIntent,
                        context.getString(DsR.string.lib_chooser_share_title),
                    ),
                )
            }
        },
        onToggleEqEnabled = viewModel::setEqualizerEnabled,
        onSelectEqPreset = viewModel::selectEqualizerPreset,
        onSetEqBandLevel = viewModel::setEqualizerBandLevel,
        onSetBassBoost = viewModel::setBassBoostStrength,
        onStartSleepTimer = viewModel::startSleepTimer,
        onCancelSleepTimer = viewModel::cancelSleepTimer,
        onPlayQueueIndex = viewModel::playQueueIndex,
        onMoveQueueItem = viewModel::moveQueueItem,
        onRemoveQueueItem = viewModel::removeQueueItem,
        onPickManualLrc = {
            // Broad MIME filter ensures .lrc files remain selectable across all OEM file pickers.
            manualLrcLauncher.launch(arrayOf("*/*"))
        },
        onGrantLyricsFolder = {
            folderAccessLauncher.launch(null)
        },
        onClearError = viewModel::clearError,
        modifier = modifier,
    )
}
