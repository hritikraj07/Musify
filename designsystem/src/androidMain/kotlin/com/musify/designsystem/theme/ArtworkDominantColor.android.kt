package com.musify.designsystem.theme

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.request.SuccessResult
import coil3.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Collections

private const val MAX_CACHE_ENTRIES = 64
private val dominantColorCache: MutableMap<String, Color> = Collections.synchronizedMap(
    object : LinkedHashMap<String, Color>(MAX_CACHE_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Color>?): Boolean {
            return size > MAX_CACHE_ENTRIES
        }
    }
)

@Composable
actual fun rememberArtworkDominantColor(
    imageUrl: String?,
    fallback: Color
): Color {
    val context = LocalContext.current
    var extracted by remember(imageUrl, fallback) {
        mutableStateOf(
            if (imageUrl.isNullOrBlank()) fallback else dominantColorCache[imageUrl] ?: fallback
        )
    }

    LaunchedEffect(imageUrl, fallback) {
        if (imageUrl.isNullOrBlank()) {
            extracted = fallback
            return@LaunchedEffect
        }
        dominantColorCache[imageUrl]?.let { cached ->
            extracted = cached
            return@LaunchedEffect
        }
        val color = withContext(Dispatchers.IO) {
            runCatching {
                val request = ImageRequest.Builder(context)
                    .data(imageUrl)
                    .size(48)
                    .allowHardware(false)
                    .build()
                val result = SingletonImageLoader.get(context).execute(request)
                val bitmap = (result as? SuccessResult)?.image?.toBitmap() ?: return@runCatching fallback
                extractMoodyLyricsTint(bitmap, fallback)
            }.getOrDefault(fallback)
        }
        dominantColorCache[imageUrl] = color
        extracted = color
    }

    return extracted
}

/**
 * Samples a small bitmap into 12 hue buckets weighted by saturation & mid-range luminance,
 * then normalizes saturation/value so crisp white lyrics remain highly legible.
 */
private fun extractMoodyLyricsTint(bitmap: Bitmap, fallback: Color): Color {
    val width = bitmap.width
    val height = bitmap.height
    if (width <= 0 || height <= 0) return fallback

    val buckets = 12
    val hueWeights = FloatArray(buckets)
    val hueSin = FloatArray(buckets)
    val hueCos = FloatArray(buckets)
    val satSums = FloatArray(buckets)
    var totalR = 0L
    var totalG = 0L
    var totalB = 0L
    var totalCount = 0

    val hsv = FloatArray(3)
    val stepX = (width / 24).coerceAtLeast(1)
    val stepY = (height / 24).coerceAtLeast(1)

    var y = 0
    while (y < height) {
        var x = 0
        while (x < width) {
            val pixel = bitmap.getPixel(x, y)
            val a = AndroidColor.alpha(pixel)
            if (a > 200) {
                val r = AndroidColor.red(pixel)
                val g = AndroidColor.green(pixel)
                val b = AndroidColor.blue(pixel)
                totalR += r
                totalG += g
                totalB += b
                totalCount++

                AndroidColor.RGBToHSV(r, g, b, hsv)
                val s = hsv[1]
                val v = hsv[2]
                // Favor chromatic mid-tone pixels over pure black/white borders
                if (s > 0.14f && v > 0.14f && v < 0.94f) {
                    val bucket = ((hsv[0] / 360f) * buckets).toInt().coerceIn(0, buckets - 1)
                    val weight = s * (1f - kotlin.math.abs(v - 0.52f))
                    val rad = Math.toRadians(hsv[0].toDouble())
                    hueWeights[bucket] += weight
                    hueSin[bucket] += (kotlin.math.sin(rad) * weight).toFloat()
                    hueCos[bucket] += (kotlin.math.cos(rad) * weight).toFloat()
                    satSums[bucket] += s * weight
                }
            }
            x += stepX
        }
        y += stepY
    }

    if (totalCount == 0) return fallback

    var bestBucket = -1
    var bestWeight = 0f
    for (i in 0 until buckets) {
        if (hueWeights[i] > bestWeight) {
            bestWeight = hueWeights[i]
            bestBucket = i
        }
    }

    val targetHsv = FloatArray(3)
    if (bestBucket >= 0 && bestWeight > 0.5f) {
        val avgAngle = Math.toDegrees(
            kotlin.math.atan2(hueSin[bestBucket].toDouble(), hueCos[bestBucket].toDouble())
        ).toFloat()
        val hue = if (avgAngle < 0f) avgAngle + 360f else avgAngle
        val avgSat = (satSums[bestBucket] / bestWeight).coerceIn(0.24f, 0.52f)
        targetHsv[0] = hue
        targetHsv[1] = avgSat
        targetHsv[2] = 0.36f // Rich moody backdrop (white lyrics remain > 7:1 contrast!)
    } else {
        // Mostly grayscale artwork — tint gently using average luminance
        AndroidColor.RGBToHSV(
            (totalR / totalCount).toInt(),
            (totalG / totalCount).toInt(),
            (totalB / totalCount).toInt(),
            targetHsv
        )
        targetHsv[1] = targetHsv[1].coerceAtMost(0.18f)
        targetHsv[2] = targetHsv[2].coerceIn(0.14f, 0.24f)
    }

    return Color(AndroidColor.HSVToColor(targetHsv))
}
