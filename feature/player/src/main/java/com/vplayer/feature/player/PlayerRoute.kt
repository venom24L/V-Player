package com.vplayer.feature.player

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vplayer.core.data.local.mediastore.AudioWriteRequestHelper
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
    resetGestureKey: Int = 0,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val uiState = viewModel.uiState.collectAsStateWithLifecycle().value
    val fileEditMessageResId by viewModel.fileEditMessageResId.collectAsStateWithLifecycle()

    BackHandler(onBack = onDismiss)

    LifecycleResumeEffect(viewModel) {
        viewModel.setUiVisible(true)
        onPauseOrDispose { viewModel.setUiVisible(false) }
    }

    val lyricsFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            viewModel.onLyricsFilePicked(uri)
        }
    }

    var pendingWriteTrackId by rememberSaveable { mutableStateOf<Long?>(null) }
    var pendingWriteTitle by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingWriteFontKey by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingWriteCoverUri by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingWriteRemoveCover by rememberSaveable { mutableStateOf(false) }
    var pendingWriteEdgeSoftness by rememberSaveable { mutableStateOf<Float?>(null) }
    var pendingWriteRenameFile by rememberSaveable { mutableStateOf(false) }

    val writeRequestLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        val vmPending = viewModel.consumePendingFileTitleEdit()
        val fallbackId = pendingWriteTrackId
        val fallbackTitle = pendingWriteTitle
        val fallbackFont = pendingWriteFontKey
        val fallbackCoverUri = pendingWriteCoverUri
        val fallbackRemoveCover = pendingWriteRemoveCover
        val fallbackSoftness = pendingWriteEdgeSoftness
        val fallbackRenameFile = pendingWriteRenameFile
        pendingWriteTrackId = null
        pendingWriteTitle = null
        pendingWriteFontKey = null
        pendingWriteCoverUri = null
        pendingWriteRemoveCover = false
        pendingWriteEdgeSoftness = null
        pendingWriteRenameFile = false

        val targetTrack = vmPending?.track ?: fallbackId?.let { id ->
            uiState.playerState.currentTrack?.takeIf { it.id == id }
                ?: uiState.playerState.queue.firstOrNull { it.id == id }
        }
        val targetTitle = vmPending?.newTitle ?: fallbackTitle
        val targetFont = vmPending?.fontKey ?: fallbackFont
        val targetCoverUri = vmPending?.pickedCoverUri ?: fallbackCoverUri
        val targetRemoveCover = vmPending?.removeCover ?: fallbackRemoveCover
        val targetSoftness = vmPending?.edgeSoftness ?: fallbackSoftness
        val targetRenameFile = vmPending?.renameFile ?: fallbackRenameFile

        if (result.resultCode == Activity.RESULT_OK && targetTrack != null) {
            val effectiveTitle = targetTitle?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: targetTrack.originalTitle.ifBlank { targetTrack.title }
            val hasCoverEdit = targetRemoveCover || !targetCoverUri.isNullOrBlank()
            if (effectiveTitle.isNotBlank() || hasCoverEdit || targetRenameFile) {
                viewModel.applyTrackTitleToFile(
                    track = targetTrack.copy(
                        contentUri = AudioWriteRequestHelper.toCanonicalAudioUri(targetTrack.contentUri),
                    ),
                    newTitle = effectiveTitle,
                    fontKey = targetFont,
                    pickedCoverUri = targetCoverUri,
                    removeCover = targetRemoveCover,
                    edgeSoftness = targetSoftness,
                    renameFile = targetRenameFile,
                    writePermissionGranted = true,
                )
            } else {
                viewModel.notifyFileEditEmptyName()
            }
        } else if (result.resultCode != Activity.RESULT_OK) {
            viewModel.notifyFileEditPermissionCancelled()
        } else {
            viewModel.notifyFileEditFailed()
        }
    }

    var activeRecoverableAction by remember {
        mutableStateOf<PlayerViewModel.PendingRecoverableEditAction?>(null)
    }
    val recoverableEditLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        val action = activeRecoverableAction
        activeRecoverableAction = null
        if (action != null) {
            viewModel.onRecoverableEditPermissionResult(
                granted = result.resultCode == Activity.RESULT_OK,
                action = action,
            )
        }
    }
    val pendingRecoverableEdit by viewModel.pendingRecoverableEdit.collectAsStateWithLifecycle()
    LaunchedEffect(pendingRecoverableEdit) {
        val action = pendingRecoverableEdit ?: return@LaunchedEffect
        val consumed = viewModel.consumePendingRecoverableEdit() ?: return@LaunchedEffect
        activeRecoverableAction = consumed
        recoverableEditLauncher.launch(IntentSenderRequest.Builder(consumed.intentSender).build())
    }

    NowPlayingScreen(
        uiState = uiState,
        onDismiss = onDismiss,
        onSeekTo = viewModel::seekTo,
        onSeekForward15s = viewModel::seekForward,
        onSeekBackward15s = viewModel::seekBackward,
        onTogglePlayPause = viewModel::togglePlayPause,
        onSkipNext = viewModel::skipToNext,
        onSkipPrevious = viewModel::skipToPrevious,
        onToggleShuffle = viewModel::enableOrReshuffle,
        onReshuffle = viewModel::enableOrReshuffle,
        onCycleRepeat = viewModel::cycleTrackRepeatCount,
        onSelectSpeed = viewModel::setPlaybackSpeed,
        onToggleHalftone = viewModel::toggleHalftoneFilter,
        onToggleFavorite = viewModel::toggleFavorite,
        onToggleBookmark = viewModel::toggleBookmark,
        onSaveTrackAppearance = { track, customTitle, fontKey, _, pickedCoverUri, removeCover, edgeSoftness, renameFile ->
            val targetTitle = customTitle?.trim().orEmpty()
            val effectiveOriginal = track.originalTitle.ifBlank { track.title }.trim()
            val titleChanged = targetTitle.isNotEmpty() && targetTitle != effectiveOriginal
            val coverChanged = removeCover || !pickedCoverUri.isNullOrBlank()
            val renameRequested = renameFile && targetTitle.isNotEmpty()
            if (!titleChanged && !coverChanged && !renameRequested) {
                // Only in-app font or draw-time edge softness changed; no file rewrite required.
                viewModel.saveTrackAppearance(
                    track = track,
                    customTitle = null,
                    fontKey = fontKey,
                    pickedCoverUri = null,
                    removeCover = false,
                    edgeSoftness = edgeSoftness,
                )
            } else if (targetTitle.isEmpty()) {
                viewModel.notifyFileEditEmptyName()
            } else if (AudioWriteRequestHelper.requiresWriteRequest(track)) {
                val pendingIntent = AudioWriteRequestHelper.createWritePendingIntent(context, track)
                if (pendingIntent != null) {
                    pendingWriteTrackId = track.id
                    pendingWriteTitle = targetTitle
                    pendingWriteFontKey = fontKey
                    pendingWriteCoverUri = pickedCoverUri
                    pendingWriteRemoveCover = removeCover
                    pendingWriteEdgeSoftness = edgeSoftness
                    pendingWriteRenameFile = renameRequested
                    viewModel.setPendingFileTitleEdit(
                        track = track,
                        newTitle = targetTitle,
                        fontKey = fontKey,
                        pickedCoverUri = pickedCoverUri,
                        removeCover = removeCover,
                        edgeSoftness = edgeSoftness,
                        renameFile = renameRequested,
                    )
                    writeRequestLauncher.launch(IntentSenderRequest.Builder(pendingIntent.intentSender).build())
                } else {
                    viewModel.notifyFileEditFailed()
                }
            } else {
                viewModel.applyTrackTitleToFile(
                    track = track,
                    newTitle = targetTitle,
                    fontKey = fontKey,
                    pickedCoverUri = pickedCoverUri,
                    removeCover = removeCover,
                    edgeSoftness = edgeSoftness,
                    renameFile = renameRequested,
                )
            }
        },
        onResetTrackInfo = viewModel::resetTrackTitleAndFont,
        fileEditMessageResId = fileEditMessageResId,
        onClearFileEditMessage = viewModel::clearFileEditMessage,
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
        onMoveQueueItem = { from, to ->
            viewModel.moveQueueItemInEffectiveOrder(from, to, rotateFromCurrent = false)
        },
        onRemoveQueueItem = viewModel::removeQueueItem,
        onRestoreQueueItem = viewModel::restoreQueueItem,
        onSetShuffleEnabled = viewModel::setShuffleEnabled,
        onIncrementRepeatCount = viewModel::incrementTrackRepeatCount,
        onDecrementRepeatCount = viewModel::decrementTrackRepeatCount,
        onSetRepeatCount = viewModel::setTrackRepeatCount,
        onPickManualLrc = {
            // Broad MIME filter ensures .lrc and .txt files remain selectable across all OEM file pickers.
            lyricsFileLauncher.launch(arrayOf("*/*"))
        },
        onSaveLyrics = viewModel::savePastedOrEditedLyrics,
        onDeleteLyrics = viewModel::deleteLyrics,
        onClearLyricsError = viewModel::clearLyricsError,
        onClearError = viewModel::clearError,
        resetGestureKey = resetGestureKey,
        modifier = modifier,
    )
}
