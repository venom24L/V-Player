package com.vplayer.core.player.di

import com.vplayer.core.player.engine.AndroidEqualizerManager
import com.vplayer.core.player.engine.DefaultSleepTimerManager
import com.vplayer.core.player.engine.EqualizerManager
import com.vplayer.core.player.engine.Media3PlayerController
import com.vplayer.core.player.engine.PlayerController
import com.vplayer.core.player.engine.SleepTimerManager
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class PlayerModule {

    @Binds
    @Singleton
    abstract fun bindPlayerController(
        impl: Media3PlayerController,
    ): PlayerController

    @Binds
    @Singleton
    abstract fun bindEqualizerManager(
        impl: AndroidEqualizerManager,
    ): EqualizerManager

    @Binds
    @Singleton
    abstract fun bindSleepTimerManager(
        impl: DefaultSleepTimerManager,
    ): SleepTimerManager
}
