package com.vplayer.feature.library

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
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
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vplayer.core.designsystem.R as DsR
import com.vplayer.core.designsystem.components.DottedDivider
import com.vplayer.core.designsystem.components.HeartShape
import com.vplayer.core.designsystem.components.NothingDotGridBackground
import com.vplayer.core.designsystem.components.NothingIconButton
import com.vplayer.core.designsystem.components.NothingPillTab
import com.vplayer.core.designsystem.components.NothingPillTabActiveStyle
import com.vplayer.core.designsystem.components.NothingStatusDot
import com.vplayer.core.designsystem.components.NothingSurfaceCard
import com.vplayer.core.designsystem.components.ThemeOrnamentGlyph
import com.vplayer.core.designsystem.components.VPlayerFastScroller
import com.vplayer.core.designsystem.components.VPlayerTransportIcons
import com.vplayer.core.designsystem.components.VPlayerUiIcons
import com.vplayer.core.designsystem.components.buildNormalizedHeartPath
import com.vplayer.core.designsystem.components.drawThemeOrnament
import com.vplayer.core.designsystem.theme.LocalAnimationsEnabled
import com.vplayer.core.designsystem.theme.VPlayerColors
import com.vplayer.core.designsystem.theme.VPlayerCornerStyle
import com.vplayer.core.designsystem.theme.VPlayerOrnamentStyle
import com.vplayer.core.designsystem.theme.VPlayerThemeExtras
import com.vplayer.core.designsystem.theme.VPlayerThemePreset
import com.vplayer.core.designsystem.theme.VPlayerThemePresets
import com.vplayer.core.designsystem.theme.VPlayerThemeSpec
import com.vplayer.core.designsystem.theme.VPlayerThemeStyle
import com.vplayer.core.designsystem.theme.bestReadableInk
import com.vplayer.core.designsystem.theme.contrastRatio
import com.vplayer.core.designsystem.theme.formatHexColor
import com.vplayer.core.designsystem.theme.parseHexColor
import com.vplayer.core.designsystem.theme.resolveVPlayerTheme
import com.vplayer.core.player.engine.AppPreferences
import com.vplayer.core.player.engine.AppThemePreferences
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private enum class ThemeTab(
    val key: String,
    @param:StringRes val labelRes: Int,
) {
    COLORS("colors", DsR.string.theme_tab_colors),
    SHAPE_FONT("shape_font", DsR.string.theme_tab_shape_font),
    BACKGROUND("background", DsR.string.theme_tab_background),
}

private enum class ColorTarget(
    val key: String,
    @param:StringRes val labelRes: Int,
) {
    ACCENT("accent", DsR.string.theme_target_accent),
    BACKGROUND("background", DsR.string.theme_target_background),
    CARDS("cards", DsR.string.theme_target_cards),
}

/**
 * Converts persisted [AppThemePreferences] into a Compose [VPlayerThemeSpec].
 */
