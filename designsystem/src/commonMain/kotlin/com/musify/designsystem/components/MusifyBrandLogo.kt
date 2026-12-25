package com.musify.designsystem.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.musify.designsystem.theme.MusifyThemeTokens

/**
 * Unified circular MUSIFY M-Note brand mark matching the Android launcher icon
 * with identical optically centered geometry across Android, JVM, and iOS.
 */
@Composable
fun MusifyBrandLogo(
    modifier: Modifier = Modifier,
    size: Dp = 28.dp,
    showBadge: Boolean = true,
    badgeColor: Color = MusifyThemeTokens.colors.primaryAccent,
    glyphColor: Color = Color.White
) {
    val containerModifier = if (showBadge) {
        modifier
            .size(size)
            .clip(CircleShape)
            .background(badgeColor)
    } else {
        modifier.size(size)
    }

    Box(modifier = containerModifier, contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            // Exact same optically centered coordinates as res/drawable/ic_launcher_foreground.xml
            val scale = if (showBadge) this.size.minDimension / 72f else this.size.minDimension / 56f
            val center = this.size.minDimension / 2f
            fun px(x: Float) = center + (x - 54f) * scale
            fun py(y: Float) = center + (y - 54f) * scale

            val headRx = 7.91f * scale
            val headRy = 5.76f * scale
            val headSize = Size(headRx * 2f, headRy * 2f)

            val leftCenter = Offset(px(37.70f), py(65.31f))
            rotate(degrees = -20f, pivot = leftCenter) {
                drawOval(
                    color = glyphColor,
                    topLeft = Offset(leftCenter.x - headRx, leftCenter.y - headRy),
                    size = headSize
                )
            }

            val rightCenter = Offset(px(67.80f), py(65.31f))
            rotate(degrees = -20f, pivot = rightCenter) {
                drawOval(
                    color = glyphColor,
                    topLeft = Offset(rightCenter.x - headRx, rightCenter.y - headRy),
                    size = headSize
                )
            }

            val stemBeam = Path().apply {
                moveTo(px(42.69f), py(63.93f))
                lineTo(px(42.69f), py(38.99f))
                lineTo(px(57.74f), py(52.75f))
                lineTo(px(72.79f), py(38.99f))
                lineTo(px(72.79f), py(63.93f))
            }
            drawPath(
                path = stemBeam,
                color = glyphColor,
                style = Stroke(
                    width = 6.54f * scale,
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round
                )
            )
        }
    }
}
