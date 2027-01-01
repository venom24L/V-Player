package com.vplayer.feature.library

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.snap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vplayer.core.designsystem.R as DsR
import com.vplayer.core.designsystem.components.ThemeOrnamentGlyph
import com.vplayer.core.designsystem.components.VPlayerFastScroller
import com.vplayer.core.designsystem.components.VPlayerUiIcons
import com.vplayer.core.designsystem.components.VPlayerVerticalScrollbar
import com.vplayer.core.designsystem.components.buildNormalizedHeartPath
import com.vplayer.core.designsystem.components.drawThemeOrnament
import com.vplayer.core.designsystem.components.formatPlayTimeMs
import com.vplayer.core.designsystem.theme.LocalAnimationsEnabled
import com.vplayer.core.designsystem.theme.VPlayerOrnamentStyle
import com.vplayer.core.designsystem.theme.VPlayerTheme
import com.vplayer.core.designsystem.theme.VPlayerThemeExtras
import com.vplayer.core.player.engine.AppPreferences
import com.vplayer.core.player.engine.DailyPlayTimeEntry
import com.vplayer.core.player.engine.PlayTimeDailyHistory
import com.vplayer.core.player.engine.PlayTimeSummarySnapshot
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Filter ranges displayed in the horizontal chip bar and Calendar dialog.
 * Currently, [TOTAL] reads the existing cumulative counters in [AppPreferences].
 * Sub-period filters safely display zero until per-day history storage is added.
 */
enum class PlayTimeFilter(
    val chipLabelRes: Int,
    val cardLabelRes: Int,
    val testTag: String,
) {
    TOTAL(
        chipLabelRes = DsR.string.playtime_filter_total,
        cardLabelRes = DsR.string.playtime_card_total_label,
        testTag = "playtime_chip_total",
    ),
    THIS_MONTH(
        chipLabelRes = DsR.string.playtime_filter_month,
        cardLabelRes = DsR.string.playtime_card_month_label,
        testTag = "playtime_chip_month",
    ),
    THIS_WEEK(
        chipLabelRes = DsR.string.playtime_filter_week,
        cardLabelRes = DsR.string.playtime_card_week_label,
        testTag = "playtime_chip_week",
    ),
    TODAY(
        chipLabelRes = DsR.string.playtime_filter_today,
        cardLabelRes = DsR.string.playtime_card_today_label,
        testTag = "playtime_chip_today",
    ),
    YESTERDAY(
        chipLabelRes = DsR.string.playtime_filter_yesterday,
        cardLabelRes = DsR.string.playtime_card_yesterday_label,
        testTag = "playtime_chip_yesterday",
    ),
}

private data class PlayTimePeriodValues(
    val musicMs: Long,
    val videoMs: Long,
    val hasBackingData: Boolean,
) {
    val safeMusicMs: Long get() = musicMs.coerceAtLeast(0L)
    val safeVideoMs: Long get() = videoMs.coerceAtLeast(0L)
    val totalMs: Long get() = safeMusicMs + safeVideoMs
}

private data class PlayTimeDaySpec(
    val shortLabelRes: Int,
    val fullLabelRes: Int,
)

private val WEEK_DAYS: List<PlayTimeDaySpec> = listOf(
    PlayTimeDaySpec(DsR.string.playtime_day_short_su, DsR.string.playtime_day_full_su),
    PlayTimeDaySpec(DsR.string.playtime_day_short_mo, DsR.string.playtime_day_full_mo),
    PlayTimeDaySpec(DsR.string.playtime_day_short_tu, DsR.string.playtime_day_full_tu),
    PlayTimeDaySpec(DsR.string.playtime_day_short_we, DsR.string.playtime_day_full_we),
    PlayTimeDaySpec(DsR.string.playtime_day_short_th, DsR.string.playtime_day_full_th),
    PlayTimeDaySpec(DsR.string.playtime_day_short_fr, DsR.string.playtime_day_full_fr),
    PlayTimeDaySpec(DsR.string.playtime_day_short_sa, DsR.string.playtime_day_full_sa),
)

/**
 * Top bar exclusively for the Play Time screen:
 * auto-mirrored back button, truly centered title (Doto for Latin / IBM Plex Sans Arabic for Arabic),
 * and functional Calendar & Info action buttons.
 */
@Composable
internal fun PlayTimeHeader(
    onBack: () -> Unit,
    onOpenCalendar: () -> Unit,
    onOpenInfo: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isArabicLocale = isCurrentLocaleArabic()
    val titleText = stringResource(DsR.string.playtime_header_title)
    val titleStyle = if (isArabicLocale) {
        TextStyle(
            fontFamily = VPlayerThemeExtras.fonts.body,
            fontWeight = FontWeight.SemiBold,
            fontSize = 21.sp,
            lineHeight = 28.sp,
            textDirection = TextDirection.Rtl,
        )
    } else {
        TextStyle(
            fontFamily = VPlayerThemeExtras.fonts.display,
            fontWeight = FontWeight.Bold,
            fontSize = 21.sp,
            lineHeight = 26.sp,
            letterSpacing = 0.8.sp,
            textDirection = TextDirection.Ltr,
        )
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(horizontal = 4.dp, vertical = 4.dp),
    ) {
        // Back button (start)
        IconButton(
            onClick = onBack,
            modifier = Modifier
                .align(Alignment.CenterStart)
                .testTag("settings_back_button"),
        ) {
            Icon(
                painter = painterResource(VPlayerUiIcons.Back),
                contentDescription = stringResource(DsR.string.settings_cd_back_to_hub),
                tint = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.size(22.dp),
            )
        }

        // Centered title
        Text(
            text = titleText,
            style = titleStyle,
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = 96.dp),
        )

        // Calendar & Info buttons (end)
        Row(
            modifier = Modifier.align(Alignment.CenterEnd),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = onOpenCalendar,
                modifier = Modifier.testTag("playtime_calendar_button"),
            ) {
                Icon(
                    painter = painterResource(VPlayerUiIcons.Calendar),
                    contentDescription = stringResource(DsR.string.playtime_cd_calendar),
                    tint = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.88f),
                    modifier = Modifier.size(22.dp),
                )
            }
            IconButton(
                onClick = onOpenInfo,
                modifier = Modifier.testTag("playtime_info_button"),
            ) {
                Icon(
                    painter = painterResource(VPlayerUiIcons.Info),
                    contentDescription = stringResource(DsR.string.playtime_cd_info),
                    tint = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.88f),
                    modifier = Modifier.size(22.dp),
                )
            }
        }
    }
}