fun AppThemePreferences.toThemeSpec(): VPlayerThemeSpec = VPlayerThemeSpec(
    themeStyle = VPlayerThemeStyle.fromKey(themeStyleKey),
    presetId = presetId,
    customAccentArgb = customAccentArgb,
    customBackgroundArgb = customBackgroundArgb,
    customCardArgb = customCardArgb,
    cornerStyle = VPlayerCornerStyle.fromKey(cornerStyleKey),
    fontScale = fontScale,
    backgroundImagePath = backgroundImagePath,
    backgroundDimPercent = backgroundDimPercent,
    showMiniPlayerHeart = showMiniPlayerHeart,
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

    val defaultArtworkPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val ok = viewModel.importDefaultArtwork(uri)
                val msgRes = if (ok) {
                    DsR.string.theme_default_artwork_saved
                } else {
                    DsR.string.theme_default_artwork_error
                }
                snackbarHostState.showSnackbar(context.getString(msgRes))
            }
        }
    }

    ThemeSettingsScreen(
        themeSpec = themeSpec,
        isRtl = appPreferences.isRtl,
        customHomeTitle = appPreferences.customHomeTitle,
        onCustomHomeTitleChange = { title ->
            viewModel.setCustomHomeTitle(title)
            scope.launch {
                snackbarHostState.showSnackbar(
                    context.getString(DsR.string.velvet_home_title_saved),
                )
            }
        },
        defaultArtworkUri = appPreferences.defaultArtworkUri,
        defaultArtworkVersion = appPreferences.defaultArtworkVersion,
        snackbarHostState = snackbarHostState,
        onSelectLayoutDirection = viewModel::setLayoutDirection,
        onSelectThemeStyle = { style -> viewModel.setThemeStyle(style.key) },
        onSelectPreset = viewModel::applyThemePreset,
        onSelectAccentColor = viewModel::setCustomAccentColor,
        onSelectBackgroundColor = viewModel::setCustomBackgroundColor,
        onSelectCardColor = viewModel::setCustomCardColor,
        onSelectCornerStyle = { style -> viewModel.setThemeCornerStyle(style.key) },
        onFontScaleChange = viewModel::setThemeFontScale,
        onMiniPlayerHeartChange = viewModel::setVelvetMiniPlayerHeartEnabled,
        onPickBackgroundImage = {
            imagePickerLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
            )
        },
        onRemoveBackgroundImage = viewModel::clearThemeBackgroundImage,
        onDimPercentChange = viewModel::setThemeBackgroundDimPercent,
        onPickDefaultArtwork = {
            defaultArtworkPickerLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
            )
        },
        onResetDefaultArtwork = {
            viewModel.resetDefaultArtwork()
            scope.launch {
                snackbarHostState.showSnackbar(
                    context.getString(DsR.string.theme_default_artwork_reset_done),
                )
            }
        },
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
    isRtl: Boolean = true,
    customHomeTitle: String? = null,
    onCustomHomeTitleChange: (String?) -> Unit = {},
    defaultArtworkUri: String? = null,
    defaultArtworkVersion: Long = 0L,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
    onSelectLayoutDirection: (Boolean) -> Unit = {},
    onSelectThemeStyle: (VPlayerThemeStyle) -> Unit = {},
    onSelectPreset: (String) -> Unit,
    onSelectAccentColor: (Long) -> Unit,
    onSelectBackgroundColor: (Long) -> Unit,
    onSelectCardColor: (Long) -> Unit,
    onSelectCornerStyle: (VPlayerCornerStyle) -> Unit,
    onFontScaleChange: (Float) -> Unit,
    onMiniPlayerHeartChange: (Boolean) -> Unit = {},
    onPickBackgroundImage: () -> Unit,
    onRemoveBackgroundImage: () -> Unit,
    onDimPercentChange: (Int) -> Unit,
    onPickDefaultArtwork: () -> Unit = {},
    onResetDefaultArtwork: () -> Unit = {},
    onResetToDefault: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BackHandler(onBack = onDismiss)

    val resolved = remember(themeSpec) { resolveVPlayerTheme(themeSpec) }
    val animationsEnabled = LocalAnimationsEnabled.current
    var selectedTab by rememberSaveable { mutableStateOf(ThemeTab.COLORS) }
    var selectedTarget by rememberSaveable { mutableStateOf(ColorTarget.ACCENT) }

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
                        painter = painterResource(VPlayerUiIcons.Back),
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
                        painter = painterResource(VPlayerUiIcons.Refresh),
                        contentDescription = stringResource(DsR.string.theme_reset_default),
                        visualSize = 40.dp,
                        iconSize = 20.dp,
                        onClick = onResetToDefault,
                        testTag = "theme_reset_top_button",
                    )
                }

                DottedDivider(modifier = Modifier.padding(horizontal = 16.dp))

                // Pinned live preview card stays visible above tabs while scrolling options.
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 10.dp),
                ) {
                    ThemePreviewCard(themeSpec = themeSpec)
                }

                // Tab bar keeping vertical scrolling minimal.
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ThemeTab.entries.forEach { tab ->
                        NothingPillTab(
                            label = stringResource(tab.labelRes),
                            isSelected = selectedTab == tab,
                            activeStyle = NothingPillTabActiveStyle.RED_OUTLINE,
                            onClick = { selectedTab = tab },
                            testTag = "theme_tab_${tab.key}",
                        )
                    }
                }

                AnimatedContent(
                    targetState = selectedTab,
                    transitionSpec = {
                        if (!animationsEnabled) {
                            fadeIn(tween(0)) togetherWith fadeOut(tween(0))
                        } else {
                            fadeIn(tween(180)) togetherWith fadeOut(tween(120))
                        }
                    },
                    label = "theme_tab_content",
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .windowInsetsPadding(
                            WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom),
                        ),
                ) { tab ->
                    val listState = rememberLazyListState()
                    Box(modifier = Modifier.fillMaxSize()) {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier
                                .fillMaxSize()
                                .testTag("theme_settings_list"),
                            contentPadding = PaddingValues(
                                start = 16.dp,
                                end = 16.dp,
                                top = 10.dp,
                                bottom = 28.dp,
                            ),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                        when (tab) {
                            ThemeTab.COLORS -> {
                                item(key = "theme_style_templates") {
                                    SettingsGroupCard(
                                        title = stringResource(DsR.string.theme_style_section_title),
                                        iconPainter = painterResource(VPlayerUiIcons.Theme),
                                        testTag = "theme_group_templates",
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 14.dp, vertical = 12.dp),
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        ) {
                                            ThemeTemplateCard(
                                                title = stringResource(DsR.string.theme_style_nothing_dot),
                                                subtitle = stringResource(DsR.string.theme_style_nothing_dot_desc),
                                                background = VPlayerThemePresets.NothingBlack.background,
                                                surface = VPlayerThemePresets.NothingBlack.surface,
                                                accent = VPlayerThemePresets.NothingBlack.accent,
                                                ornamentStyle = VPlayerOrnamentStyle.DOTS,
                                                isSelected = themeSpec.themeStyle == VPlayerThemeStyle.NOTHING_DOT,
                                                onClick = { onSelectThemeStyle(VPlayerThemeStyle.NOTHING_DOT) },
                                                testTag = "theme_style_nothing_dot",
                                                modifier = Modifier.weight(1f),
                                            )
                                            val isVelvetActive = themeSpec.themeStyle == VPlayerThemeStyle.VELVET_DUSK
                                            ThemeTemplateCard(
                                                title = stringResource(DsR.string.theme_style_velvet_dusk),
                                                subtitle = stringResource(DsR.string.theme_style_velvet_dusk_desc),
                                                background = if (isVelvetActive) resolved.colorScheme.background else VPlayerColors.VelvetBackground,
                                                surface = if (isVelvetActive) resolved.colorScheme.surface else VPlayerColors.VelvetSurface,
                                                accent = if (isVelvetActive) resolved.colorScheme.primary else VPlayerColors.VelvetPrimary,
                                                ornamentStyle = VPlayerOrnamentStyle.HEARTS,
                                                isSelected = isVelvetActive,
                                                onClick = { onSelectThemeStyle(VPlayerThemeStyle.VELVET_DUSK) },
                                                testTag = "theme_style_velvet_dusk",
                                                modifier = Modifier.weight(1f),
                                            )
                                        }
                                    }
                                }

                                if (themeSpec.themeStyle == VPlayerThemeStyle.VELVET_DUSK) {
                                    item(key = "theme_home_title") {
                                        HomeTitleEditorCard(
                                            currentTitle = customHomeTitle,
                                            onSaveTitle = onCustomHomeTitleChange,
                                        )
                                    }
                                    item(key = "theme_velvet_mini_player_heart") {
                                        VelvetMiniPlayerHeartCard(
                                            enabled = themeSpec.showMiniPlayerHeart,
                                            onToggle = onMiniPlayerHeartChange,
                                        )
                                    }
                                } else {
                                    item(key = "theme_presets") {
                                        SettingsGroupCard(
                                            title = stringResource(DsR.string.theme_presets_title),
                                            iconPainter = painterResource(VPlayerUiIcons.Presets),
                                            testTag = "theme_group_presets",
                                        ) {
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .horizontalScroll(rememberScrollState())
                                                    .padding(horizontal = 14.dp, vertical = 12.dp),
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
                                }

                                item(key = "theme_color_grid_and_hex") {
                                    val activeSwatches = when (selectedTarget) {
                                        ColorTarget.ACCENT -> VPlayerThemePresets.accentSwatches
                                        ColorTarget.BACKGROUND -> VPlayerThemePresets.backgroundSwatches
                                        ColorTarget.CARDS -> VPlayerThemePresets.cardSwatches
                                    }
                                    val activeColor = when (selectedTarget) {
                                        ColorTarget.ACCENT -> resolved.colorScheme.primary
                                        ColorTarget.BACKGROUND -> resolved.colorScheme.background
                                        ColorTarget.CARDS -> resolved.colorScheme.surface
                                    }
                                    val contrastReference = when (selectedTarget) {
                                        ColorTarget.ACCENT -> resolved.colorScheme.onPrimary
                                        ColorTarget.BACKGROUND -> resolved.colorScheme.onBackground
                                        ColorTarget.CARDS -> resolved.colorScheme.onSurface
                                    }
                                    val onSelectTargetColor: (Long) -> Unit = when (selectedTarget) {
                                        ColorTarget.ACCENT -> onSelectAccentColor
                                        ColorTarget.BACKGROUND -> onSelectBackgroundColor
                                        ColorTarget.CARDS -> onSelectCardColor
                                    }
                                    val tagPrefix = when (selectedTarget) {
                                        ColorTarget.ACCENT -> "theme_accent"
                                        ColorTarget.BACKGROUND -> "theme_bg"
                                        ColorTarget.CARDS -> "theme_card"
                                    }

                                    SettingsGroupCard(
                                        title = stringResource(DsR.string.theme_custom_colors_title),
                                        iconPainter = painterResource(VPlayerUiIcons.Theme),
                                        testTag = "theme_group_colors",
                                    ) {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 14.dp, vertical = 12.dp),
                                            verticalArrangement = Arrangement.spacedBy(12.dp),
                                        ) {
                                            // Target selector pills
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .horizontalScroll(rememberScrollState()),
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            ) {
                                                ColorTarget.entries.forEach { target ->
                                                    NothingPillTab(
                                                        label = stringResource(target.labelRes),
                                                        isSelected = selectedTarget == target,
                                                        activeStyle = NothingPillTabActiveStyle.FILLED_WHITE,
                                                        onClick = { selectedTarget = target },
                                                        testTag = "theme_color_target_${target.key}",
                                                    )
                                                }
                                            }

                                            // 4x7 Grid = 28 curated swatches
                                            ColorSwatchGrid(
                                                swatches = activeSwatches,
                                                selectedColor = activeColor,
                                                onSelect = onSelectTargetColor,
                                                testTagPrefix = tagPrefix,
                                            )

                                            DottedDivider()

                                            // Free HEX color picker with live WCAG contrast badge
                                            HexColorPickerRow(
                                                activeColor = activeColor,
                                                inkColor = contrastReference,
                                                onApplyColor = onSelectTargetColor,
                                            )
                                        }
                                    }
                                }
                            }

                            ThemeTab.SHAPE_FONT -> {
                                item(key = "theme_direction") {
                                    SettingsGroupCard(
                                        title = stringResource(DsR.string.theme_direction_section),
                                        subtitle = stringResource(DsR.string.settings_direction_subtitle),
                                        iconPainter = painterResource(VPlayerUiIcons.Direction),
                                        testTag = "settings_group_direction",
                                    ) {
                                        SettingsOptionRow(
                                            label = stringResource(DsR.string.settings_direction_rtl),
                                            badge = stringResource(DsR.string.settings_direction_rtl_badge),
                                            isSelected = isRtl,
                                            onClick = { onSelectLayoutDirection(true) },
                                            testTag = "settings_direction_rtl",
                                        )
                                        DottedDivider(modifier = Modifier.padding(horizontal = 16.dp))
                                        SettingsOptionRow(
                                            label = stringResource(DsR.string.settings_direction_ltr),
                                            badge = stringResource(DsR.string.settings_direction_ltr_badge),
                                            isSelected = !isRtl,
                                            onClick = { onSelectLayoutDirection(false) },
                                            testTag = "settings_direction_ltr",
                                        )
                                    }
                                }

                                item(key = "theme_corners") {
                                    SettingsGroupCard(
                                        title = stringResource(DsR.string.theme_corners_title),
                                        iconPainter = painterResource(VPlayerUiIcons.Corners),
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

                                item(key = "theme_font_scale") {
                                    SettingsGroupCard(
                                        title = stringResource(DsR.string.theme_font_scale_title),
                                        iconPainter = painterResource(VPlayerUiIcons.FontScale),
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
                                                    color = MaterialTheme.colorScheme.onSurface,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f),
                                                )
                                                Text(
                                                    text = stringResource(
                                                        DsR.string.theme_font_scale_value_fmt,
                                                        (themeSpec.safeFontScale * 100f).roundToInt(),
                                                    ),
                                                    style = VPlayerThemeExtras.textStyles.monoDetail,
                                                    color = VPlayerThemeExtras.colors.readableAccentOnSurface,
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
                            }

                            ThemeTab.BACKGROUND -> {
                                item(key = "theme_background_photo") {
                                    SettingsGroupCard(
                                        title = stringResource(DsR.string.theme_background_title),
                                        subtitle = stringResource(DsR.string.theme_background_subtitle),
                                        iconPainter = painterResource(VPlayerUiIcons.Image),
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
                                                        horizontalArrangement = Arrangement.spacedBy(
                                                            8.dp,
                                                            Alignment.CenterHorizontally,
                                                        ),
                                                    ) {
                                                        Icon(
                                                            painter = painterResource(VPlayerUiIcons.Image),
                                                            contentDescription = null,
                                                            tint = VPlayerThemeExtras.colors.readableAccentOnSurface,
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
                                                            modifier = Modifier.padding(
                                                                horizontal = 14.dp,
                                                                vertical = 10.dp,
                                                            ),
                                                            verticalAlignment = Alignment.CenterVertically,
                                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                        ) {
                                                            Icon(
                                                                painter = painterResource(VPlayerUiIcons.Close),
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
                                                        color = MaterialTheme.colorScheme.onSurface,
                                                    )
                                                    Text(
                                                        text = stringResource(
                                                            DsR.string.theme_background_dim_value_fmt,
                                                            themeSpec.safeDimPercent,
                                                        ),
                                                        style = VPlayerThemeExtras.textStyles.monoDetail,
                                                        color = VPlayerThemeExtras.colors.readableAccentOnSurface,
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

                                item(key = "theme_default_artwork") {
                                    DefaultArtworkSettingsCard(
                                        defaultArtworkUri = defaultArtworkUri,
                                        defaultArtworkVersion = defaultArtworkVersion,
                                        onPickDefaultArtwork = onPickDefaultArtwork,
                                        onResetDefaultArtwork = onResetDefaultArtwork,
                                    )
                                }
                            }
                        }

                        item(key = "theme_reset") {
                            Surface(
                                onClick = onResetToDefault,
                                shape = MaterialTheme.shapes.medium,
                                color = MaterialTheme.colorScheme.surface,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 50.dp)
                                    .testTag("theme_reset_default_button"),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                                ) {
                                    Icon(
                                        painter = painterResource(VPlayerUiIcons.Refresh),
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Text(
                                        text = stringResource(DsR.string.theme_reset_default),
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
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
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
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
                        NothingStatusDot(
                            isActive = true,
                            pulseWhenActive = true,
                            contentDescription = null,
                            size = 7.dp,
                        )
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
                        val showHeartCoverPreview =
                            themeSpec.themeStyle == VPlayerThemeStyle.VELVET_DUSK && themeSpec.showMiniPlayerHeart
                        Box(
                            modifier = Modifier
                                .size(if (showHeartCoverPreview) 40.dp else 38.dp)
                                .clip(if (showHeartCoverPreview) HeartShape else MaterialTheme.shapes.small)
                                .background(MaterialTheme.colorScheme.background),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                painter = painterResource(VPlayerUiIcons.MusicNote),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(if (showHeartCoverPreview) 18.dp else 20.dp),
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
                                    painter = painterResource(VPlayerTransportIcons.Play),
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }

                val previewOrnament = VPlayerThemeExtras.ornamentStyle
                val activeBarColor = MaterialTheme.colorScheme.primary
                val inactiveBarColor = MaterialTheme.colorScheme.outline
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    if (previewOrnament == VPlayerOrnamentStyle.HEARTS) {
                        androidx.compose.foundation.layout.Spacer(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(10.dp)
                                .background(Color.Transparent)
                                .clip(CircleShape)
                                .drawWithPreviewHearts(
                                    progress = 0.58f,
                                    activeColor = activeBarColor,
                                    inactiveColor = inactiveBarColor,
                                    showHeartThumb = true,
                                ),
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp)
                                .clip(CircleShape)
                                .background(inactiveBarColor),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(0.58f)
                                    .height(4.dp)
                                    .clip(CircleShape)
                                    .background(activeBarColor),
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun Modifier.drawWithPreviewHearts(
    progress: Float,
    activeColor: Color,
    inactiveColor: Color,
    showHeartThumb: Boolean,
): Modifier = drawWithCache {
    val heartPath = buildNormalizedHeartPath()
    val headDia = 12.dp.toPx()
    val dotRadius = 4.dp.toPx()
    val strokePx = 3.5.dp.toPx()
    val startX = headDia / 2f
    val endX = (size.width - headDia / 2f).coerceAtLeast(startX)
    val thumbX = startX + progress.coerceIn(0f, 1f) * (endX - startX)
    val centerY = size.height / 2f
    onDrawBehind {
        if (size.width <= 0f) return@onDrawBehind
        drawLine(
            color = inactiveColor.copy(alpha = 0.5f),
            start = androidx.compose.ui.geometry.Offset(startX, centerY),
            end = androidx.compose.ui.geometry.Offset(endX, centerY),
            strokeWidth = strokePx,
            cap = androidx.compose.ui.graphics.StrokeCap.Round,
        )
        drawLine(
            color = activeColor,
            start = androidx.compose.ui.geometry.Offset(startX, centerY),
            end = androidx.compose.ui.geometry.Offset(thumbX, centerY),
            strokeWidth = strokePx,
            cap = androidx.compose.ui.graphics.StrokeCap.Round,
        )
        if (showHeartThumb) {
            drawThemeOrnament(
                style = VPlayerOrnamentStyle.HEARTS,
                color = activeColor,
                center = androidx.compose.ui.geometry.Offset(thumbX, centerY),
                diameterPx = headDia,
                heartPath = heartPath,
            )
        } else {
            drawCircle(
                color = activeColor,
                radius = dotRadius,
                center = androidx.compose.ui.geometry.Offset(thumbX, centerY),
            )
        }
    }
}

@Composable
private fun ThemeTemplateCard(
    title: String,
    subtitle: String,
    background: Color,
    surface: Color,
    accent: Color,
    ornamentStyle: VPlayerOrnamentStyle,
    isSelected: Boolean,
    onClick: () -> Unit,
    testTag: String,
    modifier: Modifier = Modifier,
) {
    val borderColor = if (isSelected) {
        accent
    } else {
        MaterialTheme.colorScheme.outline
    }
    val readableTitle = remember(background) { bestReadableInk(background) }
    val readableSubtitle = readableTitle.copy(alpha = 0.72f)
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = background,
        border = BorderStroke(if (isSelected) 2.dp else 1.dp, borderColor),
        modifier = modifier
            .heightIn(min = 96.dp)
            .semantics {
                this.selected = isSelected
                this.role = Role.RadioButton
            }
            .testTag(testTag)
            .clickable(onClick = onClick),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(26.dp)
                        .clip(CircleShape)
                        .background(surface),
                    contentAlignment = Alignment.Center,
                ) {
                    if (ornamentStyle == VPlayerOrnamentStyle.HEARTS) {
                        Box(
                            modifier = Modifier
                                .size(width = 12.dp, height = 6.dp)
                                .clip(CircleShape)
                                .background(accent),
                        )
                    } else {
                        ThemeOrnamentGlyph(
                            color = accent,
                            size = 8.dp,
                            style = ornamentStyle,
                        )
                    }
                }
                if (isSelected) {
                    Icon(
                        painter = painterResource(VPlayerUiIcons.Check),
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = readableTitle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall.copy(
                    textDirection = TextDirection.ContentOrRtl,
                ),
                color = readableSubtitle,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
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
    val readableChipText = remember(preset.background) { bestReadableInk(preset.background) }
    Surface(
        shape = MaterialTheme.shapes.small,
        color = preset.background,
        border = BorderStroke(if (isSelected) 2.dp else 1.dp, borderColor),
        modifier = Modifier
            .heightIn(min = 50.dp)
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
                color = readableChipText,
                maxLines = 1,
            )
            if (isSelected) {
                Icon(
                    painter = painterResource(VPlayerUiIcons.Check),
                    contentDescription = null,
                    tint = preset.accent,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

/**
 * 4-column swatch grid displaying all 16 curated colors clearly without horizontal scrolling.
 */
@Composable
private fun ColorSwatchGrid(
    swatches: List<Long>,
    selectedColor: Color,
    onSelect: (Long) -> Unit,
    testTagPrefix: String,
) {
    val rows = remember(swatches) { swatches.chunked(4) }
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        rows.forEachIndexed { rowIndex, rowItems ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                rowItems.forEachIndexed { colIndex, argb ->
                    val index = rowIndex * 4 + colIndex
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
                            modifier = Modifier.size(36.dp),
                            shape = CircleShape,
                            color = color,
                            border = BorderStroke(
                                width = if (isSelected) 2.5.dp else 1.dp,
                                color = if (isSelected) {
                                    MaterialTheme.colorScheme.onSurface
                                } else {
                                    MaterialTheme.colorScheme.outline
                                },
                            ),
                        ) {
                            if (isSelected) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        painter = painterResource(VPlayerUiIcons.Check),
                                        contentDescription = null,
                                        tint = bestReadableInk(color),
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
}

@Composable
private fun HexColorPickerRow(
    activeColor: Color,
    inkColor: Color,
    onApplyColor: (Long) -> Unit,
) {
    var hexInput by remember { mutableStateOf(formatHexColor(activeColor)) }
    LaunchedEffect(activeColor) {
        hexInput = formatHexColor(activeColor)
    }
    val parsedArgb = remember(hexInput) { parseHexColor(hexInput) }
    val previewColor = remember(parsedArgb, activeColor) {
        parsedArgb?.let { Color(it) } ?: activeColor
    }
    val previewContrast = remember(previewColor, inkColor) {
        contrastRatio(bestReadableInk(previewColor), previewColor)
    }
    val isInvalid = hexInput.isNotBlank() && parsedArgb == null

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Surface(
                modifier = Modifier.size(40.dp),
                shape = MaterialTheme.shapes.small,
                color = previewColor,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = "Aa",
                        style = MaterialTheme.typography.labelLarge,
                        color = bestReadableInk(previewColor),
                    )
                }
            }

            OutlinedTextField(
                value = hexInput,
                onValueChange = { input ->
                    hexInput = input.filter { it == '#' || it.isLetterOrDigit() }.take(9)
                },
                singleLine = true,
                isError = isInvalid,
                label = {
                    Text(text = stringResource(DsR.string.theme_hex_label))
                },
                textStyle = VPlayerThemeExtras.textStyles.monoDetail.copy(
                    textDirection = TextDirection.Ltr,
                ),
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Characters,
                ),
                modifier = Modifier
                    .weight(1f)
                    .testTag("theme_hex_input"),
            )

            Surface(
                onClick = {
                    parsedArgb?.let(onApplyColor)
                },
                enabled = parsedArgb != null,
                shape = MaterialTheme.shapes.small,
                color = if (parsedArgb != null) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.outline
                },
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("theme_hex_apply_button"),
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                ) {
                    Text(
                        text = stringResource(DsR.string.theme_hex_apply),
                        style = MaterialTheme.typography.labelLarge,
                        color = if (parsedArgb != null) {
                            MaterialTheme.colorScheme.onPrimary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 1,
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (isInvalid) {
                Text(
                    text = stringResource(DsR.string.theme_hex_invalid),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("theme_hex_error"),
                )
            } else {
                Text(
                    text = stringResource(DsR.string.theme_contrast_badge_fmt, previewContrast),
                    style = VPlayerThemeExtras.textStyles.monoDetail,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("theme_contrast_badge"),
                )
            }
        }
    }
}

@Composable
private fun HomeTitleEditorCard(
    currentTitle: String?,
    onSaveTitle: (String?) -> Unit,
) {
    val defaultTitle = stringResource(DsR.string.velvet_home_greeting_title)
    val effectiveCurrent = currentTitle?.takeIf { it.isNotBlank() } ?: defaultTitle
    var draft by remember(effectiveCurrent) { mutableStateOf(effectiveCurrent) }
    val trimmedDraft = draft.trim()
    val hasChanges = trimmedDraft != effectiveCurrent.trim()
    val canReset = !currentTitle.isNullOrBlank() || trimmedDraft != defaultTitle

    SettingsGroupCard(
        title = stringResource(DsR.string.velvet_home_title_section),
        subtitle = stringResource(DsR.string.velvet_home_title_subtitle),
        iconPainter = painterResource(VPlayerUiIcons.Edit),
        testTag = "theme_group_home_title",
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedTextField(
                value = draft,
                onValueChange = { updated ->
                    if (updated.length <= AppPreferences.MAX_CUSTOM_HOME_TITLE_LENGTH) {
                        draft = updated
                    }
                },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(
                    textDirection = TextDirection.ContentOrRtl,
                ),
                placeholder = {
                    Text(
                        text = stringResource(DsR.string.velvet_edit_home_title_hint),
                        style = MaterialTheme.typography.bodyLarge.copy(
                            textDirection = TextDirection.ContentOrRtl,
                        ),
                    )
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("theme_home_title_input"),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    onClick = {
                        val valueToPersist = if (trimmedDraft.isEmpty() || trimmedDraft == defaultTitle) {
                            null
                        } else {
                            trimmedDraft
                        }
                        onSaveTitle(valueToPersist)
                    },
                    enabled = hasChanges,
                    shape = MaterialTheme.shapes.small,
                    color = if (hasChanges) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)
                    },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("theme_home_title_save_button"),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    ) {
                        Text(
                            text = stringResource(DsR.string.ui_save),
                            style = MaterialTheme.typography.labelLarge,
                            color = if (hasChanges) {
                                MaterialTheme.colorScheme.onPrimary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            maxLines = 1,
                        )
                    }
                }
                if (canReset) {
                    Surface(
                        onClick = {
                            draft = defaultTitle
                            onSaveTitle(null)
                        },
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.background,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("theme_home_title_reset_button"),
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        ) {
                            Text(
                                text = stringResource(DsR.string.velvet_edit_home_title_reset),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VelvetMiniPlayerHeartCard(
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    SettingsGroupCard(
        title = stringResource(DsR.string.theme_velvet_mini_player_heart_title),
        subtitle = stringResource(DsR.string.theme_velvet_mini_player_heart_subtitle),
        iconPainter = painterResource(VPlayerUiIcons.HeartFilled),
        testTag = "theme_group_mini_player_heart",
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .clickable { onToggle(!enabled) }
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(DsR.string.theme_velvet_mini_player_heart_title),
                style = MaterialTheme.typography.bodyLarge.copy(
                    textDirection = TextDirection.ContentOrRtl,
                ),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Switch(
                checked = enabled,
                onCheckedChange = onToggle,
                modifier = Modifier.testTag("theme_mini_player_heart_switch"),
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
}

private fun colorsClose(a: Color, b: Color): Boolean =
    kotlin.math.abs(a.red - b.red) < 0.02f &&
        kotlin.math.abs(a.green - b.green) < 0.02f &&
        kotlin.math.abs(a.blue - b.blue) < 0.02f
