package com.example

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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vplayer.core.designsystem.theme.LocalAnimationsEnabled
import com.vplayer.core.designsystem.theme.VPlayerMotion
import com.vplayer.core.designsystem.theme.VPlayerTheme
import com.vplayer.feature.library.LibraryRoute
import com.vplayer.feature.library.LibraryViewModel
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        setContent {
            val appPreferences by libraryViewModel.appPreferences.collectAsStateWithLifecycle()
            VPlayerTheme(
                darkTheme = true,
                layoutDirection = if (appPreferences.isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
            ) {
                val animationsEnabled = LocalAnimationsEnabled.current
                var showFullPlayer by rememberSaveable { mutableStateOf(false) }
                // Held as a URI string only; zero video player/surface resources exist until non-null.
                var activeVideoUri by rememberSaveable { mutableStateOf<Uri?>(null) }

                Box(modifier = Modifier.fillMaxSize()) {
                    LibraryRoute(
                        viewModel = libraryViewModel,
                        onOpenFullPlayer = { showFullPlayer = true },
                        onOpenLocalVideo = { uri -> activeVideoUri = uri },
                        suppressPlaybackErrorSnackbar = showFullPlayer,
                    )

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
}
