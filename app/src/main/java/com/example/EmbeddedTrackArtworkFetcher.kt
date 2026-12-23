package com.example

import android.content.Context
import coil3.ImageLoader
import coil3.Uri
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.key.Keyer
import coil3.request.Options
import com.vplayer.core.data.local.mediastore.EmbeddedTrackArtwork
import okio.Buffer

/**
 * Coil 3 keyer & fetcher handling `vplayer-art://<trackId>?v=<dateModifiedSec>&src=<contentUri>`.
 * Guarantees each song decodes and caches strictly its own embedded picture (keyed by
 * `trackId` + `dateModifiedSec`) instead of MediaStore's shared `albumId` artwork.
 */
object EmbeddedTrackArtworkFetcher {

    class UriKeyer : Keyer<Uri> {
        override fun key(data: Uri, options: Options): String? {
            val raw = data.toString()
            if (!EmbeddedTrackArtwork.isEmbeddedArtUri(raw)) return null
            val request = EmbeddedTrackArtwork.parseUri(raw) ?: return null
            return "vplayer_art:${request.cacheKey}:${options.size}"
        }
    }

    class Factory(
        private val context: Context,
    ) : Fetcher.Factory<Uri> {
        private val appContext = context.applicationContext

        override fun create(
            data: Uri,
            options: Options,
            imageLoader: ImageLoader,
        ): Fetcher? {
            val raw = data.toString()
            if (!EmbeddedTrackArtwork.isEmbeddedArtUri(raw)) return null
            val request = EmbeddedTrackArtwork.parseUri(raw) ?: return null
            return TrackArtFetcher(appContext, request)
        }
    }

    private class TrackArtFetcher(
        private val appContext: Context,
        private val request: EmbeddedTrackArtwork.ArtRequest,
    ) : Fetcher {
        override suspend fun fetch(): FetchResult {
            val bytes = EmbeddedTrackArtwork.getOrExtractEncodedBytes(appContext, request)
                ?: throw NoEmbeddedArtworkException("No embedded artwork for track ${request.trackId}")
            val buffer = Buffer().write(bytes)
            return SourceFetchResult(
                source = ImageSource(source = buffer, fileSystem = okio.FileSystem.SYSTEM),
                mimeType = "image/jpeg",
                dataSource = DataSource.DISK,
            )
        }
    }

    private class NoEmbeddedArtworkException(message: String) : Exception(message)
}
