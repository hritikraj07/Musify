package com.musify.feature.lyrics

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.DragInteraction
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material.icons.outlined.CloseFullscreen
import androidx.compose.material.icons.outlined.Favorite
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material.icons.outlined.RepeatOne
import androidx.compose.material.icons.outlined.Shuffle
import androidx.compose.material.icons.outlined.SkipNext
import androidx.compose.material.icons.outlined.SkipPrevious
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.musify.core.text.splitGraphemeClusters
import com.musify.core.time.formatDurationMs
import com.musify.designsystem.components.MusifyArtwork
import com.musify.designsystem.components.MusifyEmptyState
import com.musify.designsystem.components.MusifyErrorState
import com.musify.designsystem.theme.LocalReduceMotion
import com.musify.designsystem.theme.MusifyRadii
import com.musify.designsystem.theme.MusifySpacing
import com.musify.designsystem.theme.MusifyThemeTokens
import com.musify.designsystem.theme.MusifyWaveLoader
import com.musify.designsystem.theme.rememberArtworkDominantColor
import com.musify.domain.lyrics.LrcParser
import com.musify.domain.model.LyricWordTiming
import com.musify.domain.model.LyricsState
import com.musify.domain.model.PlaybackState
import com.musify.domain.model.PlaybackStatus
import com.musify.domain.model.RepeatMode
import com.musify.domain.model.SyncedLyricLine
import com.musify.domain.model.Track
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.seconds

private val LyricsInk = Color.White
private val DockButtonInk = Color(0xFF14181E)

