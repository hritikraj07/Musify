package com.musify.feature.player

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.zIndex
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.DragHandle
import androidx.compose.material.icons.outlined.Favorite
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Lyrics
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Radio
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material.icons.outlined.RepeatOne
import androidx.compose.material.icons.outlined.Shuffle
import androidx.compose.material.icons.outlined.SkipNext
import androidx.compose.material.icons.outlined.SkipPrevious
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import kotlinx.coroutines.delay
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.musify.core.time.formatDurationMs
import com.musify.designsystem.components.AddToPlaylistDialog
import com.musify.designsystem.components.MusifyArtwork
import com.musify.designsystem.components.MusifyDownloadButton
import com.musify.designsystem.components.MusifyEmptyState
import com.musify.designsystem.components.MusifyTag
import com.musify.designsystem.components.MusifyTrackOptionsSheet
import com.musify.designsystem.theme.LocalReduceMotion
import com.musify.designsystem.theme.MusifyMotion
import com.musify.designsystem.theme.MusifyRadii
import com.musify.designsystem.theme.MusifySpacing
import com.musify.designsystem.theme.MusifyThemeTokens
import com.musify.designsystem.theme.MusifyWaveLoader
import com.musify.designsystem.theme.musifyPressScale
import com.musify.designsystem.theme.rememberArtworkDominantColor
import com.musify.designsystem.theme.rememberPulseScale
import com.musify.domain.model.DownloadRecord
import com.musify.domain.model.DownloadStatus
import com.musify.domain.model.PlaybackState
import com.musify.domain.model.PlaybackStatus
import com.musify.domain.model.QueueItem
import com.musify.domain.model.QueueItemOrigin
import com.musify.domain.model.RepeatMode
import com.musify.domain.model.Track
import com.musify.domain.model.TrackSourceType

