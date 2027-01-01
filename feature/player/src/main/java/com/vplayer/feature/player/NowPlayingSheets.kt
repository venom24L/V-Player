package com.vplayer.feature.player

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.vplayer.core.data.local.mediastore.ArtworkResolver
import com.vplayer.core.data.local.mediastore.ResolvedArtwork
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.data.model.MediaType
import com.vplayer.core.designsystem.R as DsR
import com.vplayer.core.designsystem.components.DottedDivider
import com.vplayer.core.designsystem.components.NothingPillTab
import com.vplayer.core.designsystem.components.NothingPillTabActiveStyle
import com.vplayer.core.designsystem.components.NothingStatusDot
import com.vplayer.core.designsystem.components.VPlayerFastScroller
import com.vplayer.core.designsystem.components.VPlayerUiIcons
import com.vplayer.core.designsystem.components.formatDurationMs
import androidx.compose.ui.res.pluralStringResource
import com.vplayer.core.designsystem.theme.VPlayerThemeExtras
import com.vplayer.core.designsystem.theme.resolveTrackTitleFontFamily
import com.vplayer.core.player.model.EqualizerPreset
import com.vplayer.core.player.model.EqualizerUiState
import com.vplayer.core.player.model.SUPPORTED_PLAYBACK_SPEEDS
import com.vplayer.core.player.model.SleepTimerOption
import com.vplayer.core.player.model.SleepTimerState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EqualizerBottomSheet(
    equalizerState: EqualizerUiState,
    onToggleEnabled: (Boolean) -> Unit,
    onSelectPreset: (EqualizerPreset) -> Unit,
    onBandLevelChange: (Short, Short) -> Unit,
    onBassBoostChange: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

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
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(DsR.string.eq_title),
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                if (equalizerState.isEqualizerSupported || equalizerState.isBassBoostSupported) {
                    Switch(
                        checked = equalizerState.isEnabled,
                        onCheckedChange = onToggleEnabled,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                            checkedTrackColor = MaterialTheme.colorScheme.primary,
                            uncheckedThumbColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            uncheckedTrackColor = MaterialTheme.colorScheme.background,
                            uncheckedBorderColor = MaterialTheme.colorScheme.outline,
                        ),
                        modifier = Modifier.testTag("eq_enable_switch"),
                    )
                }
            }

            DottedDivider()

            if (!equalizerState.isEqualizerSupported) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(vertical = 12.dp),
                ) {
                    Icon(
                        painter = painterResource(VPlayerUiIcons.Equalizer),
                        contentDescription = stringResource(DsR.string.eq_title),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(22.dp),
                    )
                    Text(
                        text = stringResource(DsR.string.eq_unsupported),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                // Presets row
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val selectablePresets = listOf(
                        EqualizerPreset.FLAT,
                        EqualizerPreset.BASS_BOOST,
                        EqualizerPreset.ROCK,
                        EqualizerPreset.POP,
                        EqualizerPreset.VOCAL,
                        EqualizerPreset.NIGHT,
                    )
                    selectablePresets.forEach { preset ->
                        NothingPillTab(
                            label = stringResource(preset.labelRes()),
                            isSelected = equalizerState.selectedPreset == preset,
                            activeStyle = NothingPillTabActiveStyle.RED_OUTLINE,
                            onClick = { onSelectPreset(preset) },
                            testTag = "eq_preset_${preset.name.lowercase()}",
                        )
                    }
                    if (equalizerState.selectedPreset == EqualizerPreset.CUSTOM) {
                        NothingPillTab(
                            label = stringResource(DsR.string.eq_preset_custom),
                            isSelected = true,
                            activeStyle = NothingPillTabActiveStyle.RED_OUTLINE,
                            onClick = {},
                            testTag = "eq_preset_custom",
                        )
                    }
                }

                // Dynamic hardware frequency bands (LTR for Hz ordering)
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        equalizerState.bands.forEach { band ->
                            val freqText = if (band.centerFreqHz >= 1000) {
                                stringResource(DsR.string.eq_freq_khz_fmt, band.centerFreqHz / 1000f)
                            } else {
                                stringResource(DsR.string.eq_freq_hz_fmt, band.centerFreqHz)
                            }
                            val dbValue = band.levelMb / 100
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(
                                    text = freqText,
                                    style = VPlayerThemeExtras.textStyles.monoDetail,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.width(68.dp),
                                )
                                Slider(
                                    value = band.levelMb.toFloat(),
                                    onValueChange = { value ->
                                        onBandLevelChange(band.index, value.toInt().toShort())
                                    },
                                    valueRange = band.minLevelMb.toFloat()..band.maxLevelMb.toFloat(),
                                    enabled = equalizerState.isEnabled,
                                    colors = SliderDefaults.colors(
                                        thumbColor = MaterialTheme.colorScheme.primary,
                                        activeTrackColor = MaterialTheme.colorScheme.onBackground,
                                        inactiveTrackColor = MaterialTheme.colorScheme.outline,
                                    ),
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    text = stringResource(DsR.string.eq_db_fmt, dbValue),
                                    style = VPlayerThemeExtras.textStyles.monoDetail,
                                    color = MaterialTheme.colorScheme.onBackground,
                                    textAlign = TextAlign.End,
                                    modifier = Modifier.width(64.dp),
                                )
                            }
                        }
                    }
                }
            }

            if (equalizerState.isBassBoostSupported) {
                DottedDivider()
                val bassPercent = (equalizerState.bassBoostStrength / 10).coerceIn(0, 100)
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = stringResource(DsR.string.eq_bass_boost_label),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onBackground,
                        )
                        Text(
                            text = stringResource(DsR.string.eq_bass_value_fmt, bassPercent),
                            style = VPlayerThemeExtras.textStyles.duration,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Slider(
                            value = equalizerState.bassBoostStrength.toFloat(),
                            onValueChange = { onBassBoostChange(it.toInt()) },
                            valueRange = 0f..1000f,
                            enabled = equalizerState.isEnabled,
                            colors = SliderDefaults.colors(
                                thumbColor = MaterialTheme.colorScheme.primary,
                                activeTrackColor = MaterialTheme.colorScheme.primary,
                                inactiveTrackColor = MaterialTheme.colorScheme.outline,
                            ),
                            modifier = Modifier.testTag("eq_bass_slider"),
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpeedBottomSheet(
    currentSpeed: Float,
    onSelectSpeed: (Float) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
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
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                text = stringResource(DsR.string.speed_title),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Text(
                text = stringResource(DsR.string.speed_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            DottedDivider()

            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SUPPORTED_PLAYBACK_SPEEDS.forEach { speed ->
                        val formattedNumber = if (speed == speed.toInt().toFloat()) {
                            speed.toInt().toString()
                        } else {
                            speed.toString()
                        }
                        NothingPillTab(
                            label = stringResource(DsR.string.speed_value_fmt, formattedNumber),
                            isSelected = currentSpeed == speed,
                            activeStyle = NothingPillTabActiveStyle.RED_OUTLINE,
                            onClick = { onSelectSpeed(speed) },
                            testTag = "speed_option_$formattedNumber",
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SleepTimerBottomSheet(
    sleepTimerState: SleepTimerState,
    onStartTimer: (SleepTimerOption) -> Unit,
    onCancelTimer: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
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
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    painter = painterResource(VPlayerUiIcons.Sleep),
                    contentDescription = stringResource(DsR.string.sleep_title),
                    tint = if (sleepTimerState.isActive) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onBackground
                    },
                    modifier = Modifier.size(24.dp),
                )
                Text(
                    text = stringResource(DsR.string.sleep_title),
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onBackground,
                )
            }
            Text(
                text = stringResource(DsR.string.sleep_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (sleepTimerState.isActive) {
                Surface(
                    color = MaterialTheme.colorScheme.background,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = when {
                                    sleepTimerState.isFadingOut -> stringResource(DsR.string.sleep_fading_out)
                                    sleepTimerState.option == SleepTimerOption.END_OF_TRACK ->
                                        stringResource(DsR.string.sleep_active_end_track)
                                    else -> stringResource(DsR.string.sleep_active_remaining)
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            if (sleepTimerState.option != SleepTimerOption.END_OF_TRACK) {
                                Text(
                                    text = formatDurationMs(sleepTimerState.remainingMs),
                                    style = VPlayerThemeExtras.textStyles.timeCounter,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                        NothingPillTab(
                            label = stringResource(DsR.string.sleep_cancel),
                            isSelected = true,
                            activeStyle = NothingPillTabActiveStyle.RED_OUTLINE,
                            onClick = onCancelTimer,
                            testTag = "sleep_cancel_button",
                        )
                    }
                }
            }

            DottedDivider()

            val options = listOf(
                SleepTimerOption.MINUTES_15 to DsR.string.sleep_option_15,
                SleepTimerOption.MINUTES_30 to DsR.string.sleep_option_30,
                SleepTimerOption.MINUTES_45 to DsR.string.sleep_option_45,
                SleepTimerOption.MINUTES_60 to DsR.string.sleep_option_60,
                SleepTimerOption.END_OF_TRACK to DsR.string.sleep_option_end_of_track,
            )
            options.forEach { (option, labelRes) ->
                val isSelected = sleepTimerState.isActive && sleepTimerState.option == option
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.background,
                    border = BorderStroke(
                        width = 1.dp,
                        color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clickable {
                            onStartTimer(option)
                            onDismiss()
                        }
                        .testTag("sleep_option_${option.name.lowercase()}"),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(labelRes),
                            style = MaterialTheme.typography.bodyLarge,
                            color = if (isSelected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onBackground
                            },
                        )
                        if (isSelected) {
                            NothingStatusDot(
                                isActive = true,
                                contentDescription = stringResource(labelRes),
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QueueBottomSheet(
    queue: List<MediaTrack>,
    currentTrackId: Long?,
    onPlayIndex: (Int) -> Unit,
    onMoveItem: (Int, Int) -> Unit,
    onRemoveIndex: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val density = LocalDensity.current
    val itemStepPx = remember(density) { with(density) { 64.dp.toPx() } }

    var draggingIndex by remember { mutableStateOf<Int?>(null) }
    var dragOffsetY by remember { mutableFloatStateOf(0f) }

    val currentIndex = remember(queue, currentTrackId) {
        currentTrackId?.let { id -> queue.indexOfFirst { it.id == id } } ?: -1
    }
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = currentIndex.coerceAtLeast(0),
    )
    LaunchedEffect(currentIndex) {
        if (currentIndex >= 0 && !listState.isScrollInProgress && draggingIndex == null) {
            listState.scrollToItem(currentIndex)
        }
    }

    val latestQueueSize by rememberUpdatedState(queue.size)
    val latestOnMoveItem by rememberUpdatedState(onMoveItem)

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
                .heightIn(min = 240.dp, max = 520.dp)
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = stringResource(DsR.string.queue_title),
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    Text(
                        text = stringResource(DsR.string.queue_hint),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = pluralStringResource(DsR.plurals.tracks_count, queue.size, queue.size),
                    style = VPlayerThemeExtras.textStyles.duration,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            DottedDivider()

            if (queue.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(140.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(DsR.string.queue_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false),
                ) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("queue_lazy_column"),
                    ) {
                    itemsIndexed(
                        items = queue,
                        key = { index, track -> "${track.id}#$index" },
                        contentType = { _, _ -> "queue_item" },
                    ) { index, track ->
                        val entryKey = "${track.id}#$index"
                        val isActive = currentIndex >= 0 && index == currentIndex
                        val isDragging = draggingIndex == index
                        val latestIndex by rememberUpdatedState(index)
                        val resolvedArtUri = remember(
                            track.id,
                            track.dateModifiedSec,
                            track.sizeBytes,
                            track.contentUri,
                            track.albumArtUri,
                            track.coverPath,
                            track.mediaType,
                        ) {
                            when (
                                val resolved = ArtworkResolver.resolveForFields(
                                    trackId = track.id,
                                    dateModifiedSec = track.dateModifiedSec,
                                    contentUri = track.contentUri,
                                    albumArtUri = track.albumArtUri,
                                    coverPath = track.coverPath,
                                    isAudio = track.mediaType == MediaType.AUDIO,
                                    sizeBytes = track.sizeBytes,
                                )
                            ) {
                                is ResolvedArtwork.CustomCover -> resolved.uri
                                is ResolvedArtwork.FileArtwork -> resolved.uri
                                else -> null
                            }
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .zIndex(if (isDragging) 1f else 0f)
                                .graphicsLayer {
                                    translationY = if (isDragging) dragOffsetY else 0f
                                    alpha = if (isDragging) 0.92f else 1f
                                }
                                .background(
                                    if (isDragging) {
                                        MaterialTheme.colorScheme.background
                                    } else {
                                        MaterialTheme.colorScheme.surface
                                    },
                                )
                                .heightIn(min = 56.dp)
                                .clickable { onPlayIndex(index) }
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            // Drag handle supporting drag-to-reorder cleanly inside LazyColumn
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .pointerInput(entryKey) {
                                        detectDragGesturesAfterLongPress(
                                            onDragStart = {
                                                draggingIndex = latestIndex
                                                dragOffsetY = 0f
                                            },
                                            onDragEnd = {
                                                draggingIndex = null
                                                dragOffsetY = 0f
                                            },
                                            onDragCancel = {
                                                draggingIndex = null
                                                dragOffsetY = 0f
                                            },
                                            onDrag = { change, dragAmount ->
                                                change.consume()
                                                dragOffsetY += dragAmount.y
                                                val current = draggingIndex ?: return@detectDragGesturesAfterLongPress
                                                if (dragOffsetY > itemStepPx && current < latestQueueSize - 1) {
                                                    latestOnMoveItem(current, current + 1)
                                                    draggingIndex = current + 1
                                                    dragOffsetY -= itemStepPx
                                                } else if (dragOffsetY < -itemStepPx && current > 0) {
                                                    latestOnMoveItem(current, current - 1)
                                                    draggingIndex = current - 1
                                                    dragOffsetY += itemStepPx
                                                }
                                            },
                                        )
                                    }
                                    .testTag("queue_drag_$index"),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    painter = painterResource(VPlayerUiIcons.DragHandle),
                                    contentDescription = stringResource(DsR.string.queue_cd_drag, track.title),
                                    tint = if (isDragging) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    modifier = Modifier.size(20.dp),
                                )
                            }

                            QueueTrackThumbnail(
                                artUri = resolvedArtUri,
                                contentDescription = null,
                                size = 48.dp,
                                modifier = Modifier.testTag("queue_art_$index"),
                            )

                            Spacer(modifier = Modifier.width(10.dp))

                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    if (isActive) {
                                        NothingStatusDot(
                                            isActive = true,
                                            contentDescription = track.title,
                                            size = 7.dp,
                                        )
                                    }
                                    val defaultSheetFont = MaterialTheme.typography.titleMedium.fontFamily ?: androidx.compose.ui.text.font.FontFamily.Default
                                    Text(
                                        text = track.title,
                                        style = MaterialTheme.typography.titleMedium.copy(
                                            fontFamily = resolveTrackTitleFontFamily(track.fontKey, defaultSheetFont),
                                            textDirection = TextDirection.ContentOrRtl,
                                        ),
                                        color = if (isActive) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onBackground
                                        },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Text(
                                    text = "${track.artist} · ${formatDurationMs(track.durationMs)}",
                                    style = VPlayerThemeExtras.textStyles.monoDetail.copy(
                                        textDirection = TextDirection.ContentOrRtl,
                                    ),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }

                            IconButton(
                                onClick = { onRemoveIndex(index) },
                                modifier = Modifier.testTag("queue_remove_$index"),
                            ) {
                                Icon(
                                    painter = painterResource(VPlayerUiIcons.Close),
                                    contentDescription = stringResource(DsR.string.queue_cd_remove, track.title),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                        if (index < queue.lastIndex) {
                            DottedDivider(modifier = Modifier.padding(horizontal = 8.dp))
                        }
                    }
                }
                    VPlayerFastScroller(
                        listState = listState,
                        itemCount = queue.size,
                        enabled = draggingIndex == null,
                        modifier = Modifier.align(Alignment.CenterEnd),
                    )
                }
            }
        }
    }
}

private fun EqualizerPreset.labelRes(): Int = when (this) {
    EqualizerPreset.FLAT -> DsR.string.eq_preset_flat
    EqualizerPreset.BASS_BOOST -> DsR.string.eq_preset_bass_boost
    EqualizerPreset.ROCK -> DsR.string.eq_preset_rock
    EqualizerPreset.POP -> DsR.string.eq_preset_pop
    EqualizerPreset.VOCAL -> DsR.string.eq_preset_vocal
    EqualizerPreset.NIGHT -> DsR.string.eq_preset_night
    EqualizerPreset.CUSTOM -> DsR.string.eq_preset_custom
}