@Composable
fun LyricsScreen(
    viewModel: LyricsViewModel,
    onClose: () -> Unit,
    onOpenQueue: (() -> Unit)? = null,
    onOpenMoreOptions: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsState()
    val colors = MusifyThemeTokens.colors
    val track = state.track
    val reduceMotion = LocalReduceMotion.current

    val rawTint = rememberArtworkDominantColor(
        imageUrl = track?.artwork?.bestForFullScreen(),
        fallback = colors.background
    )
    val animatedTint by animateColorAsState(
        targetValue = rawTint,
        animationSpec = tween(durationMillis = if (reduceMotion) 0 else 650),
        label = "lyrics_artwork_tint"
    )
    val topBackdrop = animatedTint
    val midBackdrop = lerp(animatedTint, Color(0xFF0A0D12), 0.22f)
    val bottomBackdrop = lerp(animatedTint, Color(0xFF080A0E), 0.62f)

    val density = LocalDensity.current
    val dismissThresholdPx = with(density) { 96.dp.toPx() }
    val topBarDismissThresholdPx = with(density) { 68.dp.toPx() }
    val maxVisualPullPx = with(density) { 120.dp.toPx() }

    val overscrollPolicy = remember(dismissThresholdPx) {
        LyricsDismissGesturePolicy(dismissThresholdPx = dismissThresholdPx)
    }
    var rawPullDownPx by remember { mutableFloatStateOf(0f) }
    val animatedPullPx by animateFloatAsState(
        targetValue = rawPullDownPx,
        animationSpec = if (reduceMotion || rawPullDownPx > 0f) tween(0) else spring(stiffness = Spring.StiffnessMediumLow),
        label = "lyrics_pull_down"
    )

    // NestedScrollConnection ONLY reacts to unconsumed downward overscroll at the very top
    // of lyrics so long lyrics scroll naturally without accidental closes.
    val lyricsNestedScroll = remember(overscrollPolicy, onClose) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                // If user pulls back upward while partially pulling down to dismiss, retract cleanly.
                if (available.y < 0f && rawPullDownPx > 0f) {
                    val consumed = available.y.coerceAtLeast(-rawPullDownPx)
                    rawPullDownPx = (rawPullDownPx + consumed).coerceAtLeast(0f)
                    overscrollPolicy.onPullDelta(available.x, available.y, allowDismiss = true)
                    return Offset(0f, consumed)
                }
                return Offset.Zero
            }

            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource
            ): Offset {
                if (source == NestedScrollSource.UserInput && available.y > 0f && consumed.y == 0f) {
                    val shouldDismiss = overscrollPolicy.onPullDelta(
                        dx = available.x,
                        dy = available.y,
                        allowDismiss = true
                    )
                    rawPullDownPx = overscrollPolicy.accumulatedPullPx.coerceAtMost(maxVisualPullPx * 2f)
                    if (shouldDismiss) {
                        rawPullDownPx = 0f
                        overscrollPolicy.reset()
                        onClose()
                    }
                    return Offset(0f, available.y)
                }
                return Offset.Zero
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                rawPullDownPx = 0f
                overscrollPolicy.reset()
                return Velocity.Zero
            }
        }
    }

    val nonScrollableDismissModifier = Modifier.pointerInput(onClose, topBarDismissThresholdPx) {
        val policy = LyricsDismissGesturePolicy(dismissThresholdPx = topBarDismissThresholdPx)
        detectVerticalDragGestures(
            onDragStart = {
                policy.reset()
                rawPullDownPx = 0f
            },
            onDragCancel = {
                policy.reset()
                rawPullDownPx = 0f
            },
            onDragEnd = {
                policy.reset()
                rawPullDownPx = 0f
            },
            onVerticalDrag = { change, dragAmount ->
                if (dragAmount > 0f) {
                    val shouldClose = policy.onPullDelta(dx = 0f, dy = dragAmount, allowDismiss = true)
                    rawPullDownPx = policy.accumulatedPullPx.coerceAtMost(maxVisualPullPx * 2f)
                    if (shouldClose) {
                        change.consume()
                        policy.reset()
                        rawPullDownPx = 0f
                        onClose()
                    }
                } else {
                    policy.onPullDelta(dx = 0f, dy = dragAmount, allowDismiss = true)
                    rawPullDownPx = policy.accumulatedPullPx
                }
            }
        )
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .graphicsLayer {
                translationY = (animatedPullPx * 0.42f).coerceIn(0f, maxVisualPullPx)
            }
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
    ) {
        if (track == null) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .then(nonScrollableDismissModifier),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    MusifyEmptyState(
                        title = "No song playing",
                        message = "Start a song to view synchronized lyrics."
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = MusifySpacing.lg, vertical = MusifySpacing.lg),
                    contentAlignment = Alignment.CenterEnd
                ) {
                    CompactWhiteIconButton(
                        icon = Icons.Outlined.CloseFullscreen,
                        contentDescription = "Close lyrics",
                        onClick = onClose
                    )
                }
            }
        } else {
            val isScrollableLyrics = state.lyricsState is LyricsState.Synced || state.lyricsState is LyricsState.Plain
            Column(
                modifier = Modifier.fillMaxSize()
            ) {
                // Edge-to-edge full-screen lyrics canvas with top/bottom soft dissolve masks
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .then(
                            if (isScrollableLyrics) {
                                Modifier.nestedScroll(lyricsNestedScroll)
                            } else {
                                nonScrollableDismissModifier
                            }
                        )
                ) {
                    LyricsContentArea(
                        state = state,
                        topFadeColor = topBackdrop,
                        positionFlow = viewModel.playbackPositionMs,
                        onSeekToLine = viewModel::seekTo,
                        onRetry = viewModel::retry
                    )

                    // Top soft fade + direct downward swipe zone / grab handle back to Song Controller
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .height(100.dp)
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(topBackdrop, topBackdrop.copy(alpha = 0f))
                                )
                            )
                            .then(nonScrollableDismissModifier)
                    ) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .statusBarsPadding()
                                .padding(top = 8.dp)
                                .clickable(onClick = onClose)
                                .padding(horizontal = 24.dp, vertical = 8.dp)
                                .semantics { contentDescription = "Swipe down to return to player" }
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(38.dp)
                                    .height(4.dp)
                                    .clip(CircleShape)
                                    .background(LyricsInk.copy(alpha = 0.34f))
                            )
                        }
                    }

                    // Bottom soft fade above compact dock
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .height(84.dp)
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(bottomBackdrop.copy(alpha = 0f), bottomBackdrop)
                                )
                            )
                    )
                }

                // Compact Apple-Music / YouLyPlus style bottom dock matching video reference
                LyricsCompactBottomDock(
                    playback = state.playback,
                    track = track,
                    isLiked = state.isCurrentTrackLiked,
                    positionFlow = viewModel.playbackPositionMs,
                    onSeek = viewModel::seekTo,
                    onTogglePlayPause = viewModel::togglePlayPause,
                    onPrevious = viewModel::skipPrevious,
                    onNext = viewModel::skipNext,
                    onToggleShuffle = viewModel::toggleShuffle,
                    onCycleRepeat = viewModel::cycleRepeatMode,
                    onToggleLike = viewModel::toggleLike,
                    onRefreshLyrics = viewModel::retry,
                    onClose = onClose,
                    onOpenQueue = onOpenQueue,
                    onOpenMoreOptions = onOpenMoreOptions,
                    modifier = Modifier
                        .navigationBarsPadding()
                        .padding(
                            start = 22.dp,
                            end = 22.dp,
                            top = 10.dp,
                            bottom = 18.dp
                        )
                )
            }
        }
    }
}