/**
 * Restyled Nothing OS Play Time screen matching the reference design:
 * - Scrollable filter chips (Total, This Month, This Week, Today, Yesterday)
 * - 24dp Total card with clock icon, large Doto dot-matrix duration, active-playback caption,
 *   3-row Canvas dotted split bar (Music white / Video red), and Music & Video breakdown rows
 * - 24dp Activity & Insights card with 7 proportional rounded pill bars (Su..Sa),
 *   Daily Average & Peak Day inset cards, and View History Details button
 *
 * Uses a single [PlayTimeSummarySnapshot] built from one timestamp and timezone so every filter,
 * bar, average, peak day, calendar highlight, and history row stays consistent even across
 * midnight or when daily rows older than 400 calendar days are pruned. Lifetime cumulative totals
 * always read directly from [AppPreferences.musicPlayTimeMs] and [AppPreferences.videoPlayTimeMs].
 */
@Composable
internal fun SettingsPlayTimePage(
    appPreferences: AppPreferences,
    selectedFilter: PlayTimeFilter,
    onSelectFilter: (PlayTimeFilter) -> Unit,
    showCalendarDialog: Boolean,
    onDismissCalendarDialog: () -> Unit,
    showInfoDialog: Boolean,
    onDismissInfoDialog: () -> Unit,
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
) {
    var showHistoryDialog by rememberSaveable { mutableStateOf(false) }
    var snapshotNowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                snapshotNowMs = System.currentTimeMillis()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val dailyEntries = appPreferences.dailyPlayTime
    val summary = remember(dailyEntries, snapshotNowMs) {
        PlayTimeDailyHistory.snapshot(entries = dailyEntries, nowMs = snapshotNowMs)
    }

    val periodValues = remember(
        selectedFilter,
        appPreferences.musicPlayTimeMs,
        appPreferences.videoPlayTimeMs,
        summary,
    ) {
        when (selectedFilter) {
            PlayTimeFilter.TOTAL -> PlayTimePeriodValues(
                musicMs = appPreferences.musicPlayTimeMs.coerceAtLeast(0L),
                videoMs = appPreferences.videoPlayTimeMs.coerceAtLeast(0L),
                hasBackingData = true,
            )

            PlayTimeFilter.THIS_MONTH -> PlayTimePeriodValues(
                musicMs = summary.monthMusicMs,
                videoMs = summary.monthVideoMs,
                hasBackingData = true,
            )

            PlayTimeFilter.THIS_WEEK -> PlayTimePeriodValues(
                musicMs = summary.weekMusicMs,
                videoMs = summary.weekVideoMs,
                hasBackingData = true,
            )

            PlayTimeFilter.TODAY -> PlayTimePeriodValues(
                musicMs = summary.todayEntry?.musicMs ?: 0L,
                videoMs = summary.todayEntry?.videoMs ?: 0L,
                hasBackingData = true,
            )

            PlayTimeFilter.YESTERDAY -> PlayTimePeriodValues(
                musicMs = summary.yesterdayEntry?.musicMs ?: 0L,
                videoMs = summary.yesterdayEntry?.videoMs ?: 0L,
                hasBackingData = true,
            )
        }
    }

    val cardColor = rememberPlayTimeCardColor()
    val cardBorderColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.34f)
    val dividerColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.24f)
    val navBottomPadding = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .testTag("settings_subpage_playtime"),
            contentPadding = PaddingValues(top = 6.dp, bottom = navBottomPadding + 36.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
        item(key = "filter_chips") {
            PlayTimeFilterChipsRow(
                selectedFilter = selectedFilter,
                onSelectFilter = onSelectFilter,
            )
        }

        item(key = "summary_card") {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                contentAlignment = Alignment.Center,
            ) {
                PlayTimeSummaryCard(
                    label = stringResource(selectedFilter.cardLabelRes),
                    values = periodValues,
                    cardColor = cardColor,
                    borderColor = cardBorderColor,
                    dividerColor = dividerColor,
                    modifier = Modifier.widthIn(max = 600.dp),
                )
            }
        }

        item(key = "activity_card") {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                contentAlignment = Alignment.Center,
            ) {
                PlayTimeActivityCard(
                    weeklyPlayTimeMs = summary.weeklyTotalsMs,
                    elapsedDaysInWeek = summary.elapsedDaysInWeek,
                    hasDailyData = summary.hasWeeklyData,
                    cardColor = cardColor,
                    borderColor = cardBorderColor,
                    onOpenHistoryDetails = { showHistoryDialog = true },
                    modifier = Modifier.widthIn(max = 600.dp),
                )
            }
        }
    }
        VPlayerFastScroller(
            listState = listState,
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .padding(bottom = navBottomPadding),
        )
    }

    if (showCalendarDialog) {
        PlayTimeCalendarDialog(
            selectedFilter = selectedFilter,
            summary = summary,
            dailyPlayTime = dailyEntries,
            onSelectFilter = { filter ->
                onSelectFilter(filter)
            },
            onDismiss = onDismissCalendarDialog,
        )
    }

    if (showInfoDialog) {
        PlayTimeInfoDialog(onDismiss = onDismissInfoDialog)
    }

    if (showHistoryDialog) {
        PlayTimeHistoryDialog(
            musicTotalMs = appPreferences.musicPlayTimeMs.coerceAtLeast(0L),
            videoTotalMs = appPreferences.videoPlayTimeMs.coerceAtLeast(0L),
            summary = summary,
            onDismiss = { showHistoryDialog = false },
        )
    }
}

