package com.example

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vplayer.core.data.local.mediastore.MediaPermissionHelper
import com.vplayer.core.designsystem.theme.DefaultArtworkUiState
import com.vplayer.core.designsystem.theme.LocalAnimationsEnabled
import com.vplayer.core.designsystem.theme.VPlayerMotion
import com.vplayer.core.designsystem.theme.VPlayerTheme
import com.vplayer.core.designsystem.theme.resolveVPlayerTheme
import com.vplayer.core.player.service.PlaybackService
import com.vplayer.core.player.util.BatteryOptimizationHelper
import com.vplayer.feature.library.BackgroundPlaybackDialog
import com.vplayer.feature.library.HiddenFilesRoute
import com.vplayer.feature.library.LibraryRoute
import com.vplayer.feature.library.LibraryViewModel
import com.vplayer.feature.library.PermissionsWelcomeRoute
import com.vplayer.feature.library.RecentlyDeletedRoute
import com.vplayer.feature.library.SettingsRoute
import com.vplayer.feature.library.ThemeSettingsRoute
import com.vplayer.feature.library.toThemeSpec
import com.vplayer.feature.player.PlayerRoute
import com.vplayer.feature.player.PlayerViewModel
import com.vplayer.feature.video.VideoPlayerRoute
import dagger.hilt.android.AndroidEntryPoint

