package com.vplayer.feature.library

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.sp
import android.text.format.Formatter
import androidx.compose.foundation.lazy.itemsIndexed
import com.vplayer.core.data.local.mediastore.MediaPermissionHelper
import com.vplayer.core.data.local.mediastore.RecoveryCandidate
import com.vplayer.core.data.local.mediastore.RecoveryCandidateSource
import com.vplayer.core.data.local.mediastore.SafHiddenAudioScanner
import com.vplayer.core.data.logging.AppErrorLog
import com.vplayer.core.data.logging.LogShareRange
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.data.video.VideoPlaybackStore
import com.vplayer.core.designsystem.R as DsR
import com.vplayer.core.designsystem.components.ConfirmDeleteDialog
import com.vplayer.core.designsystem.components.DottedDivider
import com.vplayer.core.designsystem.components.ThemeOrnamentGlyph
import com.vplayer.core.designsystem.components.NothingDotGridBackground
import com.vplayer.core.designsystem.components.NothingIconButton
import com.vplayer.core.designsystem.components.NothingStatusDot
import com.vplayer.core.designsystem.components.NothingSurfaceCard
import com.vplayer.core.designsystem.components.VPlayerFastScroller
import com.vplayer.core.designsystem.components.VPlayerUiIcons
import com.vplayer.core.designsystem.components.VPlayerVerticalScrollbar
import com.vplayer.core.designsystem.components.formatDurationMs
import com.vplayer.core.designsystem.components.formatPlayTimeMs
import com.vplayer.core.designsystem.theme.LocalAnimationsEnabled
import com.vplayer.core.designsystem.theme.VPlayerOrnamentStyle
import com.vplayer.core.designsystem.theme.VPlayerTheme
import com.vplayer.core.designsystem.theme.VPlayerThemeExtras
import com.vplayer.core.player.engine.AppLanguage
import com.vplayer.core.player.engine.AppPreferences
import com.vplayer.core.player.util.BatteryOptimizationHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Compact internal destinations inside [SettingsScreen].
 * Theme and Recently Deleted open as dedicated full-screen routes from the hub.
 */
enum class SettingsSubPage {
    HUB,
    LANGUAGE,
    FILES,
    RECOVERY,
    PLAYBACK,
    SHUFFLE_EXCLUSIONS,
    PLAY_TIME,
    ERROR_LOG,
}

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
    val libraryUiState by viewModel.uiState.collectAsStateWithLifecycle()
    val hiddenTracks by viewModel.hiddenTracks.collectAsStateWithLifecycle()
    val trashedTracks by viewModel.trashedTracks.collectAsStateWithLifecycle()
    val recoveryState by viewModel.recoveryState.collectAsStateWithLifecycle()
    val recoveryEvent by viewModel.recoveryEvent.collectAsStateWithLifecycle()
    val availableAudioTracks = remember(libraryUiState) {
        (libraryUiState as? LibraryUiState.Content)?.allAudioTracks.orEmpty()
    }
    val trashedTrackIds = remember(trashedTracks) {
        trashedTracks.mapTo(HashSet(trashedTracks.size)) { it.id }
    }
    val context = LocalContext.current
    val videoStore = remember(context) { VideoPlaybackStore.getInstance(context) }
    val trashedVideos by videoStore.trashedVideos.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    var permissionRevision by remember { mutableStateOf(0) }

    LaunchedEffect(recoveryEvent) {
        val event = recoveryEvent ?: return@LaunchedEffect
        val message = when {
            event.exportedCount > 0 && event.failedCount == 0 ->
                context.getString(DsR.string.settings_recovery_success_fmt, event.exportedCount)
            event.exportedCount > 0 ->
                context.getString(DsR.string.settings_recovery_partial_fmt, event.exportedCount, event.failedCount)
            else ->
                context.getString(DsR.string.settings_recovery_failed)
        }
        snackbarHostState.showSnackbar(message)
        viewModel.clearRecoveryEvent()
    }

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

    val permissionsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { _ ->
        permissionRevision++
        viewModel.onPermissionResult(MediaPermissionHelper.hasAudioReadPermission(context))
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                permissionRevision++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val hasAudioPerm = remember(permissionRevision) {
        MediaPermissionHelper.hasAudioReadPermission(context)
    }
    val hasVideoPerm = remember(permissionRevision) {
        MediaPermissionHelper.hasVideoReadPermission(context)
    }
    val hasNotifPerm = remember(permissionRevision) {
        MediaPermissionHelper.hasNotificationPermission(context)
    }
    val isIgnoringBatteryOpt = remember(permissionRevision) {
        BatteryOptimizationHelper.isIgnoringBatteryOptimizations(context)
    }

    SettingsScreen(
        appPreferences = appPreferences,
        hiddenTracksCount = hiddenTracks.size,
        trashedTracksCount = trashedTracks.size + trashedVideos.size,
        snackbarHostState = snackbarHostState,
        hasAudioPermission = hasAudioPerm,
        hasVideoPermission = hasVideoPerm,
        hasNotificationPermission = hasNotifPerm,
        isIgnoringBatteryOptimizations = isIgnoringBatteryOpt,
        onRequestMissingPermissions = {
            val missing = MediaPermissionHelper.missingRuntimePermissions(context)
            if (missing.isNotEmpty()) {
                permissionsLauncher.launch(missing)
            }
        },
        onRequestNotificationPermission = {
            val notifPerm = MediaPermissionHelper.requiredNotificationPermission()
            if (notifPerm != null && !MediaPermissionHelper.hasNotificationPermission(context)) {
                permissionsLauncher.launch(arrayOf(notifPerm))
            }
        },
        onRequestBatteryOptimization = {
            viewModel.setBatteryOptimizationPromptDismissed(true)
            BatteryOptimizationHelper.launchRequestExemption(context)
        },
        onOpenBatterySettings = {
            BatteryOptimizationHelper.launchBatteryUsageSettings(context)
        },
        onOpenAppSettings = {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", context.packageName, null)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { context.startActivity(intent) }
        },
        onSelectLayoutDirection = viewModel::setLayoutDirection,
        onSelectLanguage = viewModel::setLanguage,
        onOpenThemeSettings = onOpenThemeSettings,
        onUpdateSeekInterval = viewModel::setSeekIntervalSeconds,
        onToggleIncludeLongTracksInShuffle = viewModel::setIncludeLongTracksInShuffle,
        availableTracks = availableAudioTracks,
        trashedTrackIds = trashedTrackIds,
        onSaveExcludedShuffleTrackIds = viewModel::setExcludedShuffleTrackIds,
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
        recoveryState = recoveryState,
        recoveryListState = viewModel.settingsRecoveryListState,
        onScanRecoverableAudio = viewModel::scanRecoverableAudio,
        onRecoverAll = { viewModel.recoverCandidates(recoveryState.candidates) },
        onRecoverCandidate = { candidate -> viewModel.recoverCandidates(listOf(candidate)) },
        hubScrollState = viewModel.settingsHubScrollState,
        languageListState = viewModel.settingsLanguageListState,
        filesListState = viewModel.settingsFilesListState,
        playbackListState = viewModel.settingsPlaybackListState,
        playTimeListState = viewModel.settingsPlayTimeListState,
        errorLogVerticalScrollState = viewModel.settingsErrorLogVerticalScrollState,
        errorLogHorizontalScrollState = viewModel.settingsErrorLogHorizontalScrollState,
        onDismiss = onDismiss,
        modifier = modifier,
    )
}

/**
 * Compact Nothing OS Settings hub designed to fit all 6 rows on one phone screen without scrolling:
 * - Theme (contains Layout direction, 16-color grid, HEX picker, corners, font scale, wallpaper)
 * - Language
 * - Files (short audio < 15s, hidden files, system hidden files + SAF folder, permissions)
 * - Recently Deleted
 * - Playback
 * - Play Time
 */