@Composable
private fun LyricsContentArea(
    state: LyricsUiState,
    topFadeColor: Color,
    positionFlow: StateFlow<Long>,
    onSeekToLine: (Long) -> Unit,
    onRetry: () -> Unit
) {
    when (val lyrics = state.lyricsState) {
        LyricsState.Idle -> {
            Box(
                modifier = Modifier.fillMaxSize().padding(horizontal = MusifySpacing.lg),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "Lyrics will appear when playback starts.",
                    style = MaterialTheme.typography.titleMedium,
                    color = LyricsInk.copy(alpha = 0.72f)
                )
            }
        }
        LyricsState.Loading -> {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(MusifySpacing.sm)
                ) {
                    MusifyWaveLoader(size = 34.dp, color = LyricsInk.copy(alpha = 0.9f))
                    Text(
                        text = "Finding lyrics...",
                        style = MaterialTheme.typography.bodyMedium,
                        color = LyricsInk.copy(alpha = 0.72f)
                    )
                }
            }
        }
        is LyricsState.Instrumental -> {
            Box(
                modifier = Modifier.fillMaxSize().padding(horizontal = MusifySpacing.xl),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(MusifySpacing.xs)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.MusicNote,
                        contentDescription = null,
                        tint = LyricsInk.copy(alpha = 0.85f),
                        modifier = Modifier.size(38.dp)
                    )
                    Text(
                        text = "Instrumental",
                        style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                        color = LyricsInk
                    )
                    Text(
                        text = "\"${lyrics.trackName}\" by ${lyrics.artistName} has no vocal lyrics.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = LyricsInk.copy(alpha = 0.72f)
                    )
                }
            }
        }
        is LyricsState.Unavailable -> {
            Box(
                modifier = Modifier.fillMaxSize().padding(horizontal = MusifySpacing.xl),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(MusifySpacing.sm)
                ) {
                    Text(
                        text = "Lyrics not available",
                        style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                        color = LyricsInk
                    )
                    Text(
                        text = lyrics.reason.ifBlank { "No matching lyrics were found for this recording." },
                        style = MaterialTheme.typography.bodyMedium,
                        color = LyricsInk.copy(alpha = 0.68f)
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Surface(
                        onClick = onRetry,
                        shape = RoundedCornerShape(12.dp),
                        color = LyricsInk.copy(alpha = 0.16f)
                    ) {
                        Text(
                            text = "Retry",
                            style = MaterialTheme.typography.labelLarge,
                            color = LyricsInk,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp)
                        )
                    }
                }
            }
        }
        is LyricsState.Error -> {
            Box(
                modifier = Modifier.fillMaxSize().padding(horizontal = MusifySpacing.xl),
                contentAlignment = Alignment.Center
            ) {
                MusifyErrorState(message = lyrics.error.message, onRetry = onRetry)
            }
        }
        is LyricsState.Plain -> {
            val scroll = rememberScrollState()
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(scroll)
                    .padding(horizontal = 28.dp, vertical = 112.dp)
            ) {
                Text(
                    text = lyrics.text,
                    style = TextStyle(
                        fontSize = 27.sp,
                        lineHeight = 36.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.3).sp
                    ),
                    color = LyricsInk.copy(alpha = 0.94f)
                )
                if (!lyrics.copyrightAttribution.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(MusifySpacing.xl))
                    Text(
                        text = lyrics.copyrightAttribution.orEmpty(),
                        style = MaterialTheme.typography.labelSmall,
                        color = LyricsInk.copy(alpha = 0.45f)
                    )
                }
            }
        }
        is LyricsState.Synced -> {
            val activeTrackId = state.lyricsTrackId ?: state.track?.id.orEmpty()
            androidx.compose.runtime.key(activeTrackId) {
                SyncedLyricsBody(
                    trackId = activeTrackId,
                    lyrics = lyrics,
                    activeLineIndex = state.activeLineIndex,
                    topFadeColor = topFadeColor,
                    positionFlow = positionFlow,
                    onSeekToLine = onSeekToLine
                )
            }
        }
    }
}

