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
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.designsystem.R as DsR
import com.vplayer.core.designsystem.components.DottedDivider
import com.vplayer.core.designsystem.components.NothingDotGridBackground
import com.vplayer.core.designsystem.components.VPlayerFastScroller
import com.vplayer.core.designsystem.components.VPlayerUiIcons
import com.vplayer.core.designsystem.components.formatDurationMs
import com.vplayer.core.designsystem.theme.VPlayerThemeExtras
import java.util.Locale

private val LongSetSaver = listSaver<Set<Long>, Long>(
    save = { it.toList() },
    restore = { it.toSet() },
)

/**
 * Normalizes Arabic and English text for forgiving title/artist search inside the
 * custom shuffle exclusions picker.
 */
internal fun normalizeShuffleSearchText(raw: String): String {
    if (raw.isEmpty()) return ""
    val sb = StringBuilder(raw.length)
    for (ch in raw) {
        when (ch) {
            // Strip Arabic tashkeel (diacritics) and tatweel
            in '\u064B'..'\u065F', '\u0670', '\u0640' -> continue
            // Normalize alef variants
            '\u0622', '\u0623', '\u0625', '\u0671' -> sb.append('\u0627')
            // Normalize alef maqsura -> ya
            '\u0649' -> sb.append('\u064A')
            // Normalize ta marbuta -> ha
            '\u0629' -> sb.append('\u0647')
            else -> sb.append(ch)
        }
    }
    return sb.toString().trim().lowercase(Locale.ROOT)
}

/**
 * Full-screen picker allowing the user to manually exclude audio files from shuffle.
 * Selections are stored in a draft set that persists while searching and are committed
 * only when tapping Done; Cancel or system back discards changes.
 */