@Composable
fun MiniPlayerBar(
    playback: PlaybackState,
    onOpenNowPlaying: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSkipNext: () -> Unit,
    modifier: Modifier = Modifier,
    onSkipPrevious: (() -> Unit)? = null,
    compact: Boolean = false,
    applyOuterPadding: Boolean = true
) {
    val track = playback.currentTrack ?: return
    val colors = MusifyThemeTokens.colors
    val progress = if (playback.durationMs > 0L) {
        (playback.positionMs.toFloat() / playback.durationMs.toFloat()).coerceIn(0f, 1f)
    } else 0f

    val barHeight = if (compact) 54.dp else 62.dp
    val ringSize = if (compact) 42.dp else 46.dp
    val artSize = if (compact) 38.dp else 42.dp
    val playBtnSize = if (compact) 38.dp else 42.dp
    val playIconSize = if (compact) 22.dp else 24.dp
    val skipBtnSize = if (compact) 30.dp else 38.dp
    val skipIconSize = if (compact) 18.dp else 20.dp

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (applyOuterPadding) Modifier.padding(horizontal = 14.dp, vertical = 2.dp)
                else Modifier
            )
            .height(barHeight),
        shape = CircleShape,
        color = colors.surfaceElevated,
        shadowElevation = 8.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .border(0.8.dp, colors.border, CircleShape)
                .clickable(onClick = onOpenNowPlaying)
                .padding(start = if (compact) 6.dp else 8.dp, end = if (compact) 6.dp else 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Circular artwork with subtle progress ring
            Box(
                modifier = Modifier
                    .size(ringSize)
                    .drawBehind {
                        val strokeW = 2.dp.toPx()
                        drawCircle(
                            color = colors.border,
                            style = Stroke(width = strokeW)
                        )
                        if (progress > 0f) {
                            drawArc(
                                color = colors.primaryAccent,
                                startAngle = -90f,
                                sweepAngle = progress * 360f,
                                useCenter = false,
                                style = Stroke(width = strokeW, cap = StrokeCap.Round)
                            )
                        }
                    }
                    .padding(2.dp),
                contentAlignment = Alignment.Center
            ) {
                MusifyArtwork(
                    imageUrl = track.artwork.bestForThumbnail(),
                    contentDescription = track.displayTitle,
                    size = artSize,
                    cornerRadius = artSize / 2
                )
            }

            Spacer(modifier = Modifier.width(if (compact) 8.dp else 10.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = track.displayTitle,
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontWeight = FontWeight.SemiBold,
                        fontSize = if (compact) 13.sp else 14.sp
                    ),
                    color = colors.textPrimary,
                    maxLines = 1,
                    modifier = Modifier.basicMarquee()
                )
                Text(
                    text = track.artistName,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontSize = if (compact) 11.sp else 12.sp
                    ),
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (onSkipPrevious != null) {
                IconButton(onClick = onSkipPrevious, modifier = Modifier.size(skipBtnSize)) {
                    Icon(
                        imageVector = Icons.Outlined.SkipPrevious,
                        contentDescription = "Previous track",
                        tint = colors.textPrimary,
                        modifier = Modifier.size(skipIconSize)
                    )
                }
            }

            Spacer(modifier = Modifier.width(2.dp))

            val playCircleBg = if (colors.isDark) colors.textPrimary else colors.primaryAccent
            val playIconTint = if (colors.isDark) colors.background else colors.onPrimaryAccent
            Box(
                modifier = Modifier
                    .size(playBtnSize)
                    .clip(CircleShape)
                    .background(playCircleBg)
                    .clickable(onClick = onTogglePlayPause),
                contentAlignment = Alignment.Center
            ) {
                if (playback.isBuffering) {
                    MusifyWaveLoader(
                        size = 16.dp,
                        color = playIconTint
                    )
                } else {
                    val dur = if (LocalReduceMotion.current) 0 else MusifyMotion.QuickDurationMs
                    AnimatedContent(
                        targetState = playback.isPlaying,
                        transitionSpec = {
                            (fadeIn(tween(dur)) + scaleIn(tween(dur), initialScale = 0.8f))
                                .togetherWith(fadeOut(tween(dur)) + scaleOut(tween(dur), targetScale = 0.8f))
                        },
                        label = "mini_play_pause_morph"
                    ) { playing ->
                        Icon(
                            imageVector = if (playing) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                            contentDescription = if (playing) "Pause" else "Play",
                            tint = playIconTint,
                            modifier = Modifier.size(playIconSize)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.width(2.dp))

            IconButton(onClick = onSkipNext, modifier = Modifier.size(skipBtnSize)) {
                Icon(
                    imageVector = Icons.Outlined.SkipNext,
                    contentDescription = "Next track",
                    tint = colors.textPrimary,
                    modifier = Modifier.size(skipIconSize)
                )
            }
        }
    }
}

private val NowPlayingInk = Color.White
private val NowPlayingSecondaryInk = Color.White.copy(alpha = 0.72f)

@Composable
fun NowPlayingScreen(
    viewModel: PlayerViewModel,
    onCollapse: () -> Unit,
    onOpenQueue: () -> Unit,
    onOpenLyrics: () -> Unit,
    onOpenRelatedTracks: (Track) -> Unit,
    modifier: Modifier = Modifier,
    onShareTrack: ((Track) -> Unit)? = null
) {
    val state by viewModel.uiState.collectAsState()
    val colors = MusifyThemeTokens.colors
    val track = state.playback.currentTrack
    val reduceMotion = LocalReduceMotion.current

    val rawTint = rememberArtworkDominantColor(
        imageUrl = track?.artwork?.bestForFullScreen(),
        fallback = colors.background
    )
    val animatedTint by animateColorAsState(
        targetValue = rawTint,
        animationSpec = tween(durationMillis = if (reduceMotion) 0 else 650),
        label = "now_playing_artwork_tint"
    )
    val topBackdrop = animatedTint
    val midBackdrop = lerp(animatedTint, Color(0xFF0A0D12), 0.22f)
    val bottomBackdrop = lerp(animatedTint, Color(0xFF080A0E), 0.62f)

    val density = LocalDensity.current
    val swipeUpThresholdPx = with(density) { -72.dp.toPx() }
    val swipeDownThresholdPx = with(density) { 96.dp.toPx() }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colorStops = arrayOf(
                        0.0f to topBackdrop,
                        0.58f to midBackdrop,
                        0.82f to bottomBackdrop,
                        1.0f to Color(0xFF07090C)
                    )
                )
            )
            .pointerInput(track?.id) {
                var totalDragY = 0f
                var triggered = false
                detectVerticalDragGestures(
                    onDragStart = {
                        totalDragY = 0f
                        triggered = false
                    },
                    onDragCancel = {
                        totalDragY = 0f
                        triggered = false
                    },
                    onDragEnd = {
                        totalDragY = 0f
                        triggered = false
                    },
                    onVerticalDrag = { _, dragAmount ->
                        if (triggered) return@detectVerticalDragGestures
                        totalDragY += dragAmount
                        if (track != null && totalDragY < swipeUpThresholdPx) {
                            triggered = true
                            onOpenLyrics()
                        } else if (totalDragY > swipeDownThresholdPx) {
                            triggered = true
                            onCollapse()
                        }
                    }
                )
            }
    ) {
        if (track == null) {
            Column(
                modifier = Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding(),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                MusifyEmptyState(
                    title = "Nothing playing",
                    message = "Pick a song from Home, Search, or your Library to start playback.",
                    actionLabel = "Close",
                    onActionClick = onCollapse
                )
            }
            return@Box
        }

        var showVolumeBar by remember { mutableStateOf(false) }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = MusifySpacing.md)
        ) {
            // Top bar
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = MusifySpacing.xs),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                IconButton(onClick = onCollapse, modifier = Modifier.size(48.dp)) {
                    Icon(
                        imageVector = Icons.Outlined.KeyboardArrowDown,
                        contentDescription = "Minimize player",
                        tint = NowPlayingInk
                    )
                }

                Spacer(modifier = Modifier.weight(1f))

                IconButton(
                    onClick = { viewModel.setShowOptionsSheet(true) },
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.MoreHoriz,
                        contentDescription = "More options",
                        tint = NowPlayingInk
                    )
                }
            }

            if (state.playback.status == PlaybackStatus.ERROR && !state.playback.errorMessage.isNullOrBlank()) {
                val externalUrl = track.externalStoreUrl?.takeIf { it.isNotBlank() }
                val errorUriHandler = LocalUriHandler.current
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.surface, RoundedCornerShape(MusifyRadii.control))
                        .border(1.dp, colors.error, RoundedCornerShape(MusifyRadii.control))
                        .padding(MusifySpacing.sm)
                ) {
                    Text(
                        text = state.playback.errorMessage.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.error
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        if (externalUrl != null) {
                            TextButton(onClick = { runCatching { errorUriHandler.openUri(externalUrl) } }) {
                                Text("Open in YouTube", color = colors.textPrimary)
                            }
                        }
                        TextButton(onClick = viewModel::togglePlayPause) {
                            Text("Retry", color = colors.primaryAccent)
                        }
                    }
                }
                Spacer(modifier = Modifier.height(MusifySpacing.xs))
            }

            BoxWithConstraints(modifier = Modifier.weight(1f).fillMaxWidth()) {
                val isWide = maxWidth >= 600.dp
                if (isWide) {
                    Row(
                        modifier = Modifier.fillMaxSize().padding(vertical = MusifySpacing.md),
                        horizontalArrangement = Arrangement.spacedBy(MusifySpacing.xl),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                            contentAlignment = Alignment.Center
                        ) {
                            AnimatedContent(targetState = track.id, label = "now_playing_art_wide") { _ ->
                                MusifyArtwork(
                                    imageUrl = track.artwork.bestForFullScreen(),
                                    contentDescription = track.displayTitle,
                                    size = 260.dp,
                                    cornerRadius = MusifyRadii.container
                                )
                            }
                        }
                        Column(
                            modifier = Modifier.weight(1.1f),
                            verticalArrangement = Arrangement.Center
                        ) {
                            TrackMetadataAndLikeRow(
                                track = track,
                                isLiked = state.isCurrentTrackLiked,
                                onToggleLike = viewModel::toggleCurrentLike
                            )
                            Spacer(modifier = Modifier.height(MusifySpacing.md))
                            PlaybackSeekerAndControls(
                                playback = state.playback,
                                onSeek = viewModel::seekTo,
                                onToggleShuffle = viewModel::toggleShuffle,
                                onPrevious = viewModel::skipPrevious,
                                onTogglePlayPause = viewModel::togglePlayPause,
                                onNext = viewModel::skipNext,
                                onCycleRepeat = viewModel::cycleRepeatMode
                            )
                            Spacer(modifier = Modifier.height(MusifySpacing.md))
                            val activeDl = state.downloadsMap[track.id]
                            PlayerUtilityRow(
                                track = track,
                                downloadRecord = activeDl,
                                showVolumeBar = showVolumeBar,
                                volume = state.playback.volume,
                                onToggleVolumeBar = { showVolumeBar = !showVolumeBar },
                                onVolumeChange = viewModel::setVolume,
                                onOpenQueue = onOpenQueue,
                                onOpenLyrics = onOpenLyrics,
                                onDownloadClick = { viewModel.downloadTrack(track) },
                                onPauseDownload = { viewModel.pauseDownload(track.id) },
                                onResumeDownload = { viewModel.resumeDownload(track.id) },
                                onCancelDownload = { viewModel.cancelDownload(track.id) },
                                onDownloadedClick = { viewModel.setShowOptionsSheet(true) }
                            )
                        }
                    }
                } else {
                    Column(
                        modifier = Modifier.fillMaxSize().padding(vertical = MusifySpacing.sm),
                        verticalArrangement = Arrangement.SpaceBetween
                    ) {
                        Box(
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                            contentAlignment = Alignment.Center
                        ) {
                            AnimatedContent(targetState = track.id, label = "now_playing_art_portrait") { _ ->
                                MusifyArtwork(
                                    imageUrl = track.artwork.bestForFullScreen(),
                                    contentDescription = track.displayTitle,
                                    modifier = Modifier.fillMaxWidth(0.84f),
                                    cornerRadius = MusifyRadii.container
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(MusifySpacing.md))

                        TrackMetadataAndLikeRow(
                            track = track,
                            isLiked = state.isCurrentTrackLiked,
                            onToggleLike = viewModel::toggleCurrentLike
                        )

                        Spacer(modifier = Modifier.height(MusifySpacing.sm))

                        PlaybackSeekerAndControls(
                            playback = state.playback,
                            onSeek = viewModel::seekTo,
                            onToggleShuffle = viewModel::toggleShuffle,
                            onPrevious = viewModel::skipPrevious,
                            onTogglePlayPause = viewModel::togglePlayPause,
                            onNext = viewModel::skipNext,
                            onCycleRepeat = viewModel::cycleRepeatMode
                        )

                        Spacer(modifier = Modifier.height(MusifySpacing.sm))

                        val activeDl = state.downloadsMap[track.id]
                        PlayerUtilityRow(
                            track = track,
                            downloadRecord = activeDl,
                            showVolumeBar = showVolumeBar,
                            volume = state.playback.volume,
                            onToggleVolumeBar = { showVolumeBar = !showVolumeBar },
                            onVolumeChange = viewModel::setVolume,
                            onOpenQueue = onOpenQueue,
                            onOpenLyrics = onOpenLyrics,
                            onDownloadClick = { viewModel.downloadTrack(track) },
                            onPauseDownload = { viewModel.pauseDownload(track.id) },
                            onResumeDownload = { viewModel.resumeDownload(track.id) },
                            onCancelDownload = { viewModel.cancelDownload(track.id) },
                            onDownloadedClick = { viewModel.setShowOptionsSheet(true) }
                        )
                    }
                }
            }
        }
    }

    val uriHandler = LocalUriHandler.current
    if (state.showOptionsSheet && track != null) {
        val activeDl = state.downloadsMap[track.id]
        MusifyTrackOptionsSheet(
            track = track,
            isLiked = state.isCurrentTrackLiked,
            onDismiss = { viewModel.setShowOptionsSheet(false) },
            onPlayNext = viewModel::playNext,
            onAddToQueue = viewModel::addToQueue,
            onToggleLike = viewModel::toggleLike,
            onAddToPlaylistClick = { viewModel.setShowAddToPlaylistDialog(true) },
            onRelatedTracksClick = onOpenRelatedTracks,
            downloadStatus = activeDl?.status,
            downloadProgress = activeDl?.progressPercent ?: 0,
            onDownloadClick = viewModel::downloadTrack,
            onCancelDownloadClick = { viewModel.cancelDownload(it.id) },
            onDeleteDownloadClick = { viewModel.deleteDownload(it.id) },
            onOpenExternalStoreUrl = { url -> runCatching { uriHandler.openUri(url) } },
            onShareClick = onShareTrack
        )
    }

    if (state.showAddToPlaylistDialog && track != null) {
        AddToPlaylistDialog(
            track = track,
            playlists = state.userPlaylists,
            onDismiss = { viewModel.setShowAddToPlaylistDialog(false) },
            onSelectPlaylist = viewModel::addTrackToPlaylist,
            onCreatePlaylistAndAdd = viewModel::createPlaylistAndAdd
        )
    }
}

