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

val DarkMusifyColors = MusifyColorTokens(
    background = Color(0xFF262A33),       // Unified slate background matching bottom nav (#262A33)
    surface = Color(0xFF2E333E),          // Subtle surface step for cards & active rows
    surfaceElevated = Color(0xFF353B48),  // Search bar, floating pill nav, mini-player, sheets
    border = Color(0xFF474E5E),           // Crisp hairline borders above #262A33
    primaryAccent = Color(0xFFEA6867),    // Coral-rose accent tuned for AA contrast (4.57:1 on #262A33)
    onPrimaryAccent = Color(0xFF171A21),
    textPrimary = Color(0xFFF3F5FA),      // 13.17:1 on #262A33
    textSecondary = Color(0xFFB4BAC9),    // 7.40:1 on #262A33
    textMuted = Color(0xFF9098AC),        // 4.98:1 on #262A33
    error = Color(0xFFE56B6F),
    success = Color(0xFF52B788),
    warning = Color(0xFFE9C46A),
    isDark = true
)

val LightMusifyColors = MusifyColorTokens(
    background = Color(0xFFF6F4EF),       // Warm off-white
    surface = Color(0xFFEDEAE2),          // Subtle contrast surface
    surfaceElevated = Color(0xFFFFFFFF),  // Crisp elevated surface
    border = Color(0xFFDAD5CA),           // Hairline border
    primaryAccent = Color(0xFFC24922),    // Deep Terracotta Copper (WCAG AA on light & white)
    onPrimaryAccent = Color(0xFFFFFFFF),
    textPrimary = Color(0xFF181A1D),      // Deep ink text
    textSecondary = Color(0xFF535862),    // High-contrast muted ink
    textMuted = Color(0xFF6B707B),
    error = Color(0xFFBA2D2D),
    success = Color(0xFF2D6A4F),
    warning = Color(0xFF9C6615),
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

object MusifyRadii {
    val artwork: Dp = 10.dp
    val control: Dp = 12.dp
    val container: Dp = 14.dp
    val sheet: Dp = 20.dp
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
        fontWeight = FontWeight.SemiBold,
        fontSize = 28.sp,
        lineHeight = 34.sp,
        letterSpacing = (-0.4).sp
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp,
        lineHeight = 28.sp,
        letterSpacing = (-0.2).sp
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 18.sp,
        lineHeight = 24.sp
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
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
            background = tokens.background,
            onBackground = tokens.textPrimary,
            surface = tokens.surface,
            onSurface = tokens.textPrimary,
            surfaceVariant = tokens.surfaceElevated,
            onSurfaceVariant = tokens.textSecondary,
            outline = tokens.border,
            error = tokens.error
        )
    } else {
        lightColorScheme(
            primary = tokens.primaryAccent,
            onPrimary = tokens.onPrimaryAccent,
            background = tokens.background,
            onBackground = tokens.textPrimary,
            surface = tokens.surface,
            onSurface = tokens.textPrimary,
            surfaceVariant = tokens.surfaceElevated,
            onSurfaceVariant = tokens.textSecondary,
            outline = tokens.border,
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