@Composable
private fun PlayTimeFilterChipsRow(
    selectedFilter: PlayTimeFilter,
    onSelectFilter: (PlayTimeFilter) -> Unit,
) {
    val isLight = MaterialTheme.colorScheme.background.luminance() > 0.5f
    val onSurface = MaterialTheme.colorScheme.onSurface
    val cardColor = rememberPlayTimeCardColor()
    val borderBase = MaterialTheme.colorScheme.outline

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .testTag("playtime_filter_chips"),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PlayTimeFilter.entries.forEach { filter ->
            val isSelected = filter == selectedFilter
            val chipBackground = if (isSelected) {
                if (isLight) {
                    onSurface.copy(alpha = 0.14f)
                } else {
                    lerp(cardColor, onSurface, 0.18f)
                }
            } else {
                lerp(MaterialTheme.colorScheme.background, cardColor, 0.72f)
            }
            val chipBorder = if (isSelected) {
                onSurface.copy(alpha = 0.24f)
            } else {
                borderBase.copy(alpha = 0.36f)
            }
            val chipTextColor = if (isSelected) {
                onSurface
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            }

            Box(
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .clip(RoundedCornerShape(50))
                    .clickable(role = Role.Tab) { onSelectFilter(filter) }
                    .semantics {
                        role = Role.Tab
                        selected = isSelected
                    }
                    .testTag(filter.testTag),
                contentAlignment = Alignment.Center,
            ) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = chipBackground,
                    border = BorderStroke(1.dp, chipBorder),
                    tonalElevation = 0.dp,
                    shadowElevation = 0.dp,
                ) {
                    Text(
                        text = stringResource(filter.chipLabelRes),
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontFamily = VPlayerThemeExtras.fonts.body,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                            fontSize = 13.5.sp,
                        ),
                        color = chipTextColor,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 9.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun PlayTimeSummaryCard(
    label: String,
    values: PlayTimePeriodValues,
    cardColor: Color,
    borderColor: Color,
    dividerColor: Color,
    modifier: Modifier = Modifier,
) {
    val totalMs = values.totalMs
    val musicMs = values.safeMusicMs
    val videoMs = values.safeVideoMs

    val musicPercent = if (totalMs > 0L) (musicMs.toDouble() / totalMs.toDouble()) * 100.0 else 0.0
    val videoPercent = if (totalMs > 0L) (videoMs.toDouble() / totalMs.toDouble()) * 100.0 else 0.0

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("settings_playtime_total"),
        shape = MaterialTheme.shapes.large,
        color = cardColor,
        border = BorderStroke(1.dp, borderColor),
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Upper section: clock + label, large dot-matrix duration, active caption
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        painter = painterResource(VPlayerUiIcons.Clock),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(19.dp),
                    )
                    Text(
                        text = label,
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontFamily = VPlayerThemeExtras.fonts.body,
                            fontWeight = FontWeight.Medium,
                            fontSize = 15.5.sp,
                        ),
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.92f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }

                // Large dot-matrix duration — strictly LTR even in Arabic RTL mode
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                        val formattedTotal = remember(totalMs) { formatPlayTimeHero(totalMs) }
                        val dynamicFontSize = when {
                            maxWidth < 250.dp && formattedTotal.length > 11 -> 22.sp
                            formattedTotal.length > 12 -> 25.sp
                            formattedTotal.length > 10 -> 28.sp
                            else -> 32.sp
                        }
                        Text(
                            text = formattedTotal,
                            style = TextStyle(
                                fontFamily = VPlayerThemeExtras.fonts.display,
                                fontWeight = FontWeight.Bold,
                                fontSize = dynamicFontSize,
                                lineHeight = dynamicFontSize * 1.18f,
                                letterSpacing = 0.6.sp,
                                fontFeatureSettings = "tnum",
                                textDirection = TextDirection.Ltr,
                            ),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 2.dp, bottom = 2.dp),
                        )
                    }
                }

                Text(
                    text = stringResource(DsR.string.playtime_active_caption),
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontFamily = VPlayerThemeExtras.fonts.body,
                        fontSize = 12.5.sp,
                        lineHeight = 18.sp,
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.82f),
                )

                if (!values.hasBackingData) {
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.05f),
                        border = BorderStroke(1.dp, dividerColor),
                    ) {
                        Text(
                            text = stringResource(DsR.string.playtime_period_unavailable_note),
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = VPlayerThemeExtras.fonts.body,
                                fontSize = 11.5.sp,
                                lineHeight = 16.sp,
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                        )
                    }
                }
            }

            HorizontalDivider(thickness = 1.dp, color = dividerColor)

            // Lower section: 3-row Canvas dotted split bar + Music & Video breakdown rows
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 20.dp),
            ) {
                PlayTimeDottedSplitBar(
                    musicMs = musicMs,
                    videoMs = videoMs,
                    musicColor = MaterialTheme.colorScheme.onSurface,
                    videoColor = VPlayerThemeExtras.colors.accentRed,
                    emptyColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(20.dp),
                )

                Spacer(modifier = Modifier.height(18.dp))

                PlayTimeBreakdownRow(
                    iconRes = VPlayerUiIcons.MusicNote,
                    label = stringResource(DsR.string.settings_playtime_music),
                    percentage = musicPercent,
                    durationMs = musicMs,
                    testTag = "settings_playtime_music",
                )

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 14.dp),
                    thickness = 1.dp,
                    color = dividerColor.copy(alpha = 0.75f),
                )

                PlayTimeBreakdownRow(
                    iconRes = VPlayerUiIcons.VideoLibrary,
                    label = stringResource(DsR.string.settings_playtime_video),
                    percentage = videoPercent,
                    durationMs = videoMs,
                    testTag = "settings_playtime_video",
                )
            }
        }
    }
}

/**
 * 3-row dot-matrix split bar drawn with Canvas.
 * Music dots render in [musicColor] (white on dark themes) and Video dots in [videoColor] (red accent).
 * Handles zero total safely without division by zero, and preserves at least 1 column for each
 * non-zero category so tiny shares remain visible.
 */
