package com.vplayer.core.designsystem.theme

import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Tiny single-entry in-memory cache holding at most one screen-sized background [ImageBitmap]
 * so Library, Now Playing, Settings, and Theme Preview share it with zero extra RAM allocations
 * on 4GB devices like Galaxy A06.
 */
object ThemeBackgroundCache {
    @Volatile
    private var cachedPath: String? = null

    @Volatile
    private var cachedBitmap: ImageBitmap? = null

    suspend fun load(path: String?): ImageBitmap? {
        if (path.isNullOrBlank()) {
            clear()
            return null
        }
        val existing = cachedBitmap
        if (cachedPath == path && existing != null) {
            return existing
        }
        return withContext(Dispatchers.IO) {
            val file = File(path)
            if (!file.exists() || file.length() <= 0L) {
                cachedPath = null
                cachedBitmap = null
                return@withContext null
            }
            val decoded = runCatching {
                BitmapFactory.decodeFile(file.absolutePath)?.asImageBitmap()
            }.getOrNull()
            cachedPath = if (decoded != null) path else null
            cachedBitmap = decoded
            decoded
        }
    }

    fun clear() {
        cachedPath = null
        cachedBitmap = null
    }
}
