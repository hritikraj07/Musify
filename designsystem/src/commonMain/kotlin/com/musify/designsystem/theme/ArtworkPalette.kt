package com.musify.designsystem.theme

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

/**
 * Extracts a dominant/muted-vibrant accent color from [artworkUrl] (cached in memory per URL).
 * Falls back cleanly to [fallbackColor] when no artwork is available or on platforms without Palette.
 */
@Composable
expect fun rememberDominantArtworkColor(
    artworkUrl: String?,
    fallbackColor: Color
): Color

/**
 * Picks a crisp high-contrast foreground color (white or deep charcoal) for buttons/labels
 * tinted with an extracted album-art [backgroundColor].
 */
fun contrastOnArtworkColor(backgroundColor: Color): Color =
    if (backgroundColor.luminance() > 0.52f) Color(0xFF161920) else Color(0xFFF6F7FB)
