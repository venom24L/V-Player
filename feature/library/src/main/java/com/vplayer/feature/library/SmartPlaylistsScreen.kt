package com.vplayer.feature.library

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.data.model.MostPlayedTrack
import com.vplayer.core.designsystem.R as DsR
import com.vplayer.core.designsystem.components.DottedDivider
import com.vplayer.core.designsystem.components.VPlayerTransportIcons
import com.vplayer.core.designsystem.components.formatDurationMs
import com.vplayer.core.designsystem.theme.VPlayerArabicFontFamily
import com.vplayer.core.designsystem.theme.VPlayerThemeExtras
import com.vplayer.core.designsystem.theme.resolveTrackTitleFontFamily

/**
 * Reusable smart playlist entry card used in the Playlists tab for
 * "With Lyrics" and "Recently Played" smart collections.
 */
@Composable
internal fun SmartPlaylistEntryCard(
    icon: ImageVector,
    title: String,
    emptySubtitle: String,
    trackCount: Int,
    enabled: Boolean,
    onClick: () -> Unit,
    testTag: String,
    modifier: Modifier = Modifier,
) {
    val cardShape = RoundedCornerShape(20.dp)
    val badgeShape = RoundedCornerShape(14.dp)
    val accentColor = MaterialTheme.colorScheme.primary
    val gradientBrush = Brush.linearGradient(
        colors = listOf(
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f),
            MaterialTheme.colorScheme.surface,
        ),
    )
    val subtitleText = if (trackCount > 0) {
        pluralStringResource(DsR.plurals.tracks_count, trackCount, trackCount)
    } else {
        emptySubtitle
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .alpha(if (enabled) 1f else 0.55f)
            .clip(cardShape)
            .clickable(enabled = enabled, onClick = onClick)
            .testTag(testTag),
        shape = cardShape,
        color = Color.Transparent,
        border = BorderStroke(1.dp, accentColor.copy(alpha = 0.45f)),
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(brush = gradientBrush)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(badgeShape)
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = title,
                    tint = accentColor,
                    modifier = Modifier.size(22.dp),
                )
            }

            Spacer(modifier = Modifier.width(14.dp))

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium.copy(
                            textDirection = TextDirection.ContentOrRtl,
                        ),
                        color = MaterialTheme.colorScheme.onBackground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Surface(
                        shape = CircleShape,
                        color = accentColor.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, accentColor.copy(alpha = 0.4f)),
                    ) {
                        Text(
                            text = stringResource(DsR.string.most_played_playlist_badge),
                            style = MaterialTheme.typography.labelSmall,
                            color = accentColor,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        )
                    }
                }

                Text(
                    text = subtitleText,
                    style = MaterialTheme.typography.bodySmall.copy(
                        textDirection = TextDirection.ContentOrRtl,
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(modifier = Modifier.width(8.dp))

            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = accentColor,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

/**
 * Live-updating smart playlist screen showing audio tracks with matching `.lrc`,
 * embedded tags, or in-app saved lyrics. Displays a subtle non-blocking LTR progress
 * bar while incremental background scanning runs.
 */
@Composable
internal fun WithLyricsDetailContent(
    tracks: List<MediaTrack>,
    isScanning: Boolean,
    activeTrackId: Long?,
    isPlaying: Boolean,
    onBack: () -> Unit,
    onPlayAll: (List<MediaTrack>) -> Unit,
    onShufflePlay: (List<MediaTrack>) -> Unit,
    onTrackClick: (Int) -> Unit,
    listState: LazyListState = rememberLazyListState(),
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .testTag("with_lyrics_detail"),
    ) {
        SmartPlaylistDetailHeader(
            title = stringResource(DsR.string.with_lyrics_playlist_title),
            subtitle = when {
                isScanning -> stringResource(DsR.string.with_lyrics_scanning)
                tracks.isEmpty() -> stringResource(DsR.string.with_lyrics_playlist_subtitle)
                else -> pluralStringResource(DsR.plurals.tracks_count, tracks.size, tracks.size)
            },
            backContentDescription = stringResource(DsR.string.with_lyrics_cd_back),
            backTestTag = "with_lyrics_back_button",
            onBack = onBack,
        )

        if (isScanning) {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                        .testTag("with_lyrics_scan_progress"),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant,
                )
            }
        }

        if (tracks.isNotEmpty()) {
            SmartPlaylistActionRow(
                playAllTestTag = "with_lyrics_play_all_button",
                shuffleTestTag = "with_lyrics_shuffle_button",
                onPlayAll = { onPlayAll(tracks) },
                onShufflePlay = { onShufflePlay(tracks) },
            )
        }

        Spacer(modifier = Modifier.height(6.dp))
        DottedDivider(modifier = Modifier.padding(horizontal = 16.dp))

        if (tracks.isEmpty()) {
            CenteredStateCard(
                icon = Icons.Rounded.Lyrics,
                title = stringResource(DsR.string.with_lyrics_empty_title),
                subtitle = stringResource(DsR.string.with_lyrics_empty_subtitle),
                testTag = "with_lyrics_empty_state",
            )
            return
        }

        Box(modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("with_lyrics_lazy_column"),
                contentPadding = PaddingValues(top = 6.dp, bottom = 20.dp),
            ) {
                itemsIndexed(
                    items = tracks,
                    key = { _, track -> track.id },
                    contentType = { _, _ -> "with_lyrics_row" },
                ) { index, track ->
                    SmartTrackRow(
                        track = track,
                        trailingText = formatDurationMs(track.durationMs),
                        isActive = track.id == activeTrackId,
                        isPlaying = track.id == activeTrackId && isPlaying,
                        onClick = { onTrackClick(index) },
                        testTag = "with_lyrics_row_${track.id}",
                    )
                    if (index < tracks.lastIndex) {
                        DottedDivider(modifier = Modifier.padding(horizontal = 16.dp))
                    }
                }
            }

            if (tracks.size > 12) {
                ElevatorFastScroller(
                    listState = listState,
                    itemCount = tracks.size,
                    modifier = Modifier.align(Alignment.CenterEnd),
                )
            }
        }
    }
}