@Composable
private fun SyncedLyricsBody(
    trackId: String,
    lyrics: LyricsState.Synced,
    activeLineIndex: Int,
    topFadeColor: Color,
    positionFlow: StateFlow<Long>,
    onSeekToLine: (Long) -> Unit
) {
    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()
    var autoScrollEnabled by remember(trackId) { mutableStateOf(true) }
    var userDragging by remember(trackId) { mutableStateOf(false) }

    // Always jump cleanly to top when a new track starts
    LaunchedEffect(trackId) {
        autoScrollEnabled = true
        userDragging = false
        listState.scrollToItem(0)
    }

    // Pause auto-scroll & sharpen blur only on real user drags, never on programmatic scrolls
    LaunchedEffect(listState, trackId) {
        listState.interactionSource.interactions.collect { interaction ->
            when (interaction) {
                is DragInteraction.Start -> {
                    autoScrollEnabled = false
                    userDragging = true
                }
                is DragInteraction.Stop, is DragInteraction.Cancel -> {
                    userDragging = false
                }
            }
        }
    }

    LaunchedEffect(autoScrollEnabled, listState.isScrollInProgress) {
        if (!autoScrollEnabled && !listState.isScrollInProgress) {
            delay(4.5.seconds)
            autoScrollEnabled = true
        }
    }

    LaunchedEffect(activeLineIndex, autoScrollEnabled, lyrics.lines.size, trackId) {
        if (autoScrollEnabled && activeLineIndex in lyrics.lines.indices) {
            val viewportH = listState.layoutInfo.viewportSize.height
            // Position active line in the upper-middle sweet spot matching the video reference (~33% from top)
            val centerOffset = if (viewportH > 0) -(viewportH * 0.30f).toInt() else 0
            listState.animateScrollToItem(index = activeLineIndex + 1, scrollOffset = centerOffset)
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val topPadding = (maxHeight * 0.24f).coerceIn(130.dp, 220.dp)
        val bottomPadding = (maxHeight * 0.28f).coerceIn(150.dp, 260.dp)

        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 26.dp,
                end = 30.dp,
                top = topPadding,
                bottom = bottomPadding
            ),
            verticalArrangement = Arrangement.spacedBy(22.dp)
        ) {
            itemsIndexed(
                items = lyrics.lines,
                key = { idx, line -> "${idx}_${line.timestampMs}" },
                contentType = { _, line -> if (line.words.isNotEmpty()) "word_line" else "plain_line" }
            ) { index, line ->
                val isActive = index == activeLineIndex
                val distance = if (activeLineIndex < 0) {
                    (index + 1).coerceAtMost(4)
                } else {
                    abs(index - activeLineIndex)
                }

                SyncedLyricRow(
                    line = line,
                    isActive = isActive,
                    distanceFromActive = distance,
                    sharpenForBrowsing = !autoScrollEnabled || userDragging,
                    positionFlow = positionFlow,
                    onClick = {
                        autoScrollEnabled = true
                        onSeekToLine(line.timestampMs)
                    }
                )
            }

            if (!lyrics.copyrightAttribution.isNullOrBlank()) {
                item(key = "lrc_attribution", contentType = "lyrics_attribution") {
                    Text(
                        text = lyrics.copyrightAttribution.orEmpty(),
                        style = MaterialTheme.typography.labelSmall,
                        color = LyricsInk.copy(alpha = 0.42f),
                        modifier = Modifier.padding(top = MusifySpacing.md)
                    )
                }
            }
        }

        // Subtle right-edge vertical scrollbar thumb matching video reference
        MinimalVerticalScrollIndicator(
            listState = listState,
            totalItems = lyrics.lines.size + 1,
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .statusBarsPadding()
                .padding(end = 6.dp, top = 48.dp, bottom = 32.dp)
        )

        AnimatedVisibility(
            visible = !autoScrollEnabled && activeLineIndex >= 0,
            enter = fadeIn(tween(180)),
            exit = fadeOut(tween(180)),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 16.dp)
        ) {
            Surface(
                onClick = {
                    autoScrollEnabled = true
                    if (activeLineIndex in lyrics.lines.indices) {
                        coroutineScope.launch {
                            val viewportH = listState.layoutInfo.viewportSize.height
                            val centerOffset = if (viewportH > 0) -(viewportH * 0.30f).toInt() else 0
                            listState.animateScrollToItem(index = activeLineIndex + 1, scrollOffset = centerOffset)
                        }
                    }
                },
                shape = RoundedCornerShape(999.dp),
                color = lerp(topFadeColor, Color.Black, 0.28f).copy(alpha = 0.88f),
                border = BorderStroke(0.8.dp, LyricsInk.copy(alpha = 0.42f))
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Sync,
                        contentDescription = null,
                        tint = LyricsInk,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "Resume sync",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = LyricsInk
                    )
                }
            }
        }
    }
}

