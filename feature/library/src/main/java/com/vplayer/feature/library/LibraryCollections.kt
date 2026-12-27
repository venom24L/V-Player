package com.vplayer.feature.library

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.res.painterResource
import com.vplayer.core.designsystem.components.NothingIconButton
import com.vplayer.core.designsystem.components.VPlayerTransportIcons
import com.vplayer.core.designsystem.components.VPlayerUiIcons
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vplayer.core.data.model.MediaAlbum
import com.vplayer.core.data.model.MediaArtist
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.designsystem.R as DsR
import com.vplayer.core.designsystem.components.DottedDivider
import com.vplayer.core.designsystem.components.formatDurationMs
import androidx.compose.ui.res.pluralStringResource
import com.vplayer.core.designsystem.theme.VPlayerThemeExtras

@Composable
internal fun ArtistsContent(
    artists: List<MediaArtist>,
    selectedArtist: MediaArtist?,
    artistTracks: List<MediaTrack>,
    activeTrackId: Long?,
    isPlaying: Boolean,
    onOpenArtist: (MediaArtist) -> Unit,
    onCloseArtist: () -> Unit,
    onPlayAll: (List<MediaTrack>) -> Unit,
    onShufflePlay: (List<MediaTrack>) -> Unit,
    onTrackClick: (Int) -> Unit,
    artistSearchQuery: String = "",
    onArtistSearchQueryChange: (String) -> Unit = {},
    selectedTrackIds: Set<Long> = emptySet(),
    onTrackLongClick: (MediaTrack) -> Unit = {},
    onToggleSelectAllTracks: (() -> Unit)? = null,
    listState: LazyListState = rememberLazyListState(),
    detailListState: LazyListState = rememberLazyListState(),
) {
    val unknownLabel = stringResource(DsR.string.lib_unknown_label)

    if (selectedArtist != null) {
        val displayName = if (selectedArtist.isUnknown) unknownLabel else selectedArtist.name
        CollectionDetailContent(
            title = displayName,
            subtitle = null,
            trackCount = artistTracks.size,
            totalDurationMs = selectedArtist.totalDurationMs,
            artworkUri = selectedArtist.artworkUri,
            backContentDescription = stringResource(DsR.string.lib_cd_back_artists),
            tracks = artistTracks,
            activeTrackId = activeTrackId,
            isPlaying = isPlaying,
            onBack = onCloseArtist,
            onPlayAll = { onPlayAll(artistTracks) },
            onShufflePlay = { onShufflePlay(artistTracks) },
            onTrackClick = onTrackClick,
            selectedTrackIds = selectedTrackIds,
            onTrackLongClick = onTrackLongClick,
            onToggleSelectAllTracks = onToggleSelectAllTracks,
            listState = detailListState,
            testTagPrefix = "artist_detail",
        )
        return
    }

    if (artists.isEmpty() && artistSearchQuery.isBlank()) {
        CenteredStateCard(
            iconPainter = painterResource(VPlayerUiIcons.Artist),
            title = stringResource(DsR.string.lib_state_artists_empty_title),
            subtitle = stringResource(DsR.string.lib_state_artists_empty_subtitle),
            testTag = "library_state_artists_empty",
        )
        return
    }

    Column(modifier = Modifier.fillMaxSize()) {
        DottedSearchBar(
            query = artistSearchQuery,
            onQueryChange = onArtistSearchQueryChange,
            placeholder = stringResource(DsR.string.lib_artists_search_placeholder),
            barTestTag = "artists_search_bar",
            inputTestTag = "artists_search_input",
            clearTestTag = "artists_search_clear",
            clearContentDescription = stringResource(DsR.string.lib_cd_clear_artists_search),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
        )
        DottedDivider(modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))

        if (artists.isEmpty()) {
            CenteredStateCard(
                iconPainter = painterResource(VPlayerUiIcons.SearchOff),
                title = stringResource(DsR.string.lib_artists_search_empty_title, artistSearchQuery.trim()),
                subtitle = stringResource(DsR.string.lib_artists_search_empty_subtitle),
                actionLabel = stringResource(DsR.string.lib_cd_clear_artists_search),
                onActionClick = { onArtistSearchQueryChange("") },
                testTag = "library_state_artists_no_results",
            )
        } else {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("artists_lazy_column"),
                    contentPadding = PaddingValues(bottom = 16.dp),
                ) {
                    itemsIndexed(
                        items = artists,
                        key = { _, artist -> artist.key },
                        contentType = { _, _ -> "artist" },
                    ) { index, artist ->
                        val displayName = if (artist.isUnknown) unknownLabel else artist.name
                        CollectionRow(
                            title = displayName,
                            subtitle = "${pluralStringResource(DsR.plurals.tracks_count, artist.trackCount, artist.trackCount)} · ${formatDurationMs(artist.totalDurationMs)}",
                            artworkUri = artist.artworkUri,
                            onClick = { onOpenArtist(artist) },
                            testTag = "artist_row_${artist.key}",
                        )
                        if (index < artists.lastIndex) {
                            DottedDivider(modifier = Modifier.padding(horizontal = 16.dp))
                        }
                    }
                }
                ElevatorFastScroller(
                    listState = listState,
                    itemCount = artists.size,
                    modifier = Modifier.align(Alignment.CenterEnd),
                )
            }
        }
    }
}