/**
 * Live-updating smart playlist screen showing the last 100 manually played tracks,
 * newest first, strictly deduplicated by `trackId`.
 */
@Composable
internal fun RecentlyPlayedDetailContent(
    items: List<MostPlayedTrack>,
    activeTrackId: Long?,
    isPlaying: Boolean,
    onBack: () -> Unit,
    onPlayAll: (List<MediaTrack>) -> Unit,
    onShufflePlay: (List<MediaTrack>) -> Unit,
    onTrackClick: (Int) -> Unit,
    listState: LazyListState = rememberLazyListState(),
    modifier: Modifier = Modifier,
) {
    val tracks = items.map { it.track }

    Column(
        modifier = modifier
            .fillMaxSize()
            .testTag("recently_played_detail"),
    ) {
        SmartPlaylistDetailHeader(
            title = stringResource(DsR.string.recently_played_playlist_title),
            subtitle = if (items.isEmpty()) {
                stringResource(DsR.string.recently_played_playlist_subtitle)
            } else {
                pluralStringResource(DsR.plurals.tracks_count, items.size, items.size)
            },
            backContentDescription = stringResource(DsR.string.recently_played_cd_back),
            backTestTag = "recently_played_back_button",
            onBack = onBack,
        )

        if (items.isNotEmpty()) {
            SmartPlaylistActionRow(
                playAllTestTag = "recently_played_play_all_button",
                shuffleTestTag = "recently_played_shuffle_button",
                onPlayAll = { onPlayAll(tracks) },
                onShufflePlay = { onShufflePlay(tracks) },
            )
        }

        Spacer(modifier = Modifier.height(6.dp))
        DottedDivider(modifier = Modifier.padding(horizontal = 16.dp))

        if (items.isEmpty()) {
            CenteredStateCard(
                icon = Icons.Rounded.History,
                title = stringResource(DsR.string.recently_played_empty_title),
                subtitle = stringResource(DsR.string.recently_played_empty_subtitle),
                testTag = "recently_played_empty_state",
            )
            return
        }

        Box(modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("recently_played_lazy_column"),
                contentPadding = PaddingValues(top = 6.dp, bottom = 20.dp),
            ) {
                itemsIndexed(
                    items = items,
                    key = { _, entry -> entry.track.id },
                    contentType = { _, _ -> "recently_played_row" },
                ) { index, entry ->
                    SmartTrackRow(
                        track = entry.track,
                        trailingText = formatDurationMs(entry.track.durationMs),
                        isActive = entry.track.id == activeTrackId,
                        isPlaying = entry.track.id == activeTrackId && isPlaying,
                        onClick = { onTrackClick(index) },
                        testTag = "recently_played_row_${entry.track.id}",
                    )
                    if (index < items.lastIndex) {
                        DottedDivider(modifier = Modifier.padding(horizontal = 16.dp))
                    }
                }
            }

            if (items.size > 12) {
                ElevatorFastScroller(
                    listState = listState,
                    itemCount = items.size,
                    modifier = Modifier.align(Alignment.CenterEnd),
                )
            }
        }
    }
}

