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
import com.vplayer.core.player.service.PlaybackService
import com.vplayer.core.player.widget.WidgetColdStartResolver
import com.vplayer.core.player.widget.WidgetPlaybackSnapshot
import com.vplayer.core.player.widget.WidgetPlaybackStore
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

@EntryPoint
@InstallIn(SingletonComponent::class)
interface WidgetStoreEntryPoint {
    fun widgetPlaybackStore(): WidgetPlaybackStore
}

/**
 * Nothing OS Home Screen Widget built with Jetpack Glance and [SizeMode.Responsive].
 *
 * - Pure OLED `#000000` background with thin `#262626` rounded border.
 * - Supports compact horizontal (`4x1`) and square (`2x2`) layouts.
 * - Controls dispatch directly to [PlaybackService] as foreground intents so playback works even
 *   when the app process was killed or after device reboot.
 * - Updates strictly on track or play/pause changes — never every second.
 */
class VPlayerGlanceWidget : GlanceAppWidget() {

    override val sizeMode: SizeMode = SizeMode.Responsive(
        setOf(SIZE_4X1, SIZE_2X2),
    )

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val store = EntryPointAccessors.fromApplication(
            context.applicationContext,
            WidgetStoreEntryPoint::class.java,
        ).widgetPlaybackStore()
        val snapshot = store.getSnapshot()

        provideContent {
            val currentSize = LocalSize.current
            val isSquare = currentSize.width < 220.dp && currentSize.height >= 96.dp
            if (isSquare) {
                SquareWidgetContent(context = context, snapshot = snapshot)
            } else {
                HorizontalWidgetContent(context = context, snapshot = snapshot)
            }
        }
    }

    @Composable
    private fun HorizontalWidgetContent(
        context: Context,
        snapshot: WidgetPlaybackSnapshot,
    ) {
        val title = snapshot.title.ifBlank { context.getString(DsR.string.widget_empty_title) }
        val artist = snapshot.artist.ifBlank { context.getString(DsR.string.widget_empty_artist) }

        Box(
            modifier = GlanceModifier
                .fillMaxSize()
                .background(ImageProvider(R.drawable.widget_nothing_bg))
                .padding(horizontal = 14.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                modifier = GlanceModifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Active red / idle muted status dot
                Image(
                    provider = ImageProvider(
                        if (snapshot.isPlaying) R.drawable.widget_dot_active else R.drawable.widget_dot_idle,
                    ),
                    contentDescription = context.getString(DsR.string.lib_cd_playback_status),
                    modifier = GlanceModifier.size(8.dp),
                )

                Spacer(modifier = GlanceModifier.width(10.dp))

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
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                        maxLines = 1,
                    )
                    Text(
                        text = artist,
                        style = TextStyle(
                            color = ColorProvider(Color(0xFF8E8E93)),
                            fontSize = 11.sp,
                        ),
                        maxLines = 1,
                    )
                }

                Spacer(modifier = GlanceModifier.width(8.dp))

                // Direct PlaybackService transport controls (cold-start safe)
                WidgetTransportControls(
                    context = context,
                    isPlaying = snapshot.isPlaying,
                    compact = true,
                )
            }
        }
    }

    @Composable
    private fun SquareWidgetContent(
        context: Context,
        snapshot: WidgetPlaybackSnapshot,
    ) {
        val title = snapshot.title.ifBlank { context.getString(DsR.string.widget_empty_title) }
        val artist = snapshot.artist.ifBlank { context.getString(DsR.string.widget_empty_artist) }

        Column(
            modifier = GlanceModifier
                .fillMaxSize()
                .background(ImageProvider(R.drawable.widget_nothing_bg))
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Header row: localized brand label + status dot
            Row(
                modifier = GlanceModifier
                    .fillMaxWidth()
                    .clickable(actionStartActivity<MainActivity>()),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = context.getString(DsR.string.ui_brand_title),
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
                    contentDescription = context.getString(DsR.string.lib_cd_playback_status),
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
                        fontSize = 15.sp,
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

            Spacer(modifier = GlanceModifier.height(12.dp))

            Row(
                modifier = GlanceModifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                WidgetTransportControls(
                    context = context,
                    isPlaying = snapshot.isPlaying,
                    compact = false,
                )
            }
        }
    }

    @Composable
    private fun WidgetTransportControls(
        context: Context,
        isPlaying: Boolean,
        compact: Boolean,
    ) {
        val secondarySize = if (compact) 34.dp else 36.dp
        val primarySize = if (compact) 40.dp else 44.dp
        val gap = if (compact) 6.dp else 10.dp

        Row(verticalAlignment = Alignment.CenterVertically) {
            WidgetControlButton(
                iconRes = R.drawable.ic_widget_prev,
                bgRes = R.drawable.widget_btn_outline,
                contentDescription = context.getString(DsR.string.player_cd_previous),
                buttonSize = secondarySize,
                iconSize = 18.dp,
                actionIntent = serviceCommandIntent(context, WidgetColdStartResolver.ACTION_PREVIOUS),
            )
            Spacer(modifier = GlanceModifier.width(gap))
            WidgetControlButton(
                iconRes = if (isPlaying) R.drawable.ic_widget_pause else R.drawable.ic_widget_play,
                bgRes = R.drawable.widget_btn_active,
                contentDescription = context.getString(
                    if (isPlaying) DsR.string.player_cd_pause else DsR.string.player_cd_play,
                ),
                buttonSize = primarySize,
                iconSize = 20.dp,
                actionIntent = serviceCommandIntent(context, WidgetColdStartResolver.ACTION_PLAY_PAUSE),
            )
            Spacer(modifier = GlanceModifier.width(gap))
            WidgetControlButton(
                iconRes = R.drawable.ic_widget_next,
                bgRes = R.drawable.widget_btn_outline,
                contentDescription = context.getString(DsR.string.player_cd_next),
                buttonSize = secondarySize,
                iconSize = 18.dp,
                actionIntent = serviceCommandIntent(context, WidgetColdStartResolver.ACTION_NEXT),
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

    private fun serviceCommandIntent(context: Context, action: String): Intent = Intent().apply {
        component = ComponentName(context, PlaybackService::class.java)
        this.action = action
    }

    companion object {
        val SIZE_4X1 = DpSize(250.dp, 56.dp)
        val SIZE_2X2 = DpSize(110.dp, 110.dp)
    }
}