@Composable
private fun MinimalVerticalScrollIndicator(
    listState: LazyListState,
    totalItems: Int,
    modifier: Modifier = Modifier
) {
    if (totalItems <= 6) return
    val layoutInfo = listState.layoutInfo
    val visibleCount = layoutInfo.visibleItemsInfo.size.coerceAtLeast(1)
    val progress = (listState.firstVisibleItemIndex.toFloat() / (totalItems - visibleCount).coerceAtLeast(1).toFloat())
        .coerceIn(0f, 1f)
    val thumbFraction = (visibleCount.toFloat() / totalItems.toFloat()).coerceIn(0.08f, 0.35f)
    var trackHeightPx by remember { mutableStateOf(0) }

    Box(
        modifier = modifier
            .width(3.dp)
            .fillMaxHeight()
            .onSizeChanged { trackHeightPx = it.height }
    ) {
        if (trackHeightPx > 0) {
            val thumbH = (trackHeightPx * thumbFraction).roundToInt().coerceAtLeast(24)
            val offsetY = ((trackHeightPx - thumbH) * progress).roundToInt()
            Box(
                modifier = Modifier
                    .offset { IntOffset(0, offsetY) }
                    .width(3.dp)
                    .height(with(LocalDensity.current) { thumbH.toDp() })
                    .clip(RoundedCornerShape(999.dp))
                    .background(LyricsInk.copy(alpha = 0.24f))
            )
        }
    }
}

@Composable
private fun SyncedLyricRow(
    line: SyncedLyricLine,
    isActive: Boolean,
    distanceFromActive: Int,
    sharpenForBrowsing: Boolean,
    positionFlow: StateFlow<Long>,
    onClick: () -> Unit
) {
    val reduceMotion = LocalReduceMotion.current

    val targetAlpha = when {
        isActive -> 1.0f
        sharpenForBrowsing -> 0.72f
        distanceFromActive == 1 -> 0.48f
        distanceFromActive == 2 -> 0.34f
        else -> 0.24f
    }
    val alpha by animateFloatAsState(
        targetValue = targetAlpha,
        animationSpec = tween(durationMillis = if (reduceMotion) 0 else 280),
        label = "lyric_alpha"
    )
    val blurRadius = when {
        isActive || sharpenForBrowsing || reduceMotion -> 0.dp
        distanceFromActive == 1 -> 0.7.dp
        distanceFromActive == 2 -> 1.5.dp
        else -> 2.4.dp
    }

    val displayStyle = TextStyle(
        fontSize = 30.sp,
        lineHeight = 36.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.45).sp
    )

    val rowInteraction = remember { MutableInteractionSource() }
    val rowModifier = Modifier
        .fillMaxWidth()
        .graphicsLayer { this.alpha = alpha }
        .let { m -> if (blurRadius > 0.dp) m.blur(blurRadius) else m }
        .clickable(
            interactionSource = rowInteraction,
            indication = null,
            onClick = onClick
        )
        .padding(vertical = 2.dp)

    if (isActive && line.words.isNotEmpty()) {
        val positionMs by positionFlow.collectAsState()
        WordSynchronizedLyricLine(
            words = line.words,
            positionMs = positionMs,
            textStyle = displayStyle,
            modifier = rowModifier
        )
    } else {
        Text(
            text = line.text,
            style = if (isActive) {
                displayStyle.copy(
                    shadow = Shadow(
                        color = LyricsInk.copy(alpha = 0.22f),
                        offset = Offset.Zero,
                        blurRadius = 10f
                    )
                )
            } else {
                displayStyle
            },
            color = LyricsInk,
            modifier = rowModifier
        )
    }
}

/**
 * Pure white Apple-Music / YouLyPlus style word-by-word & grapheme-cluster synchronized highlight:
 * unsung words remain soft translucent white and smoothly brighten into crisp white as sung.
 */