@Composable
private fun SmartPlaylistDetailHeader(
    title: String,
    subtitle: String,
    backContentDescription: String,
    backTestTag: String,
    onBack: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = onBack,
            modifier = Modifier.testTag(backTestTag),
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = backContentDescription,
                tint = MaterialTheme.colorScheme.onBackground,
            )
        }
        Spacer(modifier = Modifier.width(4.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium.copy(
                        textDirection = TextDirection.ContentOrRtl,
                    ),
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)),
                ) {
                    Text(
                        text = stringResource(DsR.string.most_played_playlist_badge),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            }
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall.copy(
                    textDirection = TextDirection.ContentOrRtl,
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun SmartPlaylistActionRow(
    playAllTestTag: String,
    shuffleTestTag: String,
    onPlayAll: () -> Unit,
    onShufflePlay: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        CollectionActionPill(
            label = stringResource(DsR.string.lib_play_all),
            painter = painterResource(VPlayerTransportIcons.Play),
            isPrimary = true,
            enabled = true,
            onClick = onPlayAll,
            modifier = Modifier.weight(1f),
            testTag = playAllTestTag,
        )
        CollectionActionPill(
            label = stringResource(DsR.string.lib_shuffle_play),
            painter = painterResource(VPlayerTransportIcons.Shuffle),
            isPrimary = false,
            enabled = true,
            onClick = onShufflePlay,
            modifier = Modifier.weight(1f),
            testTag = shuffleTestTag,
        )
    }
}

@Composable
private fun SmartTrackRow(
    track: MediaTrack,
    trailingText: String,
    isActive: Boolean,
    isPlaying: Boolean,
    onClick: () -> Unit,
    testTag: String,
) {
    val accentColor = MaterialTheme.colorScheme.primary
    val artistText = track.artist.ifBlank { stringResource(DsR.string.ui_unknown_artist) }
    val rowBackground = if (isActive) accentColor.copy(alpha = 0.08f) else Color.Transparent

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .background(rowBackground)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AlbumArtThumbnail(
            albumArtUri = track.albumArtUri,
            contentDescription = track.title,
            size = 46.dp,
            cornerRadius = 10.dp,
        )

        Spacer(modifier = Modifier.width(12.dp))

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = track.title,
                style = MaterialTheme.typography.bodyLarge.copy(
                    fontFamily = resolveTrackTitleFontFamily(
                        track.fontKey,
                        MaterialTheme.typography.bodyLarge.fontFamily ?: VPlayerArabicFontFamily,
                    ),
                    textDirection = TextDirection.ContentOrRtl,
                ),
                color = if (isActive) accentColor else MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = artistText,
                style = MaterialTheme.typography.bodySmall.copy(
                    textDirection = TextDirection.ContentOrRtl,
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Spacer(modifier = Modifier.width(8.dp))

        if (isActive) {
            RedWaveIndicator(isPlaying = isPlaying)
        } else {
            Text(
                text = trailingText,
                style = VPlayerThemeExtras.textStyles.duration,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}
