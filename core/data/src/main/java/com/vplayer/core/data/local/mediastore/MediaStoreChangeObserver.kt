package com.vplayer.core.data.local.mediastore

import android.content.ContentResolver
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Pure coroutine debouncer collapsing rapid MediaStore burst notifications into a single callback.
 * Keeps zero permanent background threads or services alive when stopped.
 */
class ChangeDebouncer(
    private val debounceMs: Long = DEFAULT_DEBOUNCE_MS,
) {
    private var pendingJob: Job? = null

    fun trigger(scope: CoroutineScope, action: () -> Unit) {
        pendingJob?.cancel()
        pendingJob = scope.launch {
            if (debounceMs > 0L) {
                delay(debounceMs)
            }
            action()
        }
    }

    fun cancel() {
        pendingJob?.cancel()
        pendingJob = null
    }

    companion object {
        const val DEFAULT_DEBOUNCE_MS = 800L
    }
}

/**
 * Foreground-only [ContentObserver] watching MediaStore Audio and Video collections.
 * - Register on `ON_RESUME` via [start] and ALWAYS unregister on `ON_PAUSE`/`onCleared` via [stop].
 * - Requires NO background service and NO `READ_MEDIA_VIDEO` permission.
 * - Collapses burst notifications (bulk downloads/renames/deletes) through [ChangeDebouncer].
 */
@Singleton
class MediaStoreChangeObserver @Inject constructor(
    private val contentResolver: ContentResolver,
) {
    private val debouncer = ChangeDebouncer()
    private var observer: ContentObserver? = null
    private var isRegistered = false

    fun start(scope: CoroutineScope, onMediaChanged: () -> Unit) {
        if (isRegistered) return

        val contentObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                debouncer.trigger(scope, onMediaChanged)
            }

            override fun onChange(selfChange: Boolean, uri: Uri?) {
                debouncer.trigger(scope, onMediaChanged)
            }
        }

        val audioUri = audioCollectionUri()
        val videoUri = videoCollectionUri()
        val registeredAudio = runCatching {
            contentResolver.registerContentObserver(audioUri, true, contentObserver)
        }.isSuccess
        val registeredVideo = runCatching {
            contentResolver.registerContentObserver(videoUri, true, contentObserver)
        }.isSuccess

        if (registeredAudio || registeredVideo) {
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
        fun audioCollectionUri(): Uri =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
            } else {
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            }

        fun videoCollectionUri(): Uri =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
            } else {
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            }
    }
}