@Composable
private fun WordSynchronizedLyricLine(
    words: List<LyricWordTiming>,
    positionMs: Long,
    textStyle: TextStyle,
    modifier: Modifier = Modifier
) {
    val activeWordIdx = LrcParser.findActiveWordIndex(words, positionMs)
    val upcomingColor = LyricsInk.copy(alpha = 0.42f)
    val sungColor = LyricsInk

    val clustersByWord = remember(words) { words.map { splitGraphemeClusters(it.text) } }

    val annotated = remember(words, clustersByWord, positionMs) {
        buildAnnotatedString {
            words.forEachIndexed { wordIdx, word ->
                if (wordIdx > 0 && words[wordIdx - 1].appendSpaceAfter) append(" ")
                val spanDur = (word.endMs - word.startMs).coerceAtLeast(80L).toFloat()
                when {
                    activeWordIdx < 0 || wordIdx > activeWordIdx -> {
                        withStyle(SpanStyle(color = upcomingColor)) {
                            append(word.text)
                        }
                    }
                    wordIdx < activeWordIdx || positionMs >= word.endMs -> {
                        withStyle(
                            SpanStyle(
                                color = sungColor,
                                shadow = Shadow(
                                    color = LyricsInk.copy(alpha = 0.18f),
                                    offset = Offset.Zero,
                                    blurRadius = 8f
                                )
                            )
                        ) {
                            append(word.text)
                        }
                    }
                    else -> {
                        val clusters = clustersByWord[wordIdx]
                        val rawProgress = ((positionMs - word.startMs).toFloat() / spanDur).coerceIn(0f, 1f)
                        val count = clusters.size.coerceAtLeast(1)
                        val exactCursor = rawProgress * count.toFloat()

                        clusters.forEachIndexed { charIdx, cluster ->
                            val charProgress = (exactCursor - charIdx.toFloat()).coerceIn(0f, 1f)
                            val letterColor = lerp(upcomingColor, sungColor, charProgress)
                            val blur = if (charProgress > 0.08f) 11f * charProgress else 0f
                            withStyle(
                                SpanStyle(
                                    color = letterColor,
                                    shadow = if (blur > 0.5f) {
                                        Shadow(
                                            color = LyricsInk.copy(alpha = 0.36f * charProgress),
                                            offset = Offset.Zero,
                                            blurRadius = blur
                                        )
                                    } else null
                                )
                            ) {
                                append(cluster)
                            }
                        }
                    }
                }
            }
        }
    }

    Text(
        text = annotated,
        style = textStyle,
        modifier = modifier
    )
}