@Composable
private fun TrackMetadataAndLikeRow(
    track: Track,
    isLiked: Boolean,
    onToggleLike: () -> Unit
) {
    val colors = MusifyThemeTokens.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = track.displayTitle,
                    style = MaterialTheme.typography.headlineSmall,
                    color = NowPlayingInk,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (track.versionTag != null) {
                    Spacer(modifier = Modifier.width(8.dp))
                    MusifyTag(label = track.versionTag!!.label)
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = listOfNotNull(track.artistName, track.albumName).joinToString(" · "),
                style = MaterialTheme.typography.bodyLarge,
                color = NowPlayingSecondaryInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        val likeScale = rememberPulseScale(isLiked)
        IconButton(onClick = onToggleLike, modifier = Modifier.size(48.dp)) {
            Icon(
                imageVector = if (isLiked) Icons.Outlined.Favorite else Icons.Outlined.FavoriteBorder,
                contentDescription = if (isLiked) "Remove from favorites" else "Add to favorites",
                tint = if (isLiked) colors.primaryAccent else NowPlayingSecondaryInk,
                modifier = Modifier.graphicsLayer {
                    scaleX = likeScale
                    scaleY = likeScale
                }
            )
        }
    }
}

@Composable
private fun PlaybackSeekerAndControls(
    playback: PlaybackState,
    onSeek: (Long) -> Unit,
    onToggleShuffle: () -> Unit,
    onPrevious: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit,
    onCycleRepeat: () -> Unit
) {
    val colors = MusifyThemeTokens.colors
    val duration = playback.durationMs.coerceAtLeast(1L)
    var isDragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }

    val activeFraction = if (isDragging) {
        dragFraction
    } else {
        (playback.positionMs.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
    }

    val displayedPositionMs = if (isDragging) (dragFraction * duration).toLong() else playback.positionMs

    Column(modifier = Modifier.fillMaxWidth()) {
        Slider(
            value = activeFraction,
            onValueChange = { value ->
                isDragging = true
                dragFraction = value
            },
            onValueChangeFinished = {
                onSeek((dragFraction * duration).toLong())
                isDragging = false
            },
            colors = SliderDefaults.colors(
                thumbColor = NowPlayingInk,
                activeTrackColor = NowPlayingInk,
                inactiveTrackColor = NowPlayingInk.copy(alpha = 0.24f)
            ),
            modifier = Modifier.fillMaxWidth()
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = formatDurationMs(displayedPositionMs),
                style = MaterialTheme.typography.labelMedium,
                color = NowPlayingSecondaryInk
            )
            Text(
                text = formatDurationMs(playback.durationMs),
                style = MaterialTheme.typography.labelMedium,
                color = NowPlayingSecondaryInk
            )
        }

        Spacer(modifier = Modifier.height(MusifySpacing.sm))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onToggleShuffle, modifier = Modifier.size(48.dp)) {
                Icon(
                    imageVector = Icons.Outlined.Shuffle,
                    contentDescription = if (playback.shuffleEnabled) "Shuffle on" else "Shuffle off",
                    tint = if (playback.shuffleEnabled) colors.primaryAccent else NowPlayingSecondaryInk
                )
            }

            IconButton(onClick = onPrevious, modifier = Modifier.size(52.dp)) {
                Icon(
                    imageVector = Icons.Outlined.SkipPrevious,
                    contentDescription = "Previous",
                    tint = NowPlayingInk,
                    modifier = Modifier.size(32.dp)
                )
            }

            val playInteraction = remember { MutableInteractionSource() }
            val playDur = if (LocalReduceMotion.current) 0 else MusifyMotion.QuickDurationMs
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .musifyPressScale(playInteraction, pressedScale = 0.93f)
                    .clip(RoundedCornerShape(MusifyRadii.container))
                    .background(colors.primaryAccent)
                    .clickable(interactionSource = playInteraction, indication = null, onClick = onTogglePlayPause),
                contentAlignment = Alignment.Center
            ) {
                if (playback.isBuffering) {
                    MusifyWaveLoader(
                        size = 26.dp,
                        color = colors.onPrimaryAccent
                    )
                } else {
                    AnimatedContent(
                        targetState = playback.isPlaying,
                        transitionSpec = {
                            (fadeIn(tween(playDur)) + scaleIn(tween(playDur), initialScale = 0.78f))
                                .togetherWith(fadeOut(tween(playDur)) + scaleOut(tween(playDur), targetScale = 0.78f))
                        },
                        label = "now_playing_play_morph"
                    ) { playing ->
                        Icon(
                            imageVector = if (playing) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                            contentDescription = if (playing) "Pause" else "Play",
                            tint = colors.onPrimaryAccent,
                            modifier = Modifier.size(34.dp)
                        )
                    }
                }
            }

            IconButton(onClick = onNext, modifier = Modifier.size(52.dp)) {
                Icon(
                    imageVector = Icons.Outlined.SkipNext,
                    contentDescription = "Next",
                    tint = NowPlayingInk,
                    modifier = Modifier.size(32.dp)
                )
            }

            IconButton(onClick = onCycleRepeat, modifier = Modifier.size(48.dp)) {
                Icon(
                    imageVector = if (playback.repeatMode == RepeatMode.ONE) Icons.Outlined.RepeatOne else Icons.Outlined.Repeat,
                    contentDescription = "Repeat mode: ${playback.repeatMode.name}",
                    tint = if (playback.repeatMode != RepeatMode.OFF) colors.primaryAccent else NowPlayingSecondaryInk
                )
            }
        }
    }
}

