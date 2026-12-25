package com.vplayer.feature.library

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material.icons.automirrored.rounded.TrendingUp
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.data.model.MostPlayedTrack
import com.vplayer.core.designsystem.R as DsR
import com.vplayer.core.designsystem.components.DottedDivider
import com.vplayer.core.designsystem.components.VPlayerTransportIcons
import com.vplayer.core.designsystem.theme.VPlayerArabicFontFamily
import com.vplayer.core.designsystem.theme.VPlayerThemeExtras
import com.vplayer.core.designsystem.theme.resolveTrackTitleFontFamily

/**
 * Smart playlist entry card displayed inside the Playlists tab for "Most Played".
 */
@Composable
internal fun MostPlayedPlaylistCard(
    trackCount: Int,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cardShape = RoundedCornerShape(20.dp)
    val badgeShape = RoundedCornerShape(14.dp)
    val accentColor = MaterialTheme.colorScheme.primary
    val gradientBrush = Brush.linearGradient(
        colors = listOf(
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.36f),
            MaterialTheme.colorScheme.surface,
        ),
    )
    val subtitleText = if (trackCount > 0) {
        pluralStringResource(DsR.plurals.tracks_count, trackCount, trackCount)
    } else {
        stringResource(DsR.string.most_played_playlist_subtitle)
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .alpha(if (enabled) 1f else 0.55f)
            .clip(cardShape)
            .clickable(enabled = enabled, onClick = onClick)
            .testTag("most_played_playlist_card"),
        shape = cardShape,
        color = Color.Transparent,
        border = BorderStroke(1.25.dp, accentColor.copy(alpha = 0.55f)),
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(brush = gradientBrush)
                .padding(horizontal = 14.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(badgeShape)
                    .background(MaterialTheme.colorScheme.onBackground),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.TrendingUp,
                    contentDescription = stringResource(DsR.string.most_played_playlist_title),
                    tint = MaterialTheme.colorScheme.background,
                    modifier = Modifier.size(24.dp),
                )
            }

            Spacer(modifier = Modifier.width(14.dp))

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(DsR.string.most_played_playlist_title),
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
 * Live-updating smart playlist screen displaying the Top 100 manually played tracks
 * with a featured hero card for rank #1, ranked rows with localized play-count plurals,
 * stable LazyColumn keys, and a clear empty state.
 */