@Composable
internal fun CustomShuffleExclusionsScreen(
    tracks: List<MediaTrack>,
    initialExcludedIds: Set<Long>,
    onDone: (Set<Long>) -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val activeLibraryIds = remember(tracks) {
        tracks.mapTo(HashSet(tracks.size)) { it.id }
    }
    var selectedIds by rememberSaveable(stateSaver = LongSetSaver) {
        mutableStateOf(initialExcludedIds.intersect(activeLibraryIds))
    }
    var searchQuery by rememberSaveable { mutableStateOf("") }

    val normalizedQuery = remember(searchQuery) { normalizeShuffleSearchText(searchQuery) }
    val filteredTracks = remember(tracks, normalizedQuery) {
        if (normalizedQuery.isEmpty()) {
            tracks
        } else {
            tracks.filter { track ->
                normalizeShuffleSearchText(track.title).contains(normalizedQuery) ||
                    normalizeShuffleSearchText(track.artist).contains(normalizedQuery)
            }
        }
    }
    val selectedCount = remember(selectedIds, activeLibraryIds) {
        selectedIds.count { it in activeLibraryIds }
    }
    val badgeText = if (selectedCount == 0) {
        stringResource(DsR.string.settings_shuffle_custom_none_badge)
    } else {
        pluralStringResource(DsR.plurals.shuffle_excluded_count, selectedCount, selectedCount)
    }
    val unknownArtistLabel = stringResource(DsR.string.settings_shuffle_custom_unknown_artist)
    val selectedCd = stringResource(DsR.string.settings_shuffle_custom_selected_cd)
    val unselectedCd = stringResource(DsR.string.settings_shuffle_custom_unselected_cd)

    Box(
        modifier = modifier
            .fillMaxSize()
            .testTag("shuffle_exclusions_screen"),
    ) {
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
            // Header
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = stringResource(DsR.string.settings_shuffle_custom_picker_title),
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onBackground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Surface(
                        shape = CircleShape,
                        color = if (selectedCount > 0) {
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                        } else {
                            MaterialTheme.colorScheme.surface
                        },
                        border = BorderStroke(
                            1.dp,
                            if (selectedCount > 0) {
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)
                            } else {
                                MaterialTheme.colorScheme.outlineVariant
                            },
                        ),
                        modifier = Modifier.testTag("shuffle_exclusions_count_badge"),
                    ) {
                        Text(
                            text = badgeText,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (selectedCount > 0) {
                                VPlayerThemeExtras.colors.readableAccentOnSurface
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        )
                    }
                }
                Text(
                    text = stringResource(DsR.string.settings_shuffle_custom_picker_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            DottedDivider(modifier = Modifier.padding(horizontal = 16.dp))

            // Search bar
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = {
                    Text(
                        text = stringResource(DsR.string.settings_shuffle_custom_search_placeholder),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                leadingIcon = {
                    Icon(
                        painter = painterResource(VPlayerUiIcons.Search),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(
                            onClick = { searchQuery = "" },
                            modifier = Modifier.testTag("shuffle_exclusions_search_clear"),
                        ) {
                            Icon(
                                painter = painterResource(VPlayerUiIcons.Close),
                                contentDescription = stringResource(DsR.string.settings_shuffle_custom_clear_search),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = MaterialTheme.colorScheme.surface,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                    focusedBorderColor = MaterialTheme.colorScheme.primary,
                    unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp)
                    .testTag("shuffle_exclusions_search_input"),
            )

            // Library list
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .imePadding(),
            ) {
                when {
                    tracks.isEmpty() -> {
                        ShuffleExclusionEmptyState(
                            iconRes = VPlayerUiIcons.MusicLibrary,
                            title = stringResource(DsR.string.settings_shuffle_custom_empty_library_title),
                            subtitle = stringResource(DsR.string.settings_shuffle_custom_empty_library_subtitle),
                            testTag = "shuffle_exclusions_empty_library",
                        )
                    }

                    filteredTracks.isEmpty() -> {
                        ShuffleExclusionEmptyState(
                            iconRes = VPlayerUiIcons.SearchOff,
                            title = stringResource(DsR.string.settings_shuffle_custom_no_results_title),
                            subtitle = stringResource(DsR.string.settings_shuffle_custom_no_results_subtitle),
                            testTag = "shuffle_exclusions_no_results",
                        )
                    }

                    else -> {
                        val listState = rememberLazyListState()
                        Box(modifier = Modifier.fillMaxSize()) {
                            LazyColumn(
                                state = listState,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .testTag("shuffle_exclusions_list"),
                            contentPadding = PaddingValues(
                                start = 16.dp,
                                end = 16.dp,
                                top = 2.dp,
                                bottom = 12.dp,
                            ),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            items(
                                items = filteredTracks,
                                key = { it.id },
                            ) { track ->
                                val isExcluded = track.id in selectedIds
                                val artistDisplay = track.artist.trim().ifEmpty { unknownArtistLabel }
                                val durationDisplay = formatDurationMs(track.durationMs)
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = if (isExcluded) {
                                        MaterialTheme.colorScheme.primary.copy(alpha = 0.09f)
                                    } else {
                                        MaterialTheme.colorScheme.surface
                                    },
                                    border = BorderStroke(
                                        width = 1.dp,
                                        color = if (isExcluded) {
                                            MaterialTheme.colorScheme.primary.copy(alpha = 0.48f)
                                        } else {
                                            MaterialTheme.colorScheme.outlineVariant
                                        },
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(14.dp))
                                        .testTag("shuffle_exclusions_item_${track.id}")
                                        .semantics(mergeDescendants = true) {
                                            role = Role.Checkbox
                                            selected = isExcluded
                                            contentDescription = "${track.title}, $artistDisplay, " +
                                                if (isExcluded) selectedCd else unselectedCd
                                        }
                                        .clickable {
                                            selectedIds = if (isExcluded) {
                                                selectedIds - track.id
                                            } else {
                                                selectedIds + track.id
                                            }
                                        },
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 60.dp)
                                            .padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(40.dp)
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(MaterialTheme.colorScheme.background),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Icon(
                                                painter = painterResource(VPlayerUiIcons.MusicNote),
                                                contentDescription = null,
                                                tint = if (isExcluded) {
                                                    VPlayerThemeExtras.colors.readableAccentOnSurface
                                                } else {
                                                    MaterialTheme.colorScheme.onSurfaceVariant
                                                },
                                                modifier = Modifier.size(20.dp),
                                            )
                                        }

                                        Column(
                                            modifier = Modifier.weight(1f),
                                            verticalArrangement = Arrangement.spacedBy(2.dp),
                                        ) {
                                            Text(
                                                text = track.title,
                                                style = MaterialTheme.typography.bodyLarge.copy(
                                                    fontWeight = if (isExcluded) FontWeight.SemiBold else FontWeight.Normal,
                                                ),
                                                color = MaterialTheme.colorScheme.onSurface,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            ) {
                                                Text(
                                                    text = artistDisplay,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f, fill = false),
                                                )
                                                Text(
                                                    text = "•",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                                Text(
                                                    text = durationDisplay,
                                                    style = MaterialTheme.typography.bodySmall.copy(
                                                        textDirection = TextDirection.Ltr,
                                                    ),
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1,
                                                )
                                            }
                                        }

                                        // Clear checkmark indicator
                                        Surface(
                                            shape = CircleShape,
                                            color = if (isExcluded) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.background
                                            },
                                            border = BorderStroke(
                                                width = if (isExcluded) 0.dp else 1.5.dp,
                                                color = if (isExcluded) {
                                                    MaterialTheme.colorScheme.primary
                                                } else {
                                                    MaterialTheme.colorScheme.outline
                                                },
                                            ),
                                            modifier = Modifier
                                                .size(26.dp)
                                                .testTag("shuffle_exclusions_check_${track.id}"),
                                        ) {
                                            if (isExcluded) {
                                                Box(contentAlignment = Alignment.Center) {
                                                    Icon(
                                                        painter = painterResource(VPlayerUiIcons.Check),
                                                        contentDescription = null,
                                                        tint = MaterialTheme.colorScheme.onPrimary,
                                                        modifier = Modifier.size(16.dp),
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
                                itemCount = filteredTracks.size,
                                modifier = Modifier.align(Alignment.CenterEnd),
                            )
                        }
                    }
                }
            }

            // Fixed bottom action bar (Done & Cancel)
            Surface(
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .windowInsetsPadding(
                            WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom),
                        ),
                ) {
                    DottedDivider()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedButton(
                            onClick = onCancel,
                            shape = CircleShape,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = MaterialTheme.colorScheme.onSurface,
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("shuffle_exclusions_cancel_button"),
                        ) {
                            Text(
                                text = stringResource(DsR.string.settings_shuffle_custom_cancel),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Button(
                            onClick = { onDone(selectedIds.intersect(activeLibraryIds)) },
                            shape = CircleShape,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary,
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("shuffle_exclusions_done_button"),
                        ) {
                            Text(
                                text = stringResource(DsR.string.settings_shuffle_custom_done),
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

@Composable
private fun ShuffleExclusionEmptyState(
    iconRes: Int,
    title: String,
    subtitle: String,
    testTag: String,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp)
            .testTag(testTag),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.size(64.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    painter = painterResource(iconRes),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(28.dp),
                )
            }
        }
        Spacer(modifier = Modifier.height(14.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}
