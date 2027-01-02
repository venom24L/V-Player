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
    private val followUpDelayMs: Long = 0L,
) {
    private var pendingJob: Job? = null
    private var followUpJob: Job? = null

    fun trigger(scope: CoroutineScope, action: () -> Unit) {
        pendingJob?.cancel()
        followUpJob?.cancel()
        pendingJob = scope.launch {
            if (debounceMs > 0L) {
                delay(debounceMs)
            }
            action()
            if (followUpDelayMs > 0L) {
                followUpJob = scope.launch {
                    delay(followUpDelayMs)
                    action()
                }
            }
        }
    }

    fun cancel() {
        pendingJob?.cancel()
        pendingJob = null
        followUpJob?.cancel()
        followUpJob = null
    }

    companion object {
        const val DEFAULT_DEBOUNCE_MS = 800L
        const val DEFAULT_FOLLOW_UP_DELAY_MS = 2_500L
    }
}

/**
 * Foreground-only [ContentObserver] watching MediaStore Audio and Video collections.
 * - Register on `ON_RESUME` via [start] and ALWAYS unregister on `ON_PAUSE`/`onCleared` via [stop].
 * - Requires NO background service and NO `READ_MEDIA_VIDEO` permission.
 * - Collapses burst notifications (bulk downloads/renames/deletes) through [ChangeDebouncer],
 *   then performs one bounded incremental catch-up check so files that finish indexing slightly
 *   after the first MediaStore notification still appear without a manual scan.
 */
@Singleton
class MediaStoreChangeObserver @Inject constructor(
    private val contentResolver: ContentResolver,
) {
    private val debouncer = ChangeDebouncer(
        debounceMs = ChangeDebouncer.DEFAULT_DEBOUNCE_MS,
        followUpDelayMs = ChangeDebouncer.DEFAULT_FOLLOW_UP_DELAY_MS,
    )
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

            override fun onChange(selfChange: Boolean, uri: Uri?, flags: Int) {
                debouncer.trigger(scope, onMediaChanged)
            }
        }

        val urisToWatch = linkedSetOf(
            audioCollectionUri(),
            videoCollectionUri(),
        ).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY))
                add(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY))
            }
        }
        var registeredAny = false
        for (uri in urisToWatch) {
            val ok = runCatching {
                contentResolver.registerContentObserver(uri, true, contentObserver)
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
