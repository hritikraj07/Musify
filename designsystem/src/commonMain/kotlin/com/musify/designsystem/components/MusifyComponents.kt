package com.musify.designsystem.components

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Album
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.DownloadDone
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Favorite
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.SubcomposeAsyncImage
import com.musify.core.time.formatDurationMs
import com.musify.domain.model.DownloadStatus
import com.musify.designsystem.theme.LocalReduceMotion
import com.musify.designsystem.theme.MusifyMotion
import com.musify.designsystem.theme.MusifyRadii
import com.musify.designsystem.theme.MusifyPulseLogoLoader
import com.musify.designsystem.theme.MusifySkeletonList
import com.musify.designsystem.theme.MusifySpacing
import com.musify.designsystem.theme.MusifyThemeTokens
import com.musify.designsystem.theme.MusifyWaveLoader
import com.musify.designsystem.theme.musifyPressScale
import com.musify.designsystem.theme.rememberPulseScale
import com.musify.domain.model.DOWNLOADED_PLAYLIST_ID
import com.musify.domain.model.Playlist
import com.musify.domain.model.Track
import com.musify.domain.model.TrackSourceType

@Composable
fun MusifyArtwork(
    imageUrl: String?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    size: Dp? = null,
    cornerRadius: Dp = MusifyRadii.artwork,
    collageUrls: List<String> = emptyList(),
    isAlbumPlaceholder: Boolean = false,
    fallbackIcon: ImageVector? = null
) {
    val colors = MusifyThemeTokens.colors
    val shape = RoundedCornerShape(cornerRadius)
    val sizedModifier = if (size != null) modifier.size(size) else modifier.aspectRatio(1f)

    Box(
        modifier = sizedModifier
            .clip(shape)
            .background(colors.surface)
            .border(1.dp, colors.border, shape),
        contentAlignment = Alignment.Center
    ) {
        when {
            !imageUrl.isNullOrBlank() -> {
                Crossfade(
                    targetState = imageUrl,
                    animationSpec = tween(durationMillis = if (LocalReduceMotion.current) 0 else MusifyMotion.CrossfadeDurationMs),
                    label = "artwork_crossfade"
                ) { url ->
                    SubcomposeAsyncImage(
                        model = url,
                        contentDescription = contentDescription,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                        loading = {
                            ArtworkFallbackIcon(isAlbumPlaceholder = isAlbumPlaceholder, customIcon = fallbackIcon)
                        },
                        error = {
                            ArtworkFallbackIcon(isAlbumPlaceholder = isAlbumPlaceholder, customIcon = fallbackIcon)
                        }
                    )
                }
            }
            collageUrls.size >= 4 -> {
                Column(modifier = Modifier.fillMaxSize()) {
                    Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        CollageCell(collageUrls[0], Modifier.weight(1f), fallbackIcon)
                        CollageCell(collageUrls[1], Modifier.weight(1f), fallbackIcon)
                    }
                    Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        CollageCell(collageUrls[2], Modifier.weight(1f), fallbackIcon)
                        CollageCell(collageUrls[3], Modifier.weight(1f), fallbackIcon)
                    }
                }
            }
            collageUrls.isNotEmpty() -> {
                SubcomposeAsyncImage(
                    model = collageUrls.first(),
                    contentDescription = contentDescription,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                    error = { ArtworkFallbackIcon(isAlbumPlaceholder = isAlbumPlaceholder, customIcon = fallbackIcon) }
                )
            }
            else -> {
                ArtworkFallbackIcon(isAlbumPlaceholder = isAlbumPlaceholder, customIcon = fallbackIcon)
            }
        }
    }
}

@Composable
private fun CollageCell(url: String, modifier: Modifier, fallbackIcon: ImageVector? = null) {
    SubcomposeAsyncImage(
        model = url,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = modifier.fillMaxSize(),
        error = { ArtworkFallbackIcon(isAlbumPlaceholder = false, customIcon = fallbackIcon) }
    )
}

