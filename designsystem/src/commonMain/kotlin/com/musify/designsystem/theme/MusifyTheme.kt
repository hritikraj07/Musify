/*
 * Musify — adapted Echo Music design tokens (GPL-3.0).
 * Theme seed (#ED5564), dark (#121212) / light (#FAFAFA) canvas hierarchy, translucent/flat
 * surface steps, and 24–28dp rounded geometry adapted from EchoMusicApp/Echo-Music
 * (https://github.com/EchoMusicApp/Echo-Music, v1.4.13, commit aacfe545e390a8354dfebd49951a813f8c6bb9ae,
 * copyright (c) Echo Music / Aditya Yadav (iad1tya) and contributors, GNU GPL-3.0).
 * Modifications: ported to Compose Multiplatform tokens inside Musify's :designsystem module.
 */
package com.musify.designsystem.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.musify.domain.model.ThemeMode

@Immutable
data class MusifyColorTokens(
    val background: Color,
    val surface: Color,
    val surfaceElevated: Color,
    val border: Color,
    val primaryAccent: Color,
    val onPrimaryAccent: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    val error: Color,
    val success: Color,
    val warning: Color,
    val isDark: Boolean
)

/** Echo Music default seed color (`Theme.kt:31`). */
val EchoDefaultThemeSeed = Color(0xFFED5564)

val DarkMusifyColors = MusifyColorTokens(
    background = Color(0xFF121212),       // Echo Music DESIGN.md dark surface canvas
    surface = Color(0xFF1E1E1E),          // Flat grouped card surface (approximates surfaceVariant 30%)
    surfaceElevated = Color(0xFF282828),  // Stadium-pill search bar, floating nav pill, mini-player, sheets
    border = Color(0xFF333333),           // Subtle 1dp hairline border on flat cards
    primaryAccent = EchoDefaultThemeSeed, // Echo Music DefaultThemeColor (#ED5564)
    onPrimaryAccent = Color(0xFF121212),
    textPrimary = Color(0xFFFFFFFF),
    textSecondary = Color(0xFFB3B3B3),
    textMuted = Color(0xFF8E8E8E),
    error = Color(0xFFFF6B73),
    success = Color(0xFF4ADE80),
    warning = Color(0xFFFBBF24),
    isDark = true
)

val LightMusifyColors = MusifyColorTokens(
    background = Color(0xFFFAFAFA),       // Echo Music DESIGN.md light surface tint
    surface = Color(0xFFF0F0F0),          // Grouped card surface
    surfaceElevated = Color(0xFFFFFFFF),  // Elevated pills, sheets, menus
    border = Color(0xFFDCDCDC),           // Crisp hairline border
    primaryAccent = Color(0xFFC63A48),    // WCAG AA accessible derivative of Echo #ED5564 on #FAFAFA/#FFFFFF
    onPrimaryAccent = Color(0xFFFFFFFF),
    textPrimary = Color(0xFF121212),
    textSecondary = Color(0xFF555555),
    textMuted = Color(0xFF737373),
    error = Color(0xFFB3261E),
    success = Color(0xFF1E7E45),
    warning = Color(0xFF9A6700),
    isDark = false
)

val LocalMusifyColors = staticCompositionLocalOf { DarkMusifyColors }

object MusifySpacing {
    val xxs: Dp = 4.dp
    val xs: Dp = 8.dp
    val sm: Dp = 12.dp
    val md: Dp = 16.dp
    val lg: Dp = 24.dp
    val xl: Dp = 32.dp
    val xxl: Dp = 48.dp
}

/** Rounded geometry matching Echo Music DESIGN.md (`24dp` cards/containers, `28dp` sheets). */
object MusifyRadii {
    val artwork: Dp = 12.dp
    val control: Dp = 16.dp
    val container: Dp = 24.dp
    val sheet: Dp = 28.dp
}

private val MusifyShapes = Shapes(
    extraSmall = RoundedCornerShape(MusifyRadii.artwork),
    small = RoundedCornerShape(MusifyRadii.control),
    medium = RoundedCornerShape(MusifyRadii.container),
    large = RoundedCornerShape(MusifyRadii.sheet),
    extraLarge = RoundedCornerShape(MusifyRadii.sheet)
)

val MusifyTypography = Typography(
    displaySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 32.sp,
        lineHeight = 38.sp,
        letterSpacing = (-0.5).sp
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 24.sp,
        lineHeight = 30.sp,
        letterSpacing = (-0.3).sp
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 26.sp
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp,
        lineHeight = 28.sp
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 18.sp
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 18.sp
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        fontFeatureSettings = "tnum"
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 10.sp,
        lineHeight = 14.sp,
        fontFeatureSettings = "tnum"
    )
)

@Composable
fun MusifyTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    reduceMotion: Boolean = false,
    content: @Composable () -> Unit
) {
    val useDark = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
    }
    val tokens = if (useDark) DarkMusifyColors else LightMusifyColors

    val colorScheme = if (useDark) {
        darkColorScheme(
            primary = tokens.primaryAccent,
            onPrimary = tokens.onPrimaryAccent,
            secondary = tokens.primaryAccent,
            onSecondary = tokens.onPrimaryAccent,
            background = tokens.background,
            onBackground = tokens.textPrimary,
            surface = tokens.surface,
            onSurface = tokens.textPrimary,
            surfaceVariant = tokens.surfaceElevated,
            onSurfaceVariant = tokens.textSecondary,
            surfaceContainerLowest = Color(0xFF0A0A0A),
            surfaceContainerLow = Color(0xFF171717),
            surfaceContainer = tokens.surface,
            surfaceContainerHigh = Color(0xFF242424),
            surfaceContainerHighest = tokens.surfaceElevated,
            outline = tokens.border,
            outlineVariant = Color(0xFF2A2A2A),
            error = tokens.error
        )
    } else {
        lightColorScheme(
            primary = tokens.primaryAccent,
            onPrimary = tokens.onPrimaryAccent,
            secondary = tokens.primaryAccent,
            onSecondary = tokens.onPrimaryAccent,
            background = tokens.background,
            onBackground = tokens.textPrimary,
            surface = tokens.surface,
            onSurface = tokens.textPrimary,
            surfaceVariant = tokens.surfaceElevated,
            onSurfaceVariant = tokens.textSecondary,
            surfaceContainerLowest = Color(0xFFFFFFFF),
            surfaceContainerLow = Color(0xFFF6F6F6),
            surfaceContainer = tokens.surface,
            surfaceContainerHigh = Color(0xFFE8E8E8),
            surfaceContainerHighest = Color(0xFFE2E2E2),
            outline = tokens.border,
            outlineVariant = Color(0xFFE5E5E5),
            error = tokens.error
        )
    }

    CompositionLocalProvider(
        LocalMusifyColors provides tokens,
        LocalReduceMotion provides reduceMotion
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = MusifyTypography,
            shapes = MusifyShapes,
            content = content
        )
    }
}

object MusifyThemeTokens {
    val colors: MusifyColorTokens
        @Composable get() = LocalMusifyColors.current
}