@Composable
private fun PlayTimeDottedSplitBar(
    musicMs: Long,
    videoMs: Long,
    musicColor: Color,
    videoColor: Color,
    emptyColor: Color,
    modifier: Modifier = Modifier,
) {
    val safeMusic = musicMs.coerceAtLeast(0L)
    val safeVideo = videoMs.coerceAtLeast(0L)
    val total = safeMusic + safeVideo
    val ornamentStyle = VPlayerThemeExtras.ornamentStyle
    val isHearts = ornamentStyle == VPlayerOrnamentStyle.HEARTS

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Spacer(
            modifier = modifier
                .drawWithCache {
                    onDrawBehind {
                        if (isHearts) {
                            val barHeight = (size.height * 0.42f).coerceIn(6.dp.toPx(), 12.dp.toPx())
                            val topY = (size.height - barHeight) / 2f
                            val radius = androidx.compose.ui.geometry.CornerRadius(barHeight / 2f, barHeight / 2f)
                            if (total <= 0L) {
                                drawRoundRect(
                                    color = emptyColor,
                                    topLeft = Offset(0f, topY),
                                    size = androidx.compose.ui.geometry.Size(size.width, barHeight),
                                    cornerRadius = radius,
                                )
                            } else {
                                val gap = if (safeMusic > 0L && safeVideo > 0L) 4.dp.toPx() else 0f
                                val musicFraction = (safeMusic.toDouble() / total.toDouble()).toFloat().coerceIn(0f, 1f)
                                val musicWidth = when {
                                    safeMusic <= 0L -> 0f
                                    safeVideo <= 0L -> size.width
                                    else -> ((size.width - gap) * musicFraction).coerceIn(barHeight, (size.width - gap - barHeight).coerceAtLeast(barHeight))
                                }
                                if (musicWidth > 0f) {
                                    drawRoundRect(
                                        color = musicColor,
                                        topLeft = Offset(0f, topY),
                                        size = androidx.compose.ui.geometry.Size(musicWidth, barHeight),
                                        cornerRadius = radius,
                                    )
                                }
                                val videoStart = if (musicWidth > 0f) musicWidth + gap else 0f
                                val videoWidth = (size.width - videoStart).coerceAtLeast(0f)
                                if (safeVideo > 0L && videoWidth > 0f) {
                                    drawRoundRect(
                                        color = videoColor,
                                        topLeft = Offset(videoStart, topY),
                                        size = androidx.compose.ui.geometry.Size(videoWidth, barHeight),
                                        cornerRadius = radius,
                                    )
                                }
                            }
                        } else {
                            val rows = 3
                            val dotRadius = (size.height / (rows * 2.65f)).coerceIn(1.5f, 4.5f)
                            val verticalStep = if (rows > 1) {
                                (size.height - dotRadius * 2f) / (rows - 1)
                            } else {
                                0f
                            }
                            val horizontalStep = dotRadius * 2.6f
                            val columns = max(1, floor((size.width - dotRadius * 2f) / horizontalStep).toInt() + 1)
                            val contentWidth = dotRadius * 2f + (columns - 1) * horizontalStep
                            val startX = ((size.width - contentWidth) / 2f).coerceAtLeast(0f) + dotRadius

                            val musicColumns = when {
                                total <= 0L -> 0
                                safeMusic <= 0L -> 0
                                safeVideo <= 0L -> columns
                                else -> {
                                    val raw = ((safeMusic.toDouble() / total.toDouble()) * columns).roundToInt()
                                    raw.coerceIn(1, max(1, columns - 1))
                                }
                            }

                            for (col in 0 until columns) {
                                val color = when {
                                    total <= 0L -> emptyColor
                                    col < musicColumns -> musicColor
                                    else -> videoColor
                                }
                                val x = startX + col * horizontalStep
                                for (row in 0 until rows) {
                                    val y = dotRadius + row * verticalStep
                                    drawCircle(
                                        color = color,
                                        radius = dotRadius,
                                        center = Offset(x, y),
                                    )
                                }
                            }
                        }
                    }
                }
                .testTag("playtime_dotted_split_bar"),
        )
    }
}

@Composable
private fun PlayTimeBreakdownRow(
    iconRes: Int,
    label: String,
    percentage: Double,
    durationMs: Long,
    testTag: String,
) {
    val badgeBg = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.09f)
    val safePercent = if (percentage.isFinite()) percentage.coerceIn(0.0, 100.0) else 0.0

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(CircleShape)
                .background(badgeBg),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(20.dp),
            )
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontFamily = VPlayerThemeExtras.fonts.body,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.5.sp,
                ),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = String.format(Locale.US, "%.1f%%", safePercent),
                style = TextStyle(
                    fontFamily = VPlayerThemeExtras.fonts.mono,
                    fontWeight = FontWeight.Normal,
                    fontSize = 12.sp,
                    letterSpacing = 0.3.sp,
                    fontFeatureSettings = "tnum",
                    textDirection = TextDirection.Ltr,
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }

        Text(
            text = formatPlayTimeMs(durationMs),
            style = TextStyle(
                fontFamily = VPlayerThemeExtras.fonts.display,
                fontWeight = FontWeight.Bold,
                fontSize = 18.sp,
                letterSpacing = 0.8.sp,
                fontFeatureSettings = "tnum",
                textDirection = TextDirection.Ltr,
            ),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
        )
    }
}

