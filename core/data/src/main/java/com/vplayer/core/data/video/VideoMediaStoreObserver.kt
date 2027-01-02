package com.vplayer.core.data.video

import android.content.ContentResolver
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import com.vplayer.core.data.local.mediastore.ChangeDebouncer
import com.vplayer.core.data.local.mediastore.MediaStoreChangeObserver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Foreground-only [ContentObserver] watching strictly `MediaStore.Video` collections.
 * Collapses burst notifications (recording, downloads, deletes, renames) through [ChangeDebouncer]
 * and schedules one bounded catch-up pass so videos that finish indexing slightly later appear automatically.
 * Register on `ON_RESUME` via [start] and always unregister on `ON_PAUSE`/`onDispose` via [stop].
 */
class VideoMediaStoreObserver(
    private val contentResolver: ContentResolver,
    debounceMs: Long = DEFAULT_DEBOUNCE_MS,
    followUpDelayMs: Long = ChangeDebouncer.DEFAULT_FOLLOW_UP_DELAY_MS,
) {
    private val debouncer = ChangeDebouncer(
        debounceMs = debounceMs,
        followUpDelayMs = followUpDelayMs,
    )
    private var observer: ContentObserver? = null
    private var isRegistered = false

    fun start(scope: CoroutineScope, onVideosChanged: () -> Unit) {
        if (isRegistered) return
        val contentObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                debouncer.trigger(scope, onVideosChanged)
            }

            override fun onChange(selfChange: Boolean, uri: Uri?) {
                debouncer.trigger(scope, onVideosChanged)
            }

            override fun onChange(selfChange: Boolean, uri: Uri?, flags: Int) {
                debouncer.trigger(scope, onVideosChanged)
            }
        }
        val urisToWatch = linkedSetOf(MediaStoreChangeObserver.videoCollectionUri()).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY))
            }
        }
        var registeredAny = false
        for (videoUri in urisToWatch) {
            val ok = runCatching {
                contentResolver.registerContentObserver(videoUri, true, contentObserver)
            }.isSuccess
            if (ok) registeredAny = true
        }
        if (registeredAny) {
            observer = contentObserver
            isRegistered = true
        }
    }

    fun stop() {
        debouncer.cancel()
        val current = observer
        observer = null
        if (isRegistered && current != null) {
            runCatching { contentResolver.unregisterContentObserver(current) }
        }
        isRegistered = false
    }

    companion object {
        const val DEFAULT_DEBOUNCE_MS = 600L
    }
}

/**
 * Lightweight singleton cache holding the latest scanned videos and their MediaStore
 * `GENERATION_MODIFIED` high-water mark so navigating between tabs or resuming from background
 * performs a fast incremental delta update instead of a full rescan.
 * Completely separate from the Room audio database.
 */
object VideoLibraryCache {
    private val _videos = MutableStateFlow<List<VideoItem>>(emptyList())
    val videos: StateFlow<List<VideoItem>> = _videos.asStateFlow()

    @Volatile
    var lastGeneration: Long = 0L
        private set

    @Volatile
    var hasLoadedOnce: Boolean = false
        private set

    fun update(videos: List<VideoItem>, newGeneration: Long) {
        _videos.value = videos
        if (newGeneration > lastGeneration) {
            lastGeneration = newGeneration
        }
        hasLoadedOnce = true
    }

    fun clear() {
        _videos.value = emptyList()
        lastGeneration = 0L
        hasLoadedOnce = false
    }
}