@Composable
private fun PlayerUtilityRow(
    track: Track,
    downloadRecord: DownloadRecord?,
    showVolumeBar: Boolean,
    volume: Float,
    onToggleVolumeBar: () -> Unit,
    onVolumeChange: (Float) -> Unit,
    onOpenQueue: () -> Unit,
    onOpenLyrics: () -> Unit,
    onDownloadClick: () -> Unit,
    onPauseDownload: () -> Unit,
    onResumeDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onDownloadedClick: () -> Unit
) {
    val colors = MusifyThemeTokens.colors
    var downloadNotice by remember(track.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(downloadNotice) {
        if (downloadNotice != null) {
            delay(2_600L)
            downloadNotice = null
        }
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        downloadNotice?.let { msg ->
            Text(
                text = msg,
                style = MaterialTheme.typography.bodySmall,
                color = colors.textPrimary,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = MusifySpacing.xs)
                    .background(colors.surfaceElevated, RoundedCornerShape(MusifyRadii.control))
                    .border(0.8.dp, colors.border, RoundedCornerShape(MusifyRadii.control))
                    .padding(horizontal = MusifySpacing.sm, vertical = 8.dp)
            )
        }
        if (showVolumeBar) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.surface, RoundedCornerShape(MusifyRadii.control))
                    .padding(horizontal = MusifySpacing.sm, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.VolumeUp,
                    contentDescription = null,
                    tint = colors.textSecondary,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(MusifySpacing.xs))
                Slider(
                    value = volume,
                    onValueChange = onVolumeChange,
                    colors = SliderDefaults.colors(
                        thumbColor = colors.primaryAccent,
                        activeTrackColor = colors.primaryAccent,
                        inactiveTrackColor = colors.border
                    ),
                    modifier = Modifier.weight(1f)
                )
            }
            Spacer(modifier = Modifier.height(MusifySpacing.xs))
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = MusifySpacing.sm),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = onOpenLyrics, modifier = Modifier.heightIn(min = 44.dp)) {
                Icon(
                    imageVector = Icons.Outlined.Lyrics,
                    contentDescription = null,
                    tint = NowPlayingInk,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("Lyrics", color = NowPlayingInk)
                Icon(
                    imageVector = Icons.Outlined.KeyboardArrowUp,
                    contentDescription = null,
                    tint = NowPlayingSecondaryInk,
                    modifier = Modifier.size(16.dp)
                )
            }

            if (track.sourceType != TrackSourceType.LOCAL) {
                MusifyDownloadButton(
                    status = downloadRecord?.status ?: DownloadStatus.NOT_DOWNLOADED,
                    progressPercent = downloadRecord?.progressPercent ?: 0,
                    isIndeterminate = downloadRecord?.isIndeterminate == true,
                    isDownloadable = track.isDownloadable && !track.isPreviewOnly,
                    sourceType = track.sourceType,
                    onDownloadClick = onDownloadClick,
                    onPauseClick = onPauseDownload,
                    onResumeClick = onResumeDownload,
                    onCancelClick = onCancelDownload,
                    onRetryClick = onDownloadClick,
                    onDownloadedClick = onDownloadedClick,
                    onUnavailableClick = {
                        downloadNotice = when {
                            track.isPreviewOnly -> "30s previews cannot be downloaded offline"
                            else -> "Offline download isn't available for this track"
                        }
                    },
                    size = 44.dp,
                    iconSize = 22.dp,
                    showPercentageText = true
                )
            }

            IconButton(onClick = onToggleVolumeBar, modifier = Modifier.size(44.dp)) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.VolumeUp,
                    contentDescription = "Volume control",
                    tint = if (showVolumeBar) colors.primaryAccent else NowPlayingSecondaryInk
                )
            }

            TextButton(onClick = onOpenQueue, modifier = Modifier.heightIn(min = 44.dp)) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.QueueMusic,
                    contentDescription = null,
                    tint = NowPlayingInk,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("Queue", color = NowPlayingInk)
            }
        }
    }
}

