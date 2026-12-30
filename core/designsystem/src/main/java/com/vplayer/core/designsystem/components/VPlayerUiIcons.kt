package com.vplayer.core.designsystem.components

import androidx.annotation.DrawableRes
import com.vplayer.core.designsystem.R as DsR

/**
 * Canonical suite of custom precision-crafted monochrome/duotone vector icons used across
 * Settings, Theme customization, Library collections, Now Playing tools, and Video player.
 * Every icon uses a 24x24 viewport with harmonious 1.75–1.95 stroke weights, rounded caps/joins,
 * and subtle duotone accents that automatically adapt to all light, dark, and custom HEX themes.
 */
object VPlayerUiIcons {
    // Settings Hub & Subpages
    @DrawableRes val Theme: Int = DsR.drawable.ic_ui_theme
    @DrawableRes val Language: Int = DsR.drawable.ic_ui_language
    @DrawableRes val Translate: Int = DsR.drawable.ic_ui_translate
    @DrawableRes val Folder: Int = DsR.drawable.ic_ui_folder
    @DrawableRes val Trash: Int = DsR.drawable.ic_ui_trash
    @DrawableRes val PlaybackSettings: Int = DsR.drawable.ic_ui_playback_settings
    @DrawableRes val Clock: Int = DsR.drawable.ic_ui_clock
    @DrawableRes val Calendar: Int = DsR.drawable.ic_ui_calendar
    @DrawableRes val Diagnostics: Int = DsR.drawable.ic_ui_diagnostics
    @DrawableRes val Timer: Int = DsR.drawable.ic_ui_timer
    @DrawableRes val Hidden: Int = DsR.drawable.ic_ui_hidden
    @DrawableRes val Visible: Int = DsR.drawable.ic_ui_visible
    @DrawableRes val Shield: Int = DsR.drawable.ic_ui_shield
    @DrawableRes val Battery: Int = DsR.drawable.ic_ui_battery
    @DrawableRes val Device: Int = DsR.drawable.ic_ui_device
    @DrawableRes val Seek: Int = DsR.drawable.ic_ui_seek
    @DrawableRes val Bell: Int = DsR.drawable.ic_ui_bell

    // Theme Settings
    @DrawableRes val Presets: Int = DsR.drawable.ic_ui_presets
    @DrawableRes val Direction: Int = DsR.drawable.ic_ui_direction
    @DrawableRes val Corners: Int = DsR.drawable.ic_ui_corners
    @DrawableRes val FontScale: Int = DsR.drawable.ic_ui_font_scale
    @DrawableRes val Image: Int = DsR.drawable.ic_ui_image
    @DrawableRes val Disc: Int = DsR.drawable.ic_ui_disc

    // Navigation, Top Bars & Common Actions
    @DrawableRes val Settings: Int = DsR.drawable.ic_ui_settings
    @DrawableRes val Refresh: Int = DsR.drawable.ic_ui_refresh
    @DrawableRes val Sort: Int = DsR.drawable.ic_ui_sort
    @DrawableRes val Search: Int = DsR.drawable.ic_ui_search
    @DrawableRes val SearchOff: Int = DsR.drawable.ic_ui_search_off
    @DrawableRes val Back: Int = DsR.drawable.ic_ui_back
    @DrawableRes val ChevronRight: Int = DsR.drawable.ic_ui_chevron_right
    @DrawableRes val ChevronDown: Int = DsR.drawable.ic_ui_chevron_down
    @DrawableRes val More: Int = DsR.drawable.ic_ui_more
    @DrawableRes val Close: Int = DsR.drawable.ic_ui_close
    @DrawableRes val Check: Int = DsR.drawable.ic_ui_check
    @DrawableRes val Add: Int = DsR.drawable.ic_ui_add
    @DrawableRes val Minus: Int = DsR.drawable.ic_ui_minus
    @DrawableRes val Share: Int = DsR.drawable.ic_ui_share
    @DrawableRes val Edit: Int = DsR.drawable.ic_ui_edit
    @DrawableRes val Info: Int = DsR.drawable.ic_ui_info
    @DrawableRes val Restore: Int = DsR.drawable.ic_ui_restore
    @DrawableRes val SelectAll: Int = DsR.drawable.ic_ui_select_all
    @DrawableRes val Deselect: Int = DsR.drawable.ic_ui_deselect
    @DrawableRes val RemoveCircle: Int = DsR.drawable.ic_ui_remove_circle
    @DrawableRes val Error: Int = DsR.drawable.ic_ui_error
    @DrawableRes val DragHandle: Int = DsR.drawable.ic_ui_drag_handle
    @DrawableRes val Lock: Int = DsR.drawable.ic_ui_lock

    // Now Playing Tools, Playlists, Library & Video
    @DrawableRes val Lyrics: Int = DsR.drawable.ic_ui_lyrics
    @DrawableRes val Equalizer: Int = DsR.drawable.ic_ui_equalizer
    @DrawableRes val Speed: Int = DsR.drawable.ic_ui_speed
    @DrawableRes val Sleep: Int = DsR.drawable.ic_ui_sleep
    @DrawableRes val Queue: Int = DsR.drawable.ic_ui_queue
    @DrawableRes val QueueOrder: Int = DsR.drawable.ic_ui_queue_order
    @DrawableRes val Trending: Int = DsR.drawable.ic_ui_trending
    @DrawableRes val History: Int = DsR.drawable.ic_ui_history
    @DrawableRes val HeartFilled: Int = DsR.drawable.ic_ui_heart_filled
    @DrawableRes val HeartOutline: Int = DsR.drawable.ic_ui_heart_outline
    @DrawableRes val BookmarkFilled: Int = DsR.drawable.ic_ui_bookmark_filled
    @DrawableRes val BookmarkOutline: Int = DsR.drawable.ic_ui_bookmark_outline
    @DrawableRes val Artist: Int = DsR.drawable.ic_ui_artist
    @DrawableRes val MusicNote: Int = DsR.drawable.ic_ui_music_note
    @DrawableRes val MusicLibrary: Int = DsR.drawable.ic_ui_music_library
    @DrawableRes val VideoLibrary: Int = DsR.drawable.ic_ui_video_library
    @DrawableRes val Videocam: Int = DsR.drawable.ic_ui_videocam
    @DrawableRes val Volume: Int = DsR.drawable.ic_ui_volume
    @DrawableRes val Brightness: Int = DsR.drawable.ic_ui_brightness
    @DrawableRes val PlaylistPlay: Int = DsR.drawable.ic_ui_playlist_play
    @DrawableRes val PlaylistAdd: Int = DsR.drawable.ic_ui_playlist_add
}
