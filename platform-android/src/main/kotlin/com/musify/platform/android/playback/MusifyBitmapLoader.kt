package com.musify.platform.android.playback

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import android.util.LruCache
import androidx.annotation.OptIn
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.ListeningExecutorService
import com.google.common.util.concurrent.MoreExecutors
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * Reliable Media3 [BitmapLoader] for lock-screen & notification artwork on all Android devices
 * (including OnePlus / OxygenOS). Sends explicit `MusifyAndroid/1.0` User-Agent, follows redirects,
 * caps decode dimensions to <= 512px to stay well below Binder limits, and caches recent bitmaps.
 */
@OptIn(UnstableApi::class)
class MusifyBitmapLoader(
    private val context: Context
) : BitmapLoader {

    private val executor: ListeningExecutorService =
        MoreExecutors.listeningDecorator(Executors.newFixedThreadPool(2))

    private val cache = object : LruCache<String, Bitmap>(16) {}

    override fun supportsMimeType(mimeType: String): Boolean =
        mimeType.startsWith("image/", ignoreCase = true)

    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> =
        executor.submit<Bitmap> {
            decodeScaledBitmap(data, MAX_ART_DIM_PX)
                ?: throw IllegalArgumentException("Could not decode artwork bytes")
        }

    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> =
        executor.submit<Bitmap> {
            val key = uri.toString()
            cache.get(key)?.let { if (!it.isRecycled) return@submit it }

            val bytes = when (uri.scheme?.lowercase()) {
                "http", "https" -> downloadImageBytes(key)
                "content" -> context.contentResolver.openInputStream(uri)?.use { it.readBytesCapped(MAX_IMAGE_BYTES) }
                "file" -> uri.path?.let { path -> File(path).takeIf { it.exists() }?.readBytes()?.takeIf { it.size <= MAX_IMAGE_BYTES } }
                else -> uri.path?.let { path -> File(path).takeIf { it.exists() }?.readBytes()?.takeIf { it.size <= MAX_IMAGE_BYTES } }
            } ?: throw IllegalStateException("Artwork unavailable for ${MusifyMediaService.sanitizeUriForLog(key)}")

            val bitmap = decodeScaledBitmap(bytes, MAX_ART_DIM_PX)
                ?: throw IllegalStateException("Artwork decode failed for ${MusifyMediaService.sanitizeUriForLog(key)}")
            cache.put(key, bitmap)
            bitmap
        }

    private fun downloadImageBytes(initialUrl: String): ByteArray? {
        var currentUrl = initialUrl
        var redirects = 0
        while (redirects < MAX_REDIRECTS) {
            val conn = (URL(currentUrl).openConnection() as? HttpURLConnection) ?: return null
            conn.instanceFollowRedirects = true
            conn.connectTimeout = TIMEOUT_MS
            conn.readTimeout = TIMEOUT_MS
            conn.setRequestProperty("User-Agent", "MusifyAndroid/1.0")
            conn.setRequestProperty("Accept", "image/*,*/*;q=0.8")
            try {
                val code = conn.responseCode
                if (code in 300..399) {
                    val location = conn.getHeaderField("Location")?.takeIf { it.isNotBlank() } ?: return null
                    currentUrl = URL(URL(currentUrl), location).toString()
                    redirects++
                    continue
                }
                if (code !in 200..299) {
                    Log.w(TAG, "Artwork HTTP $code for ${MusifyMediaService.sanitizeUriForLog(currentUrl)}")
                    return null
                }
                return conn.inputStream.use { it.readBytesCapped(MAX_IMAGE_BYTES) }
            } finally {
                conn.disconnect()
            }
        }
        return null
    }

    private fun java.io.InputStream.readBytesCapped(maxBytes: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8 * 1024)
        var total = 0
        while (true) {
            val read = read(buf)
            if (read <= 0) break
            total += read
            if (total > maxBytes) return null
            out.write(buf, 0, read)
        }
        return out.toByteArray().takeIf { it.isNotEmpty() }
    }

    private fun decodeScaledBitmap(bytes: ByteArray, maxDim: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > maxDim * 2 || bounds.outHeight / sample > maxDim * 2) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }

    private companion object {
        const val TAG = "MusifyBitmapLoader"
        const val MAX_ART_DIM_PX = 512
        const val MAX_IMAGE_BYTES = 4 * 1024 * 1024
        const val TIMEOUT_MS = 8_000
        const val MAX_REDIRECTS = 5
    }
}
