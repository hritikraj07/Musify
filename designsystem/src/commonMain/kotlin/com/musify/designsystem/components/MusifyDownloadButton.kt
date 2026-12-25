package com.musify.designsystem.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.DownloadForOffline
import androidx.compose.material.icons.outlined.OfflinePin
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.musify.designsystem.theme.LocalReduceMotion
import com.musify.designsystem.theme.MusifyMotion
import com.musify.designsystem.theme.MusifyThemeTokens
import com.musify.designsystem.theme.musifyPressScale
import com.musify.domain.model.DownloadStatus
import com.musify.domain.model.TrackSourceType

/**
 * Single reusable download-to-device control shared across Search, Song Options,
 * Full Player, Lyrics, Queue, Playlists/Albums, and Downloads Library.
 *
 * Visually distinguishes:
 * - [DownloadStatus.NOT_DOWNLOADED] -> clear offline download symbol
 * - [DownloadStatus.RESOLVING] / [DownloadStatus.WAITING] -> indeterminate spinner (blocks dup taps)
 * - [DownloadStatus.DOWNLOADING] -> smooth real circular progress ring (or indeterminate when size unknown)
 * - [DownloadStatus.PAUSED] -> paused ring + resume affordance
 * - [DownloadStatus.DOWNLOADED] -> solid copper offline pin indicator (opens contextual action)
 * - [DownloadStatus.FAILED] -> retry affordance
 * - [DownloadStatus.UNAVAILABLE] -> muted unavailable cloud-off symbol
 */
