package com.musify.designsystem.theme

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/**
 * Extracts a rich, darkened dominant tint color from [imageUrl] suitable as an immersive
 * full-screen background behind crisp white lyrics text.
 *
 * Returns [fallback] immediately until loaded, or on platforms without bitmap extraction.
 */
@Composable
expect fun rememberArtworkDominantColor(
    imageUrl: String?,
    fallback: Color
): Color