@Composable
private fun ArtworkFallbackIcon(
    isAlbumPlaceholder: Boolean,
    customIcon: ImageVector? = null
) {
    val colors = MusifyThemeTokens.colors
    val gradColors = if (colors.isDark) {
        listOf(colors.surfaceElevated, colors.surface)
    } else {
        listOf(colors.surfaceElevated, colors.border.copy(alpha = 0.55f))
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.linearGradient(gradColors)),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = customIcon ?: if (isAlbumPlaceholder) Icons.Outlined.Album else Icons.Outlined.MusicNote,
            contentDescription = null,
            tint = if (customIcon != null) colors.primaryAccent else colors.textMuted,
            modifier = Modifier.size(if (customIcon != null) 34.dp else 22.dp)
        )
    }
}

@Composable
fun MusifySectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    actionLabel: String? = null,
    onActionClick: (() -> Unit)? = null
) {
    val colors = MusifyThemeTokens.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = MusifySpacing.md, vertical = MusifySpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.headlineSmall,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (actionLabel != null && onActionClick != null) {
            TextButton(onClick = onActionClick) {
                Text(
                    text = actionLabel,
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.primaryAccent
                )
            }
        }
    }
}

@Composable
fun MusifyTrackRow(
    track: Track,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isCurrentTrack: Boolean = false,
    isPlaying: Boolean = false,
    isLiked: Boolean = false,
    onLikeClick: (() -> Unit)? = null,
    downloadStatus: DownloadStatus? = null,
    downloadProgress: Int = 0,
    isDownloadIndeterminate: Boolean = false,
    onDownloadClick: (() -> Unit)? = null,
    onPauseDownloadClick: (() -> Unit)? = null,
    onResumeDownloadClick: (() -> Unit)? = null,
    onRetryDownloadClick: (() -> Unit)? = null,
    onCancelDownloadClick: (() -> Unit)? = null,
    onDownloadedClick: (() -> Unit)? = null,
    onMoreClick: (() -> Unit)? = null,
    showDivider: Boolean = true
) {
    val colors = MusifyThemeTokens.colors
    val rowBackground = if (isCurrentTrack) colors.surface else colors.background

    Column(modifier = modifier.fillMaxWidth().background(rowBackground)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp)
                .clickable(onClick = onClick)
                .padding(horizontal = MusifySpacing.md, vertical = MusifySpacing.xs),
            verticalAlignment = Alignment.CenterVertically
        ) {
            MusifyArtwork(
                imageUrl = track.artwork.bestForThumbnail(),
                contentDescription = "${track.displayTitle} cover",
                size = 48.dp,
                cornerRadius = MusifyRadii.artwork
            )

            Spacer(modifier = Modifier.width(MusifySpacing.sm))

            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = track.displayTitle,
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontWeight = if (isCurrentTrack) FontWeight.SemiBold else FontWeight.Medium
                        ),
                        color = if (isCurrentTrack) colors.primaryAccent else colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (track.versionTag != null) {
                        Spacer(modifier = Modifier.width(6.dp))
                        MusifyTag(label = track.versionTag!!.label)
                    }
                    when {
                        track.sourceType == TrackSourceType.DOWNLOADED -> {
                            Spacer(modifier = Modifier.width(6.dp))
                            MusifyTag(label = "Downloaded")
                        }
                        track.sourceType == TrackSourceType.LOCAL -> {
                            Spacer(modifier = Modifier.width(6.dp))
                            MusifyTag(label = "Local")
                        }
                    }
                }

                Spacer(modifier = Modifier.height(2.dp))

                Row(verticalAlignment = Alignment.CenterVertically) {
                    val subtitleParts = buildList {
                        add(track.artistName)
                        if (!track.albumName.isNullOrBlank()) add(track.albumName!!)
                        if (track.durationMs > 0L) add(formatDurationMs(track.durationMs))
                        if (track.isPreviewOnly) add("30-second preview")
                    }
                    Text(
                        text = subtitleParts.joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            if (isCurrentTrack && isPlaying) {
                Text(
                    text = "PLAYING",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.primaryAccent,
                    modifier = Modifier.padding(horizontal = 6.dp)
                )
            }

            if (onLikeClick != null) {
                val heartScale = rememberPulseScale(isLiked)
                IconButton(
                    onClick = onLikeClick,
                    modifier = Modifier.size(44.dp)
                ) {
                    Icon(
                        imageVector = if (isLiked) Icons.Outlined.Favorite else Icons.Outlined.FavoriteBorder,
                        contentDescription = if (isLiked) "Remove from favorites" else "Add to favorites",
                        tint = if (isLiked) colors.primaryAccent else colors.textSecondary,
                        modifier = Modifier
                            .size(20.dp)
                            .graphicsLayer {
                                scaleX = heartScale
                                scaleY = heartScale
                            }
                    )
                }
            }

            if (downloadStatus != null && onDownloadClick != null && track.sourceType != TrackSourceType.LOCAL) {
                MusifyDownloadButton(
                    status = downloadStatus,
                    progressPercent = downloadProgress,
                    isIndeterminate = isDownloadIndeterminate,
                    isDownloadable = track.isDownloadable && !track.isPreviewOnly,
                    sourceType = track.sourceType,
                    onDownloadClick = onDownloadClick,
                    onPauseClick = onPauseDownloadClick,
                    onResumeClick = onResumeDownloadClick,
                    onRetryClick = onRetryDownloadClick ?: onDownloadClick,
                    onCancelClick = onCancelDownloadClick,
                    onDownloadedClick = onDownloadedClick,
                    size = 40.dp,
                    iconSize = 20.dp
                )
            }

            if (onMoreClick != null) {
                IconButton(
                    onClick = onMoreClick,
                    modifier = Modifier.size(44.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.MoreVert,
                        contentDescription = "Track options",
                        tint = colors.textSecondary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
        if (showDivider) {
            HorizontalDivider(
                thickness = 0.5.dp,
                color = colors.border,
                modifier = Modifier.padding(start = 76.dp, end = MusifySpacing.md)
            )
        }
    }
}

@Composable
fun MusifyTag(
    label: String,
    modifier: Modifier = Modifier
) {
    val colors = MusifyThemeTokens.colors
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(4.dp),
        color = colors.surfaceElevated,
        border = BorderStroke(0.5.dp, colors.border)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = colors.textSecondary,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            maxLines = 1
        )
    }
}

@Composable
fun MusifyPlaylistCard(
    playlist: Playlist,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    width: Dp = 148.dp
) {
    val colors = MusifyThemeTokens.colors
    val hasCustom = !playlist.customArtworkUri.isNullOrBlank()
    val effectiveUrls = if (hasCustom) emptyList() else playlist.trackArtworkUrls
    val coverUrl = when {
        hasCustom -> playlist.customArtworkUri
        effectiveUrls.size >= 4 -> null
        else -> playlist.artwork.bestForThumbnail() ?: effectiveUrls.firstOrNull()
    }
    val fallbackIcon = when {
        playlist.id == DOWNLOADED_PLAYLIST_ID -> Icons.Outlined.DownloadDone
        playlist.isAlbum -> Icons.Outlined.Album
        else -> Icons.Outlined.LibraryMusic
    }
    Column(
        modifier = modifier
            .width(width)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(MusifySpacing.xxs)
    ) {
        MusifyArtwork(
            imageUrl = coverUrl,
            collageUrls = effectiveUrls,
            contentDescription = playlist.name,
            size = width - 8.dp,
            cornerRadius = 12.dp,
            isAlbumPlaceholder = playlist.isAlbum,
            fallbackIcon = fallbackIcon
        )
        Spacer(modifier = Modifier.height(MusifySpacing.xs))
        Text(
            text = playlist.name,
            style = MaterialTheme.typography.titleSmall,
            color = colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = if (playlist.trackCount > 0) "${playlist.ownerName} · ${playlist.trackCount} tracks" else playlist.ownerName,
            style = MaterialTheme.typography.bodySmall,
            color = colors.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun MusifyPrimaryButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    isLoading: Boolean = false,
    icon: ImageVector? = null,
    containerColor: Color? = null,
    contentColor: Color? = null
) {
    val colors = MusifyThemeTokens.colors
    val resolvedContainer = containerColor ?: colors.primaryAccent
    val resolvedContent = contentColor ?: colors.onPrimaryAccent
    val interaction = remember { MutableInteractionSource() }
    Button(
        onClick = onClick,
        enabled = enabled && !isLoading,
        interactionSource = interaction,
        modifier = modifier
            .heightIn(min = 48.dp)
            .musifyPressScale(interaction),
        shape = RoundedCornerShape(MusifyRadii.control),
        colors = ButtonDefaults.buttonColors(
            containerColor = resolvedContainer,
            contentColor = resolvedContent
        ),
        contentPadding = PaddingValues(horizontal = MusifySpacing.md, vertical = MusifySpacing.sm)
    ) {
        if (isLoading) {
            MusifyWaveLoader(size = 18.dp, color = resolvedContent)
            Spacer(modifier = Modifier.width(MusifySpacing.xs))
        } else if (icon != null) {
            Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(MusifySpacing.xs))
        }
        Text(text = label, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
fun MusifySecondaryButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null
) {
    val colors = MusifyThemeTokens.colors
    val interaction = remember { MutableInteractionSource() }
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interaction,
        modifier = modifier
            .heightIn(min = 48.dp)
            .musifyPressScale(interaction),
        shape = RoundedCornerShape(MusifyRadii.control),
        border = BorderStroke(1.dp, colors.border),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.textPrimary),
        contentPadding = PaddingValues(horizontal = MusifySpacing.md, vertical = MusifySpacing.sm)
    ) {
        if (icon != null) {
            Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(MusifySpacing.xs))
        }
        Text(text = label, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
fun MusifyLoadingState(
    message: String,
    modifier: Modifier = Modifier,
    showSkeleton: Boolean = true
) {
    val colors = MusifyThemeTokens.colors
    Column(
        modifier = modifier.fillMaxWidth().padding(vertical = MusifySpacing.md),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        if (showSkeleton) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(MusifySpacing.xs),
                modifier = Modifier.padding(horizontal = MusifySpacing.md, vertical = MusifySpacing.sm)
            ) {
                MusifyPulseLogoLoader(size = 44.dp)
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.textSecondary
                )
            }
            Spacer(modifier = Modifier.height(MusifySpacing.xs))
            MusifySkeletonList(rowCount = 4)
        } else {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MusifySpacing.sm),
                modifier = Modifier.padding(horizontal = MusifySpacing.md, vertical = MusifySpacing.sm)
            ) {
                MusifyPulseLogoLoader(size = 24.dp)
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.textSecondary
                )
            }
        }
    }
}

