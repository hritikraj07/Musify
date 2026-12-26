package com.musify.designsystem.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.material3.Surface
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import kotlin.math.PI
import kotlin.math.sin

object MusifyMotion {
    const val QuickDurationMs = 150
    const val StandardDurationMs = 260
    const val NavIndicatorDurationMs = 300
    const val CrossfadeDurationMs = 240
}

val LocalReduceMotion = staticCompositionLocalOf { false }

/**
 * Applies a subtle tactile scale press animation purely on the graphics layer
 * so no relayout occurs during user touch interactions.
 */
fun Modifier.musifyPressScale(
    interactionSource: MutableInteractionSource,
    pressedScale: Float = 0.96f
): Modifier = composed {
    val reduceMotion = LocalReduceMotion.current
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed && !reduceMotion) pressedScale else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "press_scale"
    )
    this.graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/**
 * Brief subtle pop animation when toggling discrete states such as Like/Favorite.
 */
@Composable
fun rememberPulseScale(active: Boolean): Float {
    val reduceMotion = LocalReduceMotion.current
    var pulsing by remember { mutableStateOf(false) }
    var initialized by remember { mutableStateOf(false) }

    LaunchedEffect(active) {
        if (!initialized) {
            initialized = true
        } else if (active && !reduceMotion) {
            pulsing = true
        }
    }

    val scale by animateFloatAsState(
        targetValue = if (pulsing) 1.24f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        finishedListener = { pulsing = false },
        label = "discrete_pulse_scale"
    )
    return scale
}

data class MusifyNavTab<T>(
    val value: T,
    val label: String,
    val icon: ImageVector
)

/**
 * Floating pill bottom navigation bar modeled after the reference design:
 * - Elevated rounded pill container (`surfaceElevated`, hairline border, shadow).
 * - Smoothly sliding inner active capsule expanding behind the selected destination.
 * - Selected tab displays icon + label; inactive tabs show crisp icons only.
 */
