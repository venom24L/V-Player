package com.vplayer.feature.library

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.net.Uri
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vplayer.core.data.local.lyrics.LyricsSafFolderProvider
import com.vplayer.core.data.local.mediastore.AudioFileEditFailureKind
import com.vplayer.core.data.local.mediastore.AudioFileUpdateResult
import com.vplayer.core.data.local.mediastore.AudioRecoveryManager
import com.vplayer.core.data.local.mediastore.AudioScanner
import com.vplayer.core.data.local.mediastore.MediaPermissionHelper
import com.vplayer.core.data.local.mediastore.MediaStoreChangeObserver
import com.vplayer.core.data.local.mediastore.RecoveryCandidate
import com.vplayer.core.data.logging.AppErrorLog
import com.vplayer.core.data.model.LibrarySyncResult
import com.vplayer.core.data.model.MediaAlbum
import com.vplayer.core.data.model.MediaArtist
import com.vplayer.core.data.model.MediaFolder
import com.vplayer.core.data.model.MediaGrouping
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.data.model.MediaTrackSource
import com.vplayer.core.data.model.MostPlayedTrack
import com.vplayer.core.data.model.PlaybackSource
import com.vplayer.core.data.model.Playlist
import com.vplayer.core.data.model.SortDirection
import com.vplayer.core.data.model.TrackSortBy
import com.vplayer.core.data.model.TrackSortOption
import com.vplayer.core.data.repository.MediaLibraryRepository
import com.vplayer.core.designsystem.R as DsR
import com.vplayer.core.player.engine.ActiveTrackPlaybackSnapshot
import com.vplayer.core.player.engine.AppLanguage
import com.vplayer.core.player.engine.AppPreferences
import com.vplayer.core.player.engine.AppPreferencesStore
import com.vplayer.core.player.engine.AppThemeStyle
import com.vplayer.core.player.engine.PlayerController
import com.vplayer.core.player.model.PlayerUiState
import com.vplayer.core.player.widget.PlaybackWidgetUpdater
import com.vplayer.core.player.widget.WidgetPlaybackStore
import kotlinx.coroutines.flow.asStateFlow
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * MVVM ViewModel driving LibraryScreen, Mini Player sync, sorting, search,
 * artists, albums, folders, and playlists.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class LibraryViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val mediaLibraryRepository: MediaLibraryRepository,
    private val playerController: PlayerController,
    private val appPreferencesStore: AppPreferencesStore,
    private val mediaStoreChangeObserver: MediaStoreChangeObserver,
    private val widgetPlaybackStore: WidgetPlaybackStore,
    private val playbackWidgetUpdater: PlaybackWidgetUpdater,
    private val lyricsSafFolderProvider: LyricsSafFolderProvider,
    private val audioRecoveryManager: AudioRecoveryManager,
) : ViewModel() {

    private var refreshJob: Job? = null
    private var resumeFollowUpJob: Job? = null
    private var lyricsScanJob: Job? = null
    private var pendingLyricsRescan = false
    private var pendingFollowUpRefresh = false
    private var pendingRefreshAfterFileEdit = false
    private var hasCompletedInitialResume = false
    private var isForegroundResumed = false
    private val pendingTrashTracksLock = Any()
    private var pendingTrashTracks: List<MediaTrack> = emptyList()

    data class PendingFileTitleEdit(
        val track: MediaTrack,
        val newTitle: String,
        val fontKey: String?,
        val pickedCoverUri: String? = null,
        val removeCover: Boolean = false,
        val edgeSoftness: Float? = null,
        val renameFile: Boolean = false,
    )
    data class RecoveryUiEvent(
        val exportedCount: Int,
        val failedCount: Int,
    )

    data class PendingRecoverableEditAction(
        val intentSender: IntentSender,
        val track: MediaTrack,
        val newTitle: String,
        val fontKey: String?,
        val pickedCoverUri: String? = null,
        val removeCover: Boolean = false,
        val edgeSoftness: Float? = null,
        val permissionTargetUri: String? = null,
        val backupFilePath: String? = null,
        val donorTrackIds: List<Long> = emptyList(),
        val renameFile: Boolean = false,
        val pendingMetadataValues: android.content.ContentValues? = null,
        val pendingDateModifiedSec: Long = 0L,
        val pendingDateAddedSec: Long = 0L,
        val pendingExpectedTitle: String = "",
        val pendingExpectedFileName: String = "",
        val pendingExpectedSizeBytes: Long = 0L,
        val pendingClearIsPending: Boolean = false,
        val pendingWorkingFilePath: String? = null,
        val pendingBeforeLastModifiedMs: Long = 0L,
        val pendingCandidatePaths: List<String> = emptyList(),
        val pendingWriteBeforeCommit: Boolean = false,
    )

    private var pendingFileTitleEdit: PendingFileTitleEdit? = null
    private val _fileEditMessageResId = MutableStateFlow<Int?>(null)
    val fileEditMessageResId: StateFlow<Int?> = _fileEditMessageResId.asStateFlow()
    private val _pendingRecoverableEdit = MutableStateFlow<PendingRecoverableEditAction?>(null)
    val pendingRecoverableEdit: StateFlow<PendingRecoverableEditAction?> = _pendingRecoverableEdit.asStateFlow()

    private val _recoveryState = MutableStateFlow(RecoveryUiState())
    val recoveryState: StateFlow<RecoveryUiState> = _recoveryState.asStateFlow()
    private val _recoveryEvent = MutableStateFlow<RecoveryUiEvent?>(null)
    val recoveryEvent: StateFlow<RecoveryUiEvent?> = _recoveryEvent.asStateFlow()

    private val hasPermission = MutableStateFlow(MediaPermissionHelper.hasAudioReadPermission(context))
    private val isLoading = MutableStateFlow(true)
    private val selectedTab = MutableStateFlow(LibraryTab.TRACKS)
    private val sortOption = MutableStateFlow(TrackSortOption())
    private val searchQuery = MutableStateFlow("")
    private val artistSearchQuery = MutableStateFlow("")
    private val selectedArtistKey = MutableStateFlow<String?>(null)
    private val selectedAlbumKey = MutableStateFlow<String?>(null)
    private val selectedFolder = MutableStateFlow<MediaFolder?>(null)
    private val selectedPlaylistId = MutableStateFlow<Long?>(null)
    private val isFavoritesPlaylistSelected = MutableStateFlow(false)
    private val isMostPlayedPlaylistSelected = MutableStateFlow(false)
    private val isWithLyricsPlaylistSelected = MutableStateFlow(false)
    private val isRecentlyPlayedPlaylistSelected = MutableStateFlow(false)
    private val isScanningLyrics = MutableStateFlow(false)
    private val isRefreshing = MutableStateFlow(false)
    private val syncError = MutableStateFlow<String?>(null)

    // Persistent scroll states retained in ViewModel across tab switches, detail navigation,
    // full player presentation, and settings overlay dismissal without reloading lists.
    val tracksListState = LazyListState()
    val playlistsListState = LazyListState()
    val foldersListState = LazyListState()
    val artistsListState = LazyListState()
    val albumsListState = LazyListState()
    var artistDetailListState by mutableStateOf(LazyListState())
        private set
    var albumDetailListState by mutableStateOf(LazyListState())
        private set
    var folderDetailListState by mutableStateOf(LazyListState())
        private set
    var playlistDetailListState by mutableStateOf(LazyListState())
        private set
    var favoritesDetailListState by mutableStateOf(LazyListState())
        private set
    var mostPlayedDetailListState by mutableStateOf(LazyListState())
        private set
    var withLyricsDetailListState by mutableStateOf(LazyListState())
        private set
    var recentlyPlayedDetailListState by mutableStateOf(LazyListState())
        private set
    private var lastArtistDetailKey: String? = null
    private var lastAlbumDetailKey: String? = null
    private var lastFolderDetailPath: String? = null
    private var lastPlaylistDetailId: Long? = null

    val settingsHubScrollState = ScrollState(0)
    val settingsLanguageListState = LazyListState()
    val settingsFilesListState = LazyListState()
    val settingsRecoveryListState = LazyListState()
    val settingsPlaybackListState = LazyListState()
    val settingsPlayTimeListState = LazyListState()
    val settingsErrorLogVerticalScrollState = ScrollState(0)
    val settingsErrorLogHorizontalScrollState = ScrollState(0)
    val hiddenFilesListState = LazyListState()
    val recentlyDeletedListState = LazyListState()

    val playerState: StateFlow<PlayerUiState> = playerController.uiState

    private val _preferencesLoaded = MutableStateFlow(false)
    val preferencesLoaded: StateFlow<Boolean> = _preferencesLoaded

    val appPreferences: StateFlow<AppPreferences> = appPreferencesStore.preferencesFlow
        .map { prefs ->
            _preferencesLoaded.value = true
            prefs
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = AppPreferences(isRtl = true),
        )

    private val filterFlags = appPreferences
        .map { it.showShortAudio to it.showSystemHiddenFiles }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = false to false,
        )

    val hiddenTracks: StateFlow<List<MediaTrack>> = mediaLibraryRepository.observeHiddenTracks()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = emptyList(),
        )

    val trashedTracks: StateFlow<List<MediaTrack>> = mediaLibraryRepository.observeTrashedTracks()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = emptyList(),
        )

    private val visibleTracks = combine(sortOption, searchQuery, filterFlags) { sort, query, flags ->
        Triple(sort, query, flags)
    }.flatMapLatest { (sort, query, flags) ->
        val (includeShort, includeSystemHidden) = flags
        if (query.isBlank()) {
            mediaLibraryRepository.observeAudioTracks(
                sortOption = sort,
                includeShortAudio = includeShort,
                includeSystemHidden = includeSystemHidden,
            )
        } else {
            mediaLibraryRepository.searchTracks(
                query = query,
                includeShortAudio = includeShort,
                includeSystemHidden = includeSystemHidden,
            )
        }
    }

    private data class CollectionData(
        val allTracks: List<MediaTrack>,
        val artists: List<MediaArtist>,
        val artistTracksMap: Map<String, List<MediaTrack>>,
        val albums: List<MediaAlbum>,
        val albumTracksMap: Map<String, List<MediaTrack>>,
    )

    // Single Room subscription for both Artists and Albums grouping (zero extra DB queries/migrations).
    private val collectionDataFlow = filterFlags.flatMapLatest { (includeShort, includeSystemHidden) ->
        mediaLibraryRepository.observeAudioTracks(
            sortOption = TrackSortOption(),
            includeShortAudio = includeShort,
            includeSystemHidden = includeSystemHidden,
        )
    }.map { allTracks ->
        val (artists, artistMap) = MediaGrouping.groupByArtist(allTracks)
        val (albums, albumMap) = MediaGrouping.groupByAlbum(allTracks)
        CollectionData(
            allTracks = allTracks,
            artists = artists,
            artistTracksMap = artistMap,
            albums = albums,
            albumTracksMap = albumMap,
        )
    }

    private val activeFolderTracks = combine(selectedFolder, filterFlags) { folder, flags ->
        folder to flags
    }.flatMapLatest { (folder, flags) ->
        if (folder == null) {
            flowOf(emptyList())
        } else {
            mediaLibraryRepository.observeTracksByFolder(
                folderPath = folder.path,
                includeShortAudio = flags.first,
                includeSystemHidden = flags.second,
            )
        }
    }

    private val activePlaylistTracks = selectedPlaylistId.flatMapLatest { playlistId ->
        if (playlistId == null) {
            flowOf(emptyList())
        } else {
            mediaLibraryRepository.observePlaylistTracks(playlistId)
        }
    }

    private data class FoldersPlaylistsFavorites(
        val folders: List<MediaFolder>,
        val playlists: List<Playlist>,
        val favoriteTracks: List<MediaTrack>,
        val mostPlayedTracks: List<MostPlayedTrack>,
        val tracksWithLyrics: List<MediaTrack>,
        val recentlyPlayedTracks: List<MostPlayedTrack>,
    )

    private val favoriteTracksFlow = filterFlags.flatMapLatest { (includeShort, includeSystemHidden) ->
        mediaLibraryRepository.observeFavoriteTracks(
            includeShortAudio = includeShort,
            includeSystemHidden = includeSystemHidden,
        )
    }

    private val mostPlayedTracksFlow = filterFlags.flatMapLatest { (includeShort, includeSystemHidden) ->
        mediaLibraryRepository.observeMostPlayedWithCounts(
            limit = 100,
            includeShortAudio = includeShort,
            includeSystemHidden = includeSystemHidden,
        )
    }

    private val tracksWithLyricsFlow = filterFlags.flatMapLatest { (includeShort, includeSystemHidden) ->
        mediaLibraryRepository.observeTracksWithLyrics(
            includeShortAudio = includeShort,
            includeSystemHidden = includeSystemHidden,
        )
    }

    private val recentlyPlayedTracksFlow = filterFlags.flatMapLatest { (includeShort, includeSystemHidden) ->
        mediaLibraryRepository.observeRecentlyPlayedTracks(
            limit = 100,
            includeShortAudio = includeShort,
            includeSystemHidden = includeSystemHidden,
        )
    }

    private val smartPlaylistDataFlow = combine(
        mostPlayedTracksFlow,
        tracksWithLyricsFlow,
        recentlyPlayedTracksFlow,
    ) { mostPlayed, withLyrics, recentlyPlayed ->
        Triple(mostPlayed, withLyrics, recentlyPlayed)
    }

    private val foldersAndPlaylists = combine(
        filterFlags.flatMapLatest { (includeShort, includeSystemHidden) ->
            mediaLibraryRepository.observeFolders(
                includeShortAudio = includeShort,
                includeSystemHidden = includeSystemHidden,
            )
        },
        mediaLibraryRepository.observePlaylists(),
        favoriteTracksFlow,
        smartPlaylistDataFlow,
    ) { folders, playlists, favoriteTracks, smartData ->
        FoldersPlaylistsFavorites(
            folders = folders,
            playlists = playlists,
            favoriteTracks = favoriteTracks,
            mostPlayedTracks = smartData.first,
            tracksWithLyrics = smartData.second,
            recentlyPlayedTracks = smartData.third,
        )
    }

    private data class CoreMeta(
        val permitted: Boolean,
        val loading: Boolean,
        val error: String?,
        val refreshing: Boolean,
        val tab: LibraryTab,
        val sort: TrackSortOption,
        val query: String,
        val artistQuery: String,
    )

    private val metaFlow = combine(
        hasPermission,
        isLoading,
        syncError,
        isRefreshing,
        selectedTab,
        sortOption,
        searchQuery,
        artistSearchQuery,
    ) { values ->
        CoreMeta(
            permitted = values[0] as Boolean,
            loading = values[1] as Boolean,
            error = values[2] as String?,
            refreshing = values[3] as Boolean,
            tab = values[4] as LibraryTab,
            sort = values[5] as TrackSortOption,
            query = values[6] as String,
            artistQuery = values[7] as String,
        )
    }

    private val smartSelectionFlagsFlow = combine(
        isFavoritesPlaylistSelected,
        isMostPlayedPlaylistSelected,
        isWithLyricsPlaylistSelected,
        isRecentlyPlayedPlaylistSelected,
        isScanningLyrics,
    ) { favoritesSelected, mostPlayedSelected, withLyricsSelected, recentlyPlayedSelected, scanningLyrics ->
        SmartSelectionFlags(
            favoritesSelected = favoritesSelected,
            mostPlayedSelected = mostPlayedSelected,
            withLyricsSelected = withLyricsSelected,
            recentlyPlayedSelected = recentlyPlayedSelected,
            scanningLyrics = scanningLyrics,
        )
    }

    private data class SmartSelectionFlags(
        val favoritesSelected: Boolean,
        val mostPlayedSelected: Boolean,
        val withLyricsSelected: Boolean,
        val recentlyPlayedSelected: Boolean,
        val scanningLyrics: Boolean,
    )

    @Suppress("UNCHECKED_CAST")
    private val selectionFlow = combine(
        selectedArtistKey,
        selectedAlbumKey,
        selectedFolder,
        activeFolderTracks,
        selectedPlaylistId,
        activePlaylistTracks,
        smartSelectionFlagsFlow,
    ) { values ->
        val smart = values[6] as SmartSelectionFlags
        SelectionState(
            artistKey = values[0] as String?,
            albumKey = values[1] as String?,
            folder = values[2] as MediaFolder?,
            folderTracks = values[3] as List<MediaTrack>,
            playlistId = values[4] as Long?,
            playlistTracks = values[5] as List<MediaTrack>,
            favoritesSelected = smart.favoritesSelected,
            mostPlayedSelected = smart.mostPlayedSelected,
            withLyricsSelected = smart.withLyricsSelected,
            recentlyPlayedSelected = smart.recentlyPlayedSelected,
            scanningLyrics = smart.scanningLyrics,
        )
    }

    private data class SelectionState(
        val artistKey: String?,
        val albumKey: String?,
        val folder: MediaFolder?,
        val folderTracks: List<MediaTrack>,
        val playlistId: Long?,
        val playlistTracks: List<MediaTrack>,
        val favoritesSelected: Boolean,
        val mostPlayedSelected: Boolean,
        val withLyricsSelected: Boolean,
        val recentlyPlayedSelected: Boolean,
        val scanningLyrics: Boolean,
    )

    val uiState: StateFlow<LibraryUiState> = combine(
        metaFlow,
        visibleTracks,
        collectionDataFlow,
        foldersAndPlaylists,
        selectionFlow,
    ) { meta, tracks, collections, bundle, selection ->
        val folders = bundle.folders
        val playlists = bundle.playlists
        val favoriteTracks = bundle.favoriteTracks
        when {
            !meta.permitted && tracks.isEmpty() -> LibraryUiState.PermissionDenied
            meta.loading -> LibraryUiState.Loading
            meta.error != null && tracks.isEmpty() -> LibraryUiState.Error(meta.error)
            meta.query.isNotBlank() && tracks.isEmpty() && meta.tab == LibraryTab.TRACKS ->
                LibraryUiState.NoSearchResults(meta.query)

            meta.tab == LibraryTab.TRACKS && tracks.isEmpty() && folders.isEmpty() && playlists.isEmpty() ->
                LibraryUiState.Empty

            else -> {
                val activeArtist = selection.artistKey?.let { key ->
                    collections.artists.firstOrNull { it.key == key }
                }
                val activeArtistTracks = activeArtist?.let {
                    collections.artistTracksMap[it.key].orEmpty()
                }.orEmpty()

                val activeAlbum = selection.albumKey?.let { key ->
                    collections.albums.firstOrNull { it.key == key }
                }
                val activeAlbumTracks = activeAlbum?.let {
                    collections.albumTracksMap[it.key].orEmpty()
                }.orEmpty()

                val activePlaylist = if (
                    selection.favoritesSelected ||
                    selection.mostPlayedSelected ||
                    selection.withLyricsSelected ||
                    selection.recentlyPlayedSelected
                ) {
                    null
                } else {
                    selection.playlistId?.let { id -> playlists.firstOrNull { it.id == id } }
                }
                val activePlaylistTracks = if (activePlaylist != null) {
                    selection.playlistTracks
                } else {
                    emptyList()
                }

                val trimmedArtistQuery = meta.artistQuery.trim()
                val filteredArtists = if (trimmedArtistQuery.isEmpty()) {
                    collections.artists
                } else {
                    val unknownLabel = context.getString(DsR.string.lib_unknown_label)
                    collections.artists.filter { artist ->
                        val displayName = if (artist.isUnknown) unknownLabel else artist.name
                        displayName.contains(trimmedArtistQuery, ignoreCase = true) ||
                            artist.name.contains(trimmedArtistQuery, ignoreCase = true)
                    }
                }
                val sortedAllTracks = if (meta.query.isBlank()) {
                    tracks
                } else {
                    sortTracksByOption(collections.allTracks, meta.sort)
                }

                LibraryUiState.Content(
                    selectedTab = meta.tab,
                    sortOption = meta.sort,
                    searchQuery = meta.query,
                    artistSearchQuery = meta.artistQuery,
                    tracks = tracks,
                    artists = filteredArtists,
                    albums = collections.albums,
                    folders = folders,
                    playlists = playlists,
                    favoriteTracks = favoriteTracks,
                    mostPlayedTracks = bundle.mostPlayedTracks,
                    tracksWithLyrics = bundle.tracksWithLyrics,
                    recentlyPlayedTracks = bundle.recentlyPlayedTracks,
                    selectedArtist = activeArtist,
                    artistTracks = activeArtistTracks,
                    selectedAlbum = activeAlbum,
                    albumTracks = activeAlbumTracks,
                    selectedFolder = selection.folder,
                    folderTracks = selection.folderTracks,
                    selectedPlaylist = activePlaylist,
                    playlistTracks = activePlaylistTracks,
                    isFavoritesPlaylistSelected = selection.favoritesSelected && meta.tab == LibraryTab.PLAYLISTS,
                    isMostPlayedPlaylistSelected = selection.mostPlayedSelected && meta.tab == LibraryTab.PLAYLISTS,
                    isWithLyricsPlaylistSelected = selection.withLyricsSelected && meta.tab == LibraryTab.PLAYLISTS,
                    isRecentlyPlayedPlaylistSelected = selection.recentlyPlayedSelected && meta.tab == LibraryTab.PLAYLISTS,
                    isScanningLyrics = selection.scanningLyrics,
                    allAudioTracks = sortedAllTracks,
                    isRefreshing = meta.refreshing,
                )
            }
        }
    }
        .catch { throwable ->
            AppErrorLog.record(
                tag = "LibraryViewModel.uiState",
                message = "Library UI flow error",
                throwable = throwable,
            )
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
        val launchStartMs = android.os.SystemClock.elapsedRealtime()
        viewModelScope.launch {
            val saved = runCatching { appPreferencesStore.preferencesFlow.first() }.getOrNull()
            if (saved != null) {
                val restoredSortBy = TrackSortBy.entries.firstOrNull { it.name == saved.sortByKey }
                    ?: TrackSortBy.DATE_ADDED
                val restoredDirection = SortDirection.entries.firstOrNull { it.name == saved.sortDirectionKey }
                    ?: SortDirection.DESC
                sortOption.value = TrackSortOption(sortBy = restoredSortBy, direction = restoredDirection)
            }
        }
        // Display Room cache immediately on launch before background incremental sync runs.
        viewModelScope.launch {
            val initialCached = runCatching {
                mediaLibraryRepository.observeAudioTracks(
                    sortOption = sortOption.value,
                    includeShortAudio = appPreferences.value.showShortAudio,
                    includeSystemHidden = appPreferences.value.showSystemHiddenFiles,
                ).first()
            }.getOrDefault(emptyList())
            val elapsedMs = (android.os.SystemClock.elapsedRealtime() - launchStartMs).coerceAtLeast(0L)
            AppErrorLog.info(
                tag = "LibraryLoad",
                message = "roomFirstLoadMs=$elapsedMs count=${initialCached.size}",
            )
            if (initialCached.isNotEmpty() || !hasPermission.value) {
                isLoading.value = false
            }
        }
        if (!hasPermission.value) {
            isLoading.value = false
        }
        // Wait for the real persisted DataStore preferences before launching the initial scan so
        // showShortAudio, showSystemHiddenFiles, and safHiddenTreeUris are honored on cold start
        // (and never skipped in favor of default false/empty values).
        viewModelScope.launch {
            var previousConfig: Triple<Boolean, Boolean, Set<String>>? = null
            appPreferencesStore.preferencesFlow
                .map { Triple(it.showShortAudio, it.showSystemHiddenFiles, it.safHiddenTreeUris) }
                .distinctUntilChanged()
                .collect { config ->
                    val prev = previousConfig
                    previousConfig = config
                    val shouldRefresh = when {
                        prev == null -> hasPermission.value || (config.second && config.third.isNotEmpty())
                        !prev.first && config.first -> true
                        !prev.second && config.second && config.third.isNotEmpty() -> true
                        config.second && (config.third - prev.third).isNotEmpty() -> true
                        else -> false
                    }
                    if (shouldRefresh) {
                        refreshLibrary(
                            initial = false,
                            silent = true,
                            includeShortOverride = config.first,
                            includeSystemHiddenOverride = config.second,
                            safTreeUrisOverride = config.third,
                        )
                        if (prev == null && isForegroundResumed) {
                            scheduleResumeFollowUp()
                        }
                    }
                }
        }
        // Automatically copy any unexported backups in filesDir/vplayer_edit_backups
        // to Music/V-Player Recovered off the main thread without deleting backups.
        viewModelScope.launch {
            val exportResult = runCatching { audioRecoveryManager.exportEditBackupsToRecoveredFolder() }
                .onFailure { t ->
                    AppErrorLog.warn("LibraryViewModel.recovery", "Auto backup export failed", t)
                }
                .getOrNull()
            if (exportResult != null && exportResult.exportedCount > 0) {
                AppErrorLog.info(
                    tag = "LibraryViewModel.recovery",
                    message = "Auto-exported ${exportResult.exportedCount} backup file(s) to Music/V-Player Recovered (backups retained)",
                )
                if (hasPermission.value) {
                    refreshLibrary(initial = false, silent = true)
                }
            }
        }
        viewModelScope.launch {
            mediaLibraryRepository.isFileEditInProgress.collect { inProgress ->
                if (!inProgress && pendingRefreshAfterFileEdit) {
                    pendingRefreshAfterFileEdit = false
                    refreshLibrary(initial = false, silent = true)
                }
            }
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

    fun onOnboardingPermissionsFinished(audioGranted: Boolean) {
        viewModelScope.launch {
            appPreferencesStore.setOnboardingPermissionsCompleted(true)
        }
        onPermissionResult(audioGranted)
    }

    fun setBatteryOptimizationPromptDismissed(dismissed: Boolean = true) {
        viewModelScope.launch {
            appPreferencesStore.setBatteryOptimizationPromptDismissed(dismissed)
        }
    }

    fun onForegroundResumed() {
        isForegroundResumed = true
        mediaStoreChangeObserver.start(viewModelScope) {
            if (mediaLibraryRepository.isFileEditInProgress.value) {
                pendingRefreshAfterFileEdit = true
                AppErrorLog.info("LibrarySync", "Deferred MediaStoreChangeObserver sync while file edit is active")
                return@start
            }
            refreshLibrary(initial = false, silent = true)
        }
        if (!hasCompletedInitialResume) {
            hasCompletedInitialResume = true
            // Initial scan is triggered once persisted preferences load; still run a bounded
            // foreground catch-up check in case MediaStore is mid-indexing at launch.
            if (hasPermission.value) {
                scheduleResumeFollowUp()
            }
            return
        }
        // Check for files added, deleted, or renamed while the app was in background.
        refreshLibrary(initial = false, silent = true)
        if (hasPermission.value) {
            scheduleResumeFollowUp()
        }
    }

    fun onForegroundPaused() {
        isForegroundResumed = false
        resumeFollowUpJob?.cancel()
        resumeFollowUpJob = null
        mediaStoreChangeObserver.stop()
    }

    private fun scheduleResumeFollowUp() {
        resumeFollowUpJob?.cancel()
        resumeFollowUpJob = viewModelScope.launch {
            delay(com.vplayer.core.data.local.mediastore.ChangeDebouncer.DEFAULT_FOLLOW_UP_DELAY_MS)
            if (isForegroundResumed && hasPermission.value) {
                refreshLibrary(initial = false, silent = true)
            }
        }
    }

    override fun onCleared() {
        isForegroundResumed = false
        resumeFollowUpJob?.cancel()
        resumeFollowUpJob = null
        mediaStoreChangeObserver.stop()
        super.onCleared()
    }

    fun refreshLibrary(
        initial: Boolean = false,
        silent: Boolean = false,
        includeShortOverride: Boolean? = null,
        includeSystemHiddenOverride: Boolean? = null,
        safTreeUrisOverride: Set<String>? = null,
    ) {
        val permittedNow = MediaPermissionHelper.hasAudioReadPermission(context)
        hasPermission.value = permittedNow
        val prefsSnapshot = appPreferences.value
        val includeShort = includeShortOverride ?: prefsSnapshot.showShortAudio
        val includeSystemHidden = includeSystemHiddenOverride ?: prefsSnapshot.showSystemHiddenFiles
        val safTreeUris = safTreeUrisOverride ?: prefsSnapshot.safHiddenTreeUris

        if (!permittedNow) {
            isLoading.value = false
            // Still check any cached video URIs and SAF hidden folders safely even without audio permission.
            viewModelScope.launch {
                if (includeSystemHidden && safTreeUris.isNotEmpty()) {
                    mediaLibraryRepository.refreshSafHiddenAudio(safTreeUris)
                }
                mediaLibraryRepository.refreshCachedVideoTracks()
            }
            return
        }
        if (mediaLibraryRepository.isFileEditInProgress.value) {
            pendingRefreshAfterFileEdit = true
            AppErrorLog.info("LibrarySync", "Deferred refreshLibrary while file edit is active")
            return
        }
        if (refreshJob?.isActive == true) {
            pendingFollowUpRefresh = true
            return
        }
        refreshJob = viewModelScope.launch {
            var runInitial = initial
            var runSilent = silent
            var runIncludeShort = includeShort
            var runIncludeSystemHidden = includeSystemHidden
            var runSafTreeUris = safTreeUris
            do {
                pendingFollowUpRefresh = false
                if (!runSilent) {
                    if (runInitial) isLoading.value = true else isRefreshing.value = true
                    syncError.value = null
                }
                when (
                    val result = mediaLibraryRepository.refreshAudioLibrary(
                        includeShortAudio = runIncludeShort,
                        pendingTrashIds = currentPendingTrashIds(),
                    )
                ) {
                    is LibrarySyncResult.Success -> Unit
                    is LibrarySyncResult.PermissionDenied -> hasPermission.value = false
                    is LibrarySyncResult.Error -> {
                        AppErrorLog.record(
                            tag = "LibraryViewModel.refresh",
                            message = "Audio library sync error: ${result.message}",
                            throwable = result.cause,
                        )
                        if (!runSilent) syncError.value = result.message
                    }
                }
                if (runIncludeSystemHidden && runSafTreeUris.isNotEmpty()) {
                    mediaLibraryRepository.refreshSafHiddenAudio(runSafTreeUris)
                }
                mediaLibraryRepository.refreshCachedVideoTracks()
                isLoading.value = false
                isRefreshing.value = false
                scheduleLyricsScan()
                runInitial = false
                runSilent = true
                val latestPrefs = appPreferences.value
                runIncludeShort = latestPrefs.showShortAudio
                runIncludeSystemHidden = latestPrefs.showSystemHiddenFiles
                runSafTreeUris = latestPrefs.safHiddenTreeUris
            } while (pendingFollowUpRefresh)
        }
    }

    /**
     * Triggers an incremental batched background scan for `.lrc` sidecar files, embedded lyrics,
     * and saved DB lyrics strictly on the repository's IO dispatcher (never on the main thread).
     */
    fun scheduleLyricsScan() {
        if (lyricsScanJob?.isActive == true) {
            pendingLyricsRescan = true
            return
        }
        lyricsScanJob = viewModelScope.launch {
            do {
                pendingLyricsRescan = false
                isScanningLyrics.value = true
                runCatching {
                    val safFolders = lyricsSafFolderProvider.getSafFolderUris()
                    mediaLibraryRepository.scanLibraryLyrics(safFolderUris = safFolders)
                }.onFailure { throwable ->
                    AppErrorLog.record(
                        tag = "LibraryViewModel.lyricsScan",
                        message = "Background lyrics scan error",
                        throwable = throwable,
                    )
                }
                isScanningLyrics.value = false
            } while (pendingLyricsRescan)
        }
    }

    fun selectTab(tab: LibraryTab) {
        if (tab != LibraryTab.FOLDERS) selectedFolder.value = null
        if (tab != LibraryTab.ARTISTS) selectedArtistKey.value = null
        if (tab != LibraryTab.ALBUMS) selectedAlbumKey.value = null
        if (tab != LibraryTab.PLAYLISTS) {
            selectedPlaylistId.value = null
            isFavoritesPlaylistSelected.value = false
            isMostPlayedPlaylistSelected.value = false
            isWithLyricsPlaylistSelected.value = false
            isRecentlyPlayedPlaylistSelected.value = false
        }
        selectedTab.value = tab
        if (!tab.isComingSoon) {
            viewModelScope.launch {
                appPreferencesStore.setSelectedTabKey(tab.name)
            }
        }
    }

    fun updateSortOption(option: TrackSortOption) {
        sortOption.value = option
        viewModelScope.launch {
            appPreferencesStore.setSortOption(option.sortBy.name, option.direction.name)
        }
    }

    fun updateSearchQuery(query: String) {
        searchQuery.value = query
    }

    fun updateArtistSearchQuery(query: String) {
        artistSearchQuery.value = query
    }

    fun scanRecoverableAudio() {
        if (_recoveryState.value.isScanning || _recoveryState.value.isRecovering) return
        _recoveryState.value = _recoveryState.value.copy(isScanning = true)
        viewModelScope.launch {
            val found = runCatching { audioRecoveryManager.scanRecoverableAudio() }
                .onFailure { t ->
                    AppErrorLog.warn("LibraryViewModel.recovery", "Recovery scan failed", t)
                }
                .getOrDefault(emptyList())
            _recoveryState.value = _recoveryState.value.copy(
                isScanning = false,
                hasScanned = true,
                candidates = found,
            )
        }
    }

    fun recoverCandidates(candidates: List<RecoveryCandidate>) {
        if (candidates.isEmpty() || _recoveryState.value.isRecovering) return
        _recoveryState.value = _recoveryState.value.copy(isRecovering = true)
        viewModelScope.launch {
            val exportResult = runCatching { audioRecoveryManager.recoverToMusicFolder(candidates) }
                .onFailure { t ->
                    AppErrorLog.warn("LibraryViewModel.recovery", "Recovery export failed", t)
                }
                .getOrElse {
                    com.vplayer.core.data.local.mediastore.RecoveryExportResult(
                        exportedCount = 0,
                        failedCount = candidates.size,
                        exportedUris = emptyList(),
                    )
                }
            _recoveryState.value = _recoveryState.value.copy(
                isRecovering = false,
                lastExportedCount = exportResult.exportedCount,
                lastFailedCount = exportResult.failedCount,
            )
            _recoveryEvent.value = RecoveryUiEvent(
                exportedCount = exportResult.exportedCount,
                failedCount = exportResult.failedCount,
            )
            if (exportResult.exportedCount > 0) {
                refreshLibrary(initial = false, silent = false)
            }
        }
    }

    fun clearRecoveryEvent() {
        _recoveryEvent.value = null
    }

    private fun sortTracksByOption(
        tracks: List<MediaTrack>,
        option: TrackSortOption,
    ): List<MediaTrack> = when (option.sortBy) {
        TrackSortBy.NAME -> if (option.direction == SortDirection.ASC) {
            tracks.sortedBy { it.title.lowercase() }
        } else {
            tracks.sortedByDescending { it.title.lowercase() }
        }
        TrackSortBy.DATE_ADDED -> if (option.direction == SortDirection.ASC) {
            tracks.sortedWith(compareBy<MediaTrack> { it.dateAddedSec }.thenBy { it.id })
        } else {
            tracks.sortedWith(compareByDescending<MediaTrack> { it.dateAddedSec }.thenByDescending { it.id })
        }
        TrackSortBy.DURATION -> if (option.direction == SortDirection.ASC) {
            tracks.sortedWith(compareBy<MediaTrack> { it.durationMs }.thenBy { it.id })
        } else {
            tracks.sortedWith(compareByDescending<MediaTrack> { it.durationMs }.thenByDescending { it.id })
        }
        TrackSortBy.SIZE -> if (option.direction == SortDirection.ASC) {
            tracks.sortedWith(compareBy<MediaTrack> { it.sizeBytes }.thenBy { it.id })
        } else {
            tracks.sortedWith(compareByDescending<MediaTrack> { it.sizeBytes }.thenByDescending { it.id })
        }
    }

    fun openArtist(artist: MediaArtist) {
        if (lastArtistDetailKey != artist.key) {
            lastArtistDetailKey = artist.key
            artistDetailListState = LazyListState()
        }
        selectedArtistKey.value = artist.key
    }

    fun closeArtist() {
        selectedArtistKey.value = null
    }

    fun openAlbum(album: MediaAlbum) {
        if (lastAlbumDetailKey != album.key) {
            lastAlbumDetailKey = album.key
            albumDetailListState = LazyListState()
        }
        selectedAlbumKey.value = album.key
    }

    fun closeAlbum() {
        selectedAlbumKey.value = null
    }

    fun openFolder(folder: MediaFolder) {
        if (lastFolderDetailPath != folder.path) {
            lastFolderDetailPath = folder.path
            folderDetailListState = LazyListState()
        }
        selectedFolder.value = folder
    }

    fun closeFolder() {
        selectedFolder.value = null
    }

    fun openPlaylist(playlist: Playlist) {
        isFavoritesPlaylistSelected.value = false
        isMostPlayedPlaylistSelected.value = false
        isWithLyricsPlaylistSelected.value = false
        isRecentlyPlayedPlaylistSelected.value = false
        if (lastPlaylistDetailId != playlist.id) {
            lastPlaylistDetailId = playlist.id
            playlistDetailListState = LazyListState()
        }
        selectedPlaylistId.value = playlist.id
    }

    fun closePlaylist() {
        selectedPlaylistId.value = null
    }

    fun openFavoritesPlaylist() {
        selectedPlaylistId.value = null
        isMostPlayedPlaylistSelected.value = false
        isWithLyricsPlaylistSelected.value = false
        isRecentlyPlayedPlaylistSelected.value = false
        if (!isFavoritesPlaylistSelected.value) {
            favoritesDetailListState = LazyListState()
        }
        isFavoritesPlaylistSelected.value = true
    }

    fun closeFavoritesPlaylist() {
        isFavoritesPlaylistSelected.value = false
    }

    fun openMostPlayedPlaylist() {
        selectedPlaylistId.value = null
        isFavoritesPlaylistSelected.value = false
        isWithLyricsPlaylistSelected.value = false
        isRecentlyPlayedPlaylistSelected.value = false
        if (!isMostPlayedPlaylistSelected.value) {
            mostPlayedDetailListState = LazyListState()
        }
        isMostPlayedPlaylistSelected.value = true
    }

    fun closeMostPlayedPlaylist() {
        isMostPlayedPlaylistSelected.value = false
    }

    fun openWithLyricsPlaylist() {
        selectedPlaylistId.value = null
        isFavoritesPlaylistSelected.value = false
        isMostPlayedPlaylistSelected.value = false
        isRecentlyPlayedPlaylistSelected.value = false
        if (!isWithLyricsPlaylistSelected.value) {
            withLyricsDetailListState = LazyListState()
        }
        isWithLyricsPlaylistSelected.value = true
        scheduleLyricsScan()
    }

    fun closeWithLyricsPlaylist() {
        isWithLyricsPlaylistSelected.value = false
    }

    fun openRecentlyPlayedPlaylist() {
        selectedPlaylistId.value = null
        isFavoritesPlaylistSelected.value = false
        isMostPlayedPlaylistSelected.value = false
        isWithLyricsPlaylistSelected.value = false
        if (!isRecentlyPlayedPlaylistSelected.value) {
            recentlyPlayedDetailListState = LazyListState()
        }
        isRecentlyPlayedPlaylistSelected.value = true
    }

    fun closeRecentlyPlayedPlaylist() {
        isRecentlyPlayedPlaylistSelected.value = false
    }

    fun resolveCurrentPlaybackSource(tab: LibraryTab = selectedTab.value): PlaybackSource = when {
        searchQuery.value.isNotBlank() -> PlaybackSource.SEARCH
        tab == LibraryTab.PLAYLISTS && (
            selectedPlaylistId.value != null ||
                isFavoritesPlaylistSelected.value ||
                isMostPlayedPlaylistSelected.value ||
                isWithLyricsPlaylistSelected.value ||
                isRecentlyPlayedPlaylistSelected.value
            ) -> PlaybackSource.PLAYLIST
        else -> PlaybackSource.LIBRARY
    }

    fun playTrack(
        tracks: List<MediaTrack>,
        startIndex: Int,
        source: PlaybackSource = resolveCurrentPlaybackSource(),
    ) {
        val selected = tracks.getOrNull(startIndex)
        if (selected == null) {
            AppErrorLog.warn(
                tag = "LibraryViewModel.playTrack",
                message = "Invalid startIndex=$startIndex for queueSize=${tracks.size}",
            )
            return
        }
        AppErrorLog.info(
            tag = "LibraryViewModel.playTrack",
            message = "Tap index=$startIndex queueSize=${tracks.size} trackId=${selected.id} source=$source uri=${selected.contentUri}",
        )
        playerController.playTrack(track = selected, queue = tracks, source = source)
    }

    fun playAll(tracks: List<MediaTrack>) {
        if (tracks.isEmpty()) return
        val first = tracks.first()
        AppErrorLog.info(
            tag = "LibraryViewModel.playAll",
            message = "queueSize=${tracks.size} firstId=${first.id} uri=${first.contentUri}",
        )
        playerController.setShuffleEnabled(false)
        playerController.playTrack(track = first, queue = tracks, source = PlaybackSource.PLAY_ALL)
    }

    fun shufflePlay(tracks: List<MediaTrack>) {
        if (tracks.isEmpty()) return
        AppErrorLog.info(
            tag = "LibraryViewModel.shufflePlay",
            message = "Delegating unshuffled queueSize=${tracks.size} to playerController.shufflePlay",
        )
        playerController.shufflePlay(tracks)
    }

    fun playNext(tracks: List<MediaTrack>) {
        if (tracks.isEmpty()) return
        AppErrorLog.info(
            tag = "LibraryViewModel.playNext",
            message = "count=${tracks.size} ids=${tracks.joinToString(",") { it.id.toString() }}",
        )
        playerController.playNext(tracks)
    }

    fun togglePlayPause() = playerController.togglePlayPause()

    fun skipToNext() = playerController.skipToNext()

    fun setUiVisible(visible: Boolean) = playerController.setUiVisible(visible, source = "library")

    fun toggleMiniPlayerTimeDisplay() {
        val next = !appPreferences.value.showMiniPlayerTotalDuration
        viewModelScope.launch {
            appPreferencesStore.setMiniPlayerShowTotalDuration(next)
        }
    }

    fun clearPlayerError() = playerController.clearError()

    fun updateTrackTitleAndFont(
        track: MediaTrack,
        customTitle: String?,
        fontKey: String?,
    ) = updateTrackAppearance(
        track = track,
        customTitle = customTitle,
        fontKey = fontKey,
        pickedCoverUri = null,
        removeCover = false,
        edgeSoftness = null,
    )

    fun updateTrackAppearance(
        track: MediaTrack,
        customTitle: String?,
        fontKey: String?,
        pickedCoverUri: String?,
        removeCover: Boolean,
        edgeSoftness: Float?,
    ) {
        val originalTitle = track.originalTitle.ifBlank { track.title }
        val displayTitle = customTitle?.trim()?.takeIf { it.isNotEmpty() } ?: originalTitle
        val normalizedFontKey = fontKey?.trim()?.takeIf { it.isNotEmpty() }
        val coverAction = when {
            removeCover -> com.vplayer.core.data.repository.TrackCoverAction.Remove
            !pickedCoverUri.isNullOrBlank() -> com.vplayer.core.data.repository.TrackCoverAction.ReplaceWithUri(pickedCoverUri)
            else -> com.vplayer.core.data.repository.TrackCoverAction.Keep
        }
        viewModelScope.launch {
            val saved = mediaLibraryRepository.updateTrackVisualOverride(
                trackId = track.id,
                customTitle = customTitle,
                fontKey = normalizedFontKey,
                coverAction = coverAction,
                edgeSoftness = edgeSoftness,
            )
            playerController.updateTrackAppearance(
                trackId = track.id,
                displayTitle = displayTitle,
                fontKey = normalizedFontKey,
                coverPath = saved?.coverPath,
                edgeSoftness = saved?.edgeSoftness,
                clearCover = removeCover || (saved?.coverPath == null && !track.coverPath.isNullOrBlank()),
            )
        }
    }

    fun resetTrackTitleAndFont(track: MediaTrack) {
        val originalTitle = track.originalTitle.ifBlank { track.title }
        viewModelScope.launch {
            mediaLibraryRepository.resetTrackTitleAndFont(track.id)
            playerController.updateTrackMetadata(
                trackId = track.id,
                displayTitle = originalTitle,
                fontKey = null,
            )
        }
    }

    fun setPendingFileTitleEdit(
        track: MediaTrack,
        newTitle: String,
        fontKey: String?,
        pickedCoverUri: String? = null,
        removeCover: Boolean = false,
        edgeSoftness: Float? = null,
        renameFile: Boolean = false,
    ) {
        pendingFileTitleEdit = PendingFileTitleEdit(
            track = track,
            newTitle = newTitle,
            fontKey = fontKey,
            pickedCoverUri = pickedCoverUri,
            removeCover = removeCover,
            edgeSoftness = edgeSoftness,
            renameFile = renameFile,
        )
    }

    fun consumePendingFileTitleEdit(): PendingFileTitleEdit? {
        val snapshot = pendingFileTitleEdit
        pendingFileTitleEdit = null
        return snapshot
    }

    fun clearPendingFileTitleEdit() {
        pendingFileTitleEdit = null
    }

    fun clearFileEditMessage() {
        _fileEditMessageResId.value = null
    }

    fun notifyFileEditPermissionCancelled() {
        _fileEditMessageResId.value = DsR.string.edit_info_file_permission_denied
    }

    fun notifyFileEditFailed() {
        _fileEditMessageResId.value = DsR.string.edit_info_file_failed
    }

    fun notifyFileEditEmptyName() {
        _fileEditMessageResId.value = DsR.string.edit_info_file_empty_name_error
    }

    fun consumePendingRecoverableEdit(): PendingRecoverableEditAction? {
        val current = _pendingRecoverableEdit.value
        _pendingRecoverableEdit.value = null
        return current
    }

    fun onRecoverableEditPermissionResult(
        granted: Boolean,
        action: PendingRecoverableEditAction,
    ) {
        if (!granted) {
            notifyFileEditPermissionCancelled()
            return
        }
        val targetUri = action.permissionTargetUri
        val pendingValues = action.pendingMetadataValues
        if (!action.pendingWriteBeforeCommit && pendingValues != null && !targetUri.isNullOrBlank()) {
            val coverChangedInFile = action.removeCover || !action.pickedCoverUri.isNullOrBlank()
            val normalizedFontKey = action.fontKey?.trim()?.takeIf { it.isNotEmpty() }
            val resolvedSoftness = if (action.removeCover) null else action.edgeSoftness?.coerceIn(0f, 1f)?.takeIf { it > 0.005f }
            viewModelScope.launch {
                val result = mediaLibraryRepository.retryPendingFileEditMetadata(
                    track = action.track,
                    targetUri = targetUri,
                    pendingValues = pendingValues,
                    fontKey = normalizedFontKey,
                    coverChangedInFile = coverChangedInFile,
                    removeCover = action.removeCover,
                    edgeSoftness = action.edgeSoftness,
                    originalDateAddedSec = action.pendingDateAddedSec,
                    originalDateModifiedSec = action.pendingDateModifiedSec,
                    clearPending = action.pendingClearIsPending,
                    expectedTitle = action.pendingExpectedTitle,
                    expectedFileName = action.pendingExpectedFileName,
                    expectedSizeBytes = action.pendingExpectedSizeBytes,
                    backupFilePath = action.backupFilePath,
                    workingFilePath = action.pendingWorkingFilePath,
                    beforeLastModifiedMs = action.pendingBeforeLastModifiedMs,
                    candidatePaths = action.pendingCandidatePaths,
                    donorTrackIds = action.donorTrackIds,
                )
                when (result) {
                    is AudioFileUpdateResult.Success -> {
                        val resolvedTrackId = result.newTrackId.takeIf { it > 0L } ?: action.track.id
                        val isActive = playerController.uiState.value.currentTrack?.id == action.track.id
                        playerController.reloadTrackAfterFileEdit(
                            trackId = action.track.id,
                            displayTitle = result.newTitle,
                            fontKey = normalizedFontKey,
                            contentUri = result.newContentUri,
                            dateModifiedSec = result.newDateModifiedSec,
                            positionMs = if (isActive) playerController.uiState.value.positionMs else 0L,
                            wasPlaying = isActive && playerController.uiState.value.isPlaying,
                            newTrackId = resolvedTrackId,
                            sizeBytes = result.newSizeBytes,
                        )
                        if (coverChangedInFile) {
                            playerController.updateTrackAppearance(
                                trackId = resolvedTrackId,
                                displayTitle = result.newTitle,
                                fontKey = normalizedFontKey,
                                coverPath = null,
                                edgeSoftness = resolvedSoftness,
                                clearCover = true,
                                preserveEdgeSoftness = !action.removeCover,
                            )
                        } else if (action.edgeSoftness != null) {
                            playerController.updateTrackAppearance(
                                trackId = resolvedTrackId,
                                displayTitle = result.newTitle,
                                fontKey = normalizedFontKey,
                                coverPath = action.track.coverPath,
                                edgeSoftness = resolvedSoftness,
                                clearCover = false,
                            )
                        }
                        _fileEditMessageResId.value = DsR.string.edit_info_file_updated
                    }
                    is AudioFileUpdateResult.Failure -> {
                        val retrySender = result.recoverableIntentSender
                        if (retrySender != null) {
                            _pendingRecoverableEdit.value = action.copy(
                                intentSender = retrySender,
                                permissionTargetUri = result.permissionTargetUri ?: targetUri,
                                pendingMetadataValues = result.pendingMetadataValues ?: pendingValues,
                                backupFilePath = result.backupFilePath ?: action.backupFilePath,
                                pendingWorkingFilePath = result.pendingWorkingFilePath ?: action.pendingWorkingFilePath,
                                pendingWriteBeforeCommit = result.pendingWriteBeforeCommit,
                            )
                            return@launch
                        }
                        _fileEditMessageResId.value = when (result.kind) {
                            AudioFileEditFailureKind.EMPTY_NAME -> DsR.string.edit_info_file_empty_name_error
                            AudioFileEditFailureKind.UNSUPPORTED_FORMAT -> DsR.string.edit_info_file_unsupported_format
                            AudioFileEditFailureKind.PERMISSION_DENIED -> DsR.string.edit_info_file_permission_denied
                            AudioFileEditFailureKind.IO_OR_VERIFICATION_FAILED -> DsR.string.edit_info_file_failed
                        }
                    }
                }
            }
            return
        }
        if (!action.pendingWriteBeforeCommit && !action.backupFilePath.isNullOrBlank() && !targetUri.isNullOrBlank()) {
            viewModelScope.launch {
                val restored = mediaLibraryRepository.restoreFileEditBackup(
                    backupFilePath = action.backupFilePath,
                    targetUri = targetUri,
                    originalFileName = "",
                    originalTitle = action.track.originalTitle.ifBlank { action.track.title },
                    isSafTrack = action.track.source == MediaTrackSource.SAF_HIDDEN,
                )
                if (restored) {
                    val parsedId = runCatching { ContentUris.parseId(Uri.parse(targetUri)) }.getOrNull()
                    val resolvedTrackId = parsedId?.takeIf { it > 0L } ?: action.track.id
                    val allDonors = (action.donorTrackIds + action.track.id)
                        .filter { it > 0L && it != resolvedTrackId }
                        .distinct()
                    if (allDonors.isNotEmpty()) {
                        mediaLibraryRepository.reconcileRenamedTrackInDb(
                            oldTrackIds = allDonors,
                            newTrackId = resolvedTrackId,
                            newUri = targetUri,
                        )
                    }
                    playerController.reloadTrackAfterFileEdit(
                        trackId = action.track.id,
                        displayTitle = action.track.title,
                        fontKey = action.track.fontKey,
                        contentUri = targetUri,
                        dateModifiedSec = action.track.dateModifiedSec.takeIf { it > 0L }
                            ?: (System.currentTimeMillis() / 1000L),
                        positionMs = 0L,
                        wasPlaying = false,
                        newTrackId = resolvedTrackId,
                        sizeBytes = action.track.sizeBytes,
                    )
                    refreshLibrary(initial = false)
                }
                _fileEditMessageResId.value = DsR.string.edit_info_file_failed
            }
            return
        }
        val parsedId = targetUri?.let { uriStr ->
            runCatching { ContentUris.parseId(Uri.parse(uriStr)) }.getOrNull()
        }?.takeIf { it > 0L }
        val retryTrack = action.track.copy(
            id = parsedId ?: action.track.id,
            contentUri = targetUri ?: action.track.contentUri,
        )
        val retryDonorIds = (action.donorTrackIds + action.track.id)
            .filter { it > 0L && it != retryTrack.id }
            .distinct()
        applyTrackTitleToFile(
            track = retryTrack,
            newTitle = action.newTitle,
            fontKey = action.fontKey,
            pickedCoverUri = action.pickedCoverUri,
            removeCover = action.removeCover,
            edgeSoftness = action.edgeSoftness,
            donorTrackIds = retryDonorIds,
            renameFile = action.renameFile,
            writePermissionGranted = action.pendingWriteBeforeCommit,
        )
    }

    fun applyTrackTitleToFile(
        track: MediaTrack,
        newTitle: String,
        fontKey: String?,
        pickedCoverUri: String? = null,
        removeCover: Boolean = false,
        edgeSoftness: Float? = null,
        donorTrackIds: List<Long> = emptyList(),
        renameFile: Boolean = false,
        writePermissionGranted: Boolean = false,
    ) {
        val cleanTitle = newTitle.trim()
        val coverChangedInFile = removeCover || !pickedCoverUri.isNullOrBlank()
        if (cleanTitle.isEmpty() && !coverChangedInFile) {
            _fileEditMessageResId.value = DsR.string.edit_info_file_empty_name_error
            return
        }
        val normalizedFontKey = fontKey?.trim()?.takeIf { it.isNotEmpty() }
        val resolvedSoftness = if (removeCover) null else edgeSoftness?.coerceIn(0f, 1f)?.takeIf { it > 0.005f }
        viewModelScope.launch {
            val latestTrack = mediaLibraryRepository.resolveLatestTrack(track)
            val allDonorIds = (donorTrackIds + track.id)
                .filter { it > 0L && it != latestTrack.id }
                .distinct()
            var playbackSnapshot = ActiveTrackPlaybackSnapshot(isActiveTrack = false)
            val result = mediaLibraryRepository.applyTrackTitleToFile(
                track = latestTrack,
                newTitle = cleanTitle,
                fontKey = normalizedFontKey,
                beforeReplaceOriginal = {
                    val activeId = playerController.uiState.value.currentTrack?.id
                    val targetPauseId = if (activeId != null && activeId in allDonorIds) activeId else latestTrack.id
                    playbackSnapshot = playerController.pauseAndPrepareForFileEdit(targetPauseId)
                },
                onRollbackAfterPrepare = {
                    if (playbackSnapshot.isActiveTrack) {
                        playerController.reloadTrackAfterFileEdit(
                            trackId = latestTrack.id,
                            displayTitle = latestTrack.title,
                            fontKey = latestTrack.fontKey,
                            contentUri = latestTrack.contentUri,
                            dateModifiedSec = latestTrack.dateModifiedSec,
                            positionMs = playbackSnapshot.positionMs,
                            wasPlaying = playbackSnapshot.wasPlaying,
                            sizeBytes = latestTrack.sizeBytes,
                        )
                    }
                },
                pickedCoverUri = pickedCoverUri,
                removeCover = removeCover,
                edgeSoftness = edgeSoftness,
                donorTrackIds = allDonorIds,
                renameFile = renameFile,
                writePermissionGranted = writePermissionGranted,
            )
            when (result) {
                is AudioFileUpdateResult.Success -> {
                    val resolvedTrackId = result.newTrackId.takeIf { it > 0L } ?: latestTrack.id
                    val idOrUriChanged = resolvedTrackId != latestTrack.id || result.newContentUri != latestTrack.contentUri
                    if (playbackSnapshot.isActiveTrack) {
                        val reloadSourceId = playerController.uiState.value.currentTrack?.id
                            ?.takeIf { it == latestTrack.id || it in allDonorIds }
                            ?: latestTrack.id
                        playerController.reloadTrackAfterFileEdit(
                            trackId = reloadSourceId,
                            displayTitle = result.newTitle,
                            fontKey = normalizedFontKey,
                            contentUri = result.newContentUri,
                            dateModifiedSec = result.newDateModifiedSec,
                            positionMs = playbackSnapshot.positionMs,
                            wasPlaying = playbackSnapshot.wasPlaying,
                            newTrackId = resolvedTrackId,
                            sizeBytes = result.newSizeBytes,
                        )
                    } else if (idOrUriChanged ||
                        playerController.uiState.value.queue.any { it.id == latestTrack.id || it.id in allDonorIds }
                    ) {
                        playerController.reloadTrackAfterFileEdit(
                            trackId = latestTrack.id,
                            displayTitle = result.newTitle,
                            fontKey = normalizedFontKey,
                            contentUri = result.newContentUri,
                            dateModifiedSec = result.newDateModifiedSec,
                            positionMs = 0L,
                            wasPlaying = false,
                            newTrackId = resolvedTrackId,
                            sizeBytes = result.newSizeBytes,
                        )
                        for (donorId in allDonorIds) {
                            if (donorId != latestTrack.id) {
                                playerController.reloadTrackAfterFileEdit(
                                    trackId = donorId,
                                    displayTitle = result.newTitle,
                                    fontKey = normalizedFontKey,
                                    contentUri = result.newContentUri,
                                    dateModifiedSec = result.newDateModifiedSec,
                                    positionMs = 0L,
                                    wasPlaying = false,
                                    newTrackId = resolvedTrackId,
                                    sizeBytes = result.newSizeBytes,
                                )
                            }
                        }
                    }
                    if (coverChangedInFile) {
                        playerController.updateTrackAppearance(
                            trackId = resolvedTrackId,
                            displayTitle = result.newTitle,
                            fontKey = normalizedFontKey,
                            coverPath = null,
                            edgeSoftness = resolvedSoftness,
                            clearCover = true,
                            preserveEdgeSoftness = !removeCover,
                        )
                    } else if (edgeSoftness != null) {
                        playerController.updateTrackAppearance(
                            trackId = resolvedTrackId,
                            displayTitle = result.newTitle,
                            fontKey = normalizedFontKey,
                            coverPath = latestTrack.coverPath,
                            edgeSoftness = resolvedSoftness,
                            clearCover = false,
                        )
                    }
                    _fileEditMessageResId.value = DsR.string.edit_info_file_updated
                }

                is AudioFileUpdateResult.Failure -> {
                    val intentSender = result.recoverableIntentSender
                    if (intentSender != null) {
                        _pendingRecoverableEdit.value = PendingRecoverableEditAction(
                            intentSender = intentSender,
                            track = latestTrack,
                            newTitle = cleanTitle,
                            fontKey = normalizedFontKey,
                            pickedCoverUri = pickedCoverUri,
                            removeCover = removeCover,
                            edgeSoftness = edgeSoftness,
                            permissionTargetUri = result.permissionTargetUri,
                            backupFilePath = result.backupFilePath,
                            donorTrackIds = allDonorIds,
                            renameFile = renameFile,
                            pendingMetadataValues = result.pendingMetadataValues,
                            pendingDateModifiedSec = result.pendingDateModifiedSec,
                            pendingDateAddedSec = result.pendingDateAddedSec,
                            pendingExpectedTitle = result.pendingExpectedTitle,
                            pendingExpectedFileName = result.pendingExpectedFileName,
                            pendingExpectedSizeBytes = result.pendingExpectedSizeBytes,
                            pendingClearIsPending = result.pendingClearIsPending,
                            pendingWorkingFilePath = result.pendingWorkingFilePath,
                            pendingBeforeLastModifiedMs = result.pendingBeforeLastModifiedMs,
                            pendingCandidatePaths = result.pendingCandidatePaths,
                            pendingWriteBeforeCommit = result.pendingWriteBeforeCommit,
                        )
                        return@launch
                    }
                    _fileEditMessageResId.value = when (result.kind) {
                        AudioFileEditFailureKind.EMPTY_NAME -> DsR.string.edit_info_file_empty_name_error
                        AudioFileEditFailureKind.UNSUPPORTED_FORMAT -> DsR.string.edit_info_file_unsupported_format
                        AudioFileEditFailureKind.PERMISSION_DENIED -> DsR.string.edit_info_file_permission_denied
                        AudioFileEditFailureKind.IO_OR_VERIFICATION_FAILED -> DsR.string.edit_info_file_failed
                    }
                }
            }
        }
    }

    fun setLayoutDirection(isRtl: Boolean) {
        viewModelScope.launch {
            appPreferencesStore.setRtl(isRtl)
        }
    }

    fun setLanguage(language: AppLanguage) {
        viewModelScope.launch {
            appPreferencesStore.setLanguage(language)
            val snapshot = widgetPlaybackStore.getSnapshot()
            runCatching { playbackWidgetUpdater.onPlaybackSnapshotChanged(snapshot) }
        }
    }

    fun setSeekIntervalSeconds(seconds: Int) {
        val clamped = AppPreferences.clampSeekIntervalSeconds(seconds)
        viewModelScope.launch {
            appPreferencesStore.setSeekIntervalSeconds(clamped)
            val updated = widgetPlaybackStore.saveSeekIntervalSeconds(clamped)
            runCatching { playbackWidgetUpdater.onPlaybackSnapshotChanged(updated) }
        }
    }

    fun setThemeStyle(styleKey: String) {
        viewModelScope.launch {
            appPreferencesStore.setThemeStyle(styleKey)
        }
    }

    fun setCustomHomeTitle(title: String?) {
        viewModelScope.launch {
            appPreferencesStore.setCustomHomeTitle(title)
        }
    }

    fun applyThemePreset(presetId: String) {
        viewModelScope.launch {
            appPreferencesStore.applyThemePreset(presetId)
        }
    }

    fun setCustomAccentColor(argb: Long?) {
        viewModelScope.launch {
            appPreferencesStore.setCustomAccentColor(argb)
        }
    }

    fun setCustomBackgroundColor(argb: Long?) {
        viewModelScope.launch {
            appPreferencesStore.setCustomBackgroundColor(argb)
        }
    }

    fun setCustomCardColor(argb: Long?) {
        viewModelScope.launch {
            appPreferencesStore.setCustomCardColor(argb)
        }
    }

    fun setThemeCornerStyle(styleKey: String) {
        viewModelScope.launch {
            appPreferencesStore.setThemeCornerStyle(styleKey)
        }
    }

    fun setThemeFontScale(scale: Float) {
        viewModelScope.launch {
            appPreferencesStore.setThemeFontScale(scale)
        }
    }

    fun setVelvetMiniPlayerHeartEnabled(enabled: Boolean) {
        viewModelScope.launch {
            appPreferencesStore.setVelvetMiniPlayerHeartEnabled(enabled)
        }
    }

    private fun activeBackgroundTemplateKey(): String =
        if (AppThemeStyle.fromStorageKey(appPreferences.value.theme.themeStyleKey) == AppThemeStyle.VELVET_DUSK) {
            "velvet"
        } else {
            "nothing"
        }

    suspend fun importThemeBackgroundImage(uri: Uri): Boolean {
        val templateKey = activeBackgroundTemplateKey()
        val copiedPath = BackgroundImageStorage.copyAndDownscale(
            context = context,
            sourceUri = uri,
            templateKey = templateKey,
        ) ?: return false
        appPreferencesStore.setThemeBackgroundImage(copiedPath)
        return true
    }

    fun clearThemeBackgroundImage() {
        viewModelScope.launch {
            BackgroundImageStorage.deleteStoredBackground(
                context = context,
                templateKey = activeBackgroundTemplateKey(),
            )
            appPreferencesStore.setThemeBackgroundImage(null)
        }
    }

    fun setThemeBackgroundDimPercent(percent: Int) {
        viewModelScope.launch {
            appPreferencesStore.setThemeBackgroundDimPercent(percent)
        }
    }

    fun resetThemeToDefault() {
        viewModelScope.launch {
            BackgroundImageStorage.deleteStoredBackground(
                context = context,
                templateKey = activeBackgroundTemplateKey(),
            )
            appPreferencesStore.resetThemeToDefault()
        }
    }

    suspend fun importDefaultArtwork(uri: Uri): Boolean {
        val version = System.currentTimeMillis()
        val copiedPath = com.vplayer.core.data.local.mediastore.DefaultArtworkStorage
            .copyAndDownscale(context, uri, timestampMs = version) ?: return false
        appPreferencesStore.setDefaultArtwork(uri = copiedPath, version = version)
        return true
    }

    fun resetDefaultArtwork() {
        viewModelScope.launch {
            val nextVersion = System.currentTimeMillis()
            com.vplayer.core.data.local.mediastore.DefaultArtworkStorage
                .deleteStoredDefaultArtwork(context)
            appPreferencesStore.setDefaultArtwork(uri = null, version = nextVersion)
        }
    }

    fun setShowShortAudio(enabled: Boolean) {
        viewModelScope.launch {
            appPreferencesStore.setShowShortAudio(enabled)
        }
        if (enabled) {
            refreshLibrary(initial = false, silent = true, includeShortOverride = true)
        }
    }

    fun setIncludeLongTracksInShuffle(enabled: Boolean) {
        viewModelScope.launch {
            appPreferencesStore.setIncludeLongTracksInShuffle(enabled)
        }
    }

    fun setExcludedShuffleTrackIds(trackIds: Set<Long>) {
        viewModelScope.launch {
            appPreferencesStore.setExcludedShuffleTrackIds(trackIds)
        }
    }

    fun setShowSystemHiddenFiles(enabled: Boolean) {
        viewModelScope.launch {
            appPreferencesStore.setShowSystemHiddenFiles(enabled)
        }
        val uris = appPreferences.value.safHiddenTreeUris
        if (enabled && uris.isNotEmpty()) {
            viewModelScope.launch {
                mediaLibraryRepository.refreshSafHiddenAudio(uris)
            }
        }
    }

    fun addSafHiddenFolder(treeUri: Uri): Boolean {
        val persisted = runCatching {
            val takeFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION
            context.contentResolver.takePersistableUriPermission(treeUri, takeFlags)
            true
        }.getOrDefault(false)
        if (!persisted) return false

        val uriString = treeUri.toString()
        val updatedUris = appPreferences.value.safHiddenTreeUris + uriString
        viewModelScope.launch {
            appPreferencesStore.addSafHiddenTreeUri(uriString)
            appPreferencesStore.setShowSystemHiddenFiles(true)
            mediaLibraryRepository.refreshSafHiddenAudio(updatedUris)
        }
        return true
    }

    fun removeSafHiddenFolder(uriString: String) {
        runCatching {
            context.contentResolver.releasePersistableUriPermission(
                Uri.parse(uriString),
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
        val updatedUris = appPreferences.value.safHiddenTreeUris - uriString
        viewModelScope.launch {
            appPreferencesStore.removeSafHiddenTreeUri(uriString)
            mediaLibraryRepository.refreshSafHiddenAudio(updatedUris)
        }
    }

    fun hideTrack(trackId: Long) {
        viewModelScope.launch {
            mediaLibraryRepository.setTrackHidden(trackId, true)
        }
    }

    fun unhideTrack(trackId: Long) {
        viewModelScope.launch {
            mediaLibraryRepository.setTrackHidden(trackId, false)
        }
    }

    fun unhideTracks(trackIds: List<Long>) {
        if (trackIds.isEmpty()) return
        viewModelScope.launch {
            mediaLibraryRepository.setTracksHidden(trackIds, false)
        }
    }

    fun toggleFavorite(track: MediaTrack) {
        viewModelScope.launch {
            mediaLibraryRepository.setFavorite(track.id, !track.isFavorite)
        }
    }

    fun setTracksFavorite(trackIds: List<Long>, isFavorite: Boolean) {
        if (trackIds.isEmpty()) return
        viewModelScope.launch {
            mediaLibraryRepository.setFavorites(trackIds, isFavorite)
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

    fun addTracksToPlaylist(playlistId: Long, trackIds: List<Long>, startPosition: Int) {
        if (trackIds.isEmpty()) return
        viewModelScope.launch {
            mediaLibraryRepository.addTracksToPlaylist(playlistId, trackIds, startPosition)
        }
    }

    fun removeTrackFromPlaylist(playlistId: Long, trackId: Long) {
        viewModelScope.launch {
            mediaLibraryRepository.removeTrackFromPlaylist(playlistId, trackId)
        }
    }

    fun removeTracksFromPlaylist(playlistId: Long, trackIds: List<Long>) {
        if (trackIds.isEmpty()) return
        viewModelScope.launch {
            trackIds.forEach { trackId ->
                mediaLibraryRepository.removeTrackFromPlaylist(playlistId, trackId)
            }
        }
    }

    fun deletePlaylist(playlistId: Long) {
        if (selectedPlaylistId.value == playlistId) {
            selectedPlaylistId.value = null
        }
        viewModelScope.launch {
            mediaLibraryRepository.deletePlaylist(playlistId)
        }
    }

    fun deletePlaylists(playlistIds: List<Long>) {
        if (playlistIds.isEmpty()) return
        if (selectedPlaylistId.value in playlistIds) {
            selectedPlaylistId.value = null
        }
        viewModelScope.launch {
            mediaLibraryRepository.deletePlaylists(playlistIds)
        }
    }

    fun setPendingTrashTracks(tracks: List<MediaTrack>) {
        synchronized(pendingTrashTracksLock) {
            pendingTrashTracks = tracks
        }
    }

    fun consumePendingTrashTracks(): List<MediaTrack> = synchronized(pendingTrashTracksLock) {
        val snapshot = pendingTrashTracks
        pendingTrashTracks = emptyList()
        snapshot
    }

    fun clearPendingTrashTracks() {
        synchronized(pendingTrashTracksLock) {
            pendingTrashTracks = emptyList()
        }
    }

    private fun currentPendingTrashIds(): Set<Long> = synchronized(pendingTrashTracksLock) {
        if (pendingTrashTracks.isEmpty()) emptySet()
        else pendingTrashTracks.mapTo(HashSet(pendingTrashTracks.size)) { it.id }
    }

    fun markTracksTrashedConfirmed(
        tracks: List<MediaTrack>,
        trashedAtMs: Long = System.currentTimeMillis(),
        defaultExpiresAtMs: Long = trashedAtMs + AudioScanner.DEFAULT_TRASH_RETENTION_MS,
    ) {
        if (tracks.isEmpty()) return
        val handledIds = tracks.mapTo(HashSet(tracks.size)) { it.id }
        playerController.removeTracksFromQueue(handledIds)
        synchronized(pendingTrashTracksLock) {
            pendingTrashTracks = (pendingTrashTracks + tracks).distinctBy { it.id }
        }
        viewModelScope.launch {
            try {
                tracks.forEach { track ->
                    mediaLibraryRepository.markTrackTrashed(
                        track = track,
                        trashedAtMs = trashedAtMs,
                        expiresAtMs = defaultExpiresAtMs,
                    )
                }
            } finally {
                synchronized(pendingTrashTracksLock) {
                    pendingTrashTracks = pendingTrashTracks.filterNot { it.id in handledIds }
                }
            }
            mediaLibraryRepository.refreshTrashedMetadata()
        }
    }

    fun markTrackTrashed(
        trackId: Long,
        trashedAtMs: Long = System.currentTimeMillis(),
        expiresAtMs: Long? = null,
    ) {
        playerController.removeTracksFromQueue(setOf(trackId))
        viewModelScope.launch {
            mediaLibraryRepository.markTrackTrashed(
                trackId = trackId,
                trashedAtMs = trashedAtMs,
                expiresAtMs = expiresAtMs,
            )
        }
    }

    fun restoreTrashedTrack(trackId: Long) {
        viewModelScope.launch {
            mediaLibraryRepository.restoreTrashedTrack(trackId)
        }
    }

    fun restoreTrashedTracks(trackIds: List<Long>) {
        if (trackIds.isEmpty()) return
        viewModelScope.launch {
            trackIds.distinct().forEach { trackId ->
                mediaLibraryRepository.restoreTrashedTrack(trackId)
            }
        }
    }

    fun deleteTrackRecord(trackId: Long) {
        playerController.removeTracksFromQueue(setOf(trackId))
        viewModelScope.launch {
            mediaLibraryRepository.deleteTrackRecord(trackId)
        }
    }

    fun deleteTrackRecords(trackIds: List<Long>) {
        if (trackIds.isEmpty()) return
        val uniqueIds = trackIds.toSet()
        playerController.removeTracksFromQueue(uniqueIds)
        viewModelScope.launch {
            uniqueIds.forEach { trackId ->
                mediaLibraryRepository.deleteTrackRecord(trackId)
            }
        }
    }

    fun onPermanentDeleteCompleted(tracks: List<MediaTrack>) {
        if (tracks.isEmpty()) return
        val uniqueIds = tracks.mapTo(HashSet(tracks.size)) { it.id }
        playerController.removeTracksFromQueue(uniqueIds)
        viewModelScope.launch {
            AppErrorLog.info(
                tag = "LibraryViewModel.delete",
                message = "onPermanentDeleteCompleted count=${tracks.size} ids=$uniqueIds uris=${tracks.map { it.contentUri }}",
            )
            runCatching {
                audioRecoveryManager.markMediaStoreDeletesForBackupLedger(tracks)
            }.onFailure { t ->
                AppErrorLog.warn(
                    tag = "LibraryViewModel.delete",
                    message = "Failed updating backup ledger after permanent MediaStore delete",
                    throwable = t,
                )
            }
            uniqueIds.forEach { trackId ->
                mediaLibraryRepository.deleteTrackRecord(trackId)
            }
        }
    }

    fun onAppBackupDeleted(track: MediaTrack) {
        playerController.removeTracksFromQueue(setOf(track.id))
        viewModelScope.launch {
            AppErrorLog.info(
                tag = "LibraryViewModel.delete",
                message = "onAppBackupDeleted id=${track.id} uri='${track.contentUri}' title='${track.title}'",
            )
            runCatching {
                audioRecoveryManager.markBackupDeletedAndRemoveFile(
                    pathOrUri = track.contentUri,
                    displayName = track.title,
                )
            }.onFailure { t ->
                AppErrorLog.warn(
                    tag = "LibraryViewModel.delete",
                    message = "Failed updating backup ledger for app backup id=${track.id} uri='${track.contentUri}'",
                    throwable = t,
                )
            }
            mediaLibraryRepository.deleteTrackRecord(track.id)
        }
    }

    fun refreshTrashedMetadata() {
        viewModelScope.launch {
            mediaLibraryRepository.refreshTrashedMetadata()
        }
    }

    fun onTrackDeletedFromDevice() {
        refreshLibrary(initial = false)
    }
}