@Composable
private fun PlayTimeActivityCard(
    weeklyPlayTimeMs: List<Long>,
    elapsedDaysInWeek: Int = 7,
    hasDailyData: Boolean,
    cardColor: Color,
    borderColor: Color,
    onOpenHistoryDetails: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val animationsEnabled = LocalAnimationsEnabled.current
    val maxDayMs = remember(weeklyPlayTimeMs) { weeklyPlayTimeMs.maxOrNull()?.coerceAtLeast(0L) ?: 0L }
    val divisor = elapsedDaysInWeek.coerceIn(1, weeklyPlayTimeMs.size.coerceAtLeast(1))
    val averageMs = remember(weeklyPlayTimeMs, hasDailyData, divisor) {
        if (!hasDailyData || weeklyPlayTimeMs.isEmpty()) 0L else weeklyPlayTimeMs.sum() / divisor
    }
    val peakEntry = remember(weeklyPlayTimeMs, hasDailyData) {
        if (!hasDailyData) {
            null
        } else {
            val bestIdx = weeklyPlayTimeMs.indices.maxByOrNull { weeklyPlayTimeMs[it] } ?: 0
            val bestMs = weeklyPlayTimeMs.getOrElse(bestIdx) { 0L }
            if (bestMs > 0L) bestIdx to bestMs else null
        }
    }

    val noDailyDataText = stringResource(DsR.string.playtime_no_daily_data)
    val peakDayLabel = if (peakEntry != null) {
        val dayName = stringResource(WEEK_DAYS[peakEntry.first].fullLabelRes)
        stringResource(
            DsR.string.playtime_peak_day_value_fmt,
            dayName,
            formatShortHourMinute(peakEntry.second),
        )
    } else {
        noDailyDataText
    }
    val isPeakDayEmpty = peakEntry == null

    val dailyAverageLabel = if (hasDailyData) {
        formatShortHourMinute(averageMs)
    } else {
        noDailyDataText
    }
    val isDailyAverageEmpty = !hasDailyData

    val insetShape = MaterialTheme.shapes.medium
    val insetBorder = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.28f))
    val insetBg = lerp(cardColor, MaterialTheme.colorScheme.onSurface, 0.025f)

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("playtime_activity_card"),
        shape = MaterialTheme.shapes.large,
        color = cardColor,
        border = BorderStroke(1.dp, borderColor),
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 20.dp),
        ) {
            Text(
                text = stringResource(DsR.string.playtime_insights_title),
                style = MaterialTheme.typography.titleMedium.copy(
                    fontFamily = VPlayerThemeExtras.fonts.body,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 18.sp,
                ),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            Spacer(modifier = Modifier.height(22.dp))

            // 7 weekly bars (Su Mo Tu We Th Fr Sa) or intentional dot-matrix rhythm placeholder when empty
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(104.dp)
                    .padding(horizontal = 6.dp)
                    .testTag("playtime_weekly_bars"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom,
            ) {
                WEEK_DAYS.forEachIndexed { index, daySpec ->
                    val dayMs = weeklyPlayTimeMs.getOrElse(index) { 0L }.coerceAtLeast(0L)
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Bottom,
                        modifier = Modifier.widthIn(min = 28.dp),
                    ) {
                        if (!hasDailyData || maxDayMs <= 0L) {
                            EmptyDotMatrixBarColumn(
                                activeDots = EMPTY_DOT_RHYTHM.getOrElse(index) { 2 },
                                activeDotColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.48f),
                                trackDotColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.16f),
                                modifier = Modifier
                                    .width(12.dp)
                                    .height(74.dp),
                            )
                        } else {
                            val targetHeight: Dp = if (dayMs <= 0L) {
                                6.dp
                            } else {
                                val ratio = (dayMs.toFloat() / maxDayMs.toFloat()).coerceIn(0f, 1f)
                                (14f + ratio * 66f).dp
                            }
                            val barHeight by animateDpAsState(
                                targetValue = targetHeight,
                                animationSpec = if (animationsEnabled) {
                                    spring(dampingRatio = 0.78f, stiffness = 360f)
                                } else {
                                    snap()
                                },
                                label = "playtime_bar_$index",
                            )
                            val barColor = if (dayMs > 0L) {
                                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.92f)
                            } else {
                                MaterialTheme.colorScheme.outline.copy(alpha = 0.28f)
                            }
                            Box(
                                modifier = Modifier
                                    .width(11.dp)
                                    .height(barHeight)
                                    .clip(RoundedCornerShape(50))
                                    .background(barColor),
                            )
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = stringResource(daySpec.shortLabelRes),
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = VPlayerThemeExtras.fonts.body,
                                fontWeight = FontWeight.Medium,
                                fontSize = 11.sp,
                            ),
                            color = if (hasDailyData) {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.74f)
                            },
                            maxLines = 1,
                        )
                    }
                }
            }

            if (!hasDailyData) {
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = stringResource(DsR.string.playtime_insights_empty_hint),
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = VPlayerThemeExtras.fonts.body,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.84f),
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp)
                        .testTag("playtime_insights_empty_hint"),
                )
                Spacer(modifier = Modifier.height(16.dp))
            } else {
                Spacer(modifier = Modifier.height(20.dp))
            }

            // Daily Average & Peak Day inset cards (matched height via IntrinsicSize.Min)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                PlayTimeInsightInsetCard(
                    label = stringResource(DsR.string.playtime_daily_average),
                    value = dailyAverageLabel,
                    forceValueLtr = true,
                    useMonoValue = true,
                    isEmptyPlaceholder = isDailyAverageEmpty,
                    backgroundColor = insetBg,
                    border = insetBorder,
                    shape = insetShape,
                    onClick = onOpenHistoryDetails,
                    testTag = "playtime_daily_average_card",
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                )
                PlayTimeInsightInsetCard(
                    label = stringResource(DsR.string.playtime_peak_day),
                    value = peakDayLabel,
                    forceValueLtr = isPeakDayEmpty,
                    useMonoValue = isPeakDayEmpty,
                    isEmptyPlaceholder = isPeakDayEmpty,
                    backgroundColor = insetBg,
                    border = insetBorder,
                    shape = insetShape,
                    onClick = onOpenHistoryDetails,
                    testTag = "playtime_peak_day_card",
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Full-width "View History Details ->" button
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 50.dp)
                    .clip(insetShape)
                    .clickable(role = Role.Button, onClick = onOpenHistoryDetails)
                    .testTag("playtime_view_history_button"),
                shape = insetShape,
                color = insetBg,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.36f)),
                tonalElevation = 0.dp,
                shadowElevation = 0.dp,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Text(
                        text = stringResource(DsR.string.playtime_view_history_details),
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontFamily = VPlayerThemeExtras.fonts.body,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.5.sp,
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

private val EMPTY_DOT_RHYTHM = listOf(2, 3, 2, 4, 3, 2, 2)

@Composable
private fun EmptyDotMatrixBarColumn(
    activeDots: Int,
    activeDotColor: Color,
    trackDotColor: Color,
    modifier: Modifier = Modifier,
) {
    val isHearts = VPlayerThemeExtras.ornamentStyle == VPlayerOrnamentStyle.HEARTS
    Spacer(
        modifier = modifier.drawWithCache {
            onDrawBehind {
                val totalSlots = 6
                if (isHearts) {
                    val barWidth = (size.width * 0.48f).coerceIn(6.dp.toPx(), 14.dp.toPx())
                    val leftX = (size.width - barWidth) / 2f
                    val radius = androidx.compose.ui.geometry.CornerRadius(barWidth / 2f, barWidth / 2f)
                    drawRoundRect(
                        color = trackDotColor.copy(alpha = (trackDotColor.alpha * 0.6f).coerceIn(0.12f, 0.45f)),
                        topLeft = Offset(leftX, 0f),
                        size = androidx.compose.ui.geometry.Size(barWidth, size.height),
                        cornerRadius = radius,
                    )
                    val fraction = (activeDots.toFloat() / totalSlots.toFloat()).coerceIn(0f, 1f)
                    if (fraction > 0f) {
                        val fillHeight = (size.height * fraction).coerceAtLeast(barWidth)
                        drawRoundRect(
                            color = activeDotColor,
                            topLeft = Offset(leftX, size.height - fillHeight),
                            size = androidx.compose.ui.geometry.Size(barWidth, fillHeight),
                            cornerRadius = radius,
                        )
                    }
                } else {
                    val dotRadius = (size.width * 0.24f).coerceIn(2f, 4f)
                    val verticalSpan = (size.height - dotRadius * 2f).coerceAtLeast(1f)
                    val step = if (totalSlots > 1) verticalSpan / (totalSlots - 1) else 0f
                    val centerX = size.width / 2f

                    for (slot in 0 until totalSlots) {
                        val fromBottomIndex = totalSlots - 1 - slot
                        val y = dotRadius + slot * step
                        val color = if (fromBottomIndex < activeDots) activeDotColor else trackDotColor
                        drawCircle(
                            color = color,
                            radius = dotRadius,
                            center = Offset(centerX, y),
                        )
                    }
                }
            }
        },
    )
}

@Composable
private fun PlayTimeInsightInsetCard(
    label: String,
    value: String,
    forceValueLtr: Boolean,
    useMonoValue: Boolean,
    isEmptyPlaceholder: Boolean,
    backgroundColor: Color,
    border: BorderStroke,
    shape: androidx.compose.ui.graphics.Shape,
    onClick: () -> Unit,
    testTag: String,
    modifier: Modifier = Modifier,
) {
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val resolvedValueAlign = if (isRtl) TextAlign.Right else TextAlign.Left

    Surface(
        modifier = modifier
            .heightIn(min = 78.dp)
            .clip(shape)
            .clickable(role = Role.Button, onClick = onClick)
            .testTag(testTag),
        shape = shape,
        color = backgroundColor,
        border = border,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = VPlayerThemeExtras.fonts.body,
                        fontWeight = FontWeight.Medium,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
                    modifier = Modifier.size(15.dp),
                )
            }
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.titleSmall.copy(
                    fontFamily = if (useMonoValue) VPlayerThemeExtras.fonts.mono else VPlayerThemeExtras.fonts.body,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = if (isEmptyPlaceholder) 15.sp else 14.5.sp,
                    letterSpacing = if (isEmptyPlaceholder) 1.2.sp else 0.sp,
                    fontFeatureSettings = "tnum",
                    textDirection = if (forceValueLtr) TextDirection.Ltr else TextDirection.ContentOrRtl,
                ),
                color = if (isEmptyPlaceholder) {
                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f)
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                textAlign = resolvedValueAlign,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/**
 * Interactive Calendar & Quick Range dialog opened by the header Calendar button.
 * Allows switching between [PlayTimeFilter] ranges and browsing calendar dates cleanly.
 */
@Composable
private fun PlayTimeCalendarDialog(
    selectedFilter: PlayTimeFilter,
    summary: PlayTimeSummarySnapshot,
    dailyPlayTime: Map<String, DailyPlayTimeEntry>,
    onSelectFilter: (PlayTimeFilter) -> Unit,
    onDismiss: () -> Unit,
) {
    val configuration = LocalConfiguration.current
    val locale = configuration.locales[0] ?: Locale.getDefault()

    var displayedYear by rememberSaveable { mutableIntStateOf(summary.todayYear) }
    var displayedMonth by rememberSaveable { mutableIntStateOf(summary.todayMonthZeroBased) }
    var pickedDayOfMonth by rememberSaveable { mutableStateOf<Int?>(null) }

    val monthTitle = remember(displayedYear, displayedMonth, locale) {
        val cal = Calendar.getInstance().apply {
            set(Calendar.YEAR, displayedYear)
            set(Calendar.MONTH, displayedMonth)
            set(Calendar.DAY_OF_MONTH, 1)
        }
        SimpleDateFormat("LLLL yyyy", locale).format(cal.time)
    }

    val daysInMonth = remember(displayedYear, displayedMonth) {
        Calendar.getInstance().apply {
            set(Calendar.YEAR, displayedYear)
            set(Calendar.MONTH, displayedMonth)
            set(Calendar.DAY_OF_MONTH, 1)
        }.getActualMaximum(Calendar.DAY_OF_MONTH)
    }

    val firstDayOffset = remember(displayedYear, displayedMonth) {
        val cal = Calendar.getInstance().apply {
            set(Calendar.YEAR, displayedYear)
            set(Calendar.MONTH, displayedMonth)
            set(Calendar.DAY_OF_MONTH, 1)
        }
        // Sunday = 1 -> offset 0 .. Saturday = 7 -> offset 6
        (cal.get(Calendar.DAY_OF_WEEK) - Calendar.SUNDAY).coerceIn(0, 6)
    }

    val selectedDateFormatted = remember(pickedDayOfMonth, displayedYear, displayedMonth, locale) {
        pickedDayOfMonth?.let { day ->
            val cal = Calendar.getInstance().apply {
                set(Calendar.YEAR, displayedYear)
                set(Calendar.MONTH, displayedMonth)
                set(Calendar.DAY_OF_MONTH, day.coerceIn(1, daysInMonth))
            }
            DateFormat.getDateInstance(DateFormat.MEDIUM, locale).format(cal.time)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = rememberPlayTimeCardColor(),
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.testTag("playtime_calendar_dialog"),
        title = {
            Text(
                text = stringResource(DsR.string.playtime_calendar_dialog_title),
                style = MaterialTheme.typography.titleMedium.copy(
                    fontFamily = VPlayerThemeExtras.fonts.body,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 18.sp,
                ),
            )
        },
        text = {
            val calendarScrollState = rememberScrollState()
            Box(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(calendarScrollState),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                Text(
                    text = stringResource(DsR.string.playtime_calendar_quick_ranges),
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontFamily = VPlayerThemeExtras.fonts.body,
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PlayTimeFilter.entries.forEach { filter ->
                        val isSelected = filter == selectedFilter && pickedDayOfMonth == null
                        Surface(
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .clip(RoundedCornerShape(50))
                                .clickable {
                                    pickedDayOfMonth = null
                                    onSelectFilter(filter)
                                    onDismiss()
                                },
                            shape = RoundedCornerShape(50),
                            color = if (isSelected) {
                                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.16f)
                            } else {
                                Color.Transparent
                            },
                            border = BorderStroke(
                                1.dp,
                                if (isSelected) {
                                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f)
                                } else {
                                    MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)
                                },
                            ),
                        ) {
                            Text(
                                text = stringResource(filter.chipLabelRes),
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontFamily = VPlayerThemeExtras.fonts.body,
                                ),
                                color = if (isSelected) {
                                    MaterialTheme.colorScheme.onSurface
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                maxLines = 1,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                            )
                        }
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))

                // Month switcher
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    IconButton(
                        onClick = {
                            pickedDayOfMonth = null
                            if (displayedMonth == 0) {
                                displayedMonth = 11
                                displayedYear -= 1
                            } else {
                                displayedMonth -= 1
                            }
                        },
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                            contentDescription = stringResource(DsR.string.playtime_calendar_prev_month),
                            tint = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    Text(
                        text = monthTitle,
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontFamily = VPlayerThemeExtras.fonts.body,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                    )
                    IconButton(
                        onClick = {
                            pickedDayOfMonth = null
                            if (displayedMonth == 11) {
                                displayedMonth = 0
                                displayedYear += 1
                            } else {
                                displayedMonth += 1
                            }
                        },
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = stringResource(DsR.string.playtime_calendar_next_month),
                            tint = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }

                // Weekday header
                Row(modifier = Modifier.fillMaxWidth()) {
                    WEEK_DAYS.forEach { daySpec ->
                        Text(
                            text = stringResource(daySpec.shortLabelRes),
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = VPlayerThemeExtras.fonts.body,
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                // Calendar grid (6 rows max)
                val totalCells = firstDayOffset + daysInMonth
                val rowCount = (totalCells + 6) / 7
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    for (week in 0 until rowCount) {
                        Row(modifier = Modifier.fillMaxWidth()) {
                            for (dayOfWeek in 0 until 7) {
                                val cellIndex = week * 7 + dayOfWeek
                                val dayNum = cellIndex - firstDayOffset + 1
                                if (dayNum in 1..daysInMonth) {
                                    val dayKey = PlayTimeDailyHistory.dateKeyFor(
                                        year = displayedYear,
                                        monthZeroBased = displayedMonth,
                                        dayOfMonth = dayNum,
                                    )
                                    val dayEntry = dailyPlayTime[dayKey]
                                    val hasDayActivity = (dayEntry?.totalMs ?: 0L) > 0L
                                    val isToday = dayNum == summary.todayDayOfMonth &&
                                        displayedMonth == summary.todayMonthZeroBased &&
                                        displayedYear == summary.todayYear
                                    val isPicked = pickedDayOfMonth == dayNum
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .aspectRatio(1f)
                                            .padding(1.dp)
                                            .clip(CircleShape)
                                            .background(
                                                when {
                                                    isPicked -> MaterialTheme.colorScheme.onSurface
                                                    isToday -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f)
                                                    else -> Color.Transparent
                                                },
                                            )
                                            .clickable { pickedDayOfMonth = dayNum },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                            Text(
                                                text = String.format(Locale.US, "%d", dayNum),
                                                style = TextStyle(
                                                    fontFamily = VPlayerThemeExtras.fonts.mono,
                                                    fontSize = 12.sp,
                                                    fontWeight = if (isPicked || isToday) FontWeight.Bold else FontWeight.Normal,
                                                    fontFeatureSettings = "tnum",
                                                    textDirection = TextDirection.Ltr,
                                                ),
                                                color = if (isPicked) {
                                                    MaterialTheme.colorScheme.background
                                                } else {
                                                    MaterialTheme.colorScheme.onSurface
                                                },
                                            )
                                            if (hasDayActivity) {
                                                Spacer(modifier = Modifier.height(2.dp))
                                                val indicatorColor = if (isPicked) {
                                                    MaterialTheme.colorScheme.background
                                                } else {
                                                    MaterialTheme.colorScheme.primary
                                                }
                                                if (VPlayerThemeExtras.ornamentStyle == VPlayerOrnamentStyle.HEARTS) {
                                                    Box(
                                                        modifier = Modifier
                                                            .size(width = 12.dp, height = 2.5.dp)
                                                            .clip(CircleShape)
                                                            .background(indicatorColor),
                                                    )
                                                } else {
                                                    ThemeOrnamentGlyph(
                                                        color = indicatorColor,
                                                        size = 4.dp,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                } else {
                                    Spacer(modifier = Modifier.weight(1f).aspectRatio(1f))
                                }
                            }
                        }
                    }
                }

                if (selectedDateFormatted != null && pickedDayOfMonth != null) {
                    val pickedKey = PlayTimeDailyHistory.dateKeyFor(
                        year = displayedYear,
                        monthZeroBased = displayedMonth,
                        dayOfMonth = pickedDayOfMonth!!,
                    )
                    val pickedEntry = dailyPlayTime[pickedKey]
                    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
                    val selectedDetailBg = lerp(rememberPlayTimeCardColor(), MaterialTheme.colorScheme.onSurface, 0.025f)
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = selectedDetailBg,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.28f)),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = selectedDateFormatted,
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontFamily = VPlayerThemeExtras.fonts.body,
                                        fontWeight = FontWeight.SemiBold,
                                    ),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = pickedKey,
                                    style = TextStyle(
                                        fontFamily = VPlayerThemeExtras.fonts.mono,
                                        fontSize = 11.sp,
                                        fontFeatureSettings = "tnum",
                                        textDirection = TextDirection.Ltr,
                                    ),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = if (isRtl) TextAlign.Left else TextAlign.Right,
                                    maxLines = 1,
                                )
                            }
                            if (pickedEntry != null && pickedEntry.totalMs > 0L) {
                                HistoryStatLine(
                                    label = stringResource(DsR.string.settings_playtime_total),
                                    value = formatPlayTimeMs(pickedEntry.totalMs),
                                )
                                HistoryStatLine(
                                    label = stringResource(DsR.string.settings_playtime_music),
                                    value = formatPlayTimeMs(pickedEntry.musicMs),
                                )
                                HistoryStatLine(
                                    label = stringResource(DsR.string.settings_playtime_video),
                                    value = formatPlayTimeMs(pickedEntry.videoMs),
                                )
                            } else {
                                Text(
                                    text = stringResource(DsR.string.playtime_calendar_selected_empty, selectedDateFormatted),
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontFamily = VPlayerThemeExtras.fonts.body,
                                        lineHeight = 16.sp,
                                    ),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
                VPlayerVerticalScrollbar(
                    scrollState = calendarScrollState,
                    modifier = Modifier.align(Alignment.CenterEnd),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onSelectFilter(PlayTimeFilter.TOTAL)
                    onDismiss()
                },
            ) {
                Text(
                    text = stringResource(DsR.string.playtime_calendar_view_total),
                    color = MaterialTheme.colorScheme.onSurface,
                    fontFamily = VPlayerThemeExtras.fonts.body,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(
                    text = stringResource(DsR.string.ui_close),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontFamily = VPlayerThemeExtras.fonts.body,
                )
            }
        },
    )
}

@Composable
private fun PlayTimeInfoDialog(
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = rememberPlayTimeCardColor(),
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.testTag("playtime_info_dialog"),
        title = {
            Text(
                text = stringResource(DsR.string.playtime_info_dialog_title),
                style = MaterialTheme.typography.titleMedium.copy(
                    fontFamily = VPlayerThemeExtras.fonts.body,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 18.sp,
                ),
            )
        },
        text = {
            Text(
                text = stringResource(DsR.string.playtime_info_dialog_body),
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontFamily = VPlayerThemeExtras.fonts.body,
                    lineHeight = 22.sp,
                ),
            )
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(
                    text = stringResource(DsR.string.ui_close),
                    color = MaterialTheme.colorScheme.onSurface,
                    fontFamily = VPlayerThemeExtras.fonts.body,
                )
            }
        },
    )
}

