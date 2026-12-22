package com.vplayer.feature.library

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vplayer.core.designsystem.R as DsR
import com.vplayer.core.designsystem.components.DottedDivider
import com.vplayer.core.designsystem.components.NothingDotGridBackground
import com.vplayer.core.designsystem.components.NothingIconButton
import com.vplayer.core.designsystem.components.NothingPillTab
import com.vplayer.core.designsystem.components.NothingPillTabActiveStyle
import com.vplayer.core.designsystem.components.NothingStatusDot
import com.vplayer.core.designsystem.components.NothingSurfaceCard
import com.vplayer.core.designsystem.theme.VPlayerCornerStyle
import com.vplayer.core.designsystem.theme.VPlayerMonoDetailStyle
import com.vplayer.core.designsystem.theme.VPlayerThemePreset
import com.vplayer.core.designsystem.theme.VPlayerThemePresets
import com.vplayer.core.designsystem.theme.VPlayerThemeSpec
import com.vplayer.core.designsystem.theme.resolveVPlayerTheme
import com.vplayer.core.player.engine.AppThemePreferences
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Converts persisted [AppThemePreferences] into a Compose [VPlayerThemeSpec].
 */
fun AppThemePreferences.toThemeSpec(): VPlayerThemeSpec = VPlayerThemeSpec(
    presetId = presetId,
    customAccentArgb = customAccentArgb,
    customBackgroundArgb = customBackgroundArgb,
    customCardArgb = customCardArgb,
    cornerStyle = VPlayerCornerStyle.fromKey(cornerStyleKey),
    fontScale = fontScale,
    backgroundImagePath = backgroundImagePath,
    backgroundDimPercent = backgroundDimPercent,
)

@StringRes
fun themePresetLabelRes(presetId: String): Int = when (presetId) {
    VPlayerThemePresets.ID_CHARCOAL -> DsR.string.theme_preset_charcoal
    VPlayerThemePresets.ID_LIGHT -> DsR.string.theme_preset_light
    VPlayerThemePresets.ID_NAVY -> DsR.string.theme_preset_navy
    VPlayerThemePresets.ID_DARK_RED -> DsR.string.theme_preset_dark_red
    else -> DsR.string.theme_preset_nothing_black
}

@StringRes
private fun cornerStyleLabelRes(style: VPlayerCornerStyle): Int = when (style) {
    VPlayerCornerStyle.SHARP -> DsR.string.theme_corner_sharp
    VPlayerCornerStyle.ROUNDED -> DsR.string.theme_corner_rounded
    VPlayerCornerStyle.SOFT -> DsR.string.theme_corner_soft
}

/**
 * Stateful full-screen Theme customization destination connected to [LibraryViewModel].
 * Uses the zero-permission Android Photo Picker (`PickVisualMedia.ImageOnly`) and applies every
 * change immediately without stopping audio playback.
 */
@Composable
fun ThemeSettingsRoute(
    viewModel: LibraryViewModel,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val appPreferences by viewModel.appPreferences.collectAsStateWithLifecycle()
    val themeSpec = remember(appPreferences.theme) { appPreferences.theme.toThemeSpec() }
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    val imagePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val ok = viewModel.importThemeBackgroundImage(uri)
                val msgRes = if (ok) {
                    DsR.string.theme_background_saved
                } else {
                    DsR.string.theme_background_error
                }
                snackbarHostState.showSnackbar(context.getString(msgRes))
            }
        }
    }

    ThemeSettingsScreen(
        themeSpec = themeSpec,
        snackbarHostState = snackbarHostState,
        onSelectPreset = viewModel::applyThemePreset,
        onSelectAccentColor = viewModel::setCustomAccentColor,
        onSelectBackgroundColor = viewModel::setCustomBackgroundColor,
        onSelectCardColor = viewModel::setCustomCardColor,
        onSelectCornerStyle = { style -> viewModel.setThemeCornerStyle(style.key) },
        onFontScaleChange = viewModel::setThemeFontScale,
        onPickBackgroundImage = {
            imagePickerLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
            )
        },
        onRemoveBackgroundImage = viewModel::clearThemeBackgroundImage,
        onDimPercentChange = viewModel::setThemeBackgroundDimPercent,
        onResetToDefault = {
            viewModel.resetThemeToDefault()
            scope.launch {
                snackbarHostState.showSnackbar(context.getString(DsR.string.theme_reset_done))
            }
        },
        onDismiss = onDismiss,
        modifier = modifier,
    )
}

