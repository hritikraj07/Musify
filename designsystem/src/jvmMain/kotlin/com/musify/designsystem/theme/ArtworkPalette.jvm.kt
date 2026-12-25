package com.musify.designsystem.theme

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

@Composable
actual fun rememberDominantArtworkColor(
    artworkUrl: String?,
    fallbackColor: Color
): Color = fallbackColor
