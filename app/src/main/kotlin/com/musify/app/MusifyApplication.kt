package com.musify.app

import android.app.Application
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.request.crossfade
import com.musify.app.di.musifyAppModule
import com.musify.core.logging.MusifyLogger
import com.musify.domain.repository.PlaybackController
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okio.Path.Companion.toOkioPath
import org.koin.android.ext.android.inject
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.startKoin
import java.io.File

class MusifyApplication : Application(), SingletonImageLoader.Factory {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val playbackController: PlaybackController by inject()

    override fun onCreate() {
        super.onCreate()
        installCrashLogger()
        MusifyLogger.verboseLoggingEnabled = BuildConfig.DEBUG
        startKoin {
            androidContext(this@MusifyApplication)
            modules(musifyAppModule)
        }
        appScope.launch {
            try {
                playbackController.restorePreviousSessionIfEnabled()
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.e(CRASH_TAG, "Failed to restore previous playback session", t)
            }
        }
    }

    private fun installCrashLogger() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            Log.e(CRASH_TAG, "Uncaught exception on thread ${thread.name}", throwable)
            previous?.uncaughtException(thread, throwable)
        }
    }

    companion object {
        private const val CRASH_TAG = "MusifyCrash"
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader {
        val cacheDir = File(cacheDir, "image_cache")
        return ImageLoader.Builder(context)
            .memoryCache {
                MemoryCache.Builder()
                    .maxSizePercent(context, 0.25)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.toOkioPath())
                    .maxSizeBytes(250L * 1024L * 1024L)
                    .build()
            }
            .crossfade(200)
            .build()
    }
}
