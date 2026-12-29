package com.example.widget

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalSize
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionStartService
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.example.MainActivity
import com.example.R
import com.vplayer.core.designsystem.R as DsR
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.LocaleList
import android.util.Size
import com.vplayer.core.player.engine.AppLanguage
import com.vplayer.core.player.engine.AppPreferences
import com.vplayer.core.player.engine.AppPreferencesStore
import com.vplayer.core.player.service.DefaultVinylArtwork
import com.vplayer.core.player.service.PlaybackService
import com.vplayer.core.player.widget.WidgetColdStartResolver
import com.vplayer.core.player.widget.WidgetPlaybackSnapshot
import com.vplayer.core.player.widget.WidgetPlaybackStore
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.util.Locale

@EntryPoint
@InstallIn(SingletonComponent::class)
interface WidgetStoreEntryPoint {
    fun widgetPlaybackStore(): WidgetPlaybackStore
    fun appPreferencesStore(): AppPreferencesStore
}

/**
 * Nothing OS Home Screen Widget built with Jetpack Glance and [SizeMode.Responsive].
 *
 * - Pure OLED `#000000` background with thin `#262626` rounded border.
 * - Supports compact horizontal (`4x1`) and square (`2x2`) layouts with dynamic `-Ns` / `+Ns` seek pills.
 * - Controls dispatch directly to [PlaybackService] as foreground intents so playback works even
 *   when the app process was killed or after device reboot.
 * - Updates strictly on track, play/pause, language, or seek interval changes — never every second.
 */
class VPlayerGlanceWidget : GlanceAppWidget() {

    override val sizeMode: SizeMode = SizeMode.Responsive(
        setOf(SIZE_4X1, SIZE_2X2),
    )

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val entryPoint = EntryPointAccessors.fromApplication(
            context.applicationContext,
            WidgetStoreEntryPoint::class.java,
        )
        val snapshot = entryPoint.widgetPlaybackStore().getSnapshot()
        val appPrefs = runCatching { entryPoint.appPreferencesStore().preferencesFlow.first() }
            .getOrDefault(AppPreferences())
        val effectiveSeekSeconds = AppPreferences.clampSeekIntervalSeconds(snapshot.seekIntervalSeconds)
        val localizedContext = createLocalizedContext(context, appPrefs.language)
        val accentArgb = DefaultVinylArtwork.resolveAccentArgb(appPrefs.theme)
        val artworkBitmap = withContext(Dispatchers.IO) {
            loadWidgetArtworkBitmap(
                context = context,
                trackId = snapshot.trackId,
                dateModifiedSec = snapshot.dateModifiedSec,
                contentUri = snapshot.contentUri,
                accentArgb = accentArgb,
                sizeBytes = snapshot.sizeBytes,
            )
        }

