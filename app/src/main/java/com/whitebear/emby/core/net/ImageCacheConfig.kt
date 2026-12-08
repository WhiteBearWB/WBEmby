package com.whitebear.emby.core.net

import android.content.Context
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import okio.Path.Companion.toOkioPath

/**
 * The app's one Coil configuration: **25% of the app's memory** for decoded bitmaps and a **200 MB**
 * disk cache under `cacheDir/image_cache`.
 *
 * Coil 3.6.3's own defaults (read out of the shipped library) are 20% of the memory class -- 15% on a
 * device that reports itself as low-RAM -- and a disk cache capped at 2% of free space clamped to
 * [10 MiB, 250 MiB]. A 1080p TV home screen keeps several poster rows alive at once, so the memory side
 * gets the bump and the disk side gets a fixed ceiling instead of "2% of whatever is free".
 *
 * Only the two caches are overridden: the network fetcher (OkHttp, auto-registered by
 * coil-network-okhttp through Coil's service-loader registry), the decoders and the request defaults
 * stay untouched, so images load exactly as before apart from the budget.
 */
object ImageCacheConfig {
    const val MEMORY_PERCENT = 0.25
    const val DISK_BYTES = 200L * 1024 * 1024
    const val DISK_DIR = "image_cache"

    fun newImageLoader(context: Context): ImageLoader {
        val appContext = context.applicationContext ?: context
        return ImageLoader.Builder(appContext)
            .memoryCache {
                MemoryCache.Builder()
                    .maxSizePercent(appContext, MEMORY_PERCENT)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(appContext.cacheDir.resolve(DISK_DIR).toOkioPath())
                    .maxSizeBytes(DISK_BYTES)
                    .build()
            }
            .build()
    }

    /** Installs [newImageLoader] as Coil's singleton. Idempotent: a repeat call is harmless. */
    fun install(context: Context) {
        val appContext = context.applicationContext ?: context
        SingletonImageLoader.setSafe(object : SingletonImageLoader.Factory {
            override fun newImageLoader(context: Context): ImageLoader =
                ImageCacheConfig.newImageLoader(appContext)
        })
    }
}