@Composable
fun SettingsScreen(
    appPreferences: AppPreferences,
    hiddenTracksCount: Int = 0,
    trashedTracksCount: Int = 0,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
    hasAudioPermission: Boolean = true,
    hasVideoPermission: Boolean = true,
    hasNotificationPermission: Boolean = true,
    isIgnoringBatteryOptimizations: Boolean = true,
    onRequestMissingPermissions: () -> Unit = {},
    onRequestNotificationPermission: () -> Unit = {},
    onRequestBatteryOptimization: () -> Unit = {},
    onOpenBatterySettings: () -> Unit = {},
    onOpenAppSettings: () -> Unit = {},
    onSelectLayoutDirection: (isRtl: Boolean) -> Unit,
    onSelectLanguage: (AppLanguage) -> Unit,
    onOpenThemeSettings: () -> Unit = {},
    onUpdateSeekInterval: (Int) -> Unit = {},
    onToggleIncludeLongTracksInShuffle: (Boolean) -> Unit = {},
    availableTracks: List<MediaTrack> = emptyList(),
    trashedTrackIds: Set<Long> = emptySet(),
    onSaveExcludedShuffleTrackIds: (Set<Long>) -> Unit = {},
    onToggleShortAudio: (Boolean) -> Unit = {},
    onOpenHiddenFiles: () -> Unit = {},
    onOpenRecentlyDeleted: () -> Unit = {},
    onToggleSystemHiddenFiles: (Boolean) -> Unit = {},
    onPickSafFolder: () -> Unit = {},
    onRemoveSafFolder: (String) -> Unit = {},
    recoveryState: RecoveryUiState = RecoveryUiState(),
    recoveryListState: LazyListState = rememberLazyListState(),
    onScanRecoverableAudio: () -> Unit = {},
    onRecoverAll: () -> Unit = {},
    onRecoverCandidate: (RecoveryCandidate) -> Unit = {},
    hubScrollState: ScrollState = rememberScrollState(),
    languageListState: LazyListState = rememberLazyListState(),
    filesListState: LazyListState = rememberLazyListState(),
    playbackListState: LazyListState = rememberLazyListState(),
    playTimeListState: LazyListState = rememberLazyListState(),
    errorLogVerticalScrollState: ScrollState = rememberScrollState(),
    errorLogHorizontalScrollState: ScrollState = rememberScrollState(),
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var activeSubPage by rememberSaveable { mutableStateOf(SettingsSubPage.HUB) }
    var showSeekIntervalDialog by remember { mutableStateOf(false) }
    var playTimeFilter by rememberSaveable { mutableStateOf(PlayTimeFilter.TOTAL) }
    var showPlayTimeCalendarDialog by rememberSaveable { mutableStateOf(false) }
    var showPlayTimeInfoDialog by rememberSaveable { mutableStateOf(false) }
    val animationsEnabled = LocalAnimationsEnabled.current

    val activeExcludedShuffleCount = remember(appPreferences.excludedShuffleTrackIds, availableTracks) {
        val activeIds = availableTracks.mapTo(HashSet(availableTracks.size)) { it.id }
        appPreferences.excludedShuffleTrackIds.count { it in activeIds }
    }

    val handleBack: () -> Unit = {
        when (activeSubPage) {
            SettingsSubPage.RECOVERY -> activeSubPage = SettingsSubPage.FILES
            SettingsSubPage.SHUFFLE_EXCLUSIONS -> activeSubPage = SettingsSubPage.PLAYBACK
            SettingsSubPage.HUB -> onDismiss()
            else -> activeSubPage = SettingsSubPage.HUB
        }
    }
    BackHandler(onBack = handleBack)

    val headerTitleRes = when (activeSubPage) {
        SettingsSubPage.HUB -> DsR.string.settings_title
        SettingsSubPage.LANGUAGE -> DsR.string.settings_nav_language
        SettingsSubPage.FILES -> DsR.string.settings_nav_files
        SettingsSubPage.RECOVERY -> DsR.string.settings_recovery_title
        SettingsSubPage.PLAYBACK -> DsR.string.settings_nav_playback
        SettingsSubPage.SHUFFLE_EXCLUSIONS -> DsR.string.settings_shuffle_custom_picker_title
        SettingsSubPage.PLAY_TIME -> DsR.string.settings_nav_playtime
        SettingsSubPage.ERROR_LOG -> DsR.string.settings_nav_error_log
    }

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .testTag("settings_screen"),
        containerColor = Color.Transparent,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { _ ->
        Box(modifier = Modifier.fillMaxSize()) {
            if (activeSubPage == SettingsSubPage.PLAY_TIME) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.background),
                )
            } else {
                NothingDotGridBackground(modifier = Modifier.fillMaxSize())
            }

            if (activeSubPage == SettingsSubPage.SHUFFLE_EXCLUSIONS) {
                CustomShuffleExclusionsScreen(
                    tracks = availableTracks,
                    initialExcludedIds = appPreferences.excludedShuffleTrackIds,
                    onDone = { selectedIds ->
                        val preservedTrashedIds = appPreferences.excludedShuffleTrackIds.intersect(trashedTrackIds)
                        onSaveExcludedShuffleTrackIds(selectedIds + preservedTrashedIds)
                        activeSubPage = SettingsSubPage.PLAYBACK
                    },
                    onCancel = {
                        activeSubPage = SettingsSubPage.PLAYBACK
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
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
                    if (activeSubPage == SettingsSubPage.PLAY_TIME) {
                        PlayTimeHeader(
                            onBack = handleBack,
                            onOpenCalendar = { showPlayTimeCalendarDialog = true },
                            onOpenInfo = { showPlayTimeInfoDialog = true },
                        )
                    } else {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            NothingIconButton(
                                painter = painterResource(VPlayerUiIcons.Back),
                                contentDescription = stringResource(
                                    if (activeSubPage == SettingsSubPage.HUB) {
                                        DsR.string.settings_cd_back
                                    } else {
                                        DsR.string.settings_cd_back_to_hub
                                    },
                                ),
                                visualSize = 40.dp,
                                iconSize = 20.dp,
                                onClick = handleBack,
                                testTag = "settings_back_button",
                            )
                            Text(
                                text = stringResource(headerTitleRes),
                                style = MaterialTheme.typography.headlineSmall,
                                color = MaterialTheme.colorScheme.onBackground,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        DottedDivider(modifier = Modifier.padding(horizontal = 16.dp))
                    }

                    AnimatedContent(
                        targetState = activeSubPage,
                        transitionSpec = {
                            if (!animationsEnabled) {
                                fadeIn(tween(0)) togetherWith fadeOut(tween(0))
                            } else {
                                val forward = targetState != SettingsSubPage.HUB
                                (fadeIn(tween(180)) + slideInHorizontally(tween(200)) { width ->
                                    if (forward) width / 8 else -width / 8
                                }) togetherWith (fadeOut(tween(140)) + slideOutHorizontally(tween(160)) { width ->
                                    if (forward) -width / 10 else width / 10
                                })
                            }
                        },
                        label = "settings_subpage",
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .windowInsetsPadding(
                                WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom),
                            ),
                    ) { page ->
                    when (page) {
                        SettingsSubPage.HUB -> SettingsHubContent(
                            appPreferences = appPreferences,
                            hiddenTracksCount = hiddenTracksCount,
                            trashedTracksCount = trashedTracksCount,
                            allPermissionsGranted = hasAudioPermission &&
                                hasVideoPermission &&
                                hasNotificationPermission &&
                                isIgnoringBatteryOptimizations,
                            isIgnoringBatteryOptimizations = isIgnoringBatteryOptimizations,
                            scrollState = hubScrollState,
                            onOpenTheme = onOpenThemeSettings,
                            onOpenLanguage = { activeSubPage = SettingsSubPage.LANGUAGE },
                            onOpenFiles = { activeSubPage = SettingsSubPage.FILES },
                            onOpenRecentlyDeleted = onOpenRecentlyDeleted,
                            onOpenPlayback = { activeSubPage = SettingsSubPage.PLAYBACK },
                            onOpenPlayTime = { activeSubPage = SettingsSubPage.PLAY_TIME },
                            onOpenErrorLog = {
                                AppErrorLog.refresh()
                                activeSubPage = SettingsSubPage.ERROR_LOG
                            },
                        )

                        SettingsSubPage.LANGUAGE -> SettingsLanguagePage(
                            appPreferences = appPreferences,
                            listState = languageListState,
                            onSelectLanguage = onSelectLanguage,
                        )

                        SettingsSubPage.FILES -> SettingsFilesPage(
                            appPreferences = appPreferences,
                            hiddenTracksCount = hiddenTracksCount,
                            recoverableCount = recoveryState.candidates.size,
                            hasAudioPermission = hasAudioPermission,
                            hasVideoPermission = hasVideoPermission,
                            hasNotificationPermission = hasNotificationPermission,
                            isIgnoringBatteryOptimizations = isIgnoringBatteryOptimizations,
                            listState = filesListState,
                            onToggleShortAudio = onToggleShortAudio,
                            onOpenHiddenFiles = onOpenHiddenFiles,
                            onOpenRecoveryTool = {
                                onScanRecoverableAudio()
                                activeSubPage = SettingsSubPage.RECOVERY
                            },
                            onToggleSystemHiddenFiles = onToggleSystemHiddenFiles,
                            onPickSafFolder = onPickSafFolder,
                            onRemoveSafFolder = onRemoveSafFolder,
                            onRequestMissingPermissions = onRequestMissingPermissions,
                            onRequestBatteryOptimization = onRequestBatteryOptimization,
                            onOpenBatterySettings = onOpenBatterySettings,
                            onOpenAppSettings = onOpenAppSettings,
                        )

                        SettingsSubPage.RECOVERY -> SettingsRecoveryPage(
                            recoveryState = recoveryState,
                            listState = recoveryListState,
                            onScanRecoverableAudio = onScanRecoverableAudio,
                            onRecoverAll = onRecoverAll,
                            onRecoverCandidate = onRecoverCandidate,
                        )

                        SettingsSubPage.PLAYBACK -> SettingsPlaybackPage(
                            appPreferences = appPreferences,
                            excludedShuffleCount = activeExcludedShuffleCount,
                            hasNotificationPermission = hasNotificationPermission,
                            isIgnoringBatteryOptimizations = isIgnoringBatteryOptimizations,
                            listState = playbackListState,
                            onEditSeekInterval = { showSeekIntervalDialog = true },
                            onToggleIncludeLongTracksInShuffle = onToggleIncludeLongTracksInShuffle,
                            onOpenCustomShuffleExclusions = {
                                activeSubPage = SettingsSubPage.SHUFFLE_EXCLUSIONS
                            },
                            onRequestNotificationPermission = onRequestNotificationPermission,
                            onRequestBatteryOptimization = onRequestBatteryOptimization,
                            onOpenBatterySettings = onOpenBatterySettings,
                        )

                        SettingsSubPage.SHUFFLE_EXCLUSIONS -> Unit

                        SettingsSubPage.PLAY_TIME -> SettingsPlayTimePage(
                            appPreferences = appPreferences,
                            selectedFilter = playTimeFilter,
                            onSelectFilter = { playTimeFilter = it },
                            showCalendarDialog = showPlayTimeCalendarDialog,
                            onDismissCalendarDialog = { showPlayTimeCalendarDialog = false },
                            showInfoDialog = showPlayTimeInfoDialog,
                            onDismissInfoDialog = { showPlayTimeInfoDialog = false },
                            listState = playTimeListState,
                        )

                        SettingsSubPage.ERROR_LOG -> SettingsErrorLogPage(
                            snackbarHostState = snackbarHostState,
                            verticalScrollState = errorLogVerticalScrollState,
                            horizontalScrollState = errorLogHorizontalScrollState,
                        )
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

/**
 * Compact Nothing OS Settings hub arranged as a 2-column card grid (plus a full-width
 * Error Log card) so all 7 sections fill the viewport comfortably without scrolling on
 * compact devices (e.g., Galaxy A06 360x800dp) in both Arabic RTL and English LTR.
 */
@Composable
private fun SettingsHubContent(
    appPreferences: AppPreferences,
    hiddenTracksCount: Int,
    trashedTracksCount: Int,
    allPermissionsGranted: Boolean,
    isIgnoringBatteryOptimizations: Boolean,
    scrollState: ScrollState = rememberScrollState(),
    onOpenTheme: () -> Unit,
    onOpenLanguage: () -> Unit,
    onOpenFiles: () -> Unit,
    onOpenRecentlyDeleted: () -> Unit,
    onOpenPlayback: () -> Unit,
    onOpenPlayTime: () -> Unit,
    onOpenErrorLog: () -> Unit,
) {
    val directionBadge = stringResource(
        if (appPreferences.isRtl) {
            DsR.string.settings_direction_rtl_badge
        } else {
            DsR.string.settings_direction_ltr_badge
        },
    )
    val languageBadge = stringResource(
        when (appPreferences.language) {
            AppLanguage.ARABIC -> DsR.string.settings_language_arabic_badge
            AppLanguage.ENGLISH -> DsR.string.settings_language_english_badge
            AppLanguage.SYSTEM -> DsR.string.settings_language_system_badge
        },
    )
    val seekBadge = stringResource(
        DsR.string.settings_seek_interval_badge_fmt,
        appPreferences.seekIntervalSeconds,
    )
    val totalPlayTimeBadge = remember(appPreferences.musicPlayTimeMs, appPreferences.videoPlayTimeMs) {
        formatPlayTimeMs(appPreferences.musicPlayTimeMs + appPreferences.videoPlayTimeMs)
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(scrollState)
                .padding(horizontal = 16.dp, vertical = 14.dp)
                .testTag("settings_list"),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
        // Row 1: Theme & Language
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val activeThemeStyle = com.vplayer.core.designsystem.theme.VPlayerThemeStyle.fromKey(appPreferences.theme.themeStyleKey)
            val themeStyleBadge = if (activeThemeStyle == com.vplayer.core.designsystem.theme.VPlayerThemeStyle.VELVET_DUSK) {
                "${stringResource(DsR.string.theme_style_badge_velvet)} · $directionBadge"
            } else {
                directionBadge
            }
            SettingsHubGridCard(
                painter = painterResource(VPlayerUiIcons.Theme),
                label = stringResource(DsR.string.settings_nav_theme),
                badgeText = themeStyleBadge,
                onClick = onOpenTheme,
                testTag = "settings_theme_row",
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            )
            SettingsHubGridCard(
                painter = painterResource(VPlayerUiIcons.Language),
                label = stringResource(DsR.string.settings_nav_language),
                badgeText = languageBadge,
                onClick = onOpenLanguage,
                testTag = "settings_language_row",
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            )
        }

        // Row 2: Files & Recently Deleted
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SettingsHubGridCard(
                painter = painterResource(VPlayerUiIcons.Folder),
                label = stringResource(DsR.string.settings_nav_files),
                badgeText = hiddenTracksCount.takeIf { it > 0 }?.toString(),
                showAlertDot = !allPermissionsGranted,
                onClick = onOpenFiles,
                testTag = "settings_files_row",
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            )
            SettingsHubGridCard(
                painter = painterResource(VPlayerUiIcons.Trash),
                label = stringResource(DsR.string.settings_nav_recently_deleted),
                badgeText = trashedTracksCount.takeIf { it > 0 }?.toString(),
                badgeContentDescription = trashedTracksCount.takeIf { it > 0 }?.let { count ->
                    pluralStringResource(DsR.plurals.trash_deleted_files_badge_cd, count, count)
                },
                onClick = onOpenRecentlyDeleted,
                testTag = "settings_recently_deleted_row",
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            )
        }

        // Row 3: Playback & Play Time
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SettingsHubGridCard(
                painter = painterResource(VPlayerUiIcons.PlaybackSettings),
                label = stringResource(DsR.string.settings_nav_playback),
                badgeText = seekBadge,
                showAlertDot = !isIgnoringBatteryOptimizations,
                onClick = onOpenPlayback,
                testTag = "settings_playback_row",
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            )
            SettingsHubGridCard(
                painter = painterResource(VPlayerUiIcons.Clock),
                label = stringResource(DsR.string.settings_nav_playtime),
                badgeText = totalPlayTimeBadge,
                badgeForceLtr = true,
                onClick = onOpenPlayTime,
                testTag = "settings_playtime_row",
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            )
        }

        // Row 4: Full-width compact Error Log card
        SettingsHubWideCard(
            painter = painterResource(VPlayerUiIcons.Diagnostics),
            label = stringResource(DsR.string.settings_nav_error_log),
            onClick = onOpenErrorLog,
            testTag = "settings_error_log_row",
            modifier = Modifier.fillMaxWidth(),
        )
    }
        VPlayerVerticalScrollbar(
            scrollState = scrollState,
            modifier = Modifier.align(Alignment.CenterEnd),
        )
    }
}

@Composable
private fun SettingsHubIconBadge(
    painter: Painter,
) {
    val accentColor = MaterialTheme.colorScheme.primary
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.background,
        border = BorderStroke(
            width = 1.dp,
            color = accentColor.copy(alpha = 0.28f),
        ),
        modifier = Modifier.size(42.dp),
    ) {
        Box(
            modifier = Modifier.background(
                Brush.linearGradient(
                    colors = listOf(
                        accentColor.copy(alpha = 0.16f),
                        MaterialTheme.colorScheme.background,
                    ),
                ),
            ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painter,
                contentDescription = null,
                tint = VPlayerThemeExtras.colors.readableAccentOnSurface,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

@Composable
private fun SettingsHubGridCard(
    painter: Painter,
    label: String,
    badgeText: String? = null,
    badgeContentDescription: String? = null,
    badgeForceLtr: Boolean = false,
    showAlertDot: Boolean = false,
    onClick: () -> Unit,
    testTag: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(width = 1.dp, color = MaterialTheme.colorScheme.outline),
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
        modifier = modifier
            .heightIn(min = 126.dp)
            .testTag(testTag),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(14.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top,
            ) {
                SettingsHubIconBadge(painter = painter)
                Spacer(modifier = Modifier.width(6.dp))
                Row(
                    modifier = Modifier.weight(1f, fill = false),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (showAlertDot) {
                        if (VPlayerThemeExtras.ornamentStyle == VPlayerOrnamentStyle.HEARTS) {
                            Box(
                                modifier = Modifier
                                    .size(width = 10.dp, height = 6.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.error),
                            )
                        } else {
                            ThemeOrnamentGlyph(
                                color = MaterialTheme.colorScheme.error,
                                size = 8.dp,
                            )
                        }
                    }
                    if (!badgeText.isNullOrBlank()) {
                        SettingsHubBadgePill(
                            text = badgeText,
                            forceLtr = badgeForceLtr,
                            contentDescription = badgeContentDescription,
                            modifier = Modifier.testTag("${testTag}_badge"),
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom,
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Icon(
                    painter = painterResource(VPlayerUiIcons.ChevronRight),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun SettingsHubWideCard(
    painter: Painter,
    label: String,
    onClick: () -> Unit,
    testTag: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(width = 1.dp, color = MaterialTheme.colorScheme.outline),
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
        modifier = modifier
            .heightIn(min = 72.dp)
            .testTag(testTag),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SettingsHubIconBadge(painter = painter)
            Text(
                text = label,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Icon(
                painter = painterResource(VPlayerUiIcons.ChevronRight),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun SettingsHubBadgePill(
    text: String,
    forceLtr: Boolean = false,
    contentDescription: String? = null,
    modifier: Modifier = Modifier,
) {
    val centeredStyle = VPlayerThemeExtras.textStyles.monoDetail.copy(
        platformStyle = PlatformTextStyle(includeFontPadding = false),
        lineHeightStyle = LineHeightStyle(
            alignment = LineHeightStyle.Alignment.Center,
            trim = LineHeightStyle.Trim.Both,
        ),
        textAlign = TextAlign.Center,
        textDirection = if (forceLtr) {
            TextDirection.Ltr
        } else {
            VPlayerThemeExtras.textStyles.monoDetail.textDirection
        },
    )
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.background,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
        modifier = if (contentDescription != null) {
            modifier.semantics(mergeDescendants = true) {
                this.contentDescription = contentDescription
            }
        } else {
            modifier
        },
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .defaultMinSize(minHeight = 24.dp)
                .padding(horizontal = 10.dp, vertical = 4.dp),
        ) {
            Text(
                text = text,
                style = centeredStyle,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun SettingsLanguagePage(
    appPreferences: AppPreferences,
    listState: LazyListState = rememberLazyListState(),
    onSelectLanguage: (AppLanguage) -> Unit,
) {
    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .testTag("settings_subpage_language"),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
        item {
            SettingsGroupCard(
                title = stringResource(DsR.string.settings_language_label),
                subtitle = stringResource(DsR.string.settings_language_subtitle),
                iconPainter = painterResource(VPlayerUiIcons.Translate),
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
        VPlayerFastScroller(
            listState = listState,
            modifier = Modifier.align(Alignment.CenterEnd),
        )
    }
}

@Composable
private fun SettingsFilesPage(
    appPreferences: AppPreferences,
    hiddenTracksCount: Int,
    recoverableCount: Int = 0,
    hasAudioPermission: Boolean,
    hasVideoPermission: Boolean,
    hasNotificationPermission: Boolean,
    isIgnoringBatteryOptimizations: Boolean = true,
    listState: LazyListState = rememberLazyListState(),
    onToggleShortAudio: (Boolean) -> Unit,
    onOpenHiddenFiles: () -> Unit,
    onOpenRecoveryTool: () -> Unit = {},
    onToggleSystemHiddenFiles: (Boolean) -> Unit,
    onPickSafFolder: () -> Unit,
    onRemoveSafFolder: (String) -> Unit,
    onRequestMissingPermissions: () -> Unit,
    onRequestBatteryOptimization: () -> Unit = {},
    onOpenBatterySettings: () -> Unit = {},
    onOpenAppSettings: () -> Unit,
) {
    val allRuntimePermissionsGranted = hasAudioPermission && hasVideoPermission && hasNotificationPermission
    val allPermissionsGranted = allRuntimePermissionsGranted && isIgnoringBatteryOptimizations

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .testTag("settings_subpage_files"),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
        item(key = "recovery_tool") {
            SettingsGroupCard(
                title = stringResource(DsR.string.settings_recovery_title),
                subtitle = stringResource(DsR.string.settings_recovery_subtitle),
                iconPainter = painterResource(VPlayerUiIcons.Refresh),
                testTag = "settings_group_recovery",
            ) {
                SettingsNavRow(
                    iconPainter = painterResource(VPlayerUiIcons.Refresh),
                    label = stringResource(DsR.string.settings_recovery_open_btn),
                    badge = if (recoverableCount > 0) recoverableCount.toString() else "V",
                    onClick = onOpenRecoveryTool,
                    testTag = "settings_recovery_open_button",
                )
            }
        }

        item(key = "short_audio") {
            SettingsGroupCard(
                title = stringResource(DsR.string.settings_short_audio_label),
                subtitle = stringResource(DsR.string.settings_short_audio_subtitle),
                iconPainter = painterResource(VPlayerUiIcons.Timer),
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

        item(key = "hidden_files") {
            SettingsGroupCard(
                title = stringResource(DsR.string.settings_hidden_files_label),
                subtitle = stringResource(DsR.string.settings_hidden_files_subtitle),
                iconPainter = painterResource(VPlayerUiIcons.Hidden),
                testTag = "settings_group_hidden_files",
            ) {
                SettingsNavRow(
                    iconPainter = painterResource(VPlayerUiIcons.Hidden),
                    label = stringResource(DsR.string.settings_hidden_files_label),
                    badge = pluralStringResource(
                        DsR.plurals.files_count,
                        hiddenTracksCount,
                        hiddenTracksCount,
                    ),
                    onClick = onOpenHiddenFiles,
                    testTag = "settings_hidden_files_row",
                )
            }
        }

        item(key = "system_hidden") {
            SettingsGroupCard(
                title = stringResource(DsR.string.settings_system_hidden_label),
                subtitle = stringResource(DsR.string.settings_system_hidden_subtitle),
                iconPainter = painterResource(VPlayerUiIcons.Folder),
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
                            text = pluralStringResource(
                                DsR.plurals.folders_count,
                                appPreferences.safHiddenTreeUris.size,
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
                                color = MaterialTheme.colorScheme.primary,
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
                                    painter = painterResource(VPlayerUiIcons.Folder),
                                    contentDescription = null,
                                    tint = VPlayerThemeExtras.colors.readableAccentOnSurface,
                                    modifier = Modifier.size(18.dp),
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

        item(key = "permissions_status") {
            SettingsGroupCard(
                title = stringResource(DsR.string.settings_permissions_title),
                subtitle = stringResource(DsR.string.settings_permissions_subtitle),
                iconPainter = painterResource(VPlayerUiIcons.Shield),
                testTag = "settings_group_permissions",
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    PermissionStatusLine(
                        painter = painterResource(VPlayerUiIcons.MusicLibrary),
                        label = stringResource(DsR.string.welcome_perm_audio_title),
                        granted = hasAudioPermission,
                    )
                    PermissionStatusLine(
                        painter = painterResource(VPlayerUiIcons.VideoLibrary),
                        label = stringResource(DsR.string.welcome_perm_video_title),
                        granted = hasVideoPermission,
                    )
                    PermissionStatusLine(
                        painter = painterResource(VPlayerUiIcons.Bell),
                        label = stringResource(DsR.string.welcome_perm_notif_title),
                        granted = hasNotificationPermission,
                    )
                    PermissionStatusLine(
                        painter = painterResource(VPlayerUiIcons.Battery),
                        label = stringResource(DsR.string.settings_battery_opt_status_label),
                        granted = isIgnoringBatteryOptimizations,
                        statusText = stringResource(
                            if (isIgnoringBatteryOptimizations) {
                                DsR.string.settings_battery_opt_status_exempt
                            } else {
                                DsR.string.settings_battery_opt_status_restricted
                            },
                        ),
                        highlightDeniedAsError = true,
                        modifier = Modifier.testTag("settings_permissions_battery_row"),
                        badgeTestTag = "settings_permissions_battery_badge",
                    )

                    if (allPermissionsGranted) {
                        Text(
                            text = stringResource(DsR.string.settings_permissions_all_ok),
                            style = MaterialTheme.typography.bodySmall,
                            color = VPlayerThemeExtras.colors.readableAccentOnSurface,
                        )
                    } else {
                        if (!allRuntimePermissionsGranted) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Surface(
                                    onClick = onRequestMissingPermissions,
                                    shape = MaterialTheme.shapes.small,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("settings_permissions_retry_button"),
                                ) {
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    ) {
                                        Text(
                                            text = stringResource(DsR.string.settings_permissions_missing_btn),
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.onPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                Surface(
                                    onClick = onOpenAppSettings,
                                    shape = MaterialTheme.shapes.small,
                                    color = MaterialTheme.colorScheme.background,
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("settings_permissions_open_app_settings"),
                                ) {
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    ) {
                                        Text(
                                            text = stringResource(DsR.string.settings_permissions_open_settings),
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.onBackground,
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }
                        }

                        if (!isIgnoringBatteryOptimizations) {
                            Surface(
                                onClick = onRequestBatteryOptimization,
                                shape = MaterialTheme.shapes.small,
                                color = if (allRuntimePermissionsGranted) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.background
                                },
                                border = if (allRuntimePermissionsGranted) {
                                    null
                                } else {
                                    BorderStroke(1.dp, MaterialTheme.colorScheme.primary)
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag("settings_permissions_battery_request_button"),
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                ) {
                                    Text(
                                        text = stringResource(DsR.string.settings_battery_opt_request_btn),
                                        style = MaterialTheme.typography.labelLarge,
                                        color = if (allRuntimePermissionsGranted) {
                                            MaterialTheme.colorScheme.onPrimary
                                        } else {
                                            MaterialTheme.colorScheme.onBackground
                                        },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            if (allRuntimePermissionsGranted) {
                                Surface(
                                    onClick = onOpenBatterySettings,
                                    shape = MaterialTheme.shapes.small,
                                    color = MaterialTheme.colorScheme.background,
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .testTag("settings_permissions_open_battery_settings"),
                                ) {
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    ) {
                                        Text(
                                            text = stringResource(DsR.string.settings_battery_opt_open_settings_btn),
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.onBackground,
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
        }
    }
        VPlayerFastScroller(
            listState = listState,
            modifier = Modifier.align(Alignment.CenterEnd),
        )
    }
}

@Composable
private fun SettingsRecoveryPage(
    recoveryState: RecoveryUiState,
    listState: LazyListState = rememberLazyListState(),
    onScanRecoverableAudio: () -> Unit,
    onRecoverAll: () -> Unit,
    onRecoverCandidate: (RecoveryCandidate) -> Unit,
) {
    val context = LocalContext.current

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .testTag("settings_subpage_recovery"),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
        item(key = "recovery_controls") {
            SettingsGroupCard(
                title = stringResource(DsR.string.settings_recovery_title),
                subtitle = stringResource(DsR.string.settings_recovery_subtitle),
                iconPainter = painterResource(VPlayerUiIcons.Refresh),
                testTag = "settings_recovery_controls_card",
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Surface(
                        onClick = onScanRecoverableAudio,
                        enabled = !recoveryState.isScanning && !recoveryState.isRecovering,
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.onBackground,
                        contentColor = MaterialTheme.colorScheme.background,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("settings_recovery_scan_button"),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (recoveryState.isScanning) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.background,
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = stringResource(DsR.string.settings_recovery_scanning),
                                    style = MaterialTheme.typography.labelLarge,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            } else {
                                Icon(
                                    painter = painterResource(VPlayerUiIcons.Search),
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = stringResource(DsR.string.settings_recovery_scan_btn),
                                    style = MaterialTheme.typography.labelLarge,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }

                    if (recoveryState.candidates.isNotEmpty()) {
                        Surface(
                            onClick = onRecoverAll,
                            enabled = !recoveryState.isScanning && !recoveryState.isRecovering,
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("settings_recovery_recover_all_button"),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (recoveryState.isRecovering) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.onPrimary,
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = stringResource(DsR.string.settings_recovery_recovering),
                                        style = MaterialTheme.typography.labelLarge,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                } else {
                                    Icon(
                                        painter = painterResource(VPlayerUiIcons.Refresh),
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = stringResource(
                                            DsR.string.settings_recovery_recover_all_btn,
                                            recoveryState.candidates.size,
                                        ),
                                        style = MaterialTheme.typography.labelLarge,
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

        if (recoveryState.candidates.isEmpty() && !recoveryState.isScanning) {
            item(key = "recovery_empty") {
                NothingSurfaceCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_recovery_empty_state"),
                ) {
                    Text(
                        text = stringResource(
                            if (recoveryState.hasScanned) {
                                DsR.string.settings_recovery_empty
                            } else {
                                DsR.string.settings_recovery_tap_to_scan
                            },
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
        } else {
            itemsIndexed(
                items = recoveryState.candidates,
                key = { _, item -> item.id },
            ) { index, candidate ->
                val sourceLabelRes = when (candidate.source) {
                    RecoveryCandidateSource.FILES_DIR_BACKUP -> DsR.string.settings_recovery_source_files_dir
                    RecoveryCandidateSource.CACHE_DIR_TEMP -> DsR.string.settings_recovery_source_cache_dir
                    RecoveryCandidateSource.MEDIASTORE_PENDING -> DsR.string.settings_recovery_source_ms_pending
                    RecoveryCandidateSource.MEDIASTORE_TRASHED -> DsR.string.settings_recovery_source_ms_trashed
                }
                val sizeLabel = remember(candidate.sizeBytes) {
                    Formatter.formatShortFileSize(context, candidate.sizeBytes)
                }
                val durationLabel = if (candidate.durationMs > 0L) {
                    " · ${formatDurationMs(candidate.durationMs)}"
                } else {
                    ""
                }

                NothingSurfaceCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_recovery_item_$index"),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = candidate.displayName,
                                style = MaterialTheme.typography.titleMedium.copy(
                                    textDirection = TextDirection.ContentOrRtl,
                                ),
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "${stringResource(sourceLabelRes)} · $sizeLabel$durationLabel",
                                style = VPlayerThemeExtras.textStyles.monoDetail,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        Surface(
                            onClick = { onRecoverCandidate(candidate) },
                            enabled = !recoveryState.isScanning && !recoveryState.isRecovering,
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.background,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("settings_recovery_recover_item_$index"),
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            ) {
                                Text(
                                    text = stringResource(DsR.string.settings_recovery_recover_one_btn),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = VPlayerThemeExtras.colors.readableAccentOnSurface,
                                    maxLines = 1,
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
            modifier = Modifier.align(Alignment.CenterEnd),
        )
    }
}

@Composable
private fun PermissionStatusLine(
    painter: Painter,
    label: String,
    granted: Boolean,
    statusText: String? = null,
    highlightDeniedAsError: Boolean = false,
    modifier: Modifier = Modifier,
    badgeTestTag: String? = null,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Surface(
            shape = MaterialTheme.shapes.small,
            color = if (granted) {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
            } else {
                MaterialTheme.colorScheme.background
            },
            border = BorderStroke(
                width = 1.dp,
                color = if (granted) {
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)
                } else {
                    MaterialTheme.colorScheme.outline.copy(alpha = 0.65f)
                },
            ),
            modifier = Modifier.size(28.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    painter = painter,
                    contentDescription = null,
                    tint = if (granted) {
                        VPlayerThemeExtras.colors.readableAccentOnSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.size(16.dp),
                )
            }
        }
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        NothingStatusDot(
            isActive = granted,
            contentDescription = null,
            size = 7.dp,
        )
        Text(
            text = statusText ?: stringResource(
                if (granted) DsR.string.welcome_status_granted else DsR.string.welcome_status_needed,
            ),
            style = MaterialTheme.typography.labelSmall,
            color = when {
                granted -> VPlayerThemeExtras.colors.readableAccentOnSurface
                highlightDeniedAsError -> MaterialTheme.colorScheme.error
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            },
            modifier = if (badgeTestTag != null) Modifier.testTag(badgeTestTag) else Modifier,
        )
    }
}

@Composable
private fun SettingsPlaybackPage(
    appPreferences: AppPreferences,
    excludedShuffleCount: Int = 0,
    hasNotificationPermission: Boolean,
    isIgnoringBatteryOptimizations: Boolean,
    listState: LazyListState = rememberLazyListState(),
    onEditSeekInterval: () -> Unit,
    onToggleIncludeLongTracksInShuffle: (Boolean) -> Unit,
    onOpenCustomShuffleExclusions: () -> Unit = {},
    onRequestNotificationPermission: () -> Unit,
    onRequestBatteryOptimization: () -> Unit,
    onOpenBatterySettings: () -> Unit,
) {
    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .testTag("settings_subpage_playback"),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
        item(key = "seek_interval") {
            SettingsGroupCard(
                title = stringResource(DsR.string.settings_seek_interval_label),
                subtitle = stringResource(DsR.string.settings_seek_interval_subtitle),
                iconPainter = painterResource(VPlayerUiIcons.Seek),
                testTag = "settings_group_seek_interval",
            ) {
                SettingsNavRow(
                    iconPainter = painterResource(VPlayerUiIcons.Seek),
                    label = stringResource(DsR.string.settings_seek_interval_label),
                    badge = pluralStringResource(
                        DsR.plurals.seconds_count,
                        appPreferences.seekIntervalSeconds,
                        appPreferences.seekIntervalSeconds,
                    ),
                    onClick = onEditSeekInterval,
                    testTag = "settings_seek_interval_row",
                )
            }
        }

        item(key = "shuffle_long_tracks") {
            SettingsGroupCard(
                title = stringResource(DsR.string.settings_shuffle_long_tracks_label),
                subtitle = stringResource(DsR.string.settings_shuffle_long_tracks_subtitle),
                iconPainter = painterResource(VPlayerUiIcons.Timer),
                testTag = "settings_group_shuffle_long_tracks",
            ) {
                SettingsSwitchRow(
                    label = stringResource(DsR.string.settings_shuffle_long_tracks_label),
                    checked = appPreferences.includeLongTracksInShuffle,
                    onCheckedChange = onToggleIncludeLongTracksInShuffle,
                    testTag = "settings_long_tracks_shuffle_toggle",
                )
                DottedDivider(modifier = Modifier.padding(horizontal = 16.dp))
                SettingsNavRow(
                    iconPainter = painterResource(VPlayerUiIcons.QueueOrder),
                    label = stringResource(DsR.string.settings_shuffle_custom_label),
                    badge = if (excludedShuffleCount == 0) {
                        stringResource(DsR.string.settings_shuffle_custom_none_badge)
                    } else {
                        pluralStringResource(
                            DsR.plurals.shuffle_excluded_count,
                            excludedShuffleCount,
                            excludedShuffleCount,
                        )
                    },
                    onClick = onOpenCustomShuffleExclusions,
                    testTag = "settings_shuffle_custom_row",
                )
            }
        }

        item(key = "background_playback") {
            SettingsGroupCard(
                title = stringResource(DsR.string.settings_background_playback_title),
                subtitle = stringResource(DsR.string.settings_background_playback_subtitle),
                iconPainter = painterResource(VPlayerUiIcons.Battery),
                testTag = "settings_group_background_playback",
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    // Battery optimization exemption status
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_battery_opt_status_row"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = if (isIgnoringBatteryOptimizations) {
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                            } else {
                                MaterialTheme.colorScheme.background
                            },
                            border = BorderStroke(
                                width = 1.dp,
                                color = if (isIgnoringBatteryOptimizations) {
                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)
                                } else {
                                    MaterialTheme.colorScheme.outline.copy(alpha = 0.65f)
                                },
                            ),
                            modifier = Modifier.size(28.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    painter = painterResource(VPlayerUiIcons.Battery),
                                    contentDescription = null,
                                    tint = if (isIgnoringBatteryOptimizations) {
                                        VPlayerThemeExtras.colors.readableAccentOnSurface
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                        Text(
                            text = stringResource(DsR.string.settings_battery_opt_status_label),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        NothingStatusDot(
                            isActive = isIgnoringBatteryOptimizations,
                            contentDescription = null,
                            size = 7.dp,
                        )
                        Text(
                            text = stringResource(
                                if (isIgnoringBatteryOptimizations) {
                                    DsR.string.settings_battery_opt_status_exempt
                                } else {
                                    DsR.string.settings_battery_opt_status_restricted
                                },
                            ),
                            style = MaterialTheme.typography.labelMedium,
                            color = if (isIgnoringBatteryOptimizations) {
                                VPlayerThemeExtras.colors.readableAccentOnSurface
                            } else {
                                MaterialTheme.colorScheme.error
                            },
                            modifier = Modifier.testTag("settings_battery_opt_status_badge"),
                        )
                    }

                    // Background playback notification status
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = if (hasNotificationPermission) {
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                            } else {
                                MaterialTheme.colorScheme.background
                            },
                            border = BorderStroke(
                                width = 1.dp,
                                color = if (hasNotificationPermission) {
                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)
                                } else {
                                    MaterialTheme.colorScheme.outline.copy(alpha = 0.65f)
                                },
                            ),
                            modifier = Modifier.size(28.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    painter = painterResource(VPlayerUiIcons.Bell),
                                    contentDescription = null,
                                    tint = if (hasNotificationPermission) {
                                        VPlayerThemeExtras.colors.readableAccentOnSurface
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                        Text(
                            text = stringResource(DsR.string.settings_bg_notif_label),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        NothingStatusDot(
                            isActive = hasNotificationPermission,
                            contentDescription = null,
                            size = 7.dp,
                        )
                        Text(
                            text = stringResource(
                                if (hasNotificationPermission) {
                                    DsR.string.welcome_status_granted
                                } else {
                                    DsR.string.welcome_status_needed
                                },
                            ),
                            style = MaterialTheme.typography.labelMedium,
                            color = if (hasNotificationPermission) {
                                VPlayerThemeExtras.colors.readableAccentOnSurface
                            } else {
                                MaterialTheme.colorScheme.error
                            },
                        )
                    }

                    if (!isIgnoringBatteryOptimizations) {
                        Surface(
                            onClick = onRequestBatteryOptimization,
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("settings_battery_opt_request_button"),
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            ) {
                                Text(
                                    text = stringResource(DsR.string.settings_battery_opt_request_btn),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }

                    if (!hasNotificationPermission) {
                        Surface(
                            onClick = onRequestNotificationPermission,
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.background,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("settings_bg_notif_request_button"),
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            ) {
                                Text(
                                    text = stringResource(DsR.string.settings_bg_notif_grant_btn),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onBackground,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }

                    Surface(
                        onClick = onOpenBatterySettings,
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.background,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("settings_open_battery_settings_button"),
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        ) {
                            Text(
                                text = stringResource(DsR.string.settings_battery_opt_open_settings_btn),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onBackground,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }

        item(key = "samsung_guide") {
            SettingsGroupCard(
                title = stringResource(DsR.string.settings_samsung_guide_title),
                subtitle = stringResource(DsR.string.settings_samsung_guide_subtitle),
                iconPainter = painterResource(VPlayerUiIcons.Device),
                testTag = "settings_group_samsung_guide",
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(DsR.string.settings_samsung_guide_step_1),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = stringResource(DsR.string.settings_samsung_guide_step_2),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = stringResource(DsR.string.settings_samsung_guide_step_3),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Surface(
                        onClick = onOpenBatterySettings,
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.background,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("settings_samsung_battery_button"),
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        ) {
                            Text(
                                text = stringResource(DsR.string.settings_samsung_guide_open_btn),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onBackground,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
        VPlayerFastScroller(
            listState = listState,
            modifier = Modifier.align(Alignment.CenterEnd),
        )
    }
}

@Composable
private fun SettingsErrorLogPage(
    snackbarHostState: SnackbarHostState,
    verticalScrollState: ScrollState = rememberScrollState(),
    horizontalScrollState: ScrollState = rememberScrollState(),
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val logText by AppErrorLog.logText.collectAsStateWithLifecycle()
    val lastCrashText by AppErrorLog.lastCrashText.collectAsStateWithLifecycle()
    var showClearConfirmDialog by remember { mutableStateOf(false) }
    var showShareRangeDialog by remember { mutableStateOf(false) }
    var isExporting by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        AppErrorLog.refresh()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
            .testTag("settings_subpage_error_log"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = stringResource(DsR.string.settings_error_log_subtitle),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        if (lastCrashText.isNotBlank()) {
            NothingSurfaceCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("settings_last_crash_card"),
                borderColor = MaterialTheme.colorScheme.error.copy(alpha = 0.7f),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        painter = painterResource(VPlayerUiIcons.Error),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(20.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(DsR.string.settings_last_crash_title),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.error,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = lastCrashText.lineSequence().firstOrNull().orEmpty(),
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = VPlayerThemeExtras.fonts.mono,
                                textDirection = TextDirection.Ltr,
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Surface(
                        onClick = {
                            scope.launch {
                                val uri = withContext(Dispatchers.IO) {
                                    AppErrorLog.exportLastCrashUri(context).getOrNull()
                                }
                                if (uri == null) {
                                    snackbarHostState.showSnackbar(
                                        context.getString(DsR.string.settings_error_log_export_failed),
                                    )
                                    return@launch
                                }
                                val subject = context.getString(DsR.string.settings_last_crash_share_subject)
                                val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_SUBJECT, subject)
                                    putExtra(Intent.EXTRA_STREAM, uri)
                                    clipData = ClipData.newUri(context.contentResolver, subject, uri)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                val chooser = Intent.createChooser(sendIntent, subject).apply {
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    if (context.findActivity() == null) {
                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    }
                                }
                                if (runCatching { context.startActivity(chooser) }.isFailure) {
                                    snackbarHostState.showSnackbar(
                                        context.getString(DsR.string.settings_error_log_share_failed),
                                    )
                                }
                            }
                        },
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("error_log_export_last_crash_button"),
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.padding(horizontal = 12.dp),
                        ) {
                            Text(
                                text = stringResource(DsR.string.settings_last_crash_export),
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Surface(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("error_log_share_button"),
                enabled = !isExporting,
                onClick = { showShareRangeDialog = true },
                shape = CircleShape,
                color = MaterialTheme.colorScheme.onBackground,
                contentColor = MaterialTheme.colorScheme.background,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (isExporting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.background,
                        )
                    } else {
                        Icon(
                            painter = painterResource(VPlayerUiIcons.Share),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(DsR.string.settings_error_log_share),
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Surface(
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("error_log_clear_button"),
                onClick = { showClearConfirmDialog = true },
                enabled = logText.isNotBlank() || lastCrashText.isNotBlank(),
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surface,
                contentColor = MaterialTheme.colorScheme.onSurface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        painter = painterResource(VPlayerUiIcons.Trash),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(DsR.string.settings_error_log_clear),
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        NothingSurfaceCard(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            if (logText.isBlank()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(DsR.string.settings_error_log_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                Box(modifier = Modifier.fillMaxSize()) {
                    SelectionContainer {
                        Text(
                            text = logText,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = VPlayerThemeExtras.fonts.mono,
                                fontSize = 11.sp,
                                lineHeight = 16.sp,
                                textDirection = TextDirection.Ltr,
                            ),
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(verticalScrollState)
                                .horizontalScroll(horizontalScrollState)
                                .padding(12.dp)
                                .testTag("error_log_content"),
                        )
                    }
                    VPlayerVerticalScrollbar(
                        scrollState = verticalScrollState,
                        modifier = Modifier.align(Alignment.CenterEnd),
                    )
                }
            }
        }
    }

    if (showShareRangeDialog) {
        LogShareRangeDialog(
            logText = logText,
            onDismiss = { showShareRangeDialog = false },
            onConfirm = { selectedRange ->
                showShareRangeDialog = false
                isExporting = true
                scope.launch {
                    val uriResult = withContext(Dispatchers.IO) {
                        AppErrorLog.exportShareLogUri(context, selectedRange)
                    }
                    isExporting = false
                    val uri = uriResult.getOrNull()
                    if (uri == null) {
                        snackbarHostState.showSnackbar(
                            context.getString(DsR.string.settings_error_log_export_failed),
                        )
                        return@launch
                    }
                    val shareSubject = context.getString(DsR.string.settings_error_log_share_subject)
                    val sendIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, shareSubject)
                        putExtra(Intent.EXTRA_STREAM, uri)
                        clipData = ClipData.newUri(context.contentResolver, shareSubject, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    val chooser = Intent.createChooser(
                        sendIntent,
                        context.getString(DsR.string.settings_error_log_share_chooser),
                    ).apply {
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        if (context.findActivity() == null) {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                    }
                    val started = runCatching { context.startActivity(chooser) }.isSuccess
                    if (!started) {
                        snackbarHostState.showSnackbar(
                            context.getString(DsR.string.settings_error_log_share_failed),
                        )
                    }
                }
            },
        )
    }

    if (showClearConfirmDialog) {
        ConfirmDeleteDialog(
            title = stringResource(DsR.string.confirm_clear_error_log_title),
            message = stringResource(DsR.string.confirm_clear_error_log_msg),
            dialogTestTag = "error_log_clear_confirm_dialog",
            confirmTestTag = "error_log_clear_confirm_button",
            cancelTestTag = "error_log_clear_cancel_button",
            onConfirm = {
                showClearConfirmDialog = false
                AppErrorLog.clear()
                scope.launch {
                    snackbarHostState.showSnackbar(
                        context.getString(DsR.string.settings_error_log_cleared),
                    )
                }
            },
            onDismiss = { showClearConfirmDialog = false },
        )
    }
}

@Composable
private fun LogShareRangeDialog(
    logText: String,
    onDismiss: () -> Unit,
    onConfirm: (LogShareRange) -> Unit,
) {
    var selectedRange by rememberSaveable { mutableStateOf(LogShareRange.LAST_HOUR) }
    val counts = remember(logText) {
        val nowMs = System.currentTimeMillis()
        LogShareRange.entries.associateWith { range ->
            AppErrorLog.countEntriesInRange(logText, range, nowMs)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("error_log_share_range_dialog"),
        containerColor = MaterialTheme.colorScheme.surface,
        title = {
            Text(
                text = stringResource(DsR.string.settings_error_log_share_dialog_title),
                style = MaterialTheme.typography.titleLarge,
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(DsR.string.settings_error_log_share_dialog_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(4.dp))
                LogShareRange.entries.forEach { range ->
                    val isSelected = selectedRange == range
                    val labelRes = when (range) {
                        LogShareRange.LAST_HOUR -> DsR.string.settings_error_log_range_last_hour
                        LogShareRange.TODAY -> DsR.string.settings_error_log_range_today
                        LogShareRange.ALL -> DsR.string.settings_error_log_range_all
                    }
                    val optionTag = when (range) {
                        LogShareRange.LAST_HOUR -> "error_log_share_range_last_hour"
                        LogShareRange.TODAY -> "error_log_share_range_today"
                        LogShareRange.ALL -> "error_log_share_range_all"
                    }
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp)
                            .semantics {
                                role = Role.RadioButton
                                selected = isSelected
                            }
                            .testTag(optionTag),
                        onClick = { selectedRange = range },
                        shape = MaterialTheme.shapes.medium,
                        color = if (isSelected) {
                            MaterialTheme.colorScheme.surfaceVariant
                        } else {
                            Color.Transparent
                        },
                        border = BorderStroke(
                            width = 1.dp,
                            color = if (isSelected) {
                                MaterialTheme.colorScheme.onBackground
                            } else {
                                MaterialTheme.colorScheme.outlineVariant
                            },
                        ),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = isSelected,
                                onClick = null,
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(labelRes),
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = stringResource(
                                        DsR.string.settings_error_log_range_count_fmt,
                                        counts[range] ?: 0,
                                    ),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("error_log_share_cancel_button"),
            ) {
                Text(stringResource(DsR.string.settings_error_log_share_cancel))
            }
        },
        confirmButton = {
            Surface(
                onClick = { onConfirm(selectedRange) },
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("error_log_share_confirm_button"),
                shape = CircleShape,
                color = MaterialTheme.colorScheme.onBackground,
                contentColor = MaterialTheme.colorScheme.background,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        painter = painterResource(VPlayerUiIcons.Share),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = stringResource(DsR.string.settings_error_log_share_confirm),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        },
    )
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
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
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.testTag("settings_seek_interval_dialog"),
        title = {
            Text(
                text = stringResource(DsR.string.settings_seek_interval_dialog_title),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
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
                        VPlayerThemeExtras.colors.readableAccentOnSurface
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
                color = MaterialTheme.colorScheme.onSurface,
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
                            VPlayerThemeExtras.colors.readableAccentOnSurface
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
                color = VPlayerThemeExtras.colors.onBackgroundVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        content()
    }
}

/**
 * Bordered themed card grouping a single setting's header, description, and controls.
 */
@Composable
fun SettingsGroupCard(
    title: String,
    subtitle: String? = null,
    icon: ImageVector? = null,
    iconPainter: Painter? = null,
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
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (iconPainter != null || icon != null) {
                    val badgeAccent = MaterialTheme.colorScheme.primary
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = badgeAccent.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, badgeAccent.copy(alpha = 0.25f)),
                        modifier = Modifier.size(32.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            if (iconPainter != null) {
                                Icon(
                                    painter = iconPainter,
                                    contentDescription = null,
                                    tint = VPlayerThemeExtras.colors.readableAccentOnSurface,
                                    modifier = Modifier.size(18.dp),
                                )
                            } else if (icon != null) {
                                Icon(
                                    imageVector = icon,
                                    contentDescription = null,
                                    tint = VPlayerThemeExtras.colors.readableAccentOnSurface,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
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
 * Accessible selectable radio row enforcing a minimum 52.dp touch target and themed dot marker.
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
            .testTag(testTag)
            .semantics {
                this.selected = isSelected
                this.role = Role.RadioButton
            }
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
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
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.outline
                    },
                ),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    if (isSelected) {
                        if (VPlayerThemeExtras.ornamentStyle == VPlayerOrnamentStyle.HEARTS) {
                            Box(
                                modifier = Modifier
                                    .size(width = 10.dp, height = 6.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primary),
                            )
                        } else {
                            ThemeOrnamentGlyph(
                                color = MaterialTheme.colorScheme.primary,
                                size = 8.dp,
                            )
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.width(12.dp))

        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = if (isSelected) {
                MaterialTheme.colorScheme.onSurface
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
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.outline
                },
            ),
            tonalElevation = 0.dp,
            shadowElevation = 0.dp,
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .defaultMinSize(minHeight = 24.dp)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Text(
                    text = badge,
                    style = VPlayerThemeExtras.textStyles.monoDetail.copy(
                        platformStyle = PlatformTextStyle(includeFontPadding = false),
                        lineHeightStyle = LineHeightStyle(
                            alignment = LineHeightStyle.Alignment.Center,
                            trim = LineHeightStyle.Trim.Both,
                        ),
                        textAlign = TextAlign.Center,
                    ),
                    color = if (isSelected) {
                        MaterialTheme.colorScheme.onBackground
                    } else {
                        VPlayerThemeExtras.colors.onBackgroundVariant
                    },
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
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
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(testTag),
            colors = SwitchDefaults.colors(
                checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                checkedTrackColor = MaterialTheme.colorScheme.primary,
                uncheckedThumbColor = MaterialTheme.colorScheme.onSurfaceVariant,
                uncheckedTrackColor = MaterialTheme.colorScheme.background,
                uncheckedBorderColor = MaterialTheme.colorScheme.outline,
            ),
        )
    }
}

@Composable
private fun SettingsNavRow(
    icon: ImageVector? = null,
    iconPainter: Painter? = null,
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
        if (iconPainter != null || icon != null) {
            Surface(
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.10f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.22f)),
                modifier = Modifier.size(30.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    if (iconPainter != null) {
                        Icon(
                            painter = iconPainter,
                            contentDescription = null,
                            tint = VPlayerThemeExtras.colors.readableAccentOnSurface,
                            modifier = Modifier.size(17.dp),
                        )
                    } else if (icon != null) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = VPlayerThemeExtras.colors.readableAccentOnSurface,
                            modifier = Modifier.size(17.dp),
                        )
                    }
                }
            }
        }
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.background,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            tonalElevation = 0.dp,
            shadowElevation = 0.dp,
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .defaultMinSize(minHeight = 24.dp)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Text(
                    text = badge,
                    style = VPlayerThemeExtras.textStyles.monoDetail.copy(
                        platformStyle = PlatformTextStyle(includeFontPadding = false),
                        lineHeightStyle = LineHeightStyle(
                            alignment = LineHeightStyle.Alignment.Center,
                            trim = LineHeightStyle.Trim.Both,
                        ),
                        textAlign = TextAlign.Center,
                    ),
                    color = MaterialTheme.colorScheme.onBackground,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.testTag("${testTag}_badge"),
                )
            }
        }
        Icon(
            painter = painterResource(VPlayerUiIcons.ChevronRight),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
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
            painter = painterResource(VPlayerUiIcons.Folder),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        IconButton(
            onClick = onRemove,
            modifier = Modifier.testTag("settings_saf_remove_folder"),
        ) {
            Icon(
                painter = painterResource(VPlayerUiIcons.Close),
                contentDescription = stringResource(DsR.string.settings_saf_remove_folder_cd, label),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Preview(name = "SettingsScreen - Compact Hub RTL", showBackground = true, backgroundColor = 0xFF000000)
@Composable
private fun SettingsScreenRtlPreview() {
    VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl, languageTag = "ar") {
        SettingsScreen(
            appPreferences = AppPreferences(isRtl = true, language = AppLanguage.ARABIC),
            onSelectLayoutDirection = {},
            onSelectLanguage = {},
            onDismiss = {},
        )
    }
}
