package com.vplayer.core.designsystem.components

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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Album
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import com.vplayer.core.designsystem.theme.VPlayerArabicFontFamily
import com.vplayer.core.designsystem.theme.VPlayerColors
import com.vplayer.core.designsystem.theme.resolveTrackTitleFontFamily
import kotlin.math.roundToInt

/**
 * Shared "Edit Info" dialog used by both Now Playing and Library long-press actions.
 * - Edits the displayed title stored in `track_overrides` (or optionally writes to the audio file).
 * - Includes a live font picker (Space Grotesk, IBM Plex Sans Arabic, Cairo, Tajawal) with live preview.
 * - Supports per-track custom cover selection via Android Photo Picker (zero storage permissions),
 *   a Remove Cover action, and an LTR Edge Softness slider with live Dark & Light theme previews.
 * - Provides a one-tap "Reset to original" action.
 */
@Composable
fun EditTrackInfoDialog(
    currentDisplayTitle: String,
    originalTitle: String,
    currentFontKey: String?,
    currentCoverPath: String? = null,
    currentEdgeSoftness: Float? = null,
    onSave: (customTitle: String?, fontKey: String?, applyToFile: Boolean) -> Unit = { _, _, _ -> },
    onSaveWithCover: ((
        customTitle: String?,
        fontKey: String?,
        applyToFile: Boolean,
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
    var applyToFile by remember(currentDisplayTitle, originalTitle, currentFontKey) {
        mutableStateOf(false)
    }
    var pickedCoverUri by remember(currentCoverPath) { mutableStateOf<String?>(null) }
    var coverRemoved by remember(currentCoverPath) { mutableStateOf(false) }
    var draftEdgeSoftness by remember(currentCoverPath, currentEdgeSoftness) {
        mutableFloatStateOf((currentEdgeSoftness ?: 0f).coerceIn(0f, 1f))
    }

    val persistedCoverPath = currentCoverPath?.trim()?.takeIf { it.isNotEmpty() }
    val hasDraftCover = !coverRemoved && (pickedCoverUri != null || persistedCoverPath != null)

    var previewBitmap by remember { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(pickedCoverUri, persistedCoverPath, coverRemoved) {
        previewBitmap = if (!hasDraftCover) {
            null
        } else {
            decodeCoverPreviewBitmap(
                context = context,
                coverUri = pickedCoverUri,
                coverPath = persistedCoverPath,
                maxEdgePx = 512,
            )
        }
    }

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
    val defaultFontFamily = MaterialTheme.typography.titleMedium.fontFamily ?: VPlayerArabicFontFamily
    val previewFontFamily = resolveTrackTitleFontFamily(selectedFontKey, defaultFontFamily)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 520.dp)
                .padding(horizontal = 20.dp, vertical = 24.dp),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            tonalElevation = 0.dp,
            shadowElevation = 8.dp,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = stringResource(R.string.edit_info_title),
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.testTag("edit_info_dialog_title"),
                )

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    val isMissingRequiredFileTitle = applyToFile && titleInput.trim().isEmpty()
                    OutlinedTextField(
                        value = titleInput,
                        onValueChange = { titleInput = it },
                        label = {
                            Text(
                                text = stringResource(R.string.edit_info_name_label),
                                style = MaterialTheme.typography.bodyMedium,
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
                        textStyle = MaterialTheme.typography.bodyLarge.copy(
                            textDirection = TextDirection.ContentOrRtl,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("edit_info_title_input"),
                    )

                    Text(
                        text = stringResource(R.string.edit_info_original_fmt, effectiveOriginalTitle),
                        style = MaterialTheme.typography.bodySmall.copy(
                            textDirection = TextDirection.ContentOrRtl,
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )

                    // Live title preview card
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.background,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.7f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("edit_info_preview_card"),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.edit_info_preview_label),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = previewTitle,
                                style = MaterialTheme.typography.titleLarge.copy(
                                    fontFamily = previewFontFamily,
                                    fontWeight = FontWeight.SemiBold,
                                    textDirection = TextDirection.ContentOrRtl,
                                    letterSpacing = 0.sp,
                                ),
                                color = MaterialTheme.colorScheme.onBackground,
                                textAlign = TextAlign.Start,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("edit_info_preview_text"),
                            )
                        }
                    }

                    // Custom Cover & Edge Softness section
                    Text(
                        text = stringResource(R.string.edit_info_cover_section),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onBackground,
                    )

                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.background.copy(alpha = 0.6f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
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
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("edit_info_pick_cover_button"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Image,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(modifier = Modifier.size(6.dp))
                                    Text(
                                        text = stringResource(
                                            if (hasDraftCover) {
                                                R.string.edit_info_change_cover
                                            } else {
                                                R.string.edit_info_pick_cover
                                            },
                                        ),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }

                                if (hasDraftCover) {
                                    OutlinedButton(
                                        onClick = {
                                            pickedCoverUri = null
                                            coverRemoved = true
                                            draftEdgeSoftness = 0f
                                        },
                                        colors = ButtonDefaults.outlinedButtonColors(
                                            contentColor = MaterialTheme.colorScheme.error,
                                        ),
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("edit_info_remove_cover_button"),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.DeleteOutline,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Spacer(modifier = Modifier.size(4.dp))
                                        Text(
                                            text = stringResource(R.string.edit_info_remove_cover),
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }

                            if (!hasDraftCover) {
                                Text(
                                    text = stringResource(R.string.edit_info_cover_empty),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }

                            // Dual Dark & Light Live Previews
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                CoverThemePreviewTile(
                                    label = stringResource(R.string.edit_info_preview_dark),
                                    backgroundColor = VPlayerColors.DarkBackground,
                                    borderColor = VPlayerColors.DarkOutline,
                                    labelColor = VPlayerColors.DarkTextSecondary,
                                    fallbackContainerColor = VPlayerColors.DarkSurface,
                                    fallbackIconTint = VPlayerColors.DarkTextMuted,
                                    bitmap = previewBitmap,
                                    edgeSoftness = draftEdgeSoftness,
                                    testTag = "edit_info_cover_preview_dark",
                                    modifier = Modifier.weight(1f),
                                )
                                CoverThemePreviewTile(
                                    label = stringResource(R.string.edit_info_preview_light),
                                    backgroundColor = VPlayerColors.LightBackground,
                                    borderColor = VPlayerColors.LightOutline,
                                    labelColor = VPlayerColors.LightTextSecondary,
                                    fallbackContainerColor = VPlayerColors.LightSurface,
                                    fallbackIconTint = VPlayerColors.LightTextMuted,
                                    bitmap = previewBitmap,
                                    edgeSoftness = draftEdgeSoftness,
                                    testTag = "edit_info_cover_preview_light",
                                    modifier = Modifier.weight(1f),
                                )
                            }

                            // Edge Softness Slider (forced LTR per progress/slider rule)
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = stringResource(
                                        R.string.edit_info_edge_softness_label,
                                        (draftEdgeSoftness * 100f).roundToInt(),
                                    ),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onBackground,
                                )
                                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Text(
                                            text = stringResource(R.string.edit_info_edge_sharp),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                                                .testTag("edit_info_edge_softness_slider"),
                                        )
                                        Text(
                                            text = stringResource(R.string.edit_info_edge_soft),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Text(
                        text = stringResource(R.string.edit_info_font_label),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onBackground,
                    )

                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        TrackTitleFontOption.entries.forEach { option ->
                            val isSelected = selectedFontKey == option.key
                            val optionFont = option.fontFamily ?: defaultFontFamily
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = if (isSelected) {
                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                                } else {
                                    MaterialTheme.colorScheme.background.copy(alpha = 0.6f)
                                },
                                border = BorderStroke(
                                    width = 1.dp,
                                    color = if (isSelected) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.outline.copy(alpha = 0.6f)
                                    },
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable(
                                        role = Role.RadioButton,
                                        onClick = { selectedFontKey = option.key },
                                    )
                                    .testTag("edit_info_font_${option.name.lowercase()}"),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = stringResource(option.labelResId),
                                        style = MaterialTheme.typography.bodyMedium.copy(
                                            fontFamily = optionFont,
                                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                        ),
                                        color = if (isSelected) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onBackground
                                        },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        text = option.previewSample,
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            fontFamily = optionFont,
                                        ),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        modifier = Modifier.padding(start = 8.dp),
                                    )
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(2.dp))
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (applyToFile) {
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                        } else {
                            MaterialTheme.colorScheme.background.copy(alpha = 0.6f)
                        },
                        border = BorderStroke(
                            width = 1.dp,
                            color = if (applyToFile) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.outline.copy(alpha = 0.6f)
                            },
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(
                                role = Role.Switch,
                                onClick = { applyToFile = !applyToFile },
                            )
                            .testTag("edit_info_apply_to_file_row"),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.edit_info_apply_to_file_title),
                                    style = MaterialTheme.typography.bodyMedium.copy(
                                        fontWeight = FontWeight.Medium,
                                    ),
                                    color = MaterialTheme.colorScheme.onBackground,
                                )
                                Text(
                                    text = stringResource(R.string.edit_info_apply_to_file_subtitle),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(
                                checked = applyToFile,
                                onCheckedChange = { applyToFile = it },
                                modifier = Modifier.testTag("edit_info_apply_to_file_switch"),
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(2.dp))
                    TextButton(
                        onClick = {
                            onReset()
                            onDismiss()
                        },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("edit_info_reset_button"),
                    ) {
                        Text(
                            text = stringResource(R.string.edit_info_reset),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .widthIn(min = 48.dp)
                            .testTag("edit_info_cancel_button"),
                    ) {
                        Text(
                            text = stringResource(R.string.ui_cancel),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Button(
                        onClick = {
                            val trimmed = titleInput.trim()
                            val fontKey = selectedFontKey.takeIf { it.isNotBlank() }
                            val effectiveSoftness = if (hasDraftCover) draftEdgeSoftness else null
                            val saveHandler = onSaveWithCover
                            if (applyToFile) {
                                if (trimmed.isNotEmpty()) {
                                    if (saveHandler != null) {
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
                                }
                            } else {
                                val customTitle = trimmed.takeIf {
                                    it.isNotEmpty() && it != effectiveOriginalTitle
                                }
                                if (saveHandler != null) {
                                    saveHandler(
                                        customTitle,
                                        fontKey,
                                        false,
                                        pickedCoverUri,
                                        coverRemoved,
                                        effectiveSoftness,
                                    )
                                } else {
                                    onSave(customTitle, fontKey, false)
                                }
                                onDismiss()
                            }
                        },
                        enabled = !applyToFile || titleInput.trim().isNotEmpty(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                        ),
                        modifier = Modifier
                            .padding(start = 8.dp)
                            .heightIn(min = 48.dp)
                            .testTag("edit_info_save_button"),
                    ) {
                        Text(text = stringResource(R.string.edit_info_save))
                    }
                }
            }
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
        shape = RoundedCornerShape(10.dp),
        color = backgroundColor,
        border = BorderStroke(1.dp, borderColor),
        modifier = modifier.testTag(testTag),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = labelColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Box(
                modifier = Modifier
                    .size(84.dp)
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
                            .clip(RoundedCornerShape(8.dp))
                            .background(fallbackContainerColor),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Album,
                            contentDescription = null,
                            tint = fallbackIconTint,
                            modifier = Modifier.size(32.dp),
                        )
                    }
                }
            }
        }
    }
}
