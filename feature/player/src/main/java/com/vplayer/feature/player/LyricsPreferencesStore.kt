package com.vplayer.feature.player

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.vplayer.core.data.di.IoDispatcher
import com.vplayer.core.data.local.lyrics.LyricsSafFolderProvider
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

private val Context.lyricsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "vplayer_lyrics_prefs",
)

/**
 * Persists Storage Access Framework (SAF) folder tree URIs and per-track manual `.lrc` URIs.
 * Required on Android 11+ where `READ_MEDIA_AUDIO` alone cannot read `.lrc` sidecar files.
 */
@Singleton
class LyricsPreferencesStore @Inject constructor(
    @param:ApplicationContext private val context: Context,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : LyricsSafFolderProvider {
    private val safFoldersKey = stringSetPreferencesKey("saf_lyrics_folder_uris")

    override suspend fun getSafFolderUris(): Set<String> = withContext(ioDispatcher) {
        context.lyricsDataStore.data.first()[safFoldersKey].orEmpty()
    }

    suspend fun addSafFolderUri(treeUri: Uri) = withContext(ioDispatcher) {
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                treeUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
        context.lyricsDataStore.edit { prefs ->
            val current = prefs[safFoldersKey].orEmpty()
            prefs[safFoldersKey] = current + treeUri.toString()
        }
    }

    suspend fun getManualLrcUri(trackId: Long): String? = withContext(ioDispatcher) {
        val key = stringPreferencesKey("manual_lrc_uri_$trackId")
        context.lyricsDataStore.data.first()[key]
    }

    suspend fun saveManualLrcUri(trackId: Long, documentUri: Uri) = withContext(ioDispatcher) {
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                documentUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
        val key = stringPreferencesKey("manual_lrc_uri_$trackId")
        context.lyricsDataStore.edit { prefs ->
            prefs[key] = documentUri.toString()
        }
    }

    suspend fun removeManualLrcUri(trackId: Long) = withContext(ioDispatcher) {
        val key = stringPreferencesKey("manual_lrc_uri_$trackId")
        context.lyricsDataStore.edit { prefs ->
            prefs.remove(key)
        }
    }

    suspend fun isLyricsDismissed(trackId: Long): Boolean = withContext(ioDispatcher) {
        val key = androidx.datastore.preferences.core.booleanPreferencesKey("lyrics_dismissed_$trackId")
        context.lyricsDataStore.data.first()[key] ?: false
    }

    suspend fun setLyricsDismissed(trackId: Long, dismissed: Boolean) = withContext(ioDispatcher) {
        val key = androidx.datastore.preferences.core.booleanPreferencesKey("lyrics_dismissed_$trackId")
        context.lyricsDataStore.edit { prefs ->
            if (dismissed) {
                prefs[key] = true
            } else {
                prefs.remove(key)
            }
        }
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class LyricsSafFolderBindingsModule {
    @Binds
    @Singleton
    abstract fun bindLyricsSafFolderProvider(
        impl: LyricsPreferencesStore,
    ): LyricsSafFolderProvider
}

