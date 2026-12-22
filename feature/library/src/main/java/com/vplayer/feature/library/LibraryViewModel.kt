package com.vplayer.feature.library

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vplayer.core.data.local.mediastore.MediaPermissionHelper
import com.vplayer.core.data.model.LibrarySyncResult
import com.vplayer.core.data.model.MediaFolder
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.data.model.TrackSortOption
import com.vplayer.core.data.repository.MediaLibraryRepository
import com.vplayer.core.designsystem.R as DsR
import com.vplayer.core.player.engine.AppPreferences
import com.vplayer.core.player.engine.AppPreferencesStore
import com.vplayer.core.player.engine.PlayerController
import com.vplayer.core.player.model.PlayerUiState
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * MVVM ViewModel driving LibraryScreen, Mini Player sync, sorting, search, folders, and playlists.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class LibraryViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val mediaLibraryRepository: MediaLibraryRepository,
    private val playerController: PlayerController,
    private val appPreferencesStore: AppPreferencesStore,
) : ViewModel() {

    private val hasPermission = MutableStateFlow(MediaPermissionHelper.hasAudioReadPermission(context))
    private val isLoading = MutableStateFlow(true)
    private val selectedTab = MutableStateFlow(LibraryTab.TRACKS)
    private val sortOption = MutableStateFlow(TrackSortOption())
    private val searchQuery = MutableStateFlow("")
    private val selectedFolder = MutableStateFlow<MediaFolder?>(null)
    private val isRefreshing = MutableStateFlow(false)
    private val syncError = MutableStateFlow<String?>(null)

    val playerState: StateFlow<PlayerUiState> = playerController.uiState

    val appPreferences: StateFlow<AppPreferences> = appPreferencesStore.preferencesFlow
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = AppPreferences(isRtl = true),
        )

    private val visibleTracks = combine(sortOption, searchQuery) { sort, query ->
        sort to query
    }.flatMapLatest { (sort, query) ->
        if (query.isBlank()) {
            mediaLibraryRepository.observeAudioTracks(sort)
        } else {
            mediaLibraryRepository.searchTracks(query)
        }
    }

    private val activeFolderTracks = selectedFolder.flatMapLatest { folder ->
        if (folder == null) {
            flowOf(emptyList())
        } else {
            mediaLibraryRepository.observeTracksByFolder(folder.path)
        }
    }

    private data class CoreMeta(
        val permitted: Boolean,
        val loading: Boolean,
        val error: String?,
        val refreshing: Boolean,
        val tab: LibraryTab,
        val sort: TrackSortOption,
        val query: String,
    )

    private val metaFlow = combine(
        hasPermission,
        isLoading,
        syncError,
        isRefreshing,
        selectedTab,
        sortOption,
        searchQuery,
    ) { values ->
        CoreMeta(
            permitted = values[0] as Boolean,
            loading = values[1] as Boolean,
            error = values[2] as String?,
            refreshing = values[3] as Boolean,
            tab = values[4] as LibraryTab,
            sort = values[5] as TrackSortOption,
            query = values[6] as String,
        )
    }

    val uiState: StateFlow<LibraryUiState> = combine(
        metaFlow,
        visibleTracks,
        mediaLibraryRepository.observeFolders(),
        mediaLibraryRepository.observePlaylists(),
        combine(selectedFolder, activeFolderTracks) { f, t -> f to t },
    ) { meta, tracks, folders, playlists, (folder, folderTracks) ->
        when {
            !meta.permitted && tracks.isEmpty() -> LibraryUiState.PermissionDenied
            meta.loading -> LibraryUiState.Loading
            meta.error != null && tracks.isEmpty() -> LibraryUiState.Error(meta.error)
            meta.query.isNotBlank() && tracks.isEmpty() && meta.tab == LibraryTab.TRACKS ->
                LibraryUiState.NoSearchResults(meta.query)

            meta.tab == LibraryTab.TRACKS && tracks.isEmpty() && folders.isEmpty() && playlists.isEmpty() ->
                LibraryUiState.Empty

            else -> LibraryUiState.Content(
                selectedTab = meta.tab,
                sortOption = meta.sort,
                searchQuery = meta.query,
                tracks = tracks,
                folders = folders,
                playlists = playlists,
                selectedFolder = folder,
                folderTracks = folderTracks,
                isRefreshing = meta.refreshing,
            )
        }
    }
        .catch { throwable ->
            emit(
                LibraryUiState.Error(
                    throwable.localizedMessage ?: context.getString(DsR.string.lib_state_error_title),
                ),
            )
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = LibraryUiState.Loading,
        )

    init {
        if (hasPermission.value) {
            refreshLibrary(initial = true)
        } else {
            isLoading.value = false
        }
    }

    fun onPermissionResult(granted: Boolean) {
        hasPermission.value = granted
        if (granted) {
            refreshLibrary(initial = true)
        } else {
            isLoading.value = false
        }
    }

    fun refreshLibrary(initial: Boolean = false) {
        val permittedNow = MediaPermissionHelper.hasAudioReadPermission(context)
        hasPermission.value = permittedNow
        if (!permittedNow) {
            isLoading.value = false
            return
        }
        viewModelScope.launch {
            if (initial) isLoading.value = true else isRefreshing.value = true
            syncError.value = null
            when (val result = mediaLibraryRepository.refreshAudioLibrary()) {
                is LibrarySyncResult.Success -> Unit
                is LibrarySyncResult.PermissionDenied -> hasPermission.value = false
                is LibrarySyncResult.Error -> syncError.value = result.message
            }
            isLoading.value = false
            isRefreshing.value = false
        }
    }

    fun selectTab(tab: LibraryTab) {
        if (tab != LibraryTab.FOLDERS) {
            selectedFolder.value = null
        }
        selectedTab.value = tab
    }

    fun updateSortOption(option: TrackSortOption) {
        sortOption.value = option
    }

    fun updateSearchQuery(query: String) {
        searchQuery.value = query
    }

    fun openFolder(folder: MediaFolder) {
        selectedFolder.value = folder
    }

    fun closeFolder() {
        selectedFolder.value = null
    }

    fun playTrack(tracks: List<MediaTrack>, startIndex: Int) {
        val selected = tracks.getOrNull(startIndex) ?: return
        playerController.playTrack(track = selected, queue = tracks)
    }

    fun togglePlayPause() = playerController.togglePlayPause()

    fun skipToNext() = playerController.skipToNext()

    fun setUiVisible(visible: Boolean) = playerController.setUiVisible(visible)

    fun clearPlayerError() = playerController.clearError()

    fun setLayoutDirection(isRtl: Boolean) {
        viewModelScope.launch {
            appPreferencesStore.setRtl(isRtl)
        }
    }

    fun toggleFavorite(track: MediaTrack) {
        viewModelScope.launch {
            mediaLibraryRepository.setFavorite(track.id, !track.isFavorite)
        }
    }

    fun createPlaylist(name: String) {
        val cleaned = name.trim()
        if (cleaned.isEmpty()) return
        viewModelScope.launch {
            mediaLibraryRepository.createPlaylist(cleaned)
        }
    }

    fun addTrackToPlaylist(playlistId: Long, trackId: Long, position: Int) {
        viewModelScope.launch {
            mediaLibraryRepository.addTrackToPlaylist(playlistId, trackId, position)
        }
    }

    fun deletePlaylist(playlistId: Long) {
        viewModelScope.launch {
            mediaLibraryRepository.deletePlaylist(playlistId)
        }
    }

    fun onTrackDeletedFromDevice() {
        refreshLibrary(initial = false)
    }
}