@Composable
fun ThemeSettingsScreen(
    themeSpec: VPlayerThemeSpec,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
    onSelectPreset: (String) -> Unit,
    onSelectAccentColor: (Long) -> Unit,
    onSelectBackgroundColor: (Long) -> Unit,
    onSelectCardColor: (Long) -> Unit,
    onSelectCornerStyle: (VPlayerCornerStyle) -> Unit,
    onFontScaleChange: (Float) -> Unit,
    onPickBackgroundImage: () -> Unit,
    onRemoveBackgroundImage: () -> Unit,
    onDimPercentChange: (Int) -> Unit,
    onResetToDefault: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BackHandler(onBack = onDismiss)

    val resolved = remember(themeSpec) { resolveVPlayerTheme(themeSpec) }
    val activeAccent = resolved.colorScheme.primary
    val activeBackground = resolved.colorScheme.background
    val activeCard = resolved.colorScheme.surface

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .testTag("theme_settings_screen"),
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
                // Header
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    NothingIconButton(
                        icon = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = stringResource(DsR.string.theme_cd_back),
                        visualSize = 40.dp,
                        iconSize = 20.dp,
                        onClick = onDismiss,
                        testTag = "theme_back_button",
                    )
                    Text(
                        text = stringResource(DsR.string.theme_title),
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onBackground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    NothingIconButton(
                        icon = Icons.Rounded.Refresh,
                        contentDescription = stringResource(DsR.string.theme_reset_default),
                        visualSize = 40.dp,
                        iconSize = 20.dp,
                        onClick = onResetToDefault,
                        testTag = "theme_reset_top_button",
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
                        .testTag("theme_settings_list"),
                    contentPadding = PaddingValues(
                        start = 16.dp,
                        end = 16.dp,
                        top = 16.dp,
                        bottom = 32.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    // 1. Live Preview Card
                    item(key = "theme_preview") {
                        ThemePreviewCard(themeSpec = themeSpec)
                    }

                    // 2. Ready-made Presets
                    item(key = "theme_presets") {
                        SettingsGroupCard(
                            title = stringResource(DsR.string.theme_presets_title),
                            testTag = "theme_group_presets",
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState())
                                    .padding(horizontal = 14.dp, vertical = 14.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                VPlayerThemePresets.all.forEach { preset ->
                                    val isSelected = themeSpec.presetId == preset.id &&
                                        themeSpec.customAccentArgb == null &&
                                        themeSpec.customBackgroundArgb == null &&
                                        themeSpec.customCardArgb == null
                                    ThemePresetChip(
                                        preset = preset,
                                        label = stringResource(themePresetLabelRes(preset.id)),
                                        isSelected = isSelected,
                                        onClick = { onSelectPreset(preset.id) },
                                    )
                                }
                            }
                        }
                    }

                    // 3. Custom Colors: Accent, Background, Card
                    item(key = "theme_colors") {
                        SettingsGroupCard(
                            title = stringResource(DsR.string.theme_custom_colors_title),
                            testTag = "theme_group_colors",
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                ColorSwatchPickerRow(
                                    label = stringResource(DsR.string.theme_color_accent),
                                    swatches = VPlayerThemePresets.accentSwatches,
                                    selectedColor = activeAccent,
                                    onSelect = onSelectAccentColor,
                                    testTagPrefix = "theme_accent",
                                )
                                DottedDivider(modifier = Modifier.padding(horizontal = 16.dp))
                                ColorSwatchPickerRow(
                                    label = stringResource(DsR.string.theme_color_background),
                                    swatches = VPlayerThemePresets.backgroundSwatches,
                                    selectedColor = activeBackground,
                                    onSelect = onSelectBackgroundColor,
                                    testTagPrefix = "theme_bg",
                                )
                                DottedDivider(modifier = Modifier.padding(horizontal = 16.dp))
                                ColorSwatchPickerRow(
                                    label = stringResource(DsR.string.theme_color_cards),
                                    swatches = VPlayerThemePresets.cardSwatches,
                                    selectedColor = activeCard,
                                    onSelect = onSelectCardColor,
                                    testTagPrefix = "theme_card",
                                )
                            }
                        }
                    }

                    // 4. Corner Shape
                    item(key = "theme_corners") {
                        SettingsGroupCard(
                            title = stringResource(DsR.string.theme_corners_title),
                            testTag = "theme_group_corners",
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                VPlayerCornerStyle.entries.forEach { style ->
                                    NothingPillTab(
                                        label = stringResource(cornerStyleLabelRes(style)),
                                        isSelected = themeSpec.cornerStyle == style,
                                        activeStyle = NothingPillTabActiveStyle.RED_OUTLINE,
                                        onClick = { onSelectCornerStyle(style) },
                                        testTag = "theme_corner_${style.key}",
                                    )
                                }
                            }
                        }
                    }

                    // 5. Font Size Slider (85% – 130%)
                    item(key = "theme_font_scale") {
                        SettingsGroupCard(
                            title = stringResource(DsR.string.theme_font_scale_title),
                            testTag = "theme_group_font_scale",
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = stringResource(DsR.string.theme_preview_track_title),
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = MaterialTheme.colorScheme.onBackground,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        text = stringResource(
                                            DsR.string.theme_font_scale_value_fmt,
                                            (themeSpec.safeFontScale * 100f).roundToInt(),
                                        ),
                                        style = VPlayerMonoDetailStyle,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.testTag("theme_font_scale_value"),
                                    )
                                }
                                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                    Slider(
                                        value = themeSpec.safeFontScale,
                                        onValueChange = { onFontScaleChange(it) },
                                        valueRange = VPlayerThemeSpec.MIN_FONT_SCALE..VPlayerThemeSpec.MAX_FONT_SCALE,
                                        colors = SliderDefaults.colors(
                                            thumbColor = MaterialTheme.colorScheme.primary,
                                            activeTrackColor = MaterialTheme.colorScheme.primary,
                                            inactiveTrackColor = MaterialTheme.colorScheme.outline,
                                        ),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("theme_font_scale_slider"),
                                    )
                                }
                            }
                        }
                    }

                    // 6. User Background Photo + Dim Slider (0% – 100%, ZERO live blur)
                    item(key = "theme_background_photo") {
                        SettingsGroupCard(
                            title = stringResource(DsR.string.theme_background_title),
                            subtitle = stringResource(DsR.string.theme_background_subtitle),
                            testTag = "theme_group_background_photo",
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Surface(
                                        onClick = onPickBackgroundImage,
                                        shape = MaterialTheme.shapes.small,
                                        color = MaterialTheme.colorScheme.background,
                                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 48.dp)
                                            .testTag("theme_pick_bg_button"),
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Image,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(18.dp),
                                            )
                                            Text(
                                                text = stringResource(DsR.string.theme_background_pick),
                                                style = MaterialTheme.typography.labelLarge,
                                                color = MaterialTheme.colorScheme.onBackground,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }

                                    if (themeSpec.hasBackgroundImage) {
                                        Surface(
                                            onClick = onRemoveBackgroundImage,
                                            shape = MaterialTheme.shapes.small,
                                            color = MaterialTheme.colorScheme.background,
                                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                                            modifier = Modifier
                                                .heightIn(min = 48.dp)
                                                .testTag("theme_remove_bg_button"),
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Rounded.Close,
                                                    contentDescription = null,
                                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    modifier = Modifier.size(16.dp),
                                                )
                                                Text(
                                                    text = stringResource(DsR.string.theme_background_remove),
                                                    style = MaterialTheme.typography.labelLarge,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1,
                                                )
                                            }
                                        }
                                    }
                                }

                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = stringResource(DsR.string.theme_background_dim_label),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onBackground,
                                        )
                                        Text(
                                            text = stringResource(
                                                DsR.string.theme_background_dim_value_fmt,
                                                themeSpec.safeDimPercent,
                                            ),
                                            style = VPlayerMonoDetailStyle,
                                            color = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.testTag("theme_dim_value"),
                                        )
                                    }
                                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                        Slider(
                                            value = themeSpec.safeDimPercent.toFloat(),
                                            onValueChange = { onDimPercentChange(it.roundToInt()) },
                                            valueRange = 0f..100f,
                                            colors = SliderDefaults.colors(
                                                thumbColor = MaterialTheme.colorScheme.primary,
                                                activeTrackColor = MaterialTheme.colorScheme.primary,
                                                inactiveTrackColor = MaterialTheme.colorScheme.outline,
                                            ),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("theme_dim_slider"),
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // 7. Reset to Default Button
                    item(key = "theme_reset") {
                        Surface(
                            onClick = onResetToDefault,
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp)
                                .testTag("theme_reset_default_button"),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onBackground,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = stringResource(DsR.string.theme_reset_default),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onBackground,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ThemePreviewCard(
    themeSpec: VPlayerThemeSpec,
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        color = Color.Transparent,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("theme_preview_card"),
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            NothingDotGridBackground(
                modifier = Modifier.matchParentSize(),
                backgroundImagePath = themeSpec.backgroundImagePath,
                dimPercent = themeSpec.safeDimPercent,
                enableBackgroundPhoto = true,
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(DsR.string.theme_preview_label),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        NothingStatusDot(isActive = true, contentDescription = null, size = 7.dp)
                        Text(
                            text = stringResource(DsR.string.theme_preview_now_playing),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onBackground,
                        )
                    }
                }

                NothingSurfaceCard(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(MaterialTheme.shapes.small)
                                .background(MaterialTheme.colorScheme.background),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.MusicNote,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(DsR.string.theme_preview_track_title),
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = stringResource(DsR.string.theme_preview_track_artist),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(34.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Rounded.PlayArrow,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }

                // Mini progress indicator (always LTR)
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.outline),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(0.58f)
                                .height(4.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ThemePresetChip(
    preset: VPlayerThemePreset,
    label: String,
    isSelected: Boolean,
    onClick: () -> Unit,
) {
    val borderColor = if (isSelected) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.outline
    }
    Surface(
        shape = MaterialTheme.shapes.small,
        color = preset.background,
        border = BorderStroke(if (isSelected) 2.dp else 1.dp, borderColor),
        modifier = Modifier
            .heightIn(min = 56.dp)
            .semantics {
                this.selected = isSelected
                this.role = Role.RadioButton
            }
            .testTag("theme_preset_${preset.id}")
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(18.dp)
                    .clip(CircleShape)
                    .background(preset.surface),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(preset.accent),
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = if (preset.isLight) Color(0xFF0A0A0A) else Color(0xFFFFFFFF),
                maxLines = 1,
            )
            if (isSelected) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    tint = preset.accent,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Composable
private fun ColorSwatchPickerRow(
    label: String,
    swatches: List<Long>,
    selectedColor: Color,
    onSelect: (Long) -> Unit,
    testTagPrefix: String,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            swatches.forEachIndexed { index, argb ->
                val color = Color((argb and 0x00FFFFFFL) or 0xFF000000L)
                val isSelected = colorsClose(color, selectedColor)
                val cd = stringResource(DsR.string.theme_color_swatch_cd, index + 1)
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .semantics {
                            this.contentDescription = cd
                            this.selected = isSelected
                            this.role = Role.RadioButton
                        }
                        .testTag("${testTagPrefix}_swatch_$index")
                        .clip(CircleShape)
                        .clickable { onSelect(argb) },
                    contentAlignment = Alignment.Center,
                ) {
                    Surface(
                        modifier = Modifier.size(34.dp),
                        shape = CircleShape,
                        color = color,
                        border = BorderStroke(
                            width = if (isSelected) 2.5.dp else 1.dp,
                            color = if (isSelected) {
                                MaterialTheme.colorScheme.onBackground
                            } else {
                                MaterialTheme.colorScheme.outline
                            },
                        ),
                    ) {
                        if (isSelected) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = null,
                                    tint = if (color.luminance() > 0.55f) Color.Black else Color.White,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun colorsClose(a: Color, b: Color): Boolean =
    kotlin.math.abs(a.red - b.red) < 0.02f &&
        kotlin.math.abs(a.green - b.green) < 0.02f &&
        kotlin.math.abs(a.blue - b.blue) < 0.02f