@Composable
private fun PlayTimeHistoryDialog(
    musicTotalMs: Long,
    videoTotalMs: Long,
    summary: PlayTimeSummarySnapshot,
    onDismiss: () -> Unit,
) {
    val totalMs = musicTotalMs + videoTotalMs
    val musicPct = if (totalMs > 0L) (musicTotalMs.toDouble() / totalMs) * 100.0 else 0.0
    val videoPct = if (totalMs > 0L) (videoTotalMs.toDouble() / totalMs) * 100.0 else 0.0
    val recentEntries = summary.recentEntries

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = rememberPlayTimeCardColor(),
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.testTag("playtime_history_dialog"),
        title = {
            Text(
                text = stringResource(DsR.string.playtime_history_title),
                style = MaterialTheme.typography.titleMedium.copy(
                    fontFamily = VPlayerThemeExtras.fonts.body,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 18.sp,
                ),
            )
        },
        text = {
            val historyScrollState = rememberScrollState()
            Box(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(historyScrollState),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                Text(
                    text = stringResource(DsR.string.playtime_history_cumulative_section),
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontFamily = VPlayerThemeExtras.fonts.body,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                HistoryStatLine(
                    label = stringResource(DsR.string.settings_playtime_total),
                    value = formatPlayTimeMs(totalMs),
                )
                HistoryStatLine(
                    label = "${stringResource(DsR.string.settings_playtime_music)} (${String.format(Locale.US, "%.1f%%", musicPct)})",
                    value = formatPlayTimeMs(musicTotalMs),
                )
                HistoryStatLine(
                    label = "${stringResource(DsR.string.settings_playtime_video)} (${String.format(Locale.US, "%.1f%%", videoPct)})",
                    value = formatPlayTimeMs(videoTotalMs),
                )

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 4.dp),
                    color = MaterialTheme.colorScheme.outline.copy(alpha = 0.22f),
                )

                Text(
                    text = stringResource(DsR.string.playtime_history_weekly_section),
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontFamily = VPlayerThemeExtras.fonts.body,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                )

                WEEK_DAYS.forEachIndexed { idx, daySpec ->
                    HistoryStatLine(
                        label = stringResource(daySpec.fullLabelRes),
                        value = formatPlayTimeMs(summary.weeklyTotalsMs.getOrElse(idx) { 0L }),
                    )
                }

                if (recentEntries.isNotEmpty()) {
                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 4.dp),
                        color = MaterialTheme.colorScheme.outline.copy(alpha = 0.22f),
                    )
                    Text(
                        text = stringResource(DsR.string.playtime_history_daily_section),
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontFamily = VPlayerThemeExtras.fonts.body,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    recentEntries.forEach { entry ->
                        HistoryStatLine(
                            label = entry.dateKey,
                            value = formatPlayTimeMs(entry.totalMs),
                            labelLtr = true,
                        )
                    }
                } else if (!summary.hasWeeklyData) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = stringResource(DsR.string.playtime_history_no_daily_hint),
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = VPlayerThemeExtras.fonts.body,
                            lineHeight = 17.sp,
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
                VPlayerVerticalScrollbar(
                    scrollState = historyScrollState,
                    modifier = Modifier.align(Alignment.CenterEnd),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(
                    text = stringResource(DsR.string.ui_close),
                    color = MaterialTheme.colorScheme.onSurface,
                    fontFamily = VPlayerThemeExtras.fonts.body,
                )
            }
        },
    )
}

