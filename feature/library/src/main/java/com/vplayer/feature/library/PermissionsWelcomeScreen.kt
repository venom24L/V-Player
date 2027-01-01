package com.vplayer.feature.library

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vplayer.core.data.local.mediastore.MediaPermissionHelper
import com.vplayer.core.designsystem.R as DsR
import com.vplayer.core.designsystem.components.DottedDivider
import com.vplayer.core.designsystem.components.NothingDotGridBackground
import com.vplayer.core.designsystem.components.NothingStatusDot
import com.vplayer.core.designsystem.components.NothingSurfaceCard
import com.vplayer.core.designsystem.components.VPlayerUiIcons
import com.vplayer.core.designsystem.components.VPlayerVerticalScrollbar
import com.vplayer.core.designsystem.theme.VPlayerThemeExtras

/**
 * Stateful first-launch welcome route requesting all needed runtime permissions together
 * (Audio, Video, Notifications). Special permissions (SAF folder pick, WRITE_SETTINGS)
 * are strictly requested on demand when the user uses those features.
 */
@Composable
fun PermissionsWelcomeRoute(
    onFinished: (audioGranted: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var revision by remember { mutableIntStateOf(0) }

    val multiPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { _ ->
        revision++
        onFinished(MediaPermissionHelper.hasAudioReadPermission(context))
    }

    val hasAudio = remember(revision) { MediaPermissionHelper.hasAudioReadPermission(context) }
    val hasVideo = remember(revision) { MediaPermissionHelper.hasVideoReadPermission(context) }
    val hasNotif = remember(revision) { MediaPermissionHelper.hasNotificationPermission(context) }

    PermissionsWelcomeScreen(
        hasAudioPermission = hasAudio,
        hasVideoPermission = hasVideo,
        hasNotificationPermission = hasNotif,
        onGrantAllClick = {
            val missing = MediaPermissionHelper.missingRuntimePermissions(context)
            if (missing.isEmpty()) {
                onFinished(true)
            } else {
                multiPermissionLauncher.launch(missing)
            }
        },
        onContinueForNowClick = {
            onFinished(MediaPermissionHelper.hasAudioReadPermission(context))
        },
        modifier = modifier,
    )
}

@Composable
fun PermissionsWelcomeScreen(
    hasAudioPermission: Boolean,
    hasVideoPermission: Boolean,
    hasNotificationPermission: Boolean,
    onGrantAllClick: () -> Unit,
    onContinueForNowClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .testTag("permissions_welcome_screen"),
    ) {
        NothingDotGridBackground(modifier = Modifier.fillMaxSize())

        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = VPlayerThemeExtras.spacing.screenHorizontal, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(VPlayerThemeExtras.spacing.sectionSpacing),
        ) {
            val welcomeScrollState = rememberScrollState()
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(welcomeScrollState),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                Spacer(modifier = Modifier.height(8.dp))

                val heroAccent = MaterialTheme.colorScheme.primary
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, heroAccent.copy(alpha = 0.30f)),
                    modifier = Modifier.size(64.dp),
                ) {
                    Box(
                        modifier = Modifier.background(
                            Brush.linearGradient(
                                colors = listOf(
                                    heroAccent.copy(alpha = 0.18f),
                                    MaterialTheme.colorScheme.surface,
                                ),
                            ),
                        ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painter = painterResource(VPlayerUiIcons.Equalizer),
                            contentDescription = null,
                            tint = VPlayerThemeExtras.colors.readableAccentOnSurface,
                            modifier = Modifier.size(32.dp),
                        )
                    }
                }

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(DsR.string.welcome_title),
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onBackground,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        text = stringResource(DsR.string.welcome_subtitle),
                        style = MaterialTheme.typography.bodyMedium,
                        color = VPlayerThemeExtras.colors.onBackgroundVariant,
                        textAlign = TextAlign.Center,
                    )
                }

                NothingSurfaceCard(modifier = Modifier.fillMaxWidth()) {
                    WelcomePermissionRow(
                        painter = painterResource(VPlayerUiIcons.MusicLibrary),
                        title = stringResource(DsR.string.welcome_perm_audio_title),
                        description = stringResource(DsR.string.welcome_perm_audio_desc),
                        granted = hasAudioPermission,
                    )
                    DottedDivider(modifier = Modifier.padding(horizontal = 16.dp))
                    WelcomePermissionRow(
                        painter = painterResource(VPlayerUiIcons.VideoLibrary),
                        title = stringResource(DsR.string.welcome_perm_video_title),
                        description = stringResource(DsR.string.welcome_perm_video_desc),
                        granted = hasVideoPermission,
                    )
                    DottedDivider(modifier = Modifier.padding(horizontal = 16.dp))
                    WelcomePermissionRow(
                        painter = painterResource(VPlayerUiIcons.Bell),
                        title = stringResource(DsR.string.welcome_perm_notif_title),
                        description = stringResource(DsR.string.welcome_perm_notif_desc),
                        granted = hasNotificationPermission,
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        painter = painterResource(VPlayerUiIcons.Info),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = stringResource(DsR.string.welcome_special_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = VPlayerThemeExtras.colors.onBackgroundVariant,
                    )
                }
            }
                VPlayerVerticalScrollbar(
                    scrollState = welcomeScrollState,
                    modifier = Modifier.align(Alignment.CenterEnd),
                )
            }

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(
                    onClick = onGrantAllClick,
                    shape = MaterialTheme.shapes.medium,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .testTag("welcome_grant_all_button"),
                ) {
                    Text(
                        text = stringResource(DsR.string.welcome_btn_grant_all),
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                OutlinedButton(
                    onClick = onContinueForNowClick,
                    shape = MaterialTheme.shapes.medium,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.onBackground,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("welcome_skip_button"),
                ) {
                    Text(
                        text = stringResource(DsR.string.welcome_btn_skip),
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun WelcomePermissionRow(
    painter: Painter,
    title: String,
    description: String,
    granted: Boolean,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Surface(
            shape = CircleShape,
            color = if (granted) {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
            } else {
                MaterialTheme.colorScheme.background
            },
            border = BorderStroke(
                width = 1.dp,
                color = if (granted) {
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
                } else {
                    MaterialTheme.colorScheme.outline.copy(alpha = 0.65f)
                },
            ),
            modifier = Modifier.size(42.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    painter = if (granted) painterResource(VPlayerUiIcons.Check) else painter,
                    contentDescription = null,
                    tint = if (granted) {
                        VPlayerThemeExtras.colors.readableAccentOnSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            NothingStatusDot(isActive = granted, contentDescription = null, size = 6.dp)
            Text(
                text = stringResource(
                    if (granted) DsR.string.welcome_status_granted else DsR.string.welcome_status_needed,
                ),
                style = MaterialTheme.typography.labelSmall,
                color = if (granted) {
                    VPlayerThemeExtras.colors.readableAccentOnSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
        }
    }
}
