package com.musify.designsystem.theme

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

@Composable
actual fun rememberArtworkDominantColor(
    imageUrl: String?,
    fallback: Color
): Color = fallback