@Composable
fun MusifyDownloadButton(
    status: DownloadStatus,
    progressPercent: Int = 0,
    isIndeterminate: Boolean = false,
    isDownloadable: Boolean = true,
    sourceType: TrackSourceType = TrackSourceType.STREAMING,
    onDownloadClick: () -> Unit,
    onPauseClick: (() -> Unit)? = null,
    onResumeClick: (() -> Unit)? = null,
    onCancelClick: (() -> Unit)? = null,
    onRetryClick: (() -> Unit)? = null,
    onDownloadedClick: (() -> Unit)? = null,
    size: Dp = 44.dp,
    iconSize: Dp = 22.dp,
    showPercentageText: Boolean = false,
    onUnavailableClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val colors = MusifyThemeTokens.colors
    val reduceMotion = LocalReduceMotion.current
    val interactionSource = remember { MutableInteractionSource() }

    val effectiveStatus = when {
        sourceType == TrackSourceType.LOCAL || sourceType == TrackSourceType.DOWNLOADED || status == DownloadStatus.DOWNLOADED ->
            DownloadStatus.DOWNLOADED
        status == DownloadStatus.NOT_DOWNLOADED && !isDownloadable -> DownloadStatus.UNAVAILABLE
        else -> status
    }

    val a11yLabel = when (effectiveStatus) {
        DownloadStatus.NOT_DOWNLOADED, DownloadStatus.CANCELLED -> "Download for offline playback"
        DownloadStatus.RESOLVING -> "Resolving audio for download"
        DownloadStatus.WAITING -> "Waiting to download"
        DownloadStatus.DOWNLOADING -> if (isIndeterminate) "Downloading audio" else "Downloading $progressPercent percent"
        DownloadStatus.PAUSED -> "Download paused at $progressPercent percent. Tap to resume"
        DownloadStatus.DOWNLOADED -> "Available offline"
        DownloadStatus.FAILED -> "Download failed. Tap to retry"
        DownloadStatus.UNAVAILABLE -> "Offline download unavailable for this track"
    }

    val isEnabled = when (effectiveStatus) {
        DownloadStatus.RESOLVING -> false
        DownloadStatus.UNAVAILABLE -> onUnavailableClick != null
        DownloadStatus.DOWNLOADED -> onDownloadedClick != null
        else -> true
    }

    val handleClick: () -> Unit = {
        when (effectiveStatus) {
            DownloadStatus.NOT_DOWNLOADED, DownloadStatus.CANCELLED -> onDownloadClick()
            DownloadStatus.WAITING -> onCancelClick?.invoke()
            DownloadStatus.DOWNLOADING -> {
                if (onPauseClick != null) onPauseClick()
                else onCancelClick?.invoke()
            }
            DownloadStatus.PAUSED -> (onResumeClick ?: onDownloadClick).invoke()
            DownloadStatus.FAILED -> (onRetryClick ?: onDownloadClick).invoke()
            DownloadStatus.DOWNLOADED -> onDownloadedClick?.invoke()
            DownloadStatus.UNAVAILABLE -> onUnavailableClick?.invoke()
            DownloadStatus.RESOLVING -> Unit
        }
    }

    Box(
        modifier = modifier
            .size(size)
            .musifyPressScale(interactionSource, pressedScale = 0.9f)
            .clip(CircleShape)
            .semantics { contentDescription = a11yLabel }
            .clickable(
                enabled = isEnabled,
                role = Role.Button,
                interactionSource = interactionSource,
                indication = null,
                onClick = handleClick
            ),
        contentAlignment = Alignment.Center
    ) {
        val animMs = if (reduceMotion) 0 else MusifyMotion.QuickDurationMs
        AnimatedContent(
            targetState = effectiveStatus,
            transitionSpec = {
                (fadeIn(tween(animMs)) + scaleIn(tween(animMs), initialScale = 0.82f))
                    .togetherWith(fadeOut(tween(animMs)) + scaleOut(tween(animMs), targetScale = 0.82f))
            },
            label = "musify_download_state"
        ) { state ->
            when (state) {
                DownloadStatus.NOT_DOWNLOADED, DownloadStatus.CANCELLED -> {
                    Icon(
                        imageVector = Icons.Outlined.DownloadForOffline,
                        contentDescription = null,
                        tint = colors.textSecondary,
                        modifier = Modifier.size(iconSize)
                    )
                }
                DownloadStatus.RESOLVING, DownloadStatus.WAITING -> {
                    Box(contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(iconSize),
                            strokeWidth = 2.dp,
                            color = colors.primaryAccent,
                            trackColor = colors.border,
                            strokeCap = StrokeCap.Round
                        )
                        if (state == DownloadStatus.WAITING && onCancelClick != null) {
                            Icon(
                                imageVector = Icons.Outlined.Stop,
                                contentDescription = null,
                                tint = colors.textSecondary,
                                modifier = Modifier.size(10.dp)
                            )
                        }
                    }
                }
                DownloadStatus.DOWNLOADING -> {
                    val animatedProgress by animateFloatAsState(
                        targetValue = (progressPercent / 100f).coerceIn(0f, 1f),
                        animationSpec = tween(durationMillis = if (reduceMotion) 0 else 220),
                        label = "download_arc"
                    )
                    Box(contentAlignment = Alignment.Center) {
                        if (isIndeterminate) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(iconSize + 2.dp),
                                strokeWidth = 2.2.dp,
                                color = colors.primaryAccent,
                                trackColor = colors.border,
                                strokeCap = StrokeCap.Round
                            )
                        } else {
                            CircularProgressIndicator(
                                progress = { animatedProgress },
                                modifier = Modifier.size(iconSize + 2.dp),
                                strokeWidth = 2.2.dp,
                                color = colors.primaryAccent,
                                trackColor = colors.border,
                                strokeCap = StrokeCap.Round
                            )
                        }
                        if (showPercentageText && !isIndeterminate) {
                            Text(
                                text = "$progressPercent",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontSize = 8.sp,
                                    fontWeight = FontWeight.Bold
                                ),
                                color = colors.textPrimary
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Outlined.Pause,
                                contentDescription = null,
                                tint = colors.primaryAccent,
                                modifier = Modifier.size(11.dp)
                            )
                        }
                    }
                }
                DownloadStatus.PAUSED -> {
                    val pct = (progressPercent / 100f).coerceIn(0f, 1f)
                    Box(
                        modifier = Modifier
                            .size(iconSize + 2.dp)
                            .background(colors.surfaceElevated, CircleShape)
                            .border(1.dp, colors.primaryAccent.copy(alpha = 0.55f), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        if (pct > 0f) {
                            CircularProgressIndicator(
                                progress = { pct },
                                modifier = Modifier.size(iconSize + 2.dp),
                                strokeWidth = 2.dp,
                                color = colors.primaryAccent.copy(alpha = 0.7f),
                                trackColor = colors.border,
                                strokeCap = StrokeCap.Round
                            )
                        }
                        Icon(
                            imageVector = Icons.Outlined.DownloadForOffline,
                            contentDescription = null,
                            tint = colors.primaryAccent,
                            modifier = Modifier.size(13.dp)
                        )
                    }
                }
                DownloadStatus.DOWNLOADED -> {
                    Icon(
                        imageVector = Icons.Outlined.OfflinePin,
                        contentDescription = null,
                        tint = colors.primaryAccent,
                        modifier = Modifier.size(iconSize)
                    )
                }
                DownloadStatus.FAILED -> {
                    Icon(
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = null,
                        tint = colors.error,
                        modifier = Modifier.size(iconSize)
                    )
                }
                DownloadStatus.UNAVAILABLE -> {
                    Icon(
                        imageVector = Icons.Outlined.CloudOff,
                        contentDescription = null,
                        tint = colors.textMuted,
                        modifier = Modifier.size(iconSize - 2.dp)
                    )
                }
            }
        }
    }
}