@Composable
private fun HistoryStatLine(
    label: String,
    value: String,
    labelLtr: Boolean = false,
) {
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val labelAlign = if (isRtl) TextAlign.Right else TextAlign.Left

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium.copy(
                fontFamily = if (labelLtr) VPlayerThemeExtras.fonts.mono else VPlayerThemeExtras.fonts.body,
                fontFeatureSettings = if (labelLtr) "tnum" else null,
                textDirection = if (labelLtr) TextDirection.Ltr else TextDirection.ContentOrRtl,
            ),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = labelAlign,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = value,
            style = TextStyle(
                fontFamily = VPlayerThemeExtras.fonts.mono,
                fontWeight = FontWeight.Medium,
                fontSize = 12.5.sp,
                fontFeatureSettings = "tnum",
                textDirection = TextDirection.Ltr,
            ),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
        )
    }
}

/**
 * Slightly lifts dark OLED surface cards above pure black (#000000) to match the Nothing OS
 * card separation while staying fully theme-aware across light and custom HEX themes.
 */
@Composable
private fun rememberPlayTimeCardColor(): Color {
    val surface = MaterialTheme.colorScheme.surface
    val onSurface = MaterialTheme.colorScheme.onSurface
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.2f
    return remember(surface, onSurface, isDark) {
        if (isDark) lerp(surface, onSurface, 0.032f) else surface
    }
}

