package com.vplayer.feature.library

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vplayer.core.data.local.mediastore.SafHiddenAudioScanner
import com.vplayer.core.designsystem.R as DsR
import com.vplayer.core.designsystem.components.DottedDivider
import com.vplayer.core.designsystem.components.NothingDotGridBackground
import com.vplayer.core.designsystem.components.NothingIconButton
import com.vplayer.core.designsystem.components.NothingStatusDot
import com.vplayer.core.designsystem.components.NothingSurfaceCard
import com.vplayer.core.designsystem.components.formatPlayTimeMs
import com.vplayer.core.designsystem.theme.VPlayerDurationTextStyle
import com.vplayer.core.designsystem.theme.VPlayerMonoDetailStyle
import com.vplayer.core.designsystem.theme.VPlayerTheme
import com.vplayer.core.designsystem.theme.VPlayerThemeExtras
import com.vplayer.core.player.engine.AppLanguage
import com.vplayer.core.player.engine.AppPreferences
import kotlinx.coroutines.launch

/**
 * Stateful full-screen Settings destination connected to the shared [LibraryViewModel]
 * so preference updates apply live without disturbing playback.
 */
@Composable
fun SettingsRoute(
    viewModel: LibraryViewModel,
    onOpenThemeSettings: () -> Unit = {},
    onOpenHiddenFiles: () -> Unit = {},
    onOpenRecentlyDeleted: () -> Unit = {},
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val appPreferences by viewModel.appPreferences.collectAsStateWithLifecycle()
    val hiddenTracks by viewModel.hiddenTracks.collectAsStateWithLifecycle()
    val trashedTracks by viewModel.trashedTracks.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val safFolderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { treeUri: Uri? ->
        if (treeUri != null) {
            val ok = viewModel.addSafHiddenFolder(treeUri)
            scope.launch {
                val messageRes = if (ok) {
                    DsR.string.settings_saf_folder_added
                } else {
                    DsR.string.settings_saf_permission_error
                }
                snackbarHostState.showSnackbar(context.getString(messageRes))
            }
        }
    }

    SettingsScreen(
        appPreferences = appPreferences,
        hiddenTracksCount = hiddenTracks.size,
        trashedTracksCount = trashedTracks.size,
        snackbarHostState = snackbarHostState,
        onSelectLayoutDirection = viewModel::setLayoutDirection,
        onSelectLanguage = viewModel::setLanguage,
        onOpenThemeSettings = onOpenThemeSettings,
        onUpdateSeekInterval = viewModel::setSeekIntervalSeconds,
        onToggleShortAudio = viewModel::setShowShortAudio,
        onOpenHiddenFiles = onOpenHiddenFiles,
        onOpenRecentlyDeleted = onOpenRecentlyDeleted,
        onToggleSystemHiddenFiles = { enabled ->
            viewModel.setShowSystemHiddenFiles(enabled)
            if (enabled && appPreferences.safHiddenTreeUris.isEmpty()) {
                safFolderPickerLauncher.launch(null)
            }
        },
        onPickSafFolder = { safFolderPickerLauncher.launch(null) },
        onRemoveSafFolder = viewModel::removeSafHiddenFolder,
        onDismiss = onDismiss,
        modifier = modifier,
    )
}

/**
 * Full-screen Nothing OS Settings destination divided into extensible sections.
 * Order:
 * 1. Layout direction (RTL default / LTR)
 * 2. Language (Arabic / English / System default)
 * 3. Play time statistics (Total = Music + Video, Music, Video)
 * 4. Library & Files (Short audio < 15s, Hidden files screen, Hidden system files via SAF)
 */