@Composable
fun <T> MusifySlidingNavBar(
    tabs: List<MusifyNavTab<T>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MusifyThemeTokens.colors
    val reduceMotion = LocalReduceMotion.current
    val selectedIndex = tabs.indexOfFirst { it.value == selected }.coerceAtLeast(0)
    val capsuleColor = if (colors.isDark) Color(0xFF3A3A3A) else colors.primaryAccent.copy(alpha = 0.14f)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 24.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .height(58.dp),
            shape = CircleShape,
            color = colors.surfaceElevated,
            shadowElevation = 8.dp
        ) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .border(0.8.dp, colors.border, CircleShape)
                    .padding(horizontal = 6.dp, vertical = 5.dp)
            ) {
                val count = tabs.size.coerceAtLeast(1)
                // Active tab gets slightly wider pill slot (~1.45x) so icon + label breathe nicely
                val activeSlotWidth = if (count == 1) maxWidth else maxWidth * 0.44f
                val inactiveSlotWidth = if (count <= 1) 0.dp else (maxWidth - activeSlotWidth) / (count - 1)
                val targetX = inactiveSlotWidth * selectedIndex
                val indicatorOffset by animateDpAsState(
                    targetValue = targetX,
                    animationSpec = tween(
                        durationMillis = if (reduceMotion) 0 else MusifyMotion.NavIndicatorDurationMs,
                        easing = FastOutSlowInEasing
                    ),
                    label = "floating_nav_indicator_x"
                )

                // Sliding active pill capsule
                Box(
                    modifier = Modifier
                        .offset(x = indicatorOffset)
                        .width(activeSlotWidth)
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .background(capsuleColor)
                )

                Row(
                    modifier = Modifier.fillMaxSize(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    tabs.forEachIndexed { idx, tab ->
                        val isSelected = tab.value == selected
                        val interaction = remember { MutableInteractionSource() }
                        val slotWidth by animateDpAsState(
                            targetValue = if (idx == selectedIndex) activeSlotWidth else inactiveSlotWidth,
                            animationSpec = tween(
                                durationMillis = if (reduceMotion) 0 else MusifyMotion.NavIndicatorDurationMs,
                                easing = FastOutSlowInEasing
                            ),
                            label = "nav_slot_width_$idx"
                        )
                        val tintColor by animateColorAsState(
                            targetValue = if (isSelected) colors.textPrimary else colors.textSecondary,
                            animationSpec = tween(durationMillis = if (reduceMotion) 0 else 200),
                            label = "nav_tab_tint_$idx"
                        )

                        Row(
                            modifier = Modifier
                                .width(slotWidth)
                                .fillMaxHeight()
                                .clip(CircleShape)
                                .clickable(
                                    interactionSource = interaction,
                                    indication = null
                                ) {
                                    if (tab.value != selected) onSelect(tab.value)
                                },
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = tab.icon,
                                contentDescription = tab.label,
                                tint = if (isSelected && !colors.isDark) colors.primaryAccent else tintColor,
                                modifier = Modifier.size(22.dp)
                            )
                            if (isSelected) {
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = tab.label,
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                    color = if (!colors.isDark) colors.primaryAccent else colors.textPrimary,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Scroll-driven two-state bottom bar matching the Echo Music reference video while preserving
 * all existing `MusifyThemeTokens.colors` tokens:
 * - Expanded (`isCollapsed = false`): floating rounded-pill nav bar with sliding active capsule,
 *   with `miniPlayerContent` stacked directly above it (`8.dp` gap) when `hasActiveTrack = true`.
 * - Collapsed (`isCollapsed = true`): smoothly morphs (`tween(260, FastOutSlowInEasing)`) into a
 *   single row with a `54.dp` circular active-tab button on the left and the compact `54.dp`
 *   stadium mini-player filling the remaining width to the right (`8.dp` gap).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun <T> MusifyCollapsibleBottomBar(
    tabs: List<MusifyNavTab<T>>,
    selected: T,
    onSelect: (T) -> Unit,
    isCollapsed: Boolean,
    hasActiveTrack: Boolean,
    onExpandRequest: () -> Unit,
    miniPlayerContent: @Composable (compact: Boolean, modifier: Modifier) -> Unit,
    modifier: Modifier = Modifier,
    onReselect: ((T) -> Unit)? = null,
    onLongPress: ((T) -> Unit)? = null
) {
    val colors = MusifyThemeTokens.colors
    val reduceMotion = LocalReduceMotion.current
    val haptic = LocalHapticFeedback.current
    val selectedIndex = tabs.indexOfFirst { it.value == selected }.coerceAtLeast(0)
    val activeTab = tabs.getOrNull(selectedIndex) ?: return
    val capsuleColor = if (colors.isDark) Color(0xFF3A3A3A) else colors.primaryAccent.copy(alpha = 0.14f)

    val collapseProgress by animateFloatAsState(
        targetValue = if (isCollapsed) 1f else 0f,
        animationSpec = if (reduceMotion) {
            tween(durationMillis = 0)
        } else {
            spring(dampingRatio = 0.86f, stiffness = Spring.StiffnessMediumLow)
        },
        label = "bottom_bar_collapse_progress"
    )

    val navExpandedHeight = 60.dp
    val navCollapsedSize = 54.dp
    val miniExpandedHeight = 62.dp
    val miniCollapsedHeight = 54.dp
    val rowGap = 8.dp

    val containerHeight = if (hasActiveTrack) {
        lerp(navExpandedHeight + rowGap + miniExpandedHeight, navCollapsedSize, collapseProgress)
    } else {
        lerp(navExpandedHeight, navCollapsedSize, collapseProgress)
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .height(containerHeight)
    ) {
        val fullWidth = maxWidth
        val navWidth = lerp(fullWidth, navCollapsedSize, collapseProgress)
        val navHeight = lerp(navExpandedHeight, navCollapsedSize, collapseProgress)
        val expandedAlpha = (1f - collapseProgress * 2f).coerceIn(0f, 1f)
        val collapsedAlpha = ((collapseProgress - 0.5f) * 2f).coerceIn(0f, 1f)

        // Mini-player pill: glides smoothly from stacked above the nav bar down onto the right of the circular button
        if (hasActiveTrack) {
            val miniWidth = lerp(
                fullWidth,
                (fullWidth - navCollapsedSize - rowGap).coerceAtLeast(0.dp),
                collapseProgress
            )
            val miniHeight = lerp(miniExpandedHeight, miniCollapsedHeight, collapseProgress)
            val miniOffsetX = lerp(0.dp, navCollapsedSize + rowGap, collapseProgress)
            val miniOffsetBottom = lerp(navExpandedHeight + rowGap, 0.dp, collapseProgress)

            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .offset(x = miniOffsetX, y = -miniOffsetBottom)
                    .width(miniWidth)
                    .height(miniHeight)
            ) {
                miniPlayerContent(collapseProgress >= 0.45f, Modifier.fillMaxSize())
            }
        }

        // Navigation pill: shrinks smoothly to the bottom-left circular active-tab button
        Surface(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .width(navWidth)
                .height(navHeight),
            shape = CircleShape,
            color = colors.surfaceElevated,
            shadowElevation = 8.dp
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .border(0.8.dp, colors.border, CircleShape)
            ) {
                if (expandedAlpha > 0.02f) {
                    BoxWithConstraints(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer { alpha = expandedAlpha }
                            .padding(horizontal = 6.dp, vertical = 5.dp)
                    ) {
                        val count = tabs.size.coerceAtLeast(1)
                        val activeSlotWidth = if (count == 1) maxWidth else maxWidth * 0.44f
                        val inactiveSlotWidth = if (count <= 1) 0.dp else (maxWidth - activeSlotWidth) / (count - 1)
                        val targetX = inactiveSlotWidth * selectedIndex
                        val indicatorOffset by animateDpAsState(
                            targetValue = targetX,
                            animationSpec = tween(
                                durationMillis = if (reduceMotion) 0 else MusifyMotion.NavIndicatorDurationMs,
                                easing = FastOutSlowInEasing
                            ),
                            label = "collapsible_nav_indicator_x"
                        )

                        // Sliding active pill capsule
                        Box(
                            modifier = Modifier
                                .offset(x = indicatorOffset)
                                .width(activeSlotWidth)
                                .fillMaxHeight()
                                .clip(CircleShape)
                                .background(capsuleColor)
                        )

                        Row(
                            modifier = Modifier.fillMaxSize(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            tabs.forEachIndexed { idx, tab ->
                                val isSelected = tab.value == selected
                                val interaction = remember { MutableInteractionSource() }
                                val slotWidth by animateDpAsState(
                                    targetValue = if (idx == selectedIndex) activeSlotWidth else inactiveSlotWidth,
                                    animationSpec = tween(
                                        durationMillis = if (reduceMotion) 0 else MusifyMotion.NavIndicatorDurationMs,
                                        easing = FastOutSlowInEasing
                                    ),
                                    label = "collapsible_nav_slot_width_$idx"
                                )
                                val tintColor by animateColorAsState(
                                    targetValue = if (isSelected) colors.textPrimary else colors.textSecondary,
                                    animationSpec = tween(durationMillis = if (reduceMotion) 0 else 200),
                                    label = "collapsible_nav_tab_tint_$idx"
                                )

                                Row(
                                    modifier = Modifier
                                        .width(slotWidth)
                                        .fillMaxHeight()
                                        .clip(CircleShape)
                                        .combinedClickable(
                                            interactionSource = interaction,
                                            indication = null,
                                            enabled = collapseProgress < 0.5f,
                                            onClick = {
                                                if (tab.value != selected) onSelect(tab.value)
                                                else onReselect?.invoke(tab.value)
                                            },
                                            onLongClick = if (onLongPress != null) {
                                                {
                                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                    onLongPress(tab.value)
                                                }
                                            } else null
                                        ),
                                    horizontalArrangement = Arrangement.Center,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = tab.icon,
                                        contentDescription = tab.label,
                                        tint = if (isSelected && !colors.isDark) colors.primaryAccent else tintColor,
                                        modifier = Modifier.size(22.dp)
                                    )
                                    if (isSelected) {
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = tab.label,
                                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                            color = if (!colors.isDark) colors.primaryAccent else colors.textPrimary,
                                            maxLines = 1
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                if (collapsedAlpha > 0.02f) {
                    val interaction = remember { MutableInteractionSource() }
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer { alpha = collapsedAlpha }
                            .clip(CircleShape)
                            .combinedClickable(
                                interactionSource = interaction,
                                indication = null,
                                enabled = collapseProgress >= 0.5f,
                                onClick = {
                                    onExpandRequest()
                                    onReselect?.invoke(activeTab.value)
                                },
                                onLongClick = if (onLongPress != null) {
                                    {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        onLongPress(activeTab.value)
                                    }
                                } else null
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = activeTab.icon,
                            contentDescription = "Expand navigation bar (${activeTab.label})",
                            tint = if (!colors.isDark) colors.primaryAccent else colors.textPrimary,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
            }
        }
    }
}

/**
 * Soft surface-matched shimmer brush for skeleton placeholders across dark and light modes.
 * Falls back to a calm flat fill when reduced motion is enabled.
 */
@Composable
fun rememberMusifyShimmerBrush(): Brush {
    val colors = MusifyThemeTokens.colors
    val reduceMotion = LocalReduceMotion.current
    val base = if (colors.isDark) colors.surface else colors.surface
    val highlight = if (colors.isDark) Color(0xFF383838) else Color(0xFFFAF8F4)

    if (reduceMotion) {
        return Brush.linearGradient(colors = listOf(base, base))
    }

    val transition = rememberInfiniteTransition(label = "musify_shimmer")
    val translate by transition.animateFloat(
        initialValue = -320f,
        targetValue = 980f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1280, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "shimmer_offset"
    )

    return Brush.linearGradient(
        colors = listOf(base, highlight, base),
        start = Offset(translate, 0f),
        end = Offset(translate + 340f, 180f)
    )
}

/**
 * Signature MUSIFY animated M-Note brand loader.
 * - When [pullProgress] is non-null (0f..1f), progressively draws the M-Note along its path
 *   and expands its coral-rose ring as the user pulls down to refresh.
 * - When [pullProgress] is null, runs a gentle harmonic beat pulse with radiating acoustic ripples.
 */
@Composable
fun MusifyPulseLogoLoader(
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
    pullProgress: Float? = null,
    badgeColor: Color = MusifyThemeTokens.colors.primaryAccent,
    glyphColor: Color = Color.White
) {
    val reduceMotion = LocalReduceMotion.current
    val isPulling = pullProgress != null
    val clampedPull = pullProgress?.coerceIn(0f, 1f) ?: 1f

    val pulsePhase = if (reduceMotion || isPulling) {
        0f
    } else {
        val transition = rememberInfiniteTransition(label = "musify_logo_pulse")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1350, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "logo_ripple_phase"
        ).value
    }

    val glyphScale = when {
        reduceMotion -> 1f
        isPulling -> 0.72f + 0.28f * clampedPull
        else -> 1f + 0.06f * sin(pulsePhase * 2f * PI).toFloat()
    }

    Box(modifier = modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val dim = this.size.minDimension
            val center = Offset(dim / 2f, dim / 2f)
            val badgeRadius = dim * 0.34f

            // Acoustic ripple rings radiating out during active loading
            if (!isPulling && !reduceMotion) {
                for (ringIdx in 0..1) {
                    val p = (pulsePhase + ringIdx * 0.5f) % 1f
                    val ringRadius = badgeRadius + (dim * 0.16f) * p
                    val ringAlpha = (1f - p) * 0.42f
                    drawCircle(
                        color = badgeColor.copy(alpha = ringAlpha),
                        radius = ringRadius,
                        center = center,
                        style = Stroke(width = (dim * 0.032f).coerceAtLeast(1.2f))
                    )
                }
            } else if (isPulling && clampedPull > 0.1f) {
                val sweep = 360f * clampedPull
                drawArc(
                    color = badgeColor.copy(alpha = 0.55f * clampedPull),
                    startAngle = -90f,
                    sweepAngle = sweep,
                    useCenter = false,
                    topLeft = Offset(dim * 0.08f, dim * 0.08f),
                    size = Size(dim * 0.84f, dim * 0.84f),
                    style = Stroke(width = (dim * 0.045f).coerceAtLeast(1.5f), cap = StrokeCap.Round)
                )
            }

            // Solid coral-rose circular badge matching launcher icon 1:1
            val effectiveBadgeRadius = if (isPulling) badgeRadius * (0.76f + 0.24f * clampedPull) else badgeRadius
            drawCircle(
                color = badgeColor,
                radius = effectiveBadgeRadius,
                center = center
            )

            // Optically centered M-Note glyph inside the badge
            val scale = (effectiveBadgeRadius * 2f / 72f) * glyphScale
            fun px(x: Float) = center.x + (x - 54f) * scale
            fun py(y: Float) = center.y + (y - 54f) * scale

            val fullPath = Path().apply {
                moveTo(px(42.69f), py(63.93f))
                lineTo(px(42.69f), py(38.99f))
                lineTo(px(57.74f), py(52.75f))
                lineTo(px(72.79f), py(38.99f))
                lineTo(px(72.79f), py(63.93f))
            }

            val strokePath = if (isPulling && clampedPull < 0.99f) {
                val pm = PathMeasure()
                pm.setPath(fullPath, forceClosed = false)
                Path().also { partial ->
                    pm.getSegment(0f, pm.length * clampedPull.coerceAtLeast(0.04f), partial, true)
                }
            } else {
                fullPath
            }

            drawPath(
                path = strokePath,
                color = glyphColor,
                style = Stroke(
                    width = (6.54f * scale).coerceAtLeast(1.2f),
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round
                )
            )

            // Note heads pop in naturally during pull gesture
            val headProgress = if (isPulling) ((clampedPull - 0.15f) / 0.7f).coerceIn(0f, 1f) else 1f
            if (headProgress > 0.05f) {
                val headRx = 7.91f * scale * headProgress
                val headRy = 5.76f * scale * headProgress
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
            }
        }
    }
}

/**
 * Custom pull-to-refresh container replacing the generic Material circular spinner with
 * MUSIFY's M-Note acoustic-ripple pill indicator.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MusifyPullToRefreshBox(
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    topPadding: Dp = 0.dp,
    content: @Composable () -> Unit
) {
    val colors = MusifyThemeTokens.colors
    val pullState = rememberPullToRefreshState()

    PullToRefreshBox(
        isRefreshing = isRefreshing,
        onRefresh = onRefresh,
        state = pullState,
        modifier = modifier,
        indicator = {
            val fraction = pullState.distanceFraction
            val visible = isRefreshing || fraction > 0.04f
            if (visible) {
                val visualScale = if (isRefreshing) 1f else fraction.coerceIn(0f, 1f)
                val slideDp = if (isRefreshing) 18.dp else (fraction.coerceIn(0f, 1.35f) * 34f).dp
                Surface(
                    shape = CircleShape,
                    color = colors.surfaceElevated,
                    shadowElevation = 6.dp,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = topPadding + slideDp)
                        .size(48.dp)
                        .graphicsLayer {
                            alpha = if (isRefreshing) 1f else (fraction * 1.4f).coerceIn(0f, 1f)
                            scaleX = 0.8f + 0.2f * visualScale
                            scaleY = 0.8f + 0.2f * visualScale
                        }
                        .border(1.dp, colors.border, CircleShape)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        MusifyPulseLogoLoader(
                            size = 42.dp,
                            pullProgress = if (isRefreshing) null else fraction.coerceIn(0f, 1f)
                        )
                    }
                }
            }
        }
    ) {
        content()
    }
}

/**
 * Full-screen layout-matched shimmer skeleton for the Home discovery feed.
 */
@Composable
fun MusifyHomeSkeleton(
    modifier: Modifier = Modifier
) {
    val shimmer = rememberMusifyShimmerBrush()
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = MusifySpacing.sm),
        verticalArrangement = Arrangement.spacedBy(MusifySpacing.md)
    ) {
        // 1. Top Songs For You editorial header + square carousel skeleton
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = MusifySpacing.md),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(shimmer)
            )
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(
                    modifier = Modifier
                        .width(160.dp)
                        .height(10.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(shimmer)
                )
                Box(
                    modifier = Modifier
                        .width(196.dp)
                        .height(22.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(shimmer)
                )
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = MusifySpacing.md),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            repeat(3) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(
                        modifier = Modifier
                            .size(144.dp)
                            .clip(RoundedCornerShape(MusifyRadii.artwork))
                            .background(shimmer)
                    )
                    Box(
                        modifier = Modifier
                            .width(120.dp)
                            .height(13.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(shimmer)
                    )
                    Box(
                        modifier = Modifier
                            .width(86.dp)
                            .height(10.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(shimmer)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(2.dp))

        // 2. Trending Hindi Songs compact list skeleton
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = MusifySpacing.md),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(
                    modifier = Modifier
                        .width(210.dp)
                        .height(22.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(shimmer)
                )
                Box(
                    modifier = Modifier
                        .width(138.dp)
                        .height(11.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(shimmer)
                )
            }
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(shimmer)
            )
        }
        MusifySkeletonList(rowCount = 4)

        // 3. Featured playlists carousel skeleton
        Box(
            modifier = Modifier
                .padding(horizontal = MusifySpacing.md)
                .width(220.dp)
                .height(20.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(shimmer)
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = MusifySpacing.md),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            repeat(3) {
                Box(
                    modifier = Modifier
                        .size(138.dp)
                        .clip(RoundedCornerShape(MusifyRadii.artwork))
                        .background(shimmer)
                )
            }
        }
    }
}

/**
 * Layout-matched shimmer skeleton for Search results (filter chips + top tracks + artists).
 */
@Composable
fun MusifySearchSkeleton(
    modifier: Modifier = Modifier
) {
    val shimmer = rememberMusifyShimmerBrush()
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = MusifySpacing.xs),
        verticalArrangement = Arrangement.spacedBy(MusifySpacing.sm)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = MusifySpacing.md),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf(54.dp, 74.dp, 72.dp, 76.dp).forEach { w ->
                Box(
                    modifier = Modifier
                        .width(w)
                        .height(34.dp)
                        .clip(CircleShape)
                        .background(shimmer)
                )
            }
        }
        Box(
            modifier = Modifier
                .padding(horizontal = MusifySpacing.md, vertical = 4.dp)
                .width(136.dp)
                .height(18.dp)
                .clip(RoundedCornerShape(5.dp))
                .background(shimmer)
        )
        MusifySkeletonList(rowCount = 5)
        Box(
            modifier = Modifier
                .padding(horizontal = MusifySpacing.md, vertical = 4.dp)
                .width(86.dp)
                .height(18.dp)
                .clip(RoundedCornerShape(5.dp))
                .background(shimmer)
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = MusifySpacing.md),
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            repeat(3) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(84.dp)
                            .clip(CircleShape)
                            .background(shimmer)
                    )
                    Box(
                        modifier = Modifier
                            .width(64.dp)
                            .height(11.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(shimmer)
                    )
                }
            }
        }
    }
}

