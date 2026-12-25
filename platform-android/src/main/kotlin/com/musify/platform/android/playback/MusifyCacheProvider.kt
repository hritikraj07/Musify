package com.musify.platform.android.playback

import android.content.Context
import android.os.Environment
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.cache.CacheDataSink
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import java.io.File

/**
 * Shared dual-tier Media3 cache provider:
 * 1. `playbackCache`: 512 MB LRU disk cache in `cacheDir/musify_playback_cache` for smooth
 *    streaming & instant replay of recently played audio.
 * 2. `downloadCache`: dedicated persistent `NoOpCacheEvictor` cache in
 *    `getExternalFilesDir(DIRECTORY_MUSIC)/musify_offline_cache` (or `filesDir` fallback)
 *    so explicitly saved offline tracks are never evicted by storage pressure.
 */
@OptIn(UnstableApi::class)
object MusifyCacheProvider {
    private const val TAG = "MusifyCache"
    private const val PLAYBACK_CACHE_DIR = "musify_playback_cache"
    private const val OFFLINE_CACHE_DIR = "musify_offline_cache"
    private const val PLAYBACK_CACHE_MAX_BYTES = 512L * 1024L * 1024L

    @Volatile
    private var databaseProvider: StandaloneDatabaseProvider? = null

    @Volatile
    private var playbackCacheInstance: SimpleCache? = null

    @Volatile
    private var downloadCacheInstance: SimpleCache? = null

    private fun db(context: Context): StandaloneDatabaseProvider {
        return databaseProvider ?: synchronized(this) {
            databaseProvider ?: StandaloneDatabaseProvider(context.applicationContext).also {
                databaseProvider = it
            }
        }
    }

    fun getPlaybackCache(context: Context): SimpleCache {
        return playbackCacheInstance ?: synchronized(this) {
            playbackCacheInstance ?: run {
                val appCtx = context.applicationContext
                val dir = File(appCtx.cacheDir, PLAYBACK_CACHE_DIR).apply { mkdirs() }
                Log.i(TAG, "Initialized playback SimpleCache (512MB LRU) at ${dir.absolutePath}")
                SimpleCache(dir, LeastRecentlyUsedCacheEvictor(PLAYBACK_CACHE_MAX_BYTES), db(appCtx)).also {
                    playbackCacheInstance = it
                }
            }
        }
    }

    fun getDownloadCache(context: Context): SimpleCache {
        return downloadCacheInstance ?: synchronized(this) {
            downloadCacheInstance ?: run {
                val appCtx = context.applicationContext
                val baseDir = runCatching { appCtx.getExternalFilesDir(Environment.DIRECTORY_MUSIC) }.getOrNull()
                    ?: appCtx.filesDir
                val dir = File(baseDir, OFFLINE_CACHE_DIR).apply { mkdirs() }
                Log.i(TAG, "Initialized persistent download SimpleCache (NoOpEvictor) at ${dir.absolutePath}")
                SimpleCache(dir, NoOpCacheEvictor(), db(appCtx)).also {
                    downloadCacheInstance = it
                }
            }
        }
    }

    /**
     * Wraps [httpDataSourceFactory] with read-through from `downloadCache` (never evicted),
     * then read/write through `playbackCache` (512 MB LRU), ignoring cache errors gracefully.
     */
    fun buildCachingDataSourceFactory(
        context: Context,
        httpDataSourceFactory: DefaultHttpDataSource.Factory
    ): DataSource.Factory {
        val defaultUpstream = DefaultDataSource.Factory(context.applicationContext, httpDataSourceFactory)
        val playbackWriteSink = CacheDataSink.Factory()
            .setCache(getPlaybackCache(context))
            .setFragmentSize(CacheDataSink.DEFAULT_FRAGMENT_SIZE)

        val playbackCacheFactory = CacheDataSource.Factory()
            .setCache(getPlaybackCache(context))
            .setUpstreamDataSourceFactory(defaultUpstream)
            .setCacheWriteDataSinkFactory(playbackWriteSink)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

        return CacheDataSource.Factory()
            .setCache(getDownloadCache(context))
            .setUpstreamDataSourceFactory(playbackCacheFactory)
            .setCacheWriteDataSinkFactory(null) // Only explicit downloads write to downloadCache
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    fun isCachedInPlaybackCache(context: Context, url: String): Boolean {
        return runCatching {
            val cache = getPlaybackCache(context)
            cache.getCachedSpans(url).isNotEmpty()
        }.getOrDefault(false)
    }
}