@Composable
fun SettingsScreen(
    appPreferences: AppPreferences,
    hiddenTracksCount: Int = 0,
    trashedTracksCount: Int = 0,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
    onSelectLayoutDirection: (isRtl: Boolean) -> Unit,
    onSelectLanguage: (AppLanguage) -> Unit,
    onOpenThemeSettings: () -> Unit = {},
    onUpdateSeekInterval: (Int) -> Unit = {},
    onToggleShortAudio: (Boolean) -> Unit = {},
    onOpenHiddenFiles: () -> Unit = {},
    onOpenRecentlyDeleted: () -> Unit = {},
    onToggleSystemHiddenFiles: (Boolean) -> Unit = {},
    onPickSafFolder: () -> Unit = {},
    onRemoveSafFolder: (String) -> Unit = {},
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BackHandler(onBack = onDismiss)
    var showSeekIntervalDialog by remember { mutableStateOf(false) }

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .testTag("settings_screen"),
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
                // Header with Back button
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    NothingIconButton(
                        icon = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = stringResource(DsR.string.settings_cd_back),
                        visualSize = 40.dp,
                        iconSize = 20.dp,
                        onClick = onDismiss,
                        testTag = "settings_back_button",
                    )
                    Text(
                        text = stringResource(DsR.string.settings_title),
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onBackground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                DottedDivider(modifier = Modifier.padding(horizontal = 16.dp))

                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .windowInsetsPadding(
                            WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom),
                        )
                        .testTag("settings_list"),
                    contentPadding = PaddingValues(
                        start = 16.dp,
                        end = 16.dp,
                        top = 18.dp,
                        bottom = 28.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(24.dp),
                ) {
                    // Section 1: Display & Interface (Layout Direction, Language)
                    item(key = "section_interface") {
                        SettingsSection(
                            title = stringResource(DsR.string.settings_section_interface),
                            testTag = "settings_section_interface",
                        ) {
                            // 1. Layout direction (RTL / LTR)
                            SettingsGroupCard(
                                title = stringResource(DsR.string.settings_direction_label),
                                subtitle = stringResource(DsR.string.settings_direction_subtitle),
                                testTag = "settings_group_direction",
                            ) {
                                SettingsOptionRow(
                                    label = stringResource(DsR.string.settings_direction_rtl),
                                    badge = stringResource(DsR.string.settings_direction_rtl_badge),
                                    isSelected = appPreferences.isRtl,
                                    onClick = { onSelectLayoutDirection(true) },
                                    testTag = "settings_direction_rtl",
                                )
                                DottedDivider(modifier = Modifier.padding(horizontal = 16.dp))
                                SettingsOptionRow(
                                    label = stringResource(DsR.string.settings_direction_ltr),
                                    badge = stringResource(DsR.string.settings_direction_ltr_badge),
                                    isSelected = !appPreferences.isRtl,
                                    onClick = { onSelectLayoutDirection(false) },
                                    testTag = "settings_direction_ltr",
                                )
                            }

                            // 2. Language (Arabic / English / System default)
                            SettingsGroupCard(
                                title = stringResource(DsR.string.settings_language_label),
                                subtitle = stringResource(DsR.string.settings_language_subtitle),
                                testTag = "settings_group_language",
                            ) {
                                SettingsOptionRow(
                                    label = stringResource(DsR.string.settings_language_arabic),
                                    badge = stringResource(DsR.string.settings_language_arabic_badge),
                                    isSelected = appPreferences.language == AppLanguage.ARABIC,
                                    onClick = { onSelectLanguage(AppLanguage.ARABIC) },
                                    testTag = "settings_language_arabic",
                                )
                                DottedDivider(modifier = Modifier.padding(horizontal = 16.dp))
                                SettingsOptionRow(
                                    label = stringResource(DsR.string.settings_language_english),
                                    badge = stringResource(DsR.string.settings_language_english_badge),
                                    isSelected = appPreferences.language == AppLanguage.ENGLISH,
                                    onClick = { onSelectLanguage(AppLanguage.ENGLISH) },
                                    testTag = "settings_language_english",
                                )
                                DottedDivider(modifier = Modifier.padding(horizontal = 16.dp))
                                SettingsOptionRow(
                                    label = stringResource(DsR.string.settings_language_system),
                                    badge = stringResource(DsR.string.settings_language_system_badge),
                                    isSelected = appPreferences.language == AppLanguage.SYSTEM,
                                    onClick = { onSelectLanguage(AppLanguage.SYSTEM) },
                                    testTag = "settings_language_system",
                                )
                            }
                        }
                    }

                    // Theme & Appearance section
                    item(key = "section_theme") {
                        SettingsSection(
                            title = stringResource(DsR.string.settings_section_theme),
                            testTag = "settings_section_theme",
                        ) {
                            SettingsGroupCard(
                                title = stringResource(DsR.string.settings_theme_label),
                                subtitle = stringResource(DsR.string.settings_theme_subtitle),
                                testTag = "settings_group_theme",
                            ) {
                                SettingsNavRow(
                                    icon = Icons.Rounded.Palette,
                                    label = stringResource(DsR.string.settings_theme_label),
                                    badge = stringResource(themePresetLabelRes(appPreferences.theme.presetId)),
                                    onClick = onOpenThemeSettings,
                                    testTag = "settings_theme_row",
                                )
                            }
                        }
                    }

                    // Playback section (Seek interval 1..600s)
                    item(key = "section_playback") {
                        SettingsSection(
                            title = stringResource(DsR.string.settings_section_playback),
                            testTag = "settings_section_playback",
                        ) {
                            SettingsGroupCard(
                                title = stringResource(DsR.string.settings_seek_interval_label),
                                subtitle = stringResource(DsR.string.settings_seek_interval_subtitle),
                                testTag = "settings_group_seek_interval",
                            ) {
                                SettingsNavRow(
                                    icon = Icons.Rounded.FastForward,
                                    label = stringResource(DsR.string.settings_seek_interval_label),
                                    badge = stringResource(
                                        DsR.string.settings_seek_interval_badge_fmt,
                                        appPreferences.seekIntervalSeconds,
                                    ),
                                    onClick = { showSeekIntervalDialog = true },
                                    testTag = "settings_seek_interval_row",
                                )
                            }
                        }
                    }

                    // Section 2: Statistics (Play Time)
                    item(key = "section_stats") {
                        SettingsSection(
                            title = stringResource(DsR.string.settings_section_stats),
                            testTag = "settings_section_stats",
                        ) {
                            // 3. Play time (Total, Music, Video)
                            SettingsGroupCard(
                                title = stringResource(DsR.string.settings_playtime_title),
                                subtitle = stringResource(DsR.string.settings_playtime_subtitle),
                                testTag = "settings_group_playtime",
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 14.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    PlayTimeStatRow(
                                        label = stringResource(DsR.string.settings_playtime_total),
                                        durationMs = appPreferences.totalPlayTimeMs,
                                        isHighlighted = true,
                                        testTag = "settings_playtime_total",
                                    )
                                    DottedDivider()
                                    PlayTimeStatRow(
                                        label = stringResource(DsR.string.settings_playtime_music),
                                        durationMs = appPreferences.musicPlayTimeMs,
                                        isHighlighted = false,
                                        testTag = "settings_playtime_music",
                                    )
                                    PlayTimeStatRow(
                                        label = stringResource(DsR.string.settings_playtime_video),
                                        durationMs = appPreferences.videoPlayTimeMs,
                                        isHighlighted = false,
                                        testTag = "settings_playtime_video",
                                    )
                                }
                            }
                        }
                    }

                    // Section 3: Library & Files (Short Audio, Hidden Files, System Hidden via SAF)
                    item(key = "section_library_header") {
                        SettingsSection(
                            title = stringResource(DsR.string.settings_section_library),
                            testTag = "settings_section_library",
                        ) {}
                    }

                    item(key = "library_short_audio") {
                        // 1. Show files shorter than 15 seconds (default off)
                        SettingsGroupCard(
                            title = stringResource(DsR.string.settings_short_audio_label),
                            subtitle = stringResource(DsR.string.settings_short_audio_subtitle),
                            testTag = "settings_group_short_audio",
                        ) {
                            SettingsSwitchRow(
                                label = stringResource(DsR.string.settings_short_audio_label),
                                checked = appPreferences.showShortAudio,
                                onCheckedChange = onToggleShortAudio,
                                testTag = "settings_short_audio_toggle",
                            )
                        }
                    }

                    item(key = "library_hidden_files") {
                        // 2. Hidden files destination
                        SettingsGroupCard(
                            title = stringResource(DsR.string.settings_hidden_files_label),
                            subtitle = stringResource(DsR.string.settings_hidden_files_subtitle),
                            testTag = "settings_group_hidden_files",
                        ) {
                            SettingsNavRow(
                                icon = Icons.Rounded.VisibilityOff,
                                label = stringResource(DsR.string.settings_hidden_files_label),
                                badge = stringResource(
                                    DsR.string.settings_hidden_files_count_fmt,
                                    hiddenTracksCount,
                                ),
                                onClick = onOpenHiddenFiles,
                                testTag = "settings_hidden_files_row",
                            )
                        }
                    }

                    item(key = "library_recently_deleted") {
                        // 3. Recently deleted (Trash) destination
                        SettingsGroupCard(
                            title = stringResource(DsR.string.settings_recently_deleted_label),
                            subtitle = stringResource(DsR.string.settings_recently_deleted_subtitle),
                            testTag = "settings_group_recently_deleted",
                        ) {
                            SettingsNavRow(
                                icon = Icons.Rounded.DeleteOutline,
                                label = stringResource(DsR.string.settings_recently_deleted_label),
                                badge = stringResource(
                                    DsR.string.settings_recently_deleted_count_fmt,
                                    trashedTracksCount,
                                ),
                                onClick = onOpenRecentlyDeleted,
                                testTag = "settings_recently_deleted_row",
                            )
                        }
                    }

                    item(key = "library_system_hidden") {
                        // 3. Show hidden system files (.nomedia / dot-prefixed) via SAF
                        SettingsGroupCard(
                            title = stringResource(DsR.string.settings_system_hidden_label),
                            subtitle = stringResource(DsR.string.settings_system_hidden_subtitle),
                            testTag = "settings_group_system_hidden",
                        ) {
                            SettingsSwitchRow(
                                label = stringResource(DsR.string.settings_system_hidden_label),
                                checked = appPreferences.showSystemHiddenFiles,
                                onCheckedChange = onToggleSystemHiddenFiles,
                                testTag = "settings_system_hidden_toggle",
                            )

                            DottedDivider(modifier = Modifier.padding(horizontal = 16.dp))

                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = stringResource(
                                            DsR.string.settings_saf_folders_count_fmt,
                                            appPreferences.safHiddenTreeUris.size,
                                        ),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )

                                    Surface(
                                        onClick = onPickSafFolder,
                                        shape = CircleShape,
                                        color = MaterialTheme.colorScheme.background,
                                        border = BorderStroke(
                                            width = 1.dp,
                                            color = VPlayerThemeExtras.colors.accentRed,
                                        ),
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("settings_saf_pick_folder_button"),
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.FolderOpen,
                                                contentDescription = null,
                                                tint = VPlayerThemeExtras.colors.accentRed,
                                                modifier = Modifier.size(16.dp),
                                            )
                                            Text(
                                                text = stringResource(DsR.string.settings_saf_pick_folder),
                                                style = MaterialTheme.typography.labelLarge,
                                                color = MaterialTheme.colorScheme.onBackground,
                                                maxLines = 1,
                                            )
                                        }
                                    }
                                }

                                appPreferences.safHiddenTreeUris.sorted().forEach { uriString ->
                                    SafFolderRow(
                                        uriString = uriString,
                                        onRemove = { onRemoveSafFolder(uriString) },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showSeekIntervalDialog) {
        SeekIntervalDialog(
            initialSeconds = appPreferences.seekIntervalSeconds,
            onDismiss = { showSeekIntervalDialog = false },
            onSave = { seconds ->
                onUpdateSeekInterval(seconds)
                showSeekIntervalDialog = false
            },
        )
    }
}

