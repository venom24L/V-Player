package com.vplayer.feature.library

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.res.painterResource
import com.vplayer.core.designsystem.components.VPlayerUiIcons
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.size.Precision
import com.vplayer.core.data.local.mediastore.ArtworkResolver
import com.vplayer.core.data.local.mediastore.DefaultArtworkConfig
import com.vplayer.core.data.local.mediastore.ResolvedArtwork
import com.vplayer.core.designsystem.R as DsR
import com.vplayer.core.designsystem.components.VinylArtworkPlaceholder
import com.vplayer.core.designsystem.theme.VPlayerColors
import com.vplayer.core.designsystem.theme.VPlayerThemeExtras

/**
 * Default cover artwork selector card shown inside Theme Settings (`BACKGROUND` tab).
 * Displays side-by-side Dark & Light previews, a Photo Picker button (`PickVisualMedia`),
 * and a Reset button restoring the built-in V-Player logo.
 */
@Composable
internal fun DefaultArtworkSettingsCard(
    defaultArtworkUri: String?,
    defaultArtworkVersion: Long,
    onPickDefaultArtwork: () -> Unit,
    onResetDefaultArtwork: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val fallback = remember(defaultArtworkUri, defaultArtworkVersion) {
        ArtworkResolver.resolveFallback(
            DefaultArtworkConfig(
                uri = defaultArtworkUri,
                version = defaultArtworkVersion,
            ),
        )
    }
    val hasCustomDefault = fallback is ResolvedArtwork.DefaultCover

    SettingsGroupCard(
        title = stringResource(DsR.string.theme_default_artwork_title),
        subtitle = stringResource(DsR.string.theme_default_artwork_subtitle),
        iconPainter = painterResource(VPlayerUiIcons.Disc),
        testTag = "theme_group_default_artwork",
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Side-by-side Dark & Light previews
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                DefaultArtworkModePreview(
                    label = stringResource(DsR.string.theme_default_artwork_preview_dark),
                    fallback = fallback,
                    containerColor = VPlayerColors.PreviewDarkBackground,
                    borderColor = VPlayerColors.PreviewDarkBorder,
                    textColor = VPlayerColors.DarkTextPrimary,
                    placeholderBackdrop = VPlayerColors.DarkSurfaceElevated,
                    placeholderEmblem = VPlayerColors.DarkTextPrimary,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("theme_default_artwork_preview_dark"),
                )
                DefaultArtworkModePreview(
                    label = stringResource(DsR.string.theme_default_artwork_preview_light),
                    fallback = fallback,
                    containerColor = VPlayerColors.PreviewLightBackground,
                    borderColor = VPlayerColors.PreviewLightBorder,
                    textColor = VPlayerColors.LightTextPrimary,
                    placeholderBackdrop = VPlayerColors.LightSurfaceElevated,
                    placeholderEmblem = VPlayerColors.LightTextPrimary,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("theme_default_artwork_preview_light"),
                )
            }

            // Pick & Reset controls (>= 48.dp touch target)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    onClick = onPickDefaultArtwork,
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.background,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("theme_default_artwork_pick_button"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    ) {
                        Icon(
                            painter = painterResource(VPlayerUiIcons.Image),
                            contentDescription = null,
                            tint = VPlayerThemeExtras.colors.readableAccentOnSurface,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = stringResource(DsR.string.theme_default_artwork_pick),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onBackground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            Surface(
                onClick = onResetDefaultArtwork,
                enabled = hasCustomDefault,
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.background,
                border = BorderStroke(
                    width = 1.dp,
                    color = if (hasCustomDefault) {
                        MaterialTheme.colorScheme.outline
                    } else {
                        MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)
                    },
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("theme_default_artwork_reset_button"),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                ) {
                    Icon(
                        painter = painterResource(VPlayerUiIcons.Refresh),
                        contentDescription = null,
                        tint = if (hasCustomDefault) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                        },
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = stringResource(DsR.string.theme_default_artwork_reset),
                        style = MaterialTheme.typography.labelLarge,
                        color = if (hasCustomDefault) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun DefaultArtworkModePreview(
    label: String,
    fallback: ResolvedArtwork,
    containerColor: Color,
    borderColor: Color,
    textColor: Color,
    placeholderBackdrop: Color,
    placeholderEmblem: Color,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val thumbSize = 48.dp
    val targetPx = remember(density) { with(density) { thumbSize.roundToPx().coerceAtLeast(48) } }
    val thumbShape = MaterialTheme.shapes.small
    val previewCd = stringResource(DsR.string.theme_default_artwork_cd_preview)

    Surface(
        shape = MaterialTheme.shapes.small,
        color = containerColor,
        border = BorderStroke(1.dp, borderColor),
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .size(thumbSize)
                    .clip(thumbShape)
                    .background(placeholderBackdrop),
                contentAlignment = Alignment.Center,
            ) {
                when (fallback) {
                    is ResolvedArtwork.DefaultCover -> {
                        var loaded by remember(fallback.cacheKey) { mutableStateOf(false) }
                        if (!loaded) {
                            VinylArtworkPlaceholder(
                                backdropColor = placeholderBackdrop,
                                emblemColor = placeholderEmblem,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                        val request = remember(fallback.uri, fallback.cacheKey, targetPx) {
                            ImageRequest.Builder(context)
                                .data(fallback.uri)
                                .memoryCacheKey(fallback.cacheKey)
                                .diskCacheKey(fallback.cacheKey)
                                .size(targetPx, targetPx)
                                .precision(Precision.INEXACT)
                                .memoryCachePolicy(CachePolicy.ENABLED)
                                .diskCachePolicy(CachePolicy.ENABLED)
                                .crossfade(false)
                                .build()
                        }
                        AsyncImage(
                            model = request,
                            contentDescription = previewCd,
                            contentScale = ContentScale.Crop,
                            onSuccess = { loaded = true },
                            onError = { loaded = false },
                            modifier = Modifier
                                .fillMaxSize()
                                .clip(thumbShape),
                        )
                    }
                    else -> {
                        VinylArtworkPlaceholder(
                            backdropColor = placeholderBackdrop,
                            emblemColor = placeholderEmblem,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = textColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
