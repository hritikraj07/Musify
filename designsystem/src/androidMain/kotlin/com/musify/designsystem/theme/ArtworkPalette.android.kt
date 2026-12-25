package com.musify.designsystem.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.palette.graphics.Palette
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Collections

private val paletteColorCache: MutableMap<String, Color> =
    Collections.synchronizedMap(
        object : LinkedHashMap<String, Color>(48, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Color>?): Boolean =
                size > 64
        }
    )

@Composable
actual fun rememberDominantArtworkColor(
    artworkUrl: String?,
    fallbackColor: Color
): Color {
    val context = LocalContext.current.applicationContext
    var extracted by remember(artworkUrl, fallbackColor) {
        mutableStateOf(
            artworkUrl?.let { paletteColorCache[it] } ?: fallbackColor
        )
    }

    LaunchedEffect(artworkUrl) {
        val url = artworkUrl?.takeIf { it.isNotBlank() } ?: run {
            extracted = fallbackColor
            return@LaunchedEffect
        }
        paletteColorCache[url]?.let { cached ->
            extracted = cached
            return@LaunchedEffect
        }
        val swatchColor = withContext(Dispatchers.IO) {
            runCatching {
                val loader = SingletonImageLoader.get(context)
                val req = ImageRequest.Builder(context)
                    .data(url)
                    .size(128, 128)
                    .allowHardware(false)
                    .build()
                val bitmap = loader.execute(req).image?.toBitmap() ?: return@runCatching null
                val palette = Palette.from(bitmap).generate()
                val argb = palette.vibrantSwatch?.rgb
                    ?: palette.mutedSwatch?.rgb
                    ?: palette.dominantSwatch?.rgb
                    ?: palette.darkVibrantSwatch?.rgb
                    ?: fallbackColor.toArgb()
                Color(argb)
            }.getOrNull()
        }
        if (swatchColor != null) {
            paletteColorCache[url] = swatchColor
            extracted = swatchColor
        } else {
            extracted = fallbackColor
        }
    }

    return extracted
}