@Composable
fun SeekIntervalDialog(
    initialSeconds: Int,
    onDismiss: () -> Unit,
    onSave: (Int) -> Unit,
) {
    var rawText by remember(initialSeconds) { mutableStateOf(initialSeconds.toString()) }
    val parsed = AppPreferences.parseSeekIntervalSeconds(rawText)
    val isInvalid = parsed == null

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        modifier = Modifier.testTag("settings_seek_interval_dialog"),
        title = {
            Text(
                text = stringResource(DsR.string.settings_seek_interval_dialog_title),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onBackground,
            )
        },
        text = {
            SeekIntervalInputBody(
                rawText = rawText,
                isInvalid = isInvalid,
                onRawTextChange = { input ->
                    rawText = input.filter { it.isDigit() }.take(3)
                },
            )
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(
                    text = stringResource(DsR.string.ui_cancel),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = parsed != null,
                onClick = { parsed?.let(onSave) },
                modifier = Modifier.testTag("settings_seek_interval_save_button"),
            ) {
                Text(
                    text = stringResource(DsR.string.ui_save),
                    color = if (parsed != null) {
                        VPlayerThemeExtras.colors.accentRed
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                    },
                )
            }
        },
    )
}

@Composable
fun SeekIntervalDialogCard(
    initialSeconds: Int,
    onDismiss: () -> Unit,
    onSave: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    var rawText by remember(initialSeconds) { mutableStateOf(initialSeconds.toString()) }
    val parsed = AppPreferences.parseSeekIntervalSeconds(rawText)
    val isInvalid = parsed == null

    NothingSurfaceCard(
        modifier = modifier
            .fillMaxWidth()
            .testTag("settings_seek_interval_dialog"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(DsR.string.settings_seek_interval_dialog_title),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onBackground,
            )
            SeekIntervalInputBody(
                rawText = rawText,
                isInvalid = isInvalid,
                onRawTextChange = { input ->
                    rawText = input.filter { it.isDigit() }.take(3)
                },
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(onClick = onDismiss) {
                    Text(
                        text = stringResource(DsR.string.ui_cancel),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(
                    enabled = parsed != null,
                    onClick = { parsed?.let(onSave) },
                    modifier = Modifier.testTag("settings_seek_interval_save_button"),
                ) {
                    Text(
                        text = stringResource(DsR.string.ui_save),
                        color = if (parsed != null) {
                            VPlayerThemeExtras.colors.accentRed
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun SeekIntervalInputBody(
    rawText: String,
    isInvalid: Boolean,
    onRawTextChange: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = rawText,
            onValueChange = onRawTextChange,
            singleLine = true,
            isError = isInvalid,
            label = {
                Text(text = stringResource(DsR.string.settings_seek_interval_hint))
            },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("settings_seek_interval_input"),
        )
        if (isInvalid) {
            Text(
                text = stringResource(DsR.string.settings_seek_interval_error_range),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("settings_seek_interval_error"),
            )
        }
    }
}

/**
 * Reusable section container allowing future setting groups to be appended cleanly.
 */
@Composable
fun SettingsSection(
    title: String,
    modifier: Modifier = Modifier,
    testTag: String = "settings_section",
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag(testTag),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(horizontal = 4.dp),
        ) {
            NothingStatusDot(
                isActive = false,
                contentDescription = null,
                size = 6.dp,
            )
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        content()
    }
}

/**
 * Bordered OLED card grouping a single setting's header, description, and controls.
 */
@Composable
fun SettingsGroupCard(
    title: String,
    subtitle: String? = null,
    modifier: Modifier = Modifier,
    testTag: String = "settings_group_card",
    content: @Composable ColumnScope.() -> Unit,
) {
    NothingSurfaceCard(
        modifier = modifier
            .fillMaxWidth()
            .testTag(testTag),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        DottedDivider(modifier = Modifier.padding(horizontal = 16.dp))
        content()
    }
}

/**
 * Accessible selectable radio row enforcing a minimum 52.dp touch target and Nothing OS dot marker.
 */
@Composable
fun SettingsOptionRow(
    label: String,
    badge: String,
    isSelected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    testTag: String = "settings_option_row",
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .semantics {
                this.selected = isSelected
                this.role = Role.RadioButton
            }
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Radio indicator ring with red dot when selected
        Box(
            modifier = Modifier
                .size(20.dp)
                .clip(CircleShape)
                .background(Color.Transparent),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                modifier = Modifier.size(18.dp),
                shape = CircleShape,
                color = Color.Transparent,
                border = BorderStroke(
                    width = 1.dp,
                    color = if (isSelected) {
                        VPlayerThemeExtras.colors.accentRed
                    } else {
                        MaterialTheme.colorScheme.outline
                    },
                ),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    if (isSelected) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(VPlayerThemeExtras.colors.accentRed),
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.width(12.dp))

        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = if (isSelected) {
                MaterialTheme.colorScheme.onBackground
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )

        Spacer(modifier = Modifier.width(8.dp))

        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.background,
            border = BorderStroke(
                width = 1.dp,
                color = if (isSelected) {
                    VPlayerThemeExtras.colors.accentRed
                } else {
                    MaterialTheme.colorScheme.outline
                },
            ),
        ) {
            Text(
                text = badge,
                style = VPlayerMonoDetailStyle,
                color = if (isSelected) {
                    MaterialTheme.colorScheme.onBackground
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 1,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
    }
}

@Composable
private fun PlayTimeStatRow(
    label: String,
    durationMs: Long,
    isHighlighted: Boolean,
    testTag: String,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(testTag),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = if (isHighlighted) {
                MaterialTheme.colorScheme.onBackground
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = formatPlayTimeMs(durationMs),
            style = VPlayerDurationTextStyle,
            color = if (isHighlighted) {
                VPlayerThemeExtras.colors.accentRed
            } else {
                MaterialTheme.colorScheme.onBackground
            },
            maxLines = 1,
        )
    }
}

@Composable
private fun SettingsSwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(testTag),
            colors = SwitchDefaults.colors(
                checkedThumbColor = MaterialTheme.colorScheme.onBackground,
                checkedTrackColor = VPlayerThemeExtras.colors.accentRed,
                uncheckedThumbColor = MaterialTheme.colorScheme.onSurfaceVariant,
                uncheckedTrackColor = MaterialTheme.colorScheme.background,
                uncheckedBorderColor = MaterialTheme.colorScheme.outline,
            ),
        )
    }
}

@Composable
private fun SettingsNavRow(
    icon: ImageVector,
    label: String,
    badge: String,
    onClick: () -> Unit,
    testTag: String,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .testTag(testTag)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.background,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        ) {
            Text(
                text = badge,
                style = VPlayerMonoDetailStyle,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                modifier = Modifier
                    .padding(horizontal = 10.dp, vertical = 4.dp)
                    .testTag("${testTag}_badge"),
            )
        }
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun SafFolderRow(
    uriString: String,
    onRemove: () -> Unit,
) {
    val label = remember(uriString) {
        val parsed = runCatching { Uri.parse(uriString) }.getOrNull()
        if (parsed != null) {
            SafHiddenAudioScanner.extractReadableTreeName(parsed)
        } else {
            uriString
        }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .testTag("settings_saf_folder_row"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.FolderOpen,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        IconButton(
            onClick = onRemove,
            modifier = Modifier.testTag("settings_saf_remove_folder"),
        ) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = stringResource(DsR.string.settings_saf_remove_folder_cd, label),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Preview(name = "SettingsScreen - RTL Arabic", showBackground = true, backgroundColor = 0xFF000000)
@Composable
private fun SettingsScreenRtlPreview() {
    VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl, languageTag = "ar") {
        SettingsScreen(
            appPreferences = AppPreferences(
                isRtl = true,
                language = AppLanguage.ARABIC,
                musicPlayTimeMs = 5_432_000L,
                videoPlayTimeMs = 1_234_000L,
            ),
            onSelectLayoutDirection = {},
            onSelectLanguage = {},
            onDismiss = {},
        )
    }
}

@Preview(name = "SettingsScreen - LTR English", showBackground = true, backgroundColor = 0xFF000000)
@Composable
private fun SettingsScreenLtrPreview() {
    VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Ltr, languageTag = "en") {
        SettingsScreen(
            appPreferences = AppPreferences(
                isRtl = false,
                language = AppLanguage.ENGLISH,
                musicPlayTimeMs = 5_432_000L,
                videoPlayTimeMs = 1_234_000L,
            ),
            onSelectLayoutDirection = {},
            onSelectLanguage = {},
            onDismiss = {},
        )
    }
}