@Composable
private fun isCurrentLocaleArabic(): Boolean {
    val locales = LocalConfiguration.current.locales
    val lang = if (!locales.isEmpty) locales[0]?.language else Locale.getDefault().language
    return lang.equals("ar", ignoreCase = true)
}

/**
 * Formats milliseconds into the hero dot-matrix format: e.g. `42h 22m 16s` or `0h 0m 0s`.
 * Always uses Latin digits (`Locale.US`) so dot-matrix glyphs align cleanly.
 */
internal fun formatPlayTimeHero(durationMs: Long): String {
    val safeMs = durationMs.coerceAtLeast(0L)
    val totalSeconds = safeMs / 1000L
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return String.format(Locale.US, "%dh %dm %ds", hours, minutes, seconds)
}

/**
 * Formats milliseconds into compact insight format: e.g. `2h 14m` or `0h 0m`.
 */
internal fun formatShortHourMinute(durationMs: Long): String {
    val safeMs = durationMs.coerceAtLeast(0L)
    val totalMinutes = safeMs / 60_000L
    val hours = totalMinutes / 60L
    val minutes = totalMinutes % 60L
    return String.format(Locale.US, "%dh %dm", hours, minutes)
}

@Preview(name = "Play Time - English Dark", showBackground = true, backgroundColor = 0xFF000000)
@Composable
private fun PlayTimeScreenEnglishPreview() {
    VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Ltr, languageTag = "en") {
        Column(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            PlayTimeHeader(onBack = {}, onOpenCalendar = {}, onOpenInfo = {})
            SettingsPlayTimePage(
                appPreferences = AppPreferences(
                    musicPlayTimeMs = (40 * 3600L + 28 * 60L + 54L) * 1000L,
                    videoPlayTimeMs = (1 * 3600L + 53 * 60L + 21L) * 1000L,
                ),
                selectedFilter = PlayTimeFilter.TOTAL,
                onSelectFilter = {},
                showCalendarDialog = false,
                onDismissCalendarDialog = {},
                showInfoDialog = false,
                onDismissInfoDialog = {},
            )
        }
    }
}

@Preview(name = "Play Time - Arabic RTL Zero", showBackground = true, backgroundColor = 0xFF000000)
@Composable
private fun PlayTimeScreenArabicZeroPreview() {
    VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl, languageTag = "ar") {
        Column(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            PlayTimeHeader(onBack = {}, onOpenCalendar = {}, onOpenInfo = {})
            SettingsPlayTimePage(
                appPreferences = AppPreferences(musicPlayTimeMs = 0L, videoPlayTimeMs = 0L),
                selectedFilter = PlayTimeFilter.TOTAL,
                onSelectFilter = {},
                showCalendarDialog = false,
                onDismissCalendarDialog = {},
                showInfoDialog = false,
                onDismissInfoDialog = {},
            )
        }
    }
}