@Composable
internal fun MostPlayedDetailContent(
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
            .testTag("most_played_detail"),
    ) {
        // Header row with 48.dp back button
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.testTag("most_played_back_button"),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = stringResource(DsR.string.most_played_cd_back),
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
                        text = stringResource(DsR.string.most_played_playlist_title),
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
                    text = if (items.isEmpty()) {
                        stringResource(DsR.string.most_played_playlist_subtitle)
                    } else {
                        pluralStringResource(DsR.plurals.tracks_count, items.size, items.size)
                    },
                    style = MaterialTheme.typography.bodySmall.copy(
                        textDirection = TextDirection.ContentOrRtl,
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        if (items.isNotEmpty()) {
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
                    onClick = { onPlayAll(tracks) },
                    modifier = Modifier.weight(1f),
                    testTag = "most_played_play_all_button",
                )
                CollectionActionPill(
                    label = stringResource(DsR.string.lib_shuffle_play),
                    painter = painterResource(VPlayerTransportIcons.Shuffle),
                    isPrimary = false,
                    enabled = true,
                    onClick = { onShufflePlay(tracks) },
                    modifier = Modifier.weight(1f),
                    testTag = "most_played_shuffle_button",
                )
            }
        }

        Spacer(modifier = Modifier.height(6.dp))
        DottedDivider(modifier = Modifier.padding(horizontal = 16.dp))

        if (items.isEmpty()) {
            CenteredStateCard(
                icon = Icons.AutoMirrored.Rounded.TrendingUp,
                title = stringResource(DsR.string.most_played_empty_title),
                subtitle = stringResource(DsR.string.most_played_empty_subtitle),
                testTag = "most_played_empty_state",
            )
            return
        }

        val topItem = items.first()
        val remainingItems = if (items.size > 1) items.subList(1, items.size) else emptyList()

        Box(modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("most_played_lazy_column"),
                contentPadding = PaddingValues(top = 12.dp, bottom = 20.dp),
            ) {
                // Featured hero card for rank #1 (stable key bound to track.id)
                item(
                    key = "top_${topItem.track.id}",
                    contentType = "most_played_featured",
                ) {
                    MostPlayedFeaturedCard(
                        item = topItem,
                        isActive = topItem.track.id == activeTrackId,
                        isPlaying = topItem.track.id == activeTrackId && isPlaying,
                        onClick = { onTrackClick(0) },
                    )
                    if (remainingItems.isNotEmpty()) {
                        DottedDivider(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        )
                    }
                }

                // Ranked rows for #2..#100 with stable keys bound to track.id
                itemsIndexed(
                    items = remainingItems,
                    key = { _, entry -> entry.track.id },
                    contentType = { _, _ -> "most_played_row" },
                ) { offset, entry ->
                    val actualIndex = offset + 1
                    val rank = actualIndex + 1
                    MostPlayedTrackRow(
                        rank = rank,
                        item = entry,
                        isActive = entry.track.id == activeTrackId,
                        isPlaying = entry.track.id == activeTrackId && isPlaying,
                        onClick = { onTrackClick(actualIndex) },
                    )
                    if (offset < remainingItems.lastIndex) {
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
private fun MostPlayedFeaturedCard(
    item: MostPlayedTrack,
    isActive: Boolean,
    isPlaying: Boolean,
    onClick: () -> Unit,
) {
    val cardShape = RoundedCornerShape(22.dp)
    val accentColor = MaterialTheme.colorScheme.primary
    val borderColor = if (isActive) accentColor else accentColor.copy(alpha = 0.65f)
    val backgroundBrush = Brush.linearGradient(
        colors = listOf(
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
            MaterialTheme.colorScheme.surface,
        ),
    )
    val artistText = item.track.artist.ifBlank { stringResource(DsR.string.ui_unknown_artist) }
    val playsLabel = pluralStringResource(
        DsR.plurals.plays_count,
        item.manualPlayCount,
        item.manualPlayCount,
    )

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clip(cardShape)
            .semantics { role = Role.Button }
            .clickable(onClick = onClick)
            .testTag("most_played_featured_card"),
        shape = cardShape,
        color = Color.Transparent,
        border = BorderStroke(1.5.dp, borderColor),
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(brush = backgroundBrush)
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box {
                AlbumArtThumbnail(
                    albumArtUri = item.track.albumArtUri,
                    contentDescription = item.track.title,
                    size = 84.dp,
                    cornerRadius = 16.dp,
                )
                Surface(
                    shape = CircleShape,
                    color = accentColor,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp),
                ) {
                    Text(
                        text = stringResource(DsR.string.most_played_rank_badge, 1),
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                    )
                }
            }

            Spacer(modifier = Modifier.width(14.dp))

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = stringResource(DsR.string.most_played_featured_label),
                        style = MaterialTheme.typography.labelSmall,
                        color = accentColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (isActive) {
                        RedWaveIndicator(isPlaying = isPlaying)
                    }
                }

                Text(
                    text = item.track.title,
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontFamily = resolveTrackTitleFontFamily(
                            item.track.fontKey,
                            MaterialTheme.typography.titleMedium.fontFamily ?: VPlayerArabicFontFamily,
                        ),
                        fontWeight = FontWeight.SemiBold,
                        textDirection = TextDirection.ContentOrRtl,
                    ),
                    color = if (isActive) accentColor else MaterialTheme.colorScheme.onBackground,
                    maxLines = 2,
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

                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.onBackground,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.background,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = playsLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.background,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MostPlayedTrackRow(
    rank: Int,
    item: MostPlayedTrack,
    isActive: Boolean,
    isPlaying: Boolean,
    onClick: () -> Unit,
) {
    val accentColor = MaterialTheme.colorScheme.primary
    val artistText = item.track.artist.ifBlank { stringResource(DsR.string.ui_unknown_artist) }
    val playsLabel = pluralStringResource(
        DsR.plurals.plays_count,
        item.manualPlayCount,
        item.manualPlayCount,
    )
    val rowBackground = if (isActive) {
        accentColor.copy(alpha = 0.08f)
    } else {
        Color.Transparent
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .background(rowBackground)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .testTag("most_played_row_${item.track.id}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier.width(32.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (isActive) {
                RedWaveIndicator(isPlaying = isPlaying)
            } else {
                Text(
                    text = stringResource(DsR.string.most_played_rank_badge, rank),
                    style = VPlayerThemeExtras.textStyles.duration,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }

        Spacer(modifier = Modifier.width(10.dp))

        AlbumArtThumbnail(
            albumArtUri = item.track.albumArtUri,
            contentDescription = item.track.title,
            size = 46.dp,
            cornerRadius = 10.dp,
        )

        Spacer(modifier = Modifier.width(12.dp))

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = item.track.title,
                style = MaterialTheme.typography.bodyLarge.copy(
                    fontFamily = resolveTrackTitleFontFamily(
                        item.track.fontKey,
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

        Surface(
            shape = CircleShape,
            color = if (isActive) accentColor.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surface,
            modifier = Modifier.border(
                width = 1.dp,
                color = if (isActive) accentColor.copy(alpha = 0.5f) else MaterialTheme.colorScheme.outline.copy(alpha = 0.6f),
                shape = CircleShape,
            ),
        ) {
            Text(
                text = playsLabel,
                style = MaterialTheme.typography.labelSmall,
                color = if (isActive) accentColor else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
            )
        }
    }
}