@Composable
internal fun AlbumsContent(
    albums: List<MediaAlbum>,
    selectedAlbum: MediaAlbum?,
    albumTracks: List<MediaTrack>,
    activeTrackId: Long?,
    isPlaying: Boolean,
    onOpenAlbum: (MediaAlbum) -> Unit,
    onCloseAlbum: () -> Unit,
    onPlayAll: (List<MediaTrack>) -> Unit,
    onShufflePlay: (List<MediaTrack>) -> Unit,
    onTrackClick: (Int) -> Unit,
    selectedTrackIds: Set<Long> = emptySet(),
    onTrackLongClick: (MediaTrack) -> Unit = {},
    onToggleSelectAllTracks: (() -> Unit)? = null,
    listState: LazyListState = rememberLazyListState(),
    detailListState: LazyListState = rememberLazyListState(),
) {
    val unknownLabel = stringResource(DsR.string.lib_unknown_label)

    if (selectedAlbum != null) {
        val displayTitle = if (selectedAlbum.isUnknown) unknownLabel else selectedAlbum.title
        val artistSubtitle = when {
            selectedAlbum.artistLabel != null -> selectedAlbum.artistLabel
            selectedAlbum.isArtistUnknown -> unknownLabel
            else -> null
        }
        CollectionDetailContent(
            title = displayTitle,
            subtitle = artistSubtitle,
            trackCount = albumTracks.size,
            totalDurationMs = selectedAlbum.totalDurationMs,
            artworkUri = selectedAlbum.artworkUri,
            backContentDescription = stringResource(DsR.string.lib_cd_back_albums),
            tracks = albumTracks,
            activeTrackId = activeTrackId,
            isPlaying = isPlaying,
            onBack = onCloseAlbum,
            onPlayAll = { onPlayAll(albumTracks) },
            onShufflePlay = { onShufflePlay(albumTracks) },
            onTrackClick = onTrackClick,
            selectedTrackIds = selectedTrackIds,
            onTrackLongClick = onTrackLongClick,
            onToggleSelectAllTracks = onToggleSelectAllTracks,
            listState = detailListState,
            testTagPrefix = "album_detail",
        )
        return
    }

    if (albums.isEmpty()) {
        CenteredStateCard(
            iconPainter = painterResource(VPlayerUiIcons.Disc),
            title = stringResource(DsR.string.lib_state_albums_empty_title),
            subtitle = stringResource(DsR.string.lib_state_albums_empty_subtitle),
            testTag = "library_state_albums_empty",
        )
        return
    }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .testTag("albums_lazy_column"),
            contentPadding = PaddingValues(bottom = 16.dp),
        ) {
            itemsIndexed(
                items = albums,
                key = { _, album -> album.key },
                contentType = { _, _ -> "album" },
            ) { index, album ->
                val displayTitle = if (album.isUnknown) unknownLabel else album.title
                val artistPrefix = when {
                    album.artistLabel != null -> album.artistLabel
                    album.isArtistUnknown -> unknownLabel
                    else -> null
                }
                val meta = "${pluralStringResource(DsR.plurals.tracks_count, album.trackCount, album.trackCount)} · ${formatDurationMs(album.totalDurationMs)}"
                CollectionRow(
                    title = displayTitle,
                    subtitle = if (artistPrefix != null) "$artistPrefix · $meta" else meta,
                    artworkUri = album.artworkUri,
                    onClick = { onOpenAlbum(album) },
                    testTag = "album_row_${album.key}",
                )
                if (index < albums.lastIndex) {
                    DottedDivider(modifier = Modifier.padding(horizontal = 16.dp))
                }
            }
        }
        ElevatorFastScroller(
            listState = listState,
            itemCount = albums.size,
            modifier = Modifier.align(Alignment.CenterEnd),
        )
    }
}

