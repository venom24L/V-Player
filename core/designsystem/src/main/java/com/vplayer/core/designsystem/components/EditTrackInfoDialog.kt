package com.vplayer.core.designsystem.components

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.res.painterResource
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.vplayer.core.designsystem.R
import com.vplayer.core.designsystem.theme.TrackTitleFontOption
import com.vplayer.core.designsystem.theme.VPlayerColors
import com.vplayer.core.designsystem.theme.VPlayerThemeExtras
import com.vplayer.core.designsystem.theme.resolveTrackTitleFontFamily
import kotlin.math.roundToInt

/**
 * Full-screen "Edit Track Info" editor used by both Now Playing and Library actions.
 *
 * Saving updates the real audio file directly (filename, embedded `TITLE` tag, and embedded
 * cover picture after system write permission when required), with no separate "apply to file"
 * toggle or button. In-app display font and draw-time edge softness are persisted alongside it.
 */
@Composable
fun EditTrackInfoDialog(
    currentDisplayTitle: String,
    originalTitle: String,
    currentFontKey: String?,
    currentCoverPath: String? = null,
    currentEdgeSoftness: Float? = null,
    currentEmbeddedContentUri: String? = null,
    onSave: (customTitle: String?, fontKey: String?, applyToFile: Boolean) -> Unit = { _, _, _ -> },
    onSaveWithCover: ((
        customTitle: String?,
        fontKey: String?,
        applyToFile: Boolean,
        pickedCoverUri: String?,
        removeCover: Boolean,
        edgeSoftness: Float?,
    ) -> Unit)? = null,
    onSaveWithOptions: ((
        customTitle: String?,
        fontKey: String?,
        applyToFile: Boolean,
        renameFile: Boolean,
        pickedCoverUri: String?,
        removeCover: Boolean,
        edgeSoftness: Float?,
    ) -> Unit)? = null,
    onReset: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current

    var titleInput by remember(currentDisplayTitle) { mutableStateOf(currentDisplayTitle) }
    var selectedFontKey by remember(currentFontKey) {
        mutableStateOf(TrackTitleFontOption.fromKey(currentFontKey).key)
    }
    var renameFile by remember { mutableStateOf(false) }
    var pickedCoverUri by remember(currentCoverPath, currentEmbeddedContentUri) { mutableStateOf<String?>(null) }
    var coverRemoved by remember(currentCoverPath, currentEmbeddedContentUri) { mutableStateOf(false) }
    var draftEdgeSoftness by remember(currentCoverPath, currentEmbeddedContentUri, currentEdgeSoftness) {
        mutableFloatStateOf((currentEdgeSoftness ?: 0f).coerceIn(0f, 1f))
    }

    val persistedCoverPath = currentCoverPath?.trim()?.takeIf { it.isNotEmpty() }
    val embeddedUri = currentEmbeddedContentUri?.trim()?.takeIf { it.isNotEmpty() }
    var embeddedPreviewBitmap by remember(embeddedUri) { mutableStateOf<ImageBitmap?>(null) }
    var previewBitmap by remember { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(pickedCoverUri, persistedCoverPath, embeddedUri, coverRemoved) {
        if (coverRemoved) {
            previewBitmap = null
        } else if (pickedCoverUri != null || persistedCoverPath != null) {
            previewBitmap = decodeCoverPreviewBitmap(
                context = context,
                coverUri = pickedCoverUri,
                coverPath = persistedCoverPath,
                maxEdgePx = 512,
            )
        } else if (embeddedUri != null) {
            val decoded = decodeCoverPreviewBitmap(
                context = context,
                coverUri = null,
                coverPath = null,
                maxEdgePx = 512,
                embeddedContentUri = embeddedUri,
            )
            embeddedPreviewBitmap = decoded
            previewBitmap = decoded
        } else {
            embeddedPreviewBitmap = null
            previewBitmap = null
        }
    }

    val hasDraftCover = !coverRemoved && (
        pickedCoverUri != null ||
            persistedCoverPath != null ||
            embeddedPreviewBitmap != null
        )

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) {
            pickedCoverUri = uri.toString()
            coverRemoved = false
        }
    }

    val effectiveOriginalTitle = originalTitle.ifBlank { currentDisplayTitle }
    val previewTitle = titleInput.trim().ifBlank { effectiveOriginalTitle }
    val defaultFontFamily = MaterialTheme.typography.titleMedium.fontFamily ?: VPlayerThemeExtras.fonts.body
    val previewFontFamily = resolveTrackTitleFontFamily(selectedFontKey, defaultFontFamily)
    val isMissingRequiredFileTitle = titleInput.trim().isEmpty()

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        BackHandler(onBack = onDismiss)

        Surface(
            modifier = Modifier
                .fillMaxSize()
                .testTag("edit_info_fullscreen_root"),
            color = MaterialTheme.colorScheme.background,
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                NothingDotGridBackground(modifier = Modifier.fillMaxSize())

                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .windowInsetsPadding(WindowInsets.safeDrawing)
                        .imePadding(),
                ) {
                    // 1. Compact Full-Screen Header (Back/Cancel | Title | Reset)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp)
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(
                            onClick = onDismiss,
                            modifier = Modifier.testTag("edit_info_cancel_button"),
                        ) {
                            Icon(
                                painter = painterResource(VPlayerUiIcons.Back),
                                contentDescription = stringResource(R.string.ui_cancel),
                                tint = MaterialTheme.colorScheme.onBackground,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                        Text(
                            text = stringResource(R.string.edit_info_title),
                            style = MaterialTheme.typography.titleLarge.copy(
                                fontWeight = FontWeight.SemiBold,
                            ),
                            color = MaterialTheme.colorScheme.onBackground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .padding(horizontal = 4.dp)
                                .testTag("edit_info_dialog_title"),
                        )
                        TextButton(
                            onClick = {
                                onReset()
                                onDismiss()
                            },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .widthIn(min = 48.dp)
                                .testTag("edit_info_reset_button"),
                        ) {
                            Text(
                                text = stringResource(R.string.edit_info_reset),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                            )
                        }
                    }

                    DottedDivider()

                    // 2. Main compact editor content (fits A06 without scroll; scrolls if keyboard/large font)
                    val editScrollState = rememberScrollState()
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(editScrollState)
                                .padding(horizontal = 14.dp, vertical = 5.dp)
                                .testTag("edit_info_scroll_column"),
                            verticalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                        // Display name input
                        OutlinedTextField(
                            value = titleInput,
                            onValueChange = { titleInput = it },
                            label = {
                                Text(
                                    text = stringResource(R.string.edit_info_name_label),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            },
                            placeholder = {
                                Text(
                                    text = stringResource(R.string.edit_info_name_hint),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            },
                            isError = isMissingRequiredFileTitle,
                            supportingText = if (isMissingRequiredFileTitle) {
                                {
                                    Text(
                                        text = stringResource(R.string.edit_info_file_empty_name_error),
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                            } else {
                                null
                            },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(
                                textDirection = TextDirection.ContentOrRtl,
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("edit_info_title_input"),
                        )

                        // Compact live preview card (also shows original title subtly in header row)
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(
                                width = 1.dp,
                                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.7f),
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("edit_info_preview_card"),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = stringResource(R.string.edit_info_preview_label),
                                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                        color = MaterialTheme.colorScheme.primary,
                                        maxLines = 1,
                                    )
                                    Text(
                                        text = stringResource(
                                            R.string.edit_info_original_fmt,
                                            effectiveOriginalTitle,
                                        ),
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontSize = 10.sp,
                                            textDirection = TextDirection.ContentOrRtl,
                                        ),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(start = 8.dp),
                                    )
                                }
                                Text(
                                    text = previewTitle,
                                    style = MaterialTheme.typography.titleMedium.copy(
                                        fontSize = 17.sp,
                                        fontFamily = previewFontFamily,
                                        fontWeight = FontWeight.Normal,
                                        textDirection = TextDirection.ContentOrRtl,
                                        letterSpacing = 0.sp,
                                    ),
                                    color = MaterialTheme.colorScheme.onBackground,
                                    textAlign = TextAlign.Start,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("edit_info_preview_text"),
                                )
                            }
                        }

                        // 2x4 Font Preview Grid (Default + 4 Arabic + 3 Latin)
                        Text(
                            text = stringResource(R.string.edit_info_font_label),
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = FontWeight.SemiBold,
                            ),
                            color = MaterialTheme.colorScheme.onBackground,
                        )

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("edit_info_font_grid"),
                            verticalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            TrackTitleFontOption.entries.chunked(2).forEach { rowOptions ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    rowOptions.forEach { option ->
                                        FontPreviewTile(
                                            option = option,
                                            previewTitle = previewTitle,
                                            isSelected = selectedFontKey == option.key,
                                            fontFamily = option.fontFamily ?: defaultFontFamily,
                                            onClick = { selectedFontKey = option.key },
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                    if (rowOptions.size == 1) {
                                        Spacer(modifier = Modifier.weight(1f))
                                    }
                                }
                            }
                        }

                        // Compact Custom Cover & Edge Softness Card
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(
                                width = 1.dp,
                                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.65f),
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    CoverThemePreviewTile(
                                        label = stringResource(R.string.edit_info_preview_dark),
                                        backgroundColor = VPlayerColors.PreviewDarkBackground,
                                        borderColor = VPlayerColors.PreviewDarkBorder,
                                        labelColor = VPlayerColors.PreviewDarkCaption,
                                        fallbackContainerColor = VPlayerColors.DarkSurface,
                                        fallbackIconTint = VPlayerColors.DarkTextMuted,
                                        bitmap = previewBitmap,
                                        edgeSoftness = draftEdgeSoftness,
                                        testTag = "edit_info_cover_preview_dark",
                                    )
                                    CoverThemePreviewTile(
                                        label = stringResource(R.string.edit_info_preview_light),
                                        backgroundColor = VPlayerColors.PreviewLightBackground,
                                        borderColor = VPlayerColors.PreviewLightBorder,
                                        labelColor = VPlayerColors.PreviewLightCaption,
                                        fallbackContainerColor = VPlayerColors.LightSurface,
                                        fallbackIconTint = VPlayerColors.LightTextMuted,
                                        bitmap = previewBitmap,
                                        edgeSoftness = draftEdgeSoftness,
                                        testTag = "edit_info_cover_preview_light",
                                    )

                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        Text(
                                            text = stringResource(R.string.edit_info_cover_section),
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                fontWeight = FontWeight.SemiBold,
                                            ),
                                            color = MaterialTheme.colorScheme.onBackground,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            OutlinedButton(
                                                onClick = {
                                                    photoPickerLauncher.launch(
                                                        PickVisualMediaRequest(
                                                            ActivityResultContracts.PickVisualMedia.ImageOnly,
                                                        ),
                                                    )
                                                },
                                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .heightIn(min = 48.dp)
                                                    .testTag("edit_info_pick_cover_button"),
                                            ) {
                                                Icon(
                                                    painter = painterResource(VPlayerUiIcons.Image),
                                                    contentDescription = null,
                                                    modifier = Modifier.size(18.dp),
                                                )
                                                Spacer(modifier = Modifier.width(4.dp))
                                                Text(
                                                    text = stringResource(
                                                        if (hasDraftCover) {
                                                            R.string.edit_info_change_cover
                                                        } else {
                                                            R.string.edit_info_pick_cover
                                                        },
                                                    ),
                                                    style = MaterialTheme.typography.labelMedium,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                            if (hasDraftCover) {
                                                IconButton(
                                                    onClick = {
                                                        pickedCoverUri = null
                                                        coverRemoved = true
                                                        draftEdgeSoftness = 0f
                                                    },
                                                    modifier = Modifier.testTag("edit_info_remove_cover_button"),
                                                ) {
                                                    Icon(
                                                        painter = painterResource(VPlayerUiIcons.Trash),
                                                        contentDescription = stringResource(R.string.edit_info_remove_cover),
                                                        tint = MaterialTheme.colorScheme.error,
                                                        modifier = Modifier.size(20.dp),
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }

                                // Edge Softness Slider (strictly LTR)
                                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Text(
                                            text = "${stringResource(R.string.edit_info_edge_sharp)} ${(draftEdgeSoftness * 100f).roundToInt()}%",
                                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                        )
                                        Slider(
                                            value = draftEdgeSoftness,
                                            onValueChange = { draftEdgeSoftness = it.coerceIn(0f, 1f) },
                                            valueRange = 0f..1f,
                                            enabled = hasDraftCover,
                                            colors = SliderDefaults.colors(
                                                thumbColor = MaterialTheme.colorScheme.primary,
                                                activeTrackColor = MaterialTheme.colorScheme.primary,
                                            ),
                                            modifier = Modifier
                                                .weight(1f)
                                                .heightIn(min = 48.dp)
                                                .testTag("edit_info_edge_softness_slider"),
                                        )
                                        Text(
                                            text = stringResource(R.string.edit_info_edge_soft),
                                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }
                        }

                        // Separate opt-in file rename toggle (OFF by default — tags only unless enabled)
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(
                                width = 1.dp,
                                color = if (renameFile) {
                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.7f)
                                } else {
                                    MaterialTheme.colorScheme.outline.copy(alpha = 0.55f)
                                },
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clickable(role = Role.Switch) { renameFile = !renameFile }
                                .testTag("edit_info_rename_file_row"),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(1.dp),
                                ) {
                                    Text(
                                        text = stringResource(R.string.edit_info_rename_file_label),
                                        style = MaterialTheme.typography.labelMedium.copy(
                                            fontWeight = FontWeight.SemiBold,
                                        ),
                                        color = MaterialTheme.colorScheme.onBackground,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = stringResource(R.string.edit_info_rename_file_warning),
                                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.testTag("edit_info_rename_file_warning"),
                                    )
                                }
                                Switch(
                                    checked = renameFile,
                                    onCheckedChange = { renameFile = it },
                                    colors = SwitchDefaults.colors(
                                        checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                                        checkedTrackColor = MaterialTheme.colorScheme.primary,
                                    ),
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("edit_info_rename_file_switch"),
                                )
                            }
                        }

                        Text(
                            text = stringResource(R.string.edit_info_direct_file_hint),
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 2.dp, vertical = 1.dp)
                                .testTag("edit_info_direct_file_hint"),
                        )
                    }
                        VPlayerVerticalScrollbar(
                            scrollState = editScrollState,
                            modifier = Modifier.align(Alignment.CenterEnd),
                        )
                    }

                    DottedDivider()

                    // 3. Fixed bottom Save action (edits tags + cover directly by default)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                    ) {
                        Button(
                            onClick = {
                                val trimmed = titleInput.trim()
                                if (trimmed.isEmpty()) return@Button
                                val fontKey = selectedFontKey.takeIf { it.isNotBlank() }
                                val effectiveSoftness = if (hasDraftCover) draftEdgeSoftness else null
                                val optionsHandler = onSaveWithOptions
                                val saveHandler = onSaveWithCover
                                if (optionsHandler != null) {
                                    optionsHandler(
                                        trimmed,
                                        fontKey,
                                        true,
                                        renameFile,
                                        pickedCoverUri,
                                        coverRemoved,
                                        effectiveSoftness,
                                    )
                                } else if (saveHandler != null) {
                                    saveHandler(
                                        trimmed,
                                        fontKey,
                                        true,
                                        pickedCoverUri,
                                        coverRemoved,
                                        effectiveSoftness,
                                    )
                                } else {
                                    onSave(trimmed, fontKey, true)
                                }
                                onDismiss()
                            },
                            enabled = titleInput.trim().isNotEmpty(),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary,
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("edit_info_save_button"),
                        ) {
                            Text(
                                text = stringResource(R.string.edit_info_save),
                                style = MaterialTheme.typography.titleSmall.copy(
                                    fontWeight = FontWeight.SemiBold,
                                ),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FontPreviewTile(
    option: TrackTitleFontOption,
    previewTitle: String,
    isSelected: Boolean,
    fontFamily: FontFamily,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = if (isSelected) {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
        } else {
            MaterialTheme.colorScheme.surface
        },
        border = BorderStroke(
            width = if (isSelected) 1.5.dp else 1.dp,
            color = if (isSelected) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.outline.copy(alpha = 0.65f)
            },
        ),
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(MaterialTheme.shapes.small)
            .clickable(
                role = Role.RadioButton,
                onClick = onClick,
            )
            .testTag("edit_info_font_${option.name.lowercase()}"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = option.previewSample,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 10.sp,
                        fontFamily = fontFamily,
                        fontWeight = FontWeight.Normal,
                    ),
                    color = if (isSelected) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (isSelected) {
                    NothingStatusDot(
                        isActive = true,
                        contentDescription = stringResource(option.labelResId),
                        size = 6.dp,
                    )
                }
            }
            Text(
                text = previewTitle,
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontSize = 14.sp,
                    fontFamily = fontFamily,
                    fontWeight = FontWeight.Normal,
                    textDirection = TextDirection.ContentOrRtl,
                    letterSpacing = 0.sp,
                ),
                color = if (isSelected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onBackground
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("edit_info_font_sample_${option.name.lowercase()}"),
            )
        }
    }
}

@Composable
private fun CoverThemePreviewTile(
    label: String,
    backgroundColor: Color,
    borderColor: Color,
    labelColor: Color,
    fallbackContainerColor: Color,
    fallbackIconTint: Color,
    bitmap: ImageBitmap?,
    edgeSoftness: Float,
    testTag: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = backgroundColor,
        border = BorderStroke(1.dp, borderColor),
        modifier = modifier.testTag(testTag),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .softEdgeMask(if (bitmap != null) edgeSoftness else 0f),
                contentAlignment = Alignment.Center,
            ) {
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap,
                        contentDescription = stringResource(R.string.edit_info_cover_cd),
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(MaterialTheme.shapes.extraSmall)
                            .background(fallbackContainerColor),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painter = painterResource(VPlayerUiIcons.Disc),
                            contentDescription = null,
                            tint = fallbackIconTint,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
                color = labelColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