@Composable
private fun LyricsCompactBottomDock(
    playback: PlaybackState,
    track: Track,
    isLiked: Boolean,
    positionFlow: StateFlow<Long>,
    onSeek: (Long) -> Unit,
    onTogglePlayPause: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onToggleLike: () -> Unit,
    onRefreshLyrics: () -> Unit,
    onClose: () -> Unit,
    onOpenQueue: (() -> Unit)?,
    onOpenMoreOptions: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    val livePositionMs by positionFlow.collectAsState()
    val effectiveDurationMs = playback.durationMs.takeIf { it > 0L } ?: track.durationMs.coerceAtLeast(1L)

    var isDragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    var showMenu by remember { mutableStateOf(false) }

    val activeFraction = if (isDragging) {
        dragFraction
    } else {
        (livePositionMs.toFloat() / effectiveDurationMs.toFloat()).coerceIn(0f, 1f)
    }
    val displayedPositionMs = if (isDragging) (dragFraction * effectiveDurationMs).toLong() else livePositionMs

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        if (playback.status == PlaybackStatus.ERROR && !playback.errorMessage.isNullOrBlank()) {
            Text(
                text = playback.errorMessage.orEmpty(),
                style = MaterialTheme.typography.labelSmall,
                color = Color(0xFFFFB4B4),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        // Row 1: Artwork (tap to Play/Pause) | Title & Artist | White [Collapse] | White [More]
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(50.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(onClick = onTogglePlayPause)
                    .semantics {
                        contentDescription = if (playback.isPlaying) "Pause playback" else "Resume playback"
                    },
                contentAlignment = Alignment.Center
            ) {
                MusifyArtwork(
                    imageUrl = track.artwork.bestForThumbnail(),
                    contentDescription = track.displayTitle,
                    size = 50.dp,
                    cornerRadius = 10.dp
                )
                if (playback.isBuffering) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black.copy(alpha = 0.48f)),
                        contentAlignment = Alignment.Center
                    ) {
                        MusifyWaveLoader(size = 20.dp, color = LyricsInk)
                    }
                } else if (!playback.isPlaying) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black.copy(alpha = 0.40f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.PlayArrow,
                            contentDescription = null,
                            tint = LyricsInk,
                            modifier = Modifier.size(26.dp)
                        )
                    }
                }
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .clickable(onClick = onTogglePlayPause),
                verticalArrangement = Arrangement.spacedBy(1.dp)
            ) {
                Text(
                    text = track.displayTitle,
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.25).sp
                    ),
                    color = LyricsInk,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = track.artistName,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Normal
                    ),
                    color = LyricsInk.copy(alpha = 0.80f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            CompactWhiteIconButton(
                icon = Icons.Outlined.CloseFullscreen,
                contentDescription = "Close lyrics",
                onClick = onClose
            )

            Box {
                CompactWhiteIconButton(
                    icon = Icons.Outlined.MoreHoriz,
                    contentDescription = "Lyrics and playback options",
                    onClick = { showMenu = true }
                )
                DropdownMenu(
                    expanded = showMenu,
                    onDismissRequest = { showMenu = false }
                ) {
                    DropdownMenuItem(
                        text = { Text(if (playback.isPlaying) "Pause" else "Play") },
                        leadingIcon = {
                            Icon(
                                imageVector = if (playback.isPlaying) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                                contentDescription = null
                            )
                        },
                        onClick = {
                            showMenu = false
                            onTogglePlayPause()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Previous track") },
                        leadingIcon = { Icon(Icons.Outlined.SkipPrevious, contentDescription = null) },
                        onClick = {
                            showMenu = false
                            onPrevious()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Next track") },
                        leadingIcon = { Icon(Icons.Outlined.SkipNext, contentDescription = null) },
                        onClick = {
                            showMenu = false
                            onNext()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text(if (playback.shuffleEnabled) "Shuffle: On" else "Shuffle: Off") },
                        leadingIcon = { Icon(Icons.Outlined.Shuffle, contentDescription = null) },
                        onClick = {
                            showMenu = false
                            onToggleShuffle()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Repeat: ${playback.repeatMode.name.lowercase().replaceFirstChar { it.uppercase() }}") },
                        leadingIcon = {
                            Icon(
                                imageVector = if (playback.repeatMode == RepeatMode.ONE) {
                                    Icons.Outlined.RepeatOne
                                } else {
                                    Icons.Outlined.Repeat
                                },
                                contentDescription = null
                            )
                        },
                        onClick = {
                            showMenu = false
                            onCycleRepeat()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text(if (isLiked) "Remove from favorites" else "Add to favorites") },
                        leadingIcon = {
                            Icon(
                                imageVector = if (isLiked) Icons.Outlined.Favorite else Icons.Outlined.FavoriteBorder,
                                contentDescription = null
                            )
                        },
                        onClick = {
                            showMenu = false
                            onToggleLike()
                        }
                    )
                    if (onOpenQueue != null) {
                        DropdownMenuItem(
                            text = { Text("Open queue") },
                            leadingIcon = { Icon(Icons.AutoMirrored.Outlined.QueueMusic, contentDescription = null) },
                            onClick = {
                                showMenu = false
                                onOpenQueue()
                            }
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("Refresh lyrics") },
                        leadingIcon = { Icon(Icons.Outlined.Refresh, contentDescription = null) },
                        onClick = {
                            showMenu = false
                            onRefreshLyrics()
                        }
                    )
                    if (onOpenMoreOptions != null) {
                        DropdownMenuItem(
                            text = { Text("Track options") },
                            leadingIcon = { Icon(Icons.Outlined.Tune, contentDescription = null) },
                            onClick = {
                                showMenu = false
                                onOpenMoreOptions()
                            }
                        )
                    }
                }
            }
        }

        // Row 2 & 3: Thick white pill scrubber + timestamps directly underneath
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PillProgressScrubber(
                fraction = activeFraction,
                onFractionChange = { f ->
                    isDragging = true
                    dragFraction = f
                },
                onFractionCommit = { f ->
                    onSeek((f * effectiveDurationMs).toLong())
                    isDragging = false
                }
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = formatDurationMs(displayedPositionMs),
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium
                    ),
                    color = LyricsInk.copy(alpha = 0.88f)
                )

                Text(
                    text = formatDurationMs(effectiveDurationMs),
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium
                    ),
                    color = LyricsInk.copy(alpha = 0.88f)
                )
            }
        }
    }
}