/**
 * Shimmer skeleton track rows matching MusifyTrackRow dimensions cleanly.
 */
@Composable
fun MusifySkeletonList(
    modifier: Modifier = Modifier,
    rowCount: Int = 5
) {
    val shimmer = rememberMusifyShimmerBrush()

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = MusifySpacing.md, vertical = MusifySpacing.xs),
        verticalArrangement = Arrangement.spacedBy(MusifySpacing.sm)
    ) {
        repeat(rowCount) { index ->
            val titleFrac = when (index % 3) {
                0 -> 0.64f
                1 -> 0.52f
                else -> 0.72f
            }
            val subFrac = when (index % 3) {
                0 -> 0.40f
                1 -> 0.34f
                else -> 0.46f
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(MusifyRadii.artwork))
                        .background(shimmer)
                )
                Spacer(modifier = Modifier.width(MusifySpacing.sm))
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(titleFrac)
                            .height(13.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(shimmer)
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(subFrac)
                            .height(10.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(shimmer)
                    )
                }
                Spacer(modifier = Modifier.width(MusifySpacing.sm))
                Box(
                    modifier = Modifier
                        .size(width = 18.dp, height = 18.dp)
                        .clip(CircleShape)
                        .background(shimmer)
                )
            }
        }
    }
}

/**
 * Signature MUSIFY 5-bar waveform loading indicator.
 * Renders cleanly via Canvas with continuous harmonic wave motion in both light and dark themes
 * and respects reduced-motion preferences.
 */