@Composable
fun MusifyEmptyState(
    title: String,
    message: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onActionClick: (() -> Unit)? = null
) {
    val colors = MusifyThemeTokens.colors
    Column(
        modifier = modifier.fillMaxWidth().padding(MusifySpacing.xl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = colors.textPrimary
        )
        Spacer(modifier = Modifier.height(MusifySpacing.xs))
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.textSecondary
        )
        if (actionLabel != null && onActionClick != null) {
            Spacer(modifier = Modifier.height(MusifySpacing.md))
            MusifySecondaryButton(label = actionLabel, onClick = onActionClick)
        }
    }
}

@Composable
fun MusifyErrorState(
    message: String,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MusifyThemeTokens.colors
    Column(
        modifier = modifier.fillMaxWidth().padding(MusifySpacing.xl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = Icons.Outlined.ErrorOutline,
            contentDescription = null,
            tint = colors.error,
            modifier = Modifier.size(28.dp)
        )
        Spacer(modifier = Modifier.height(MusifySpacing.xs))
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.textPrimary
        )
        Spacer(modifier = Modifier.height(MusifySpacing.md))
        MusifyPrimaryButton(label = "Retry", onClick = onRetry)
    }
}

@Composable
fun MusifyOfflineBanner(
    modifier: Modifier = Modifier
) {
    val colors = MusifyThemeTokens.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(colors.surface)
            .border(width = 0.5.dp, color = colors.border)
            .padding(horizontal = MusifySpacing.md, vertical = MusifySpacing.xs),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.Outlined.CloudOff,
            contentDescription = null,
            tint = colors.warning,
            modifier = Modifier.size(16.dp)
        )
        Spacer(modifier = Modifier.width(MusifySpacing.xs))
        Text(
            text = "Offline mode: showing cached metadata and local device audio",
            style = MaterialTheme.typography.bodySmall,
            color = colors.textSecondary
        )
    }
}