@Composable
private fun CompactWhiteIconButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = LyricsInk,
        modifier = Modifier.size(44.dp)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = DockButtonInk,
                modifier = Modifier.size(21.dp)
            )
        }
    }
}

@Composable
private fun PillProgressScrubber(
    fraction: Float,
    onFractionChange: (Float) -> Unit,
    onFractionCommit: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    var widthPx by remember { mutableStateOf(1f) }
    var lastDragFraction by remember { mutableFloatStateOf(fraction) }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(26.dp)
            .onSizeChanged { widthPx = it.width.coerceAtLeast(1).toFloat() }
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    val target = (offset.x / widthPx).coerceIn(0f, 1f)
                    lastDragFraction = target
                    onFractionChange(target)
                    onFractionCommit(target)
                }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        val target = (offset.x / widthPx).coerceIn(0f, 1f)
                        lastDragFraction = target
                        onFractionChange(target)
                    },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        val target = (change.position.x / widthPx).coerceIn(0f, 1f)
                        lastDragFraction = target
                        onFractionChange(target)
                    },
                    onDragEnd = { onFractionCommit(lastDragFraction) },
                    onDragCancel = { onFractionCommit(lastDragFraction) }
                )
            }
            .semantics { contentDescription = "Seek track position" },
        contentAlignment = Alignment.CenterStart
    ) {
        // Track background
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp)
                .clip(CircleShape)
                .background(LyricsInk.copy(alpha = 0.28f))
        ) {
            // Active white fill bar
            Box(
                modifier = Modifier
                    .fillMaxWidth(fraction.coerceIn(0.02f, 1f))
                    .fillMaxHeight()
                    .clip(CircleShape)
                    .background(LyricsInk)
            )
        }
    }
}

/**
 * Compact mobile Lyrics preview card embedded inside Now Playing.
 * Observes the same singleton [LyricsViewModel] and live playback position without creating a second player.
 */
@Composable
fun LyricsPreviewCard(
    viewModel: LyricsViewModel,
    onExpandLyrics: () -> Unit,
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsState()
    val colors = MusifyThemeTokens.colors
    val track = state.track ?: return
    if (state.lyricsTrackId != null && state.lyricsTrackId != track.id) return

    val previewLines = when (val l = state.lyricsState) {
        is LyricsState.Synced -> {
            val idx = state.activeLineIndex.coerceAtLeast(0)
            val start = (idx - 1).coerceAtLeast(0)
            val end = (idx + 1).coerceAtMost(l.lines.lastIndex)
            if (l.lines.isNotEmpty()) {
                (start..end).map { i -> l.lines[i].text to (i == state.activeLineIndex) }
            } else {
                emptyList()
            }
        }
        is LyricsState.Plain -> l.text.lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .take(3)
            .mapIndexed { idx, line -> line to (idx == 0) }
        else -> emptyList()
    }

    Surface(
        onClick = onExpandLyrics,
        shape = RoundedCornerShape(MusifyRadii.container),
        color = colors.surface,
        border = BorderStroke(0.5.dp, colors.border),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = MusifySpacing.md, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = when (val l = state.lyricsState) {
                        is LyricsState.Synced -> if (l.hasWordTimings) "LYRICS · WORD-SYNCED" else "LYRICS · SYNCED"
                        is LyricsState.Plain -> "LYRICS · PLAIN"
                        LyricsState.Loading -> "LYRICS · LOADING"
                        is LyricsState.Instrumental -> "INSTRUMENTAL"
                        else -> "LYRICS"
                    },
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.8.sp
                    ),
                    color = colors.primaryAccent
                )
                Text(
                    text = "Expand",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textSecondary
                )
            }
            when {
                previewLines.isNotEmpty() -> {
                    previewLines.forEach { (text, active) ->
                        Text(
                            text = text,
                            style = if (active) {
                                MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold)
                            } else {
                                MaterialTheme.typography.bodyMedium
                            },
                            color = if (active) colors.textPrimary else colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                state.lyricsState is LyricsState.Loading -> {
                    Text(
                        text = "Finding lyrics for ${track.displayTitle}...",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                state.lyricsState is LyricsState.Instrumental -> {
                    Text(
                        text = "Instrumental track — tap to open lyrics view",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textSecondary,
                        maxLines = 1
                    )
                }
                else -> {
                    Text(
                        text = "Tap to view or retry lyrics",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textSecondary,
                        maxLines = 1
                    )
                }
            }
        }
    }
}
