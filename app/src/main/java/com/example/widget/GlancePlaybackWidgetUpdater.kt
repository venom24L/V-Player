package com.example.widget

import android.content.Context
import androidx.glance.appwidget.updateAll
import com.vplayer.core.player.widget.PlaybackWidgetUpdater
import com.vplayer.core.player.widget.WidgetPlaybackSnapshot
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Event-driven Glance updater called by [com.vplayer.core.player.service.PlaybackService]
 * strictly when the active track or play/pause state changes.
 */
@Singleton
class GlancePlaybackWidgetUpdater @Inject constructor(
    @param:ApplicationContext private val context: Context,
) : PlaybackWidgetUpdater {

    override suspend fun onPlaybackSnapshotChanged(snapshot: WidgetPlaybackSnapshot) {
        VPlayerGlanceWidget().updateAll(context)
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class WidgetModule {
    @Binds
    @Singleton
    abstract fun bindPlaybackWidgetUpdater(
        impl: GlancePlaybackWidgetUpdater,
    ): PlaybackWidgetUpdater
}