@Composable
private fun CollectionRow(
    title: String,
    subtitle: String,
    artworkUri: String?,
    onClick: () -> Unit,
    testTag: String,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Strictly downsampled 48.dp thumbnail via Coil 3
        AlbumArtThumbnail(
            albumArtUri = artworkUri,
            contentDescription = title,
            size = 48.dp,
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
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
            Text(
                text = subtitle,
                style = VPlayerThemeExtras.textStyles.duration.copy(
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
internal fun CollectionDetailContent(
    title: String,
    subtitle: String?,
    trackCount: Int,
    totalDurationMs: Long,
    artworkUri: String?,
    backContentDescription: String,
    tracks: List<MediaTrack>,
    activeTrackId: Long?,
    isPlaying: Boolean,
    onBack: () -> Unit,
    onPlayAll: () -> Unit,
    onShufflePlay: () -> Unit,
    onTrackClick: (Int) -> Unit,
    selectedTrackIds: Set<Long> = emptySet(),
    onTrackLongClick: (MediaTrack) -> Unit = {},
    onToggleSelectAllTracks: (() -> Unit)? = null,
    listState: LazyListState = rememberLazyListState(),
    onRemoveTrack: ((MediaTrack) -> Unit)? = null,
    removeTrackContentDescription: ((MediaTrack) -> String)? = null,
    removeTrackTestTagPrefix: String? = null,
    onAddTracksClick: (() -> Unit)? = null,
    addTracksLabel: String? = null,
    emptyContent: (@Composable () -> Unit)? = null,
    testTagPrefix: String,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .testTag(testTagPrefix),
    ) {
        // Header with back arrow, downsampled album cover, and metadata
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 4.dp, end = 16.dp, top = 4.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.testTag("${testTagPrefix}_back_button"),
            ) {
                Icon(
                    painter = painterResource(VPlayerUiIcons.Back),
                    contentDescription = backContentDescription,
                    tint = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.size(22.dp),
                )
            }
            AlbumArtThumbnail(
                albumArtUri = artworkUri,
                contentDescription = title,
                size = 56.dp,
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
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
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            textDirection = TextDirection.ContentOrRtl,
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = "${pluralStringResource(DsR.plurals.tracks_count, trackCount, trackCount)} · ${formatDurationMs(totalDurationMs)}",
                    style = VPlayerThemeExtras.textStyles.duration,
                    color = VPlayerThemeExtras.colors.textMuted,
                    maxLines = 1,
                )
            }
            if (onToggleSelectAllTracks != null && tracks.isNotEmpty()) {
                val allSelected = tracks.all { it.id in selectedTrackIds }
                NothingIconButton(
                    painter = painterResource(if (allSelected) VPlayerUiIcons.Deselect else VPlayerUiIcons.SelectAll),
                    contentDescription = stringResource(
                        if (allSelected) DsR.string.lib_deselect_all else DsR.string.lib_select_all,
                    ),
                    isActive = allSelected,
                    visualSize = 40.dp,
                    iconSize = 20.dp,
                    onClick = onToggleSelectAllTracks,
                    testTag = "${testTagPrefix}_select_all_button",
                )
            }
        }

        // Play All & Shuffle action pills (>= 48.dp touch targets)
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
                enabled = tracks.isNotEmpty(),
                onClick = onPlayAll,
                modifier = Modifier.weight(1f),
                testTag = "collection_play_all_button",
            )
            CollectionActionPill(
                label = stringResource(DsR.string.lib_shuffle_play),
                painter = painterResource(VPlayerTransportIcons.Shuffle),
                isPrimary = false,
                enabled = tracks.isNotEmpty(),
                onClick = onShufflePlay,
                modifier = Modifier.weight(1f),
                testTag = "collection_shuffle_button",
            )
        }

        if (onAddTracksClick != null && addTracksLabel != null) {
            Spacer(modifier = Modifier.height(6.dp))
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .heightIn(min = 48.dp)
                    .semantics { role = Role.Button }
                    .testTag("playlist_add_tracks_button"),
                onClick = onAddTracksClick,
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surface,
                contentColor = MaterialTheme.colorScheme.primary,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)),
                tonalElevation = 0.dp,
                shadowElevation = 0.dp,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        painter = painterResource(VPlayerUiIcons.Add),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = addTracksLabel,
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(6.dp))
        DottedDivider(modifier = Modifier.padding(horizontal = 16.dp))

        if (tracks.isEmpty() && emptyContent != null) {
            emptyContent()
        } else {
            TracksListContent(
                tracks = tracks,
                activeTrackId = activeTrackId,
                isPlaying = isPlaying,
                onTrackClick = onTrackClick,
                selectedTrackIds = selectedTrackIds,
                onTrackLongClick = onTrackLongClick,
                listState = listState,
                onRemoveTrack = onRemoveTrack,
                removeTrackContentDescription = removeTrackContentDescription,
                removeTrackTestTagPrefix = removeTrackTestTagPrefix,
            )
        }
    }
}

@Composable
internal fun CollectionActionPill(
    label: String,
    painter: Painter,
    isPrimary: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    testTag: String,
) {
    val containerColor: Color = if (isPrimary) {
        MaterialTheme.colorScheme.onBackground
    } else {
        MaterialTheme.colorScheme.surface
    }
    val contentColor: Color = if (isPrimary) {
        MaterialTheme.colorScheme.background
    } else {
        MaterialTheme.colorScheme.onBackground
    }
    val borderStroke: BorderStroke? = if (isPrimary) {
        null
    } else {
        BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    }

    Surface(
        modifier = modifier
            .heightIn(min = 48.dp)
            .semantics { role = Role.Button }
            .testTag(testTag),
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        color = containerColor,
        contentColor = contentColor,
        border = borderStroke,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painter = painter,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