        provideContent {
            val currentSize = LocalSize.current
            val isSquare = currentSize.width < 220.dp && currentSize.height >= 96.dp
            if (isSquare) {
                SquareWidgetContent(
                    serviceContext = context,
                    textContext = localizedContext,
                    snapshot = snapshot,
                    artworkBitmap = artworkBitmap,
                    seekSeconds = effectiveSeekSeconds,
                )
            } else {
                HorizontalWidgetContent(
                    serviceContext = context,
                    textContext = localizedContext,
                    snapshot = snapshot,
                    artworkBitmap = artworkBitmap,
                    seekSeconds = effectiveSeekSeconds,
                )
            }
        }
    }

    @Composable
    private fun HorizontalWidgetContent(
        serviceContext: Context,
        textContext: Context,
        snapshot: WidgetPlaybackSnapshot,
        artworkBitmap: Bitmap,
        seekSeconds: Int,
    ) {
        val title = snapshot.title.ifBlank { textContext.getString(DsR.string.widget_empty_title) }
        val artist = snapshot.artist.ifBlank { textContext.getString(DsR.string.widget_empty_artist) }

        Box(
            modifier = GlanceModifier
                .fillMaxSize()
                .background(ImageProvider(R.drawable.widget_nothing_bg))
                .padding(horizontal = 10.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                modifier = GlanceModifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Vinyl default cover or track artwork
                Image(
                    provider = ImageProvider(artworkBitmap),
                    contentDescription = title,
                    modifier = GlanceModifier
                        .size(44.dp)
                        .clickable(actionStartActivity<MainActivity>()),
                )

                Spacer(modifier = GlanceModifier.width(8.dp))

                // Active red / idle muted status dot
                Image(
                    provider = ImageProvider(
                        if (snapshot.isPlaying) R.drawable.widget_dot_active else R.drawable.widget_dot_idle,
                    ),
                    contentDescription = textContext.getString(DsR.string.lib_cd_playback_status),
                    modifier = GlanceModifier.size(7.dp),
                )

                Spacer(modifier = GlanceModifier.width(6.dp))

                // Track title + artist (tapping opens MainActivity directly)
                Column(
                    modifier = GlanceModifier
                        .defaultWeight()
                        .clickable(actionStartActivity<MainActivity>()),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = title,
                        style = TextStyle(
                            color = ColorProvider(Color.White),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                        maxLines = 1,
                    )
                    Text(
                        text = artist,
                        style = TextStyle(
                            color = ColorProvider(Color(0xFF8E8E93)),
                            fontSize = 10.sp,
                        ),
                        maxLines = 1,
                    )
                }

                Spacer(modifier = GlanceModifier.width(6.dp))

                // Right column: compact transport row + dynamic seek pills stacked neatly to fit 4x1 height
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    WidgetTransportControls(
                        serviceContext = serviceContext,
                        textContext = textContext,
                        isPlaying = snapshot.isPlaying,
                        compact = true,
                    )
                    Spacer(modifier = GlanceModifier.height(2.dp))
                    WidgetSeekControlsRow(
                        serviceContext = serviceContext,
                        textContext = textContext,
                        seekSeconds = seekSeconds,
                        compact = true,
                    )
                }
            }
        }
    }

    @Composable
    private fun SquareWidgetContent(
        serviceContext: Context,
        textContext: Context,
        snapshot: WidgetPlaybackSnapshot,
        artworkBitmap: Bitmap,
        seekSeconds: Int,
    ) {
        val title = snapshot.title.ifBlank { textContext.getString(DsR.string.widget_empty_title) }
        val artist = snapshot.artist.ifBlank { textContext.getString(DsR.string.widget_empty_artist) }

        Column(
            modifier = GlanceModifier
                .fillMaxSize()
                .background(ImageProvider(R.drawable.widget_nothing_bg))
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Header row: vinyl/cover art + localized brand label + status dot
            Row(
                modifier = GlanceModifier
                    .fillMaxWidth()
                    .clickable(actionStartActivity<MainActivity>()),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Image(
                    provider = ImageProvider(artworkBitmap),
                    contentDescription = title,
                    modifier = GlanceModifier.size(28.dp),
                )
                Spacer(modifier = GlanceModifier.width(8.dp))
                Text(
                    text = textContext.getString(DsR.string.ui_brand_title),
                    style = TextStyle(
                        color = ColorProvider(Color(0xFF8E8E93)),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                    maxLines = 1,
                    modifier = GlanceModifier.defaultWeight(),
                )
                Image(
                    provider = ImageProvider(
                        if (snapshot.isPlaying) R.drawable.widget_dot_active else R.drawable.widget_dot_idle,
                    ),
                    contentDescription = textContext.getString(DsR.string.lib_cd_playback_status),
                    modifier = GlanceModifier.size(8.dp),
                )
            }

            Spacer(modifier = GlanceModifier.defaultWeight())

            // Track info opening app directly
            Column(
                modifier = GlanceModifier
                    .fillMaxWidth()
                    .clickable(actionStartActivity<MainActivity>()),
            ) {
                Text(
                    text = title,
                    style = TextStyle(
                        color = ColorProvider(Color.White),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                    maxLines = 2,
                )
                Spacer(modifier = GlanceModifier.height(2.dp))
                Text(
                    text = artist,
                    style = TextStyle(
                        color = ColorProvider(Color(0xFF8E8E93)),
                        fontSize = 11.sp,
                    ),
                    maxLines = 1,
                )
            }

            Spacer(modifier = GlanceModifier.height(8.dp))

            Row(
                modifier = GlanceModifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                WidgetTransportControls(
                    serviceContext = serviceContext,
                    textContext = textContext,
                    isPlaying = snapshot.isPlaying,
                    compact = false,
                )
            }

            Spacer(modifier = GlanceModifier.height(6.dp))

            Row(
                modifier = GlanceModifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                WidgetSeekControlsRow(
                    serviceContext = serviceContext,
                    textContext = textContext,
                    seekSeconds = seekSeconds,
                    compact = false,
                )
            }
        }
    }

    @Composable
    private fun WidgetTransportControls(
        serviceContext: Context,
        textContext: Context,
        isPlaying: Boolean,
        compact: Boolean,
    ) {
        val secondarySize = if (compact) 28.dp else 34.dp
        val primarySize = if (compact) 32.dp else 40.dp
        val iconSmall = if (compact) 14.dp else 17.dp
        val iconMain = if (compact) 16.dp else 19.dp
        val gap = if (compact) 6.dp else 10.dp

        Row(verticalAlignment = Alignment.CenterVertically) {
            WidgetControlButton(
                iconRes = R.drawable.ic_widget_prev,
                bgRes = R.drawable.widget_btn_outline,
                contentDescription = textContext.getString(DsR.string.player_cd_previous),
                buttonSize = secondarySize,
                iconSize = iconSmall,
                actionIntent = serviceCommandIntent(serviceContext, WidgetColdStartResolver.ACTION_PREVIOUS),
            )
            Spacer(modifier = GlanceModifier.width(gap))
            WidgetControlButton(
                iconRes = if (isPlaying) R.drawable.ic_widget_pause else R.drawable.ic_widget_play,
                bgRes = R.drawable.widget_btn_active,
                contentDescription = textContext.getString(
                    if (isPlaying) DsR.string.player_cd_pause else DsR.string.player_cd_play,
                ),
                buttonSize = primarySize,
                iconSize = iconMain,
                actionIntent = serviceCommandIntent(serviceContext, WidgetColdStartResolver.ACTION_PLAY_PAUSE),
            )
            Spacer(modifier = GlanceModifier.width(gap))
            WidgetControlButton(
                iconRes = R.drawable.ic_widget_next,
                bgRes = R.drawable.widget_btn_outline,
                contentDescription = textContext.getString(DsR.string.player_cd_next),
                buttonSize = secondarySize,
                iconSize = iconSmall,
                actionIntent = serviceCommandIntent(serviceContext, WidgetColdStartResolver.ACTION_NEXT),
            )
        }
    }

    @Composable
    private fun WidgetSeekControlsRow(
        serviceContext: Context,
        textContext: Context,
        seekSeconds: Int,
        compact: Boolean,
    ) {
        val backLabel = textContext.getString(DsR.string.player_seek_back_label_fmt, seekSeconds)
        val forwardLabel = textContext.getString(DsR.string.player_seek_forward_label_fmt, seekSeconds)
        val gap = if (compact) 6.dp else 10.dp
        val fontSize = if (compact) 9.sp else 10.sp
        val horizontalPadding = if (compact) 7.dp else 10.dp
        val verticalPadding = if (compact) 2.dp else 4.dp

        Row(verticalAlignment = Alignment.CenterVertically) {
            WidgetSeekPillButton(
                label = backLabel,
                fontSize = fontSize,
                horizontalPadding = horizontalPadding,
                verticalPadding = verticalPadding,
                actionIntent = serviceCommandIntent(serviceContext, WidgetColdStartResolver.ACTION_SEEK_BACK),
            )
            Spacer(modifier = GlanceModifier.width(gap))
            WidgetSeekPillButton(
                label = forwardLabel,
                fontSize = fontSize,
                horizontalPadding = horizontalPadding,
                verticalPadding = verticalPadding,
                actionIntent = serviceCommandIntent(serviceContext, WidgetColdStartResolver.ACTION_SEEK_FORWARD),
            )
        }
    }

    @Composable
    private fun WidgetSeekPillButton(
        label: String,
        fontSize: androidx.compose.ui.unit.TextUnit,
        horizontalPadding: androidx.compose.ui.unit.Dp,
        verticalPadding: androidx.compose.ui.unit.Dp,
        actionIntent: Intent,
    ) {
        Box(
            modifier = GlanceModifier
                .background(ImageProvider(R.drawable.widget_pill_outline))
                .clickable(actionStartService(intent = actionIntent, isForegroundService = true))
                .padding(horizontal = horizontalPadding, vertical = verticalPadding),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                style = TextStyle(
                    color = ColorProvider(Color.White),
                    fontSize = fontSize,
                    fontWeight = FontWeight.Medium,
                ),
                maxLines = 1,
            )
        }
    }

    @Composable
    private fun WidgetControlButton(
        iconRes: Int,
        bgRes: Int,
        contentDescription: String,
        buttonSize: androidx.compose.ui.unit.Dp,
        iconSize: androidx.compose.ui.unit.Dp,
        actionIntent: Intent,
    ) {
        Box(
            modifier = GlanceModifier
                .size(buttonSize)
                .background(ImageProvider(bgRes))
                .clickable(actionStartService(intent = actionIntent, isForegroundService = true)),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                provider = ImageProvider(iconRes),
                contentDescription = contentDescription,
                modifier = GlanceModifier.size(iconSize),
            )
        }
    }

    private fun createLocalizedContext(base: Context, language: AppLanguage): Context {
        val tag = language.languageTag ?: return base
        val locale = Locale.forLanguageTag(tag)
        val config = Configuration(base.resources.configuration).apply {
            setLocales(LocaleList(locale))
        }
        return base.createConfigurationContext(config)
    }

    private fun serviceCommandIntent(context: Context, action: String): Intent = Intent().apply {
        component = ComponentName(context, PlaybackService::class.java)
        this.action = action
    }

    private fun loadWidgetArtworkBitmap(
        context: Context,
        trackId: Long?,
        dateModifiedSec: Long,
        contentUri: String,
        accentArgb: Int,
        sizeBytes: Long = 0L,
    ): Bitmap {
        val targetPx = DefaultVinylArtwork.DEFAULT_WIDGET_PX
        if (trackId != null && trackId > 0L && contentUri.isNotBlank()) {
            val loaded = com.vplayer.core.data.local.mediastore.EmbeddedTrackArtwork.loadBitmap(
                context = context,
                trackId = trackId,
                dateModifiedSec = dateModifiedSec,
                contentUri = contentUri,
                targetPx = targetPx,
                sizeBytes = sizeBytes,
            )
            if (loaded != null) return loaded
        }
        return DefaultVinylArtwork.getOrCreateBitmap(
            accentArgb = accentArgb,
            sizePx = targetPx,
        )
    }

    companion object {
        val SIZE_4X1 = DpSize(250.dp, 56.dp)
        val SIZE_2X2 = DpSize(110.dp, 110.dp)
    }
}
