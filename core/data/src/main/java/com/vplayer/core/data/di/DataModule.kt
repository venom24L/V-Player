package com.vplayer.core.data.di

import android.content.ContentResolver
import android.content.Context
import androidx.room.Room
import com.vplayer.core.data.local.db.BookmarkDao
import com.vplayer.core.data.local.db.PlaylistDao
import com.vplayer.core.data.local.db.TrackDao
import com.vplayer.core.data.local.db.TrackLyricsDao
import com.vplayer.core.data.local.db.TrackOverrideDao
import com.vplayer.core.data.local.db.TrackStatsDao
import com.vplayer.core.data.local.db.VPlayerDatabase
import com.vplayer.core.data.local.mediastore.AudioFileTagEditor
import com.vplayer.core.data.local.mediastore.TagLibAudioFileTagEditor
import com.vplayer.core.data.repository.LocalMediaLibraryRepository
import com.vplayer.core.data.repository.MediaLibraryRepository
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import javax.inject.Qualifier
import javax.inject.Singleton

@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class IoDispatcher

@Module
@InstallIn(SingletonComponent::class)
object DataModule {

    @Provides
    @IoDispatcher
    fun provideIoDispatcher(): CoroutineDispatcher = Dispatchers.IO

    @Provides
    @Singleton
    fun provideContentResolver(@ApplicationContext context: Context): ContentResolver =
        context.contentResolver

    @Provides
    @Singleton
    fun provideVPlayerDatabase(@ApplicationContext context: Context): VPlayerDatabase =
        Room.databaseBuilder(
            context,
            VPlayerDatabase::class.java,
            "vplayer_local.db",
        )
            .addMigrations(
                VPlayerDatabase.MIGRATION_2_3,
                VPlayerDatabase.MIGRATION_3_4,
                VPlayerDatabase.MIGRATION_4_5,
                VPlayerDatabase.MIGRATION_5_6,
                VPlayerDatabase.MIGRATION_6_7,
                VPlayerDatabase.MIGRATION_7_8,
                VPlayerDatabase.MIGRATION_8_9,
                VPlayerDatabase.MIGRATION_9_10,
            )
            .build()

    @Provides
    fun provideTrackDao(database: VPlayerDatabase): TrackDao =
        database.trackDao()

    @Provides
    fun providePlaylistDao(database: VPlayerDatabase): PlaylistDao =
        database.playlistDao()

    @Provides
    fun provideTrackLyricsDao(database: VPlayerDatabase): TrackLyricsDao =
        database.trackLyricsDao()

    @Provides
    fun provideTrackStatsDao(database: VPlayerDatabase): TrackStatsDao =
        database.trackStatsDao()

    @Provides
    fun provideTrackOverrideDao(database: VPlayerDatabase): TrackOverrideDao =
        database.trackOverrideDao()

    @Provides
    fun provideBookmarkDao(database: VPlayerDatabase): BookmarkDao =
        database.bookmarkDao()
}

@Module
@InstallIn(SingletonComponent::class)
abstract class DataBindingsModule {

    @Binds
    @Singleton
    abstract fun bindMediaLibraryRepository(
        impl: LocalMediaLibraryRepository,
    ): MediaLibraryRepository

    @Binds
    @Singleton
    abstract fun bindAudioFileTagEditor(
        impl: TagLibAudioFileTagEditor,
    ): AudioFileTagEditor
}