@Composable
fun QueueScreen(
    viewModel: PlayerViewModel,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsState()
    val colors = MusifyThemeTokens.colors
    val playback = state.playback
    val upcoming = playback.upcomingItems
    val manualUpcoming = playback.manualUpcomingItems
    val radioUpcoming = playback.radioUpcomingItems

    Surface(modifier = modifier.fillMaxSize(), color = colors.background) {
        Column(modifier = Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = MusifySpacing.xs, vertical = MusifySpacing.xs),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onClose, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Outlined.Close, contentDescription = "Close queue", tint = colors.textPrimary)
                    }
                    Text("Playback Queue", style = MaterialTheme.typography.titleMedium, color = colors.textPrimary)
                }
                if (upcoming.isNotEmpty()) {
                    TextButton(onClick = viewModel::clearUpcoming) {
                        Text("Clear upcoming", color = colors.primaryAccent)
                    }
                }
            }
            HorizontalDivider(color = colors.border, thickness = 0.5.dp)

            // Autoplay Radio toggle
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.surface)
                    .padding(horizontal = MusifySpacing.md, vertical = MusifySpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Radio,
                        contentDescription = null,
                        tint = if (playback.autoplayRadioEnabled) colors.primaryAccent else colors.textSecondary,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(MusifySpacing.sm))
                    Column {
                        Text(
                            text = "Autoplay radio",
                            style = MaterialTheme.typography.titleSmall,
                            color = colors.textPrimary
                        )
                        Text(
                            text = when {
                                playback.isRadioFetching -> "Finding similar songs..."
                                playback.autoplayRadioEnabled && playback.isRadioPlaybackActive -> "Playing similar music automatically"
                                playback.autoplayRadioEnabled -> "Continues with similar songs when queue ends"
                                else -> "Stops when your queue ends"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Switch(
                    checked = playback.autoplayRadioEnabled,
                    onCheckedChange = { viewModel.toggleAutoplayRadio() },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = colors.onPrimaryAccent,
                        checkedTrackColor = colors.primaryAccent
                    ),
                    modifier = Modifier.semantics {
                        contentDescription = if (playback.autoplayRadioEnabled) "Disable autoplay radio" else "Enable autoplay radio"
                    }
                )
            }
            if (playback.playlistRadioEnabled && !playback.sourcePlaylistName.isNullOrBlank()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.primaryAccent.copy(alpha = 0.12f))
                        .padding(horizontal = MusifySpacing.md, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Playlist Radio · ${playback.sourcePlaylistName}",
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.primaryAccent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = viewModel::disablePlaylistRadio) {
                        Text("Turn off", color = colors.primaryAccent)
                    }
                }
            }
            HorizontalDivider(color = colors.border, thickness = 0.5.dp)

            val queueListState = rememberLazyListState()
            val rowHeightPx = with(LocalDensity.current) { 64.dp.toPx() }
            var draggingItemId by remember { mutableStateOf<String?>(null) }
            var dragOffsetY by remember { mutableFloatStateOf(0f) }

            LazyColumn(
                state = queueListState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = MusifySpacing.xl)
            ) {
                playback.currentTrack?.let { current ->
                    item(key = "q_now_header") {
                        Text(
                            text = when {
                                playback.playlistRadioEnabled && playback.currentItem?.origin == QueueItemOrigin.RADIO_AUTOPLAY ->
                                    "Now playing · Playlist radio"
                                playback.currentItem?.origin == QueueItemOrigin.RADIO_AUTOPLAY ->
                                    "Now playing · Autoplay radio"
                                else -> "Now playing"
                            },
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.textSecondary,
                            modifier = Modifier.padding(horizontal = MusifySpacing.md, vertical = MusifySpacing.sm)
                        )
                    }
                    item(key = "q_now_item") {
                        val dl = state.downloadsMap[current.id]
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(colors.surface)
                                .padding(horizontal = MusifySpacing.md, vertical = MusifySpacing.sm),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            MusifyArtwork(
                                imageUrl = current.artwork.bestForThumbnail(),
                                contentDescription = current.displayTitle,
                                size = 44.dp
                            )
                            Spacer(modifier = Modifier.width(MusifySpacing.sm))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = current.displayTitle,
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.primaryAccent,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = current.artistName,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.textSecondary,
                                    maxLines = 1
                                )
                            }
                            if (current.sourceType != TrackSourceType.LOCAL) {
                                MusifyDownloadButton(
                                    status = dl?.status ?: DownloadStatus.NOT_DOWNLOADED,
                                    progressPercent = dl?.progressPercent ?: 0,
                                    isIndeterminate = dl?.isIndeterminate == true,
                                    isDownloadable = current.isDownloadable && !current.isPreviewOnly,
                                    sourceType = current.sourceType,
                                    onDownloadClick = { viewModel.downloadTrack(current) },
                                    onPauseClick = { viewModel.pauseDownload(current.id) },
                                    onResumeClick = { viewModel.resumeDownload(current.id) },
                                    onCancelClick = { viewModel.cancelDownload(current.id) },
                                    onRetryClick = { viewModel.downloadTrack(current) },
                                    size = 40.dp,
                                    iconSize = 20.dp
                                )
                            }
                        }
                    }
                }

                if (manualUpcoming.isNotEmpty() || radioUpcoming.isEmpty()) {
                    item(key = "q_up_header") {
                        Text(
                            text = "Next up",
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.textSecondary,
                            modifier = Modifier.padding(horizontal = MusifySpacing.md, vertical = MusifySpacing.sm)
                        )
                    }
                }

                if (upcoming.isEmpty() && !playback.isRadioFetching) {
                    item(key = "q_empty") {
                        MusifyEmptyState(
                            title = if (playback.playlistRadioEnabled || playback.autoplayRadioEnabled) {
                                "Ready for similar music"
                            } else {
                                "Queue is empty"
                            },
                            message = when {
                                playback.playlistRadioEnabled ->
                                    "Random songs from ${playback.sourcePlaylistName ?: "this playlist"} will keep playing automatically."
                                playback.autoplayRadioEnabled ->
                                    "Similar recommendations will play automatically when the current song finishes."
                                else ->
                                    "Use the options menu on any song to play it next or add it to the queue."
                            }
                        )
                    }
                } else {
                    itemsIndexed(manualUpcoming, key = { _, item -> item.queueItemId }) { idx, item ->
                        val absIndex = playback.queue.indexOfFirst { it.queueItemId == item.queueItemId }
                        val dl = state.downloadsMap[item.track.id]
                        val isDragging = draggingItemId == item.queueItemId
                        QueueItemRow(
                            item = item,
                            downloadRecord = dl,
                            canMoveUp = idx > 0,
                            canMoveDown = idx < manualUpcoming.lastIndex,
                            isDragging = isDragging,
                            dragTranslationY = if (isDragging) dragOffsetY else 0f,
                            onDragStart = {
                                draggingItemId = item.queueItemId
                                dragOffsetY = 0f
                            },
                            onDragDelta = { dy ->
                                dragOffsetY += dy
                                if (dragOffsetY > rowHeightPx && idx < manualUpcoming.lastIndex) {
                                    viewModel.moveUpcomingItem(idx, idx + 1)
                                    dragOffsetY -= rowHeightPx
                                } else if (dragOffsetY < -rowHeightPx && idx > 0) {
                                    viewModel.moveUpcomingItem(idx, idx - 1)
                                    dragOffsetY += rowHeightPx
                                }
                            },
                            onDragEnd = {
                                draggingItemId = null
                                dragOffsetY = 0f
                            },
                            onPlayNow = { if (absIndex >= 0) viewModel.skipToQueueIndex(absIndex) },
                            onMoveUp = { viewModel.moveUpcomingItem(idx, idx - 1) },
                            onMoveDown = { viewModel.moveUpcomingItem(idx, idx + 1) },
                            onDownloadClick = { viewModel.downloadTrack(item.track) },
                            onPauseDownload = { viewModel.pauseDownload(item.track.id) },
                            onResumeDownload = { viewModel.resumeDownload(item.track.id) },
                            onCancelDownload = { viewModel.cancelDownload(item.track.id) },
                            onRemove = { viewModel.removeFromQueue(item.queueItemId) }
                        )
                    }

                    if (radioUpcoming.isNotEmpty()) {
                        item(key = "q_radio_header") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = MusifySpacing.md, vertical = MusifySpacing.sm),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Radio,
                                    contentDescription = null,
                                    tint = colors.primaryAccent,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = if (playback.playlistRadioEnabled && !playback.sourcePlaylistName.isNullOrBlank()) {
                                        "Playlist radio · ${playback.sourcePlaylistName}"
                                    } else {
                                        "Autoplay radio"
                                    },
                                    style = MaterialTheme.typography.labelLarge,
                                    color = colors.primaryAccent
                                )
                            }
                        }
                        itemsIndexed(radioUpcoming, key = { _, item -> item.queueItemId }) { _, item ->
                            val absIndex = playback.queue.indexOfFirst { it.queueItemId == item.queueItemId }
                            val upIdx = upcoming.indexOfFirst { it.queueItemId == item.queueItemId }
                            val dl = state.downloadsMap[item.track.id]
                            val isDragging = draggingItemId == item.queueItemId
                            val minRadioIdx = manualUpcoming.size
                            QueueItemRow(
                                item = item,
                                downloadRecord = dl,
                                canMoveUp = upIdx > minRadioIdx,
                                canMoveDown = upIdx in 0 until upcoming.lastIndex,
                                isDragging = isDragging,
                                dragTranslationY = if (isDragging) dragOffsetY else 0f,
                                onDragStart = {
                                    draggingItemId = item.queueItemId
                                    dragOffsetY = 0f
                                },
                                onDragDelta = { dy ->
                                    dragOffsetY += dy
                                    if (dragOffsetY > rowHeightPx && upIdx in 0 until upcoming.lastIndex) {
                                        viewModel.moveUpcomingItem(upIdx, upIdx + 1)
                                        dragOffsetY -= rowHeightPx
                                    } else if (dragOffsetY < -rowHeightPx && upIdx > minRadioIdx) {
                                        viewModel.moveUpcomingItem(upIdx, upIdx - 1)
                                        dragOffsetY += rowHeightPx
                                    }
                                },
                                onDragEnd = {
                                    draggingItemId = null
                                    dragOffsetY = 0f
                                },
                                onPlayNow = { if (absIndex >= 0) viewModel.skipToQueueIndex(absIndex) },
                                onMoveUp = { if (upIdx > minRadioIdx) viewModel.moveUpcomingItem(upIdx, upIdx - 1) },
                                onMoveDown = { if (upIdx in 0 until upcoming.lastIndex) viewModel.moveUpcomingItem(upIdx, upIdx + 1) },
                                onDownloadClick = { viewModel.downloadTrack(item.track) },
                                onPauseDownload = { viewModel.pauseDownload(item.track.id) },
                                onResumeDownload = { viewModel.resumeDownload(item.track.id) },
                                onCancelDownload = { viewModel.cancelDownload(item.track.id) },
                                onRemove = { viewModel.removeFromQueue(item.queueItemId) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QueueItemRow(
    item: QueueItem,
    downloadRecord: DownloadRecord?,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    isDragging: Boolean,
    dragTranslationY: Float,
    onDragStart: () -> Unit,
    onDragDelta: (Float) -> Unit,
    onDragEnd: () -> Unit,
    onPlayNow: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onDownloadClick: () -> Unit,
    onPauseDownload: () -> Unit,
    onResumeDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onRemove: () -> Unit
) {
    val colors = MusifyThemeTokens.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .zIndex(if (isDragging) 1f else 0f)
            .graphicsLayer {
                translationY = dragTranslationY
                shadowElevation = if (isDragging) 10f else 0f
                scaleX = if (isDragging) 1.02f else 1f
                scaleY = if (isDragging) 1.02f else 1f
            }
            .background(if (isDragging) colors.surfaceElevated else colors.background)
            .then(
                if (isDragging) Modifier.border(0.8.dp, colors.primaryAccent.copy(alpha = 0.7f)) else Modifier
            )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp)
                .clickable(enabled = !isDragging, onClick = onPlayNow)
                .padding(start = MusifySpacing.xs, end = MusifySpacing.xs, top = MusifySpacing.xs, bottom = MusifySpacing.xs),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .pointerInput(item.queueItemId) {
                        detectVerticalDragGestures(
                            onDragStart = { onDragStart() },
                            onDragCancel = { onDragEnd() },
                            onDragEnd = { onDragEnd() },
                            onVerticalDrag = { change, dragAmount ->
                                change.consume()
                                onDragDelta(dragAmount)
                            }
                        )
                    }
                    .semantics { contentDescription = "Drag to reorder ${item.track.displayTitle}" },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Outlined.DragHandle,
                    contentDescription = null,
                    tint = if (isDragging) colors.primaryAccent else colors.textMuted,
                    modifier = Modifier.size(20.dp)
                )
            }
            MusifyArtwork(
                imageUrl = item.track.artwork.bestForThumbnail(),
                contentDescription = item.track.displayTitle,
                size = 44.dp
            )
            Spacer(modifier = Modifier.width(MusifySpacing.sm))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.track.displayTitle,
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = item.track.artistName,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (item.track.sourceType != TrackSourceType.LOCAL) {
                MusifyDownloadButton(
                    status = downloadRecord?.status ?: DownloadStatus.NOT_DOWNLOADED,
                    progressPercent = downloadRecord?.progressPercent ?: 0,
                    isIndeterminate = downloadRecord?.isIndeterminate == true,
                    isDownloadable = item.track.isDownloadable && !item.track.isPreviewOnly,
                    sourceType = item.track.sourceType,
                    onDownloadClick = onDownloadClick,
                    onPauseClick = onPauseDownload,
                    onResumeClick = onResumeDownload,
                    onCancelClick = onCancelDownload,
                    onRetryClick = onDownloadClick,
                    size = 38.dp,
                    iconSize = 18.dp
                )
            }
            IconButton(onClick = onMoveUp, enabled = canMoveUp && !isDragging, modifier = Modifier.size(34.dp)) {
                Icon(
                    imageVector = Icons.Outlined.ArrowUpward,
                    contentDescription = "Move up",
                    tint = if (canMoveUp) colors.textSecondary else colors.border,
                    modifier = Modifier.size(17.dp)
                )
            }
            IconButton(onClick = onMoveDown, enabled = canMoveDown && !isDragging, modifier = Modifier.size(34.dp)) {
                Icon(
                    imageVector = Icons.Outlined.ArrowDownward,
                    contentDescription = "Move down",
                    tint = if (canMoveDown) colors.textSecondary else colors.border,
                    modifier = Modifier.size(17.dp)
                )
            }
            IconButton(onClick = onRemove, enabled = !isDragging, modifier = Modifier.size(36.dp)) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = "Remove from queue",
                    tint = colors.textSecondary,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
        HorizontalDivider(color = colors.border, thickness = 0.5.dp, modifier = Modifier.padding(start = 96.dp))
    }
}