/**
 * Main host activity for V-Player.
 * Renders the Nothing OS OLED LibraryScreen (defaulting to RTL) with a persistent Mini Player and expandable PlayerRoute.
 */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    private val libraryViewModel: LibraryViewModel by viewModels()
    private val playerViewModel: PlayerViewModel by viewModels()
    private var openPlayerRequestToken by mutableStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        consumeOpenPlayerIntent(intent)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        setContent {
            val appPreferences by libraryViewModel.appPreferences.collectAsStateWithLifecycle()
            val preferencesLoaded by libraryViewModel.preferencesLoaded.collectAsStateWithLifecycle()
            val themeSpec = remember(appPreferences.theme) { appPreferences.theme.toThemeSpec() }
            val resolvedIsLight = remember(themeSpec) {
                resolveVPlayerTheme(themeSpec).isLightBackground
            }
            LaunchedEffect(resolvedIsLight) {
                val barStyle = if (resolvedIsLight) {
                    SystemBarStyle.light(
                        android.graphics.Color.TRANSPARENT,
                        android.graphics.Color.TRANSPARENT,
                    )
                } else {
                    SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                }
                enableEdgeToEdge(
                    statusBarStyle = barStyle,
                    navigationBarStyle = barStyle,
                )
            }
            VPlayerTheme(
                darkTheme = !resolvedIsLight,
                layoutDirection = if (appPreferences.isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
                languageTag = appPreferences.language.languageTag,
                themeSpec = themeSpec,
                defaultArtwork = remember(appPreferences.defaultArtworkUri, appPreferences.defaultArtworkVersion) {
                    DefaultArtworkUiState(
                        uri = appPreferences.defaultArtworkUri,
                        version = appPreferences.defaultArtworkVersion,
                    )
                },
            ) {
                val animationsEnabled = LocalAnimationsEnabled.current
                var showFullPlayer by rememberSaveable { mutableStateOf(false) }
                var playerOpenSessionId by rememberSaveable { mutableStateOf(0) }
                var consumedOpenToken by rememberSaveable { mutableStateOf(0) }
                val openFullPlayer: () -> Unit = {
                    playerOpenSessionId++
                    showFullPlayer = true
                }
                LaunchedEffect(openPlayerRequestToken) {
                    if (openPlayerRequestToken > consumedOpenToken) {
                        consumedOpenToken = openPlayerRequestToken
                        openFullPlayer()
                    }
                }
                var showSettings by rememberSaveable { mutableStateOf(false) }
                var showThemeSettings by rememberSaveable { mutableStateOf(false) }
                var showHiddenFiles by rememberSaveable { mutableStateOf(false) }
                var showRecentlyDeleted by rememberSaveable { mutableStateOf(false) }
                // Held as a URI string only; zero video player/surface resources exist until non-null.
                var activeVideoUri by rememberSaveable { mutableStateOf<Uri?>(null) }
                val lifecycleOwner = LocalLifecycleOwner.current
                var isIgnoringBatteryOpt by remember {
                    mutableStateOf(BatteryOptimizationHelper.isIgnoringBatteryOptimizations(this@MainActivity))
                }
                var hasNotifPerm by remember {
                    mutableStateOf(MediaPermissionHelper.hasNotificationPermission(this@MainActivity))
                }
                DisposableEffect(lifecycleOwner) {
                    val observer = LifecycleEventObserver { _, event ->
                        if (event == Lifecycle.Event.ON_RESUME) {
                            isIgnoringBatteryOpt =
                                BatteryOptimizationHelper.isIgnoringBatteryOptimizations(this@MainActivity)
                            hasNotifPerm =
                                MediaPermissionHelper.hasNotificationPermission(this@MainActivity)
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
                }
                val needsWelcome = preferencesLoaded &&
                    !appPreferences.onboardingPermissionsCompleted &&
                    !MediaPermissionHelper.hasAllRuntimePermissions(this@MainActivity)
                val shouldShowBatteryOptDialog = preferencesLoaded &&
                    !needsWelcome &&
                    appPreferences.onboardingPermissionsCompleted &&
                    hasNotifPerm &&
                    !isIgnoringBatteryOpt &&
                    !appPreferences.batteryOptimizationPromptDismissed &&
                    activeVideoUri == null

                Box(modifier = Modifier.fillMaxSize()) {
                    LibraryRoute(
                        viewModel = libraryViewModel,
                        onOpenFullPlayer = openFullPlayer,
                        onOpenSettings = { showSettings = true },
                        onOpenLocalVideo = { uri -> activeVideoUri = uri },
                        suppressPlaybackErrorSnackbar = showFullPlayer ||
                            showSettings ||
                            showThemeSettings ||
                            showHiddenFiles ||
                            showRecentlyDeleted ||
                            needsWelcome,
                    )

                    AnimatedVisibility(
                        visible = needsWelcome,
                        enter = fadeIn(
                            animationSpec = VPlayerMotion.screenEnterFloatSpec(animationsEnabled),
                        ),
                        exit = fadeOut(
                            animationSpec = VPlayerMotion.screenExitFloatSpec(animationsEnabled),
                        ),
                    ) {
                        PermissionsWelcomeRoute(
                            onFinished = { audioGranted ->
                                hasNotifPerm = MediaPermissionHelper.hasNotificationPermission(this@MainActivity)
                                isIgnoringBatteryOpt =
                                    BatteryOptimizationHelper.isIgnoringBatteryOptimizations(this@MainActivity)
                                libraryViewModel.onOnboardingPermissionsFinished(audioGranted)
                            },
                        )
                    }

                    if (shouldShowBatteryOptDialog) {
                        BackgroundPlaybackDialog(
                            onAllowExemption = {
                                libraryViewModel.setBatteryOptimizationPromptDismissed(true)
                                BatteryOptimizationHelper.launchRequestExemption(this@MainActivity)
                            },
                            onDismiss = {
                                libraryViewModel.setBatteryOptimizationPromptDismissed(true)
                            },
                        )
                    }

                    AnimatedVisibility(
                        visible = showSettings,
                        enter = slideInVertically(
                            animationSpec = VPlayerMotion.screenEnterOffsetSpec(animationsEnabled),
                            initialOffsetY = { (it * VPlayerMotion.SCREEN_SLIDE_OFFSET_FRACTION).toInt() },
                        ) + fadeIn(
                            animationSpec = VPlayerMotion.screenEnterFloatSpec(animationsEnabled),
                        ),
                        exit = slideOutVertically(
                            animationSpec = VPlayerMotion.screenExitOffsetSpec(animationsEnabled),
                            targetOffsetY = { (it * VPlayerMotion.SCREEN_SLIDE_OFFSET_FRACTION).toInt() },
                        ) + fadeOut(
                            animationSpec = VPlayerMotion.screenExitFloatSpec(animationsEnabled),
                        ),
                    ) {
                        SettingsRoute(
                            viewModel = libraryViewModel,
                            onOpenThemeSettings = { showThemeSettings = true },
                            onOpenHiddenFiles = { showHiddenFiles = true },
                            onOpenRecentlyDeleted = { showRecentlyDeleted = true },
                            onDismiss = {
                                showThemeSettings = false
                                showHiddenFiles = false
                                showRecentlyDeleted = false
                                showSettings = false
                            },
                        )
                    }

                    AnimatedVisibility(
                        visible = showThemeSettings,
                        enter = slideInVertically(
                            animationSpec = VPlayerMotion.screenEnterOffsetSpec(animationsEnabled),
                            initialOffsetY = { (it * VPlayerMotion.SCREEN_SLIDE_OFFSET_FRACTION).toInt() },
                        ) + fadeIn(
                            animationSpec = VPlayerMotion.screenEnterFloatSpec(animationsEnabled),
                        ),
                        exit = slideOutVertically(
                            animationSpec = VPlayerMotion.screenExitOffsetSpec(animationsEnabled),
                            targetOffsetY = { (it * VPlayerMotion.SCREEN_SLIDE_OFFSET_FRACTION).toInt() },
                        ) + fadeOut(
                            animationSpec = VPlayerMotion.screenExitFloatSpec(animationsEnabled),
                        ),
                    ) {
                        ThemeSettingsRoute(
                            viewModel = libraryViewModel,
                            onDismiss = { showThemeSettings = false },
                        )
                    }

                    AnimatedVisibility(
                        visible = showHiddenFiles,
                        enter = slideInVertically(
                            animationSpec = VPlayerMotion.screenEnterOffsetSpec(animationsEnabled),
                            initialOffsetY = { (it * VPlayerMotion.SCREEN_SLIDE_OFFSET_FRACTION).toInt() },
                        ) + fadeIn(
                            animationSpec = VPlayerMotion.screenEnterFloatSpec(animationsEnabled),
                        ),
                        exit = slideOutVertically(
                            animationSpec = VPlayerMotion.screenExitOffsetSpec(animationsEnabled),
                            targetOffsetY = { (it * VPlayerMotion.SCREEN_SLIDE_OFFSET_FRACTION).toInt() },
                        ) + fadeOut(
                            animationSpec = VPlayerMotion.screenExitFloatSpec(animationsEnabled),
                        ),
                    ) {
                        HiddenFilesRoute(
                            viewModel = libraryViewModel,
                            onDismiss = { showHiddenFiles = false },
                        )
                    }

                    AnimatedVisibility(
                        visible = showRecentlyDeleted,
                        enter = slideInVertically(
                            animationSpec = VPlayerMotion.screenEnterOffsetSpec(animationsEnabled),
                            initialOffsetY = { (it * VPlayerMotion.SCREEN_SLIDE_OFFSET_FRACTION).toInt() },
                        ) + fadeIn(
                            animationSpec = VPlayerMotion.screenEnterFloatSpec(animationsEnabled),
                        ),
                        exit = slideOutVertically(
                            animationSpec = VPlayerMotion.screenExitOffsetSpec(animationsEnabled),
                            targetOffsetY = { (it * VPlayerMotion.SCREEN_SLIDE_OFFSET_FRACTION).toInt() },
                        ) + fadeOut(
                            animationSpec = VPlayerMotion.screenExitFloatSpec(animationsEnabled),
                        ),
                    ) {
                        RecentlyDeletedRoute(
                            viewModel = libraryViewModel,
                            onDismiss = { showRecentlyDeleted = false },
                        )
                    }

                    AnimatedVisibility(
                        visible = showFullPlayer,
                        enter = slideInVertically(
                            animationSpec = VPlayerMotion.screenEnterOffsetSpec(animationsEnabled),
                            initialOffsetY = { (it * VPlayerMotion.SCREEN_SLIDE_OFFSET_FRACTION).toInt() },
                        ) + fadeIn(
                            animationSpec = VPlayerMotion.screenEnterFloatSpec(animationsEnabled),
                        ),
                        exit = slideOutVertically(
                            animationSpec = VPlayerMotion.screenExitOffsetSpec(animationsEnabled),
                            targetOffsetY = { (it * VPlayerMotion.SCREEN_SLIDE_OFFSET_FRACTION).toInt() },
                        ) + fadeOut(
                            animationSpec = VPlayerMotion.screenExitFloatSpec(animationsEnabled),
                        ),
                    ) {
                        PlayerRoute(
                            viewModel = playerViewModel,
                            onDismiss = { showFullPlayer = false },
                            resetGestureKey = playerOpenSessionId,
                        )
                    }

                    activeVideoUri?.let { uri ->
                        VideoPlayerRoute(
                            videoUri = uri,
                            onDismiss = { activeVideoUri = null },
                        )
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        consumeOpenPlayerIntent(intent)
    }

    private fun consumeOpenPlayerIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(PlaybackService.EXTRA_OPEN_PLAYER, false) == true) {
            intent.removeExtra(PlaybackService.EXTRA_OPEN_PLAYER)
            openPlayerRequestToken++
        }
    }
}