@Composable
fun MusifyWaveLoader(
    modifier: Modifier = Modifier,
    size: Dp = 28.dp,
    color: Color = MusifyThemeTokens.colors.primaryAccent
) {
    val reduceMotion = LocalReduceMotion.current
    val staticHeights = remember { floatArrayOf(0.42f, 0.78f, 1.0f, 0.72f, 0.48f) }

    val phase = if (reduceMotion) {
        0f
    } else {
        val transition = rememberInfiniteTransition(label = "musify_wave_loader")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = (2.0 * PI).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1100, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "wave_phase"
        ).value
    }

    Canvas(modifier = modifier.size(size)) {
        val barCount = 5
        val gap = this.size.width * 0.11f
        val barWidth = ((this.size.width - gap * (barCount - 1)) / barCount).coerceAtLeast(1.5f)
        val radius = barWidth / 2f
        val maxH = this.size.height

        for (i in 0 until barCount) {
            val fraction = if (reduceMotion) {
                staticHeights[i]
            } else {
                // Balanced envelope weighted slightly higher at the center like Musify's acoustic mark
                val envelope = when (i) {
                    0, 4 -> 0.78f
                    1, 3 -> 0.92f
                    else -> 1.0f
                }
                val wave = 0.5f + 0.5f * sin(phase - i * 0.85f)
                (0.28f + 0.72f * wave) * envelope
            }
            val barH = (maxH * fraction).coerceAtLeast(barWidth)
            val left = i * (barWidth + gap)
            val top = (maxH - barH) / 2f
            drawRoundRect(
                color = color,
                topLeft = Offset(left, top),
                size = Size(barWidth, barH),
                cornerRadius = CornerRadius(radius, radius)
            )
        }
    }
}
