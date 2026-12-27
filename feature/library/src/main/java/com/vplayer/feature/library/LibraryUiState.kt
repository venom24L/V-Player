package com.vplayer.feature.library

import androidx.annotation.StringRes
import com.vplayer.core.data.local.mediastore.RecoveryCandidate
import com.vplayer.core.data.model.MediaAlbum
import com.vplayer.core.data.model.MediaArtist
import com.vplayer.core.data.model.MediaFolder
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.data.model.MostPlayedTrack
import com.vplayer.core.data.model.Playlist
import com.vplayer.core.data.model.TrackSortOption
import com.vplayer.core.designsystem.R as DsR

enum class LibraryTab(@param:StringRes val labelRes: Int, val isComingSoon: Boolean = false) {
    TRACKS(DsR.string.lib_tab_tracks),
    PLAYLISTS(DsR.string.lib_tab_playlists),
    FOLDERS(DsR.string.lib_tab_folders),
    ARTISTS(DsR.string.lib_tab_artists),
    ALBUMS(DsR.string.lib_tab_albums),
    VIDEOS(DsR.string.lib_tab_videos, isComingSoon = false),
}

data class RecoveryUiState(
    val isScanning: Boolean = false,
    val isRecovering: Boolean = false,
    val hasScanned: Boolean = false,
    val candidates: List<RecoveryCandidate> = emptyList(),
    val lastExportedCount: Int = 0,
    val lastFailedCount: Int = 0,
)

sealed interface LibraryUiState {
    data object Loading : LibraryUiState
    data object PermissionDenied : LibraryUiState
    data object Empty : LibraryUiState
    data class NoSearchResults(val query: String) : LibraryUiState
    data class Content(
        val selectedTab: LibraryTab = LibraryTab.TRACKS,
        val sortOption: TrackSortOption = TrackSortOption(),
        val searchQuery: String = "",
        val artistSearchQuery: String = "",
        val tracks: List<MediaTrack> = emptyList(),
        val artists: List<MediaArtist> = emptyList(),
        val albums: List<MediaAlbum> = emptyList(),
        val folders: List<MediaFolder> = emptyList(),
        val playlists: List<Playlist> = emptyList(),
        val favoriteTracks: List<MediaTrack> = emptyList(),
        val mostPlayedTracks: List<MostPlayedTrack> = emptyList(),
        val tracksWithLyrics: List<MediaTrack> = emptyList(),
        val recentlyPlayedTracks: List<MostPlayedTrack> = emptyList(),
        val selectedArtist: MediaArtist? = null,
        val artistTracks: List<MediaTrack> = emptyList(),
        val selectedAlbum: MediaAlbum? = null,
        val albumTracks: List<MediaTrack> = emptyList(),
        val selectedFolder: MediaFolder? = null,
        val folderTracks: List<MediaTrack> = emptyList(),
        val selectedPlaylist: Playlist? = null,
        val playlistTracks: List<MediaTrack> = emptyList(),
        val isFavoritesPlaylistSelected: Boolean = false,
        val isMostPlayedPlaylistSelected: Boolean = false,
        val isWithLyricsPlaylistSelected: Boolean = false,
        val isRecentlyPlayedPlaylistSelected: Boolean = false,
        val isScanningLyrics: Boolean = false,
        val allAudioTracks: List<MediaTrack> = emptyList(),
        val isRefreshing: Boolean = false,
    ) : LibraryUiState

    data class Error(val message: String) : LibraryUiState
}
