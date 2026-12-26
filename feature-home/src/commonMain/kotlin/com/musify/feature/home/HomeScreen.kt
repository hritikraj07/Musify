/*
 * Musify Home screen — layout patterns adapted from EchoMusicApp/Echo-Music
 * (ui/screens/HomeScreen.kt, v1.4.13, commit aacfe545e390a8354dfebd49951a813f8c6bb9ae, GPL-3.0).
 * Added Echo-style filter chip row with leading Surprise Me shuffle button and compact 2-column
 * quick-access shortcut grid while preserving Musify branding and HomeViewModel state.
 */
package com.musify.feature.home

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.automirrored.outlined.TrendingUp
import androidx.compose.material.icons.outlined.DownloadDone
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PersonOutline
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Shuffle
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.musify.designsystem.components.AddToPlaylistDialog
import com.musify.designsystem.components.MusifyArtwork
import com.musify.designsystem.components.MusifyBrandLogo
import com.musify.designsystem.components.MusifyEmptyState
import com.musify.designsystem.components.MusifyErrorState
import com.musify.designsystem.components.MusifyLoadingState
import com.musify.designsystem.components.MusifyOfflineBanner
import com.musify.designsystem.components.MusifyPlaylistCard
import com.musify.designsystem.components.MusifyPrimaryButton
import com.musify.designsystem.components.MusifySecondaryButton
import com.musify.designsystem.components.MusifyTrackOptionsSheet
import com.musify.designsystem.components.MusifyTrackRow
import com.musify.designsystem.theme.MusifyHomeSkeleton
import com.musify.designsystem.theme.MusifyPullToRefreshBox
import com.musify.designsystem.theme.MusifyPulseLogoLoader
import com.musify.designsystem.theme.MusifyRadii
import com.musify.designsystem.theme.MusifySpacing
import com.musify.core.time.formatDurationMs
import com.musify.designsystem.theme.MusifyThemeTokens
import com.musify.designsystem.theme.MusifyWaveLoader
import com.musify.designsystem.theme.contrastOnArtworkColor
import com.musify.designsystem.theme.rememberDominantArtworkColor
import com.musify.domain.model.ChartSnapshot
import com.musify.domain.model.DOWNLOADED_PLAYLIST_ID
import com.musify.domain.model.DownloadStatus
import com.musify.domain.model.Playlist
import com.musify.domain.model.Track
import androidx.compose.ui.graphics.Brush

@Composable
fun HomeScreen(
    viewModel: HomeViewModel,
    onOpenSettings: () -> Unit,
    onOpenAccount: () -> Unit,
    onOpenRelatedTracks: (Track) -> Unit,
    bottomContentPadding: PaddingValues,
    modifier: Modifier = Modifier,
    onBottomBarCollapsedChange: (Boolean) -> Unit = {},
    scrollToTopTrigger: Int = 0
) {
    val state by viewModel.uiState.collectAsState()
    val colors = MusifyThemeTokens.colors
    val uriHandler = LocalUriHandler.current
    val listState = rememberLazyListState()
    val currentCollapsedCallback by rememberUpdatedState(onBottomBarCollapsedChange)

    LaunchedEffect(scrollToTopTrigger) {
        if (scrollToTopTrigger > 0) {
            listState.animateScrollToItem(0)
            currentCollapsedCallback(false)
        }
    }

    val isAtTop by remember {
        derivedStateOf {
            listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0
        }
    }
    LaunchedEffect(isAtTop) {
        if (isAtTop) {
            currentCollapsedCallback(false)
        }
    }

    val collapseNestedScroll = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                when {
                    available.y < -14f -> currentCollapsedCallback(true)
                    available.y > 14f -> currentCollapsedCallback(false)
                }
                return Offset.Zero
            }
        }
    }

    val activePlaylist = state.selectedPlaylist
    when {
        activePlaylist != null -> {
            PlaylistDetailView(
                playlist = activePlaylist,
                isLoading = state.isLoadingPlaylist,
                currentTrackId = state.currentTrackId,
                isPlaying = state.isPlaying,
                likedIds = state.likedTrackIds,
                bottomContentPadding = bottomContentPadding,
                onBack = viewModel::closePlaylist,
                onPlayAll = { viewModel.playPlaylist(activePlaylist, shuffle = false) },
                onShuffle = { viewModel.playPlaylist(activePlaylist, shuffle = true) },
                onDownloadAll = { viewModel.downloadTracks(activePlaylist.tracks) },
                onTrackClick = { track -> viewModel.playTrack(track, activePlaylist.tracks) },
                onLikeClick = viewModel::toggleLike,
                onMoreClick = viewModel::openTrackOptions,
                modifier = modifier
            )
        }
        state.showTrendingHindiFull -> {
            TrendingHindiFullView(
                snapshot = state.trendingChartSnapshot,
                fallbackTracks = state.feed.trendingHindiTracks,
                isLoading = state.isLoadingTrendingChart,
                errorMessage = state.trendingChartError,
                currentTrackId = state.currentTrackId,
                isPlaying = state.isPlaying,
                likedIds = state.likedTrackIds,
                bottomContentPadding = bottomContentPadding,
                onBack = viewModel::closeTrendingHindi,
                onRefresh = { viewModel.refreshTrendingHindi(forceRefresh = true) },
                onPlayAll = { tracks -> viewModel.playTracks(tracks, shuffle = false) },
                onShuffle = { tracks -> viewModel.playTracks(tracks, shuffle = true) },
                onTrackClick = { track, context -> viewModel.playTrack(track, context) },
                onLikeClick = viewModel::toggleLike,
                onMoreClick = viewModel::openTrackOptions,
                modifier = modifier
            )
        }
        state.showHistoryView -> {
            ListeningHistoryView(
                tracks = state.feed.recentlyPlayed,
                currentTrackId = state.currentTrackId,
                isPlaying = state.isPlaying,
                likedIds = state.likedTrackIds,
                bottomContentPadding = bottomContentPadding,
                onBack = viewModel::closeHistoryView,
                onTrackClick = { track -> viewModel.playTrack(track, state.feed.recentlyPlayed) },
                onLikeClick = viewModel::toggleLike,
                onMoreClick = viewModel::openTrackOptions,
                modifier = modifier
            )
        }
        else -> {
            var selectedHomeChip by rememberSaveable { mutableStateOf("All") }
            val homeChips = remember { listOf("All", "Trending", "Bollywood", "Punjabi", "Romantic", "Discover") }
            val allPool = remember(state.feed, state.ytFeed) {
                (state.feed.recentlyPlayed + state.ytFeed.trendingIndiaTop25 +
                    state.ytFeed.bollywoodNewReleases + state.ytFeed.trendingPunjabiHits +
                    state.feed.topSongsForYou + state.feed.trendingHindiTracks +
                    state.feed.discoverNewMusic + state.feed.popularIndianMusic)
                    .distinctBy { it.id }
            }
            val shortcutTracks = remember(allPool) { allPool.take(6) }

            MusifyPullToRefreshBox(
                isRefreshing = state.isRefreshing,
                onRefresh = { viewModel.loadHome(forceRefresh = true) },
                topPadding = bottomContentPadding.calculateTopPadding(),
                modifier = modifier.fillMaxSize().background(colors.background)
            ) {
            Box(modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .nestedScroll(collapseNestedScroll),
                contentPadding = PaddingValues(
                    top = bottomContentPadding.calculateTopPadding(),
                    bottom = maxOf(bottomContentPadding.calculateBottomPadding(), 140.dp) + MusifySpacing.sm
                )
            ) {
                item(key = "header", contentType = "header") {
                    HomeTopBar(
                        isSignedIn = state.isSignedIn,
                        isRefreshing = state.isRefreshing,
                        onOpenHistory = viewModel::openHistoryView,
                        onOpenTrending = { viewModel.openTrendingHindi(forceRefresh = false) },
                        onOpenAccount = onOpenAccount,
                        onOpenSettings = onOpenSettings
                    )
                }

                // Echo-style mood/filter chips row with leading circular "Surprise me" shuffle button
                item(key = "echo_home_chips", contentType = "chips_row") {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = MusifySpacing.md, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        item(key = "surprise_me") {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .background(colors.surfaceElevated)
                                    .border(1.dp, colors.border, CircleShape)
                                    .clickable(enabled = allPool.isNotEmpty()) {
                                        allPool.randomOrNull()?.let { viewModel.playTrack(it, allPool.shuffled()) }
                                    }
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Shuffle,
                                    contentDescription = "Surprise me",
                                    tint = colors.primaryAccent,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                        items(homeChips, key = { "chip_$it" }) { chip ->
                            val selected = selectedHomeChip == chip
                            Box(
                                modifier = Modifier
                                    .heightIn(min = 34.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (selected) colors.primaryAccent else colors.surfaceElevated)
                                    .border(
                                        1.dp,
                                        if (selected) colors.primaryAccent else colors.border,
                                        RoundedCornerShape(10.dp)
                                    )
                                    .clickable { selectedHomeChip = if (selected && chip != "All") "All" else chip }
                                    .padding(horizontal = 14.dp, vertical = 7.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = chip,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = if (selected) colors.onPrimaryAccent else colors.textPrimary,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }

                if (!state.isOnline) {
                    item(key = "offline_banner", contentType = "banner") {
                        MusifyOfflineBanner(
                            modifier = Modifier.padding(horizontal = MusifySpacing.md, vertical = MusifySpacing.xs)
                        )
                    }
                }

                // Echo-style compact 2-column quick-access shortcut grid (HomeShortcutTile)
                if (selectedHomeChip == "All" && shortcutTracks.size >= 4) {
                    item(key = "echo_shortcuts_grid", contentType = "shortcuts_grid") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = MusifySpacing.md, vertical = MusifySpacing.xs),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            shortcutTracks.chunked(2).forEach { pair ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    pair.forEach { track ->
                                        val isActive = state.currentTrackId == track.id
                                        Row(
                                            modifier = Modifier
                                                .weight(1f)
                                                .height(54.dp)
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(if (isActive) colors.surfaceElevated else colors.surface)
                                                .border(
                                                    1.dp,
                                                    if (isActive) colors.primaryAccent.copy(alpha = 0.7f) else colors.border,
                                                    RoundedCornerShape(10.dp)
                                                )
                                                .combinedClickable(
                                                    onClick = { viewModel.playTrack(track, allPool) },
                                                    onLongClick = { viewModel.openTrackOptions(track) }
                                                ),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            MusifyArtwork(
                                                imageUrl = track.artwork.bestForThumbnail(),
                                                contentDescription = track.displayTitle,
                                                size = 54.dp,
                                                cornerRadius = 10.dp,
                                                fallbackIcon = Icons.Outlined.LibraryMusic
                                            )
                                            Text(
                                                text = track.displayTitle,
                                                style = MaterialTheme.typography.labelLarge,
                                                fontWeight = FontWeight.Medium,
                                                color = if (isActive) colors.primaryAccent else colors.textPrimary,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .padding(horizontal = 10.dp)
                                            )
                                        }
                                    }
                                    if (pair.size == 1) Spacer(modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }

                // Signed-in Recently Played shelf pinned at the very top of Home
                if ((selectedHomeChip == "All") && state.isSignedIn && state.feed.recentlyPlayed.isNotEmpty()) {
                    val recent = state.feed.recentlyPlayed.take(12)
                    item(key = "recently_played_header", contentType = "arrow_header") {
                        ArrowSectionHeader(
                            title = "Recently Played",
                            onArrowClick = viewModel::openHistoryView
                        )
                    }
                    item(key = "recently_played_row", contentType = "recently_played_carousel") {
                        RecentlyPlayedCarousel(
                            tracks = recent,
                            currentTrackId = state.currentTrackId,
                            onTrackClick = { track -> viewModel.playTrack(track, state.feed.recentlyPlayed) },
                            onMoreClick = { track -> viewModel.openTrackOptions(track) }
                        )
                    }
                }

                val hasContent = state.feed.topSongsForYou.isNotEmpty() ||
                    state.feed.trendingHindiTracks.isNotEmpty() ||
                    state.feed.popularIndianMusic.isNotEmpty() ||
                    state.feed.recentlyPlayed.isNotEmpty() ||
                    !state.ytFeed.isEmpty

                if (state.isLoading && !hasContent && !state.isLoadingYtFeed) {
                    item(key = "loading", contentType = "loading") {
                        MusifyHomeSkeleton()
                    }
                } else if (state.errorMessage != null && !hasContent && state.ytFeedError == null) {
                    item(key = "error", contentType = "error") {
                        MusifyErrorState(
                            message = state.errorMessage ?: "Unable to load music catalog.",
                            onRetry = { viewModel.loadHome(forceRefresh = true) }
                        )
                    }
                } else {
                    // Live YouTube Data API v3 Individual-Track Trending Rows
                    if (state.isLoadingYtFeed && state.ytFeed.isEmpty) {
                        item(key = "yt_loading", contentType = "loading") {
                            MusifyHomeSkeleton()
                        }
                    } else if (state.ytFeedError != null && state.ytFeed.isEmpty &&
                        !state.ytFeedError.orEmpty().contains("local.properties", ignoreCase = true)
                    ) {
                        item(key = "yt_error", contentType = "banner") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = MusifySpacing.md, vertical = MusifySpacing.xs)
                                    .background(colors.surface, RoundedCornerShape(MusifyRadii.control))
                                    .border(1.dp, colors.border, RoundedCornerShape(MusifyRadii.control))
                                    .padding(MusifySpacing.sm),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = state.ytFeedError.orEmpty(),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.textSecondary,
                                    modifier = Modifier.weight(1f)
                                )
                                IconButton(onClick = { viewModel.loadYouTubeTrending(forceRefresh = true) }) {
                                    Icon(
                                        imageVector = Icons.Outlined.Refresh,
                                        contentDescription = "Retry trending songs",
                                        tint = colors.primaryAccent
                                    )
                                }
                            }
                        }
                    }

                    val ytTop25 = state.ytFeed.trendingIndiaTop25
                    if (ytTop25.isNotEmpty() && (selectedHomeChip == "All" || selectedHomeChip == "Trending")) {
                        item(key = "yt_top25_header", contentType = "editorial_header") {
                            EditorialShelfHeader(
                                eyebrow = "LIVE OFFICIAL CHARTS · INDIA",
                                title = "Trending India Top 25",
                                thumbnailUrl = ytTop25.firstOrNull()?.artwork?.bestForThumbnail()
                            )
                        }
                        item(key = "yt_top25_row", contentType = "yt_carousel") {
                            YouTubeTrackCarousel(
                                tracks = ytTop25,
                                currentTrackId = state.currentTrackId,
                                showRank = true,
                                onTrackClick = { track -> viewModel.playTrack(track, ytTop25) }
                            )
                        }
                    }

                    val ytBollywood = state.ytFeed.bollywoodNewReleases
                    if (ytBollywood.isNotEmpty() && (selectedHomeChip == "All" || selectedHomeChip == "Bollywood")) {
                        item(key = "yt_bollywood_header", contentType = "arrow_header") {
                            ArrowSectionHeader(
                                title = "Bollywood New Releases",
                                onArrowClick = { viewModel.playTracks(ytBollywood, shuffle = false) }
                            )
                        }
                        item(key = "yt_bollywood_row", contentType = "yt_carousel") {
                            YouTubeTrackCarousel(
                                tracks = ytBollywood,
                                currentTrackId = state.currentTrackId,
                                showRank = false,
                                onTrackClick = { track -> viewModel.playTrack(track, ytBollywood) }
                            )
                        }
                    }

                    val ytPunjabi = state.ytFeed.trendingPunjabiHits
                    if (ytPunjabi.isNotEmpty() && (selectedHomeChip == "All" || selectedHomeChip == "Punjabi" || selectedHomeChip == "Trending")) {
                        item(key = "yt_punjabi_header", contentType = "arrow_header") {
                            ArrowSectionHeader(
                                title = "Trending Punjabi Hits",
                                onArrowClick = { viewModel.playTracks(ytPunjabi, shuffle = false) }
                            )
                        }
                        item(key = "yt_punjabi_row", contentType = "yt_carousel") {
                            YouTubeTrackCarousel(
                                tracks = ytPunjabi,
                                currentTrackId = state.currentTrackId,
                                showRank = false,
                                onTrackClick = { track -> viewModel.playTrack(track, ytPunjabi) }
                            )
                        }
                    }

                    val ytRomantic = state.ytFeed.romanticHindiHits
                    if (ytRomantic.isNotEmpty() && (selectedHomeChip == "All" || selectedHomeChip == "Romantic" || selectedHomeChip == "Bollywood")) {
                        item(key = "yt_romantic_header", contentType = "list_shelf_header") {
                            ListShelfHeader(
                                title = "Romantic Hindi Hits",
                                subtitle = "Arijit Singh, Shreya Ghoshal & more",
                                onPlayAll = { viewModel.playTracks(ytRomantic, shuffle = false) },
                                onSeeAll = null
                            )
                        }
                        items(
                            items = ytRomantic.take(4),
                            key = { "yt_rom_${it.id}" },
                            contentType = { "compact_shelf_row" }
                        ) { track ->
                            CompactShelfTrackRow(
                                track = track,
                                rank = null,
                                isCurrent = state.currentTrackId == track.id,
                                onClick = { viewModel.playTrack(track, ytRomantic) },
                                onMoreClick = { viewModel.openTrackOptions(track) }
                            )
                        }
                    }

                    // 1. Top Songs For You (personalized vs cold-start) — Editorial Shelf
                    val topSongs = state.feed.topSongsForYou
                    if (topSongs.isNotEmpty() && (selectedHomeChip == "All" || selectedHomeChip == "Discover")) {
                        item(key = "top_for_you_header", contentType = "editorial_header") {
                            EditorialShelfHeader(
                                eyebrow = if (state.feed.isPersonalizedForYou) {
                                    "PICKED FROM YOUR LISTENING TASTE"
                                } else {
                                    "POPULAR PICKS TO GET YOU STARTED"
                                },
                                title = "Top Songs For You",
                                thumbnailUrl = topSongs.firstOrNull()?.artwork?.bestForThumbnail()
                            )
                        }
                        item(key = "top_for_you_row", contentType = "square_carousel") {
                            SquareArtworkCarousel(
                                tracks = topSongs,
                                currentTrackId = state.currentTrackId,
                                onTrackClick = { track -> viewModel.playTrack(track, topSongs) }
                            )
                        }
                    }

                    // 2. Trending Hindi Songs — 4-song compact list shelf with circular Play + See All
                    val hindiTrending = state.feed.trendingHindiTracks
                    if (hindiTrending.isNotEmpty() && (selectedHomeChip == "All" || selectedHomeChip == "Trending" || selectedHomeChip == "Bollywood")) {
                        item(key = "trending_hindi_header", contentType = "list_shelf_header") {
                            ListShelfHeader(
                                title = "Trending Hindi Songs",
                                subtitle = if (state.feed.trendingHindiIsOfficialChart) {
                                    state.feed.trendingHindiSourceLabel
                                } else {
                                    null
                                },
                                onPlayAll = { viewModel.playTracks(hindiTrending, shuffle = false) },
                                onSeeAll = { viewModel.openTrendingHindi(forceRefresh = false) }
                            )
                        }
                        items(
                            items = hindiTrending.take(4),
                            key = { "tr_hi_${it.id}" },
                            contentType = { "compact_shelf_row" }
                        ) { track ->
                            CompactShelfTrackRow(
                                track = track,
                                rank = if (state.feed.trendingHindiIsOfficialChart) track.chartRank else null,
                                isCurrent = state.currentTrackId == track.id,
                                onClick = { viewModel.playTrack(track, hindiTrending) },
                                onMoreClick = { viewModel.openTrackOptions(track) }
                            )
                        }
                    }

                    // 3. Featured playlists & charts — Horizontal carousel with arrow
                    val playlists = state.feed.featuredPlaylists.ifEmpty { state.feed.recentAlbumsAndPlaylists }
                    if (playlists.isNotEmpty()) {
                        item(key = "featured_playlists_header", contentType = "arrow_header") {
                            ArrowSectionHeader(
                                title = "Featured playlists for you",
                                onArrowClick = { viewModel.openTrendingHindi(forceRefresh = false) }
                            )
                        }
                        item(key = "featured_playlists_row", contentType = "playlist_carousel") {
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = MusifySpacing.md, vertical = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                items(playlists, key = { "fpl_${it.id}" }, contentType = { "playlist_card" }) { pl ->
                                    MusifyPlaylistCard(
                                        playlist = pl,
                                        onClick = { viewModel.openPlaylist(pl) },
                                        width = 162.dp
                                    )
                                }
                            }
                        }
                    }

                    // 4. Based on Your Listening — Personalized Editorial Shelf
                    if (state.feed.basedOnListeningTracks.isNotEmpty()) {
                        item(key = "based_listening_header", contentType = "editorial_header") {
                            EditorialShelfHeader(
                                eyebrow = (state.feed.basedOnListeningLabel ?: "BASED ON YOUR LISTENING").uppercase(),
                                title = "Based on Your Listening",
                                thumbnailUrl = state.feed.basedOnListeningTracks.firstOrNull()?.artwork?.bestForThumbnail()
                            )
                        }
                        item(key = "based_listening_row", contentType = "square_carousel") {
                            SquareArtworkCarousel(
                                tracks = state.feed.basedOnListeningTracks,
                                currentTrackId = state.currentTrackId,
                                onTrackClick = { track -> viewModel.playTrack(track, state.feed.basedOnListeningTracks) }
                            )
                        }
                    }

                    // 5. Similar to <Artist> — Arrow Header Archetype B
                    if (!state.feed.similarArtistName.isNullOrBlank() && state.feed.similarArtistTracks.isNotEmpty()) {
                        item(key = "similar_artist_header", contentType = "similar_header") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        viewModel.playTracks(state.feed.similarArtistTracks, shuffle = false)
                                    }
                                    .padding(
                                        start = MusifySpacing.md,
                                        end = MusifySpacing.md,
                                        top = MusifySpacing.md,
                                        bottom = MusifySpacing.xs
                                    ),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Similar to",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.textSecondary
                                    )
                                    Text(
                                        text = state.feed.similarArtistName.orEmpty(),
                                        style = MaterialTheme.typography.headlineMedium.copy(
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 23.sp
                                        ),
                                        color = colors.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Icon(
                                    imageVector = Icons.AutoMirrored.Outlined.ArrowForward,
                                    contentDescription = "See all similar tracks",
                                    tint = colors.textPrimary,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                        item(key = "similar_artist_row", contentType = "square_carousel") {
                            SquareArtworkCarousel(
                                tracks = state.feed.similarArtistTracks,
                                currentTrackId = state.currentTrackId,
                                onTrackClick = { track -> viewModel.playTrack(track, state.feed.similarArtistTracks) }
                            )
                        }
                    }

                    // 6. Discover New Music — 4-song compact list shelf
                    if (state.feed.discoverNewMusic.isNotEmpty()) {
                        item(key = "discover_new_header", contentType = "list_shelf_header") {
                            ListShelfHeader(
                                title = "Discover New Music",
                                subtitle = null,
                                onPlayAll = { viewModel.playTracks(state.feed.discoverNewMusic, shuffle = false) },
                                onSeeAll = null
                            )
                        }
                        items(
                            items = state.feed.discoverNewMusic.take(4),
                            key = { "disc_${it.id}" },
                            contentType = { "compact_shelf_row" }
                        ) { track ->
                            CompactShelfTrackRow(
                                track = track,
                                rank = null,
                                isCurrent = state.currentTrackId == track.id,
                                onClick = { viewModel.playTrack(track, state.feed.discoverNewMusic) },
                                onMoreClick = { viewModel.openTrackOptions(track) }
                            )
                        }
                    }

                    // 7. Popular Indian Music (diverse non-duplicate regional picks)
                    if (state.feed.popularIndianMusic.isNotEmpty()) {
                        item(key = "pop_indian_header", contentType = "editorial_header") {
                            EditorialShelfHeader(
                                eyebrow = "ACROSS INDIA · REGIONAL & POP",
                                title = "Popular Indian Music",
                                thumbnailUrl = state.feed.popularIndianMusic.firstOrNull()?.artwork?.bestForThumbnail()
                            )
                        }
                        item(key = "pop_indian_row", contentType = "square_carousel") {
                            SquareArtworkCarousel(
                                tracks = state.feed.popularIndianMusic,
                                currentTrackId = state.currentTrackId,
                                onTrackClick = { track -> viewModel.playTrack(track, state.feed.popularIndianMusic) }
                            )
                        }
                    }

                    if (!hasContent) {
                        item(key = "empty_home", contentType = "empty") {
                            MusifyEmptyState(
                                title = "No music loaded yet",
                                message = "Connect to the internet or grant audio permission to browse local tracks.",
                                actionLabel = "Retry",
                                onActionClick = { viewModel.loadHome(forceRefresh = true) }
                            )
                        }
                    }
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .windowInsetsTopHeight(WindowInsets.statusBars)
                    .background(colors.background.copy(alpha = 0.99f))
                    .align(Alignment.TopCenter)
            )
            }
            }
        }
    }

    state.activeOptionsTrack?.let { track ->
        val dlRecord = state.downloads[track.id]
        MusifyTrackOptionsSheet(
            track = track,
            isLiked = track.id in state.likedTrackIds,
            onDismiss = { viewModel.openTrackOptions(null) },
            onPlayNext = viewModel::playNext,
            onAddToQueue = viewModel::addToQueue,
            onToggleLike = viewModel::toggleLike,
            onAddToPlaylistClick = { viewModel.openAddToPlaylist(it) },
            onRelatedTracksClick = onOpenRelatedTracks,
            downloadStatus = dlRecord?.status,
            downloadProgress = dlRecord?.progressPercent ?: 0,
            onDownloadClick = {
                if (dlRecord?.status == DownloadStatus.FAILED) {
                    viewModel.retryDownload(it.id)
                } else {
                    viewModel.downloadTrack(it)
                }
            },
            onCancelDownloadClick = { viewModel.cancelDownload(it.id) },
            onDeleteDownloadClick = { viewModel.deleteDownload(it.id) },
            onOpenExternalStoreUrl = { url -> runCatching { uriHandler.openUri(url) } }
        )
    }

    state.addToPlaylistTrack?.let { track ->
        AddToPlaylistDialog(
            track = track,
            playlists = state.userPlaylists,
            onDismiss = { viewModel.openAddToPlaylist(null) },
            onSelectPlaylist = viewModel::addTrackToPlaylist,
            onCreatePlaylistAndAdd = viewModel::createPlaylistAndAdd
        )
    }
}

@Composable
private fun HomeTopBar(
    isSignedIn: Boolean,
    isRefreshing: Boolean,
    onOpenHistory: () -> Unit,
    onOpenTrending: () -> Unit,
    onOpenAccount: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val colors = MusifyThemeTokens.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = MusifySpacing.md, vertical = MusifySpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            MusifyBrandLogo(size = 28.dp)
            Text(
                text = "MUSIFY",
                style = MaterialTheme.typography.displaySmall.copy(
                    fontWeight = FontWeight.Bold,
                    fontSize = 24.sp,
                    letterSpacing = (-0.4).sp
                ),
                color = colors.textPrimary
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            if (isRefreshing) {
                Box(modifier = Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                    MusifyPulseLogoLoader(size = 26.dp)
                }
            }
            IconButton(onClick = onOpenHistory, modifier = Modifier.size(40.dp)) {
                Icon(
                    imageVector = Icons.Outlined.History,
                    contentDescription = "Listening history",
                    tint = colors.textPrimary,
                    modifier = Modifier.size(22.dp)
                )
            }
            IconButton(onClick = onOpenTrending, modifier = Modifier.size(40.dp)) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.TrendingUp,
                    contentDescription = "Trending Hindi songs",
                    tint = colors.textPrimary,
                    modifier = Modifier.size(22.dp)
                )
            }
            IconButton(onClick = onOpenAccount, modifier = Modifier.size(40.dp)) {
                Icon(
                    imageVector = Icons.Outlined.PersonOutline,
                    contentDescription = if (isSignedIn) "Account profile" else "Sign in",
                    tint = if (isSignedIn) colors.primaryAccent else colors.textPrimary,
                    modifier = Modifier.size(22.dp)
                )
            }
            Box(
                modifier = Modifier
                    .padding(start = 2.dp)
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(colors.surfaceElevated)
                    .border(1.4.dp, colors.primaryAccent.copy(alpha = 0.9f), CircleShape)
                    .clickable(onClick = onOpenSettings),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Outlined.Settings,
                    contentDescription = "Open settings",
                    tint = colors.textPrimary,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

@Composable
private fun EditorialShelfHeader(
    eyebrow: String,
    title: String,
    thumbnailUrl: String?
) {
    val colors = MusifyThemeTokens.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = MusifySpacing.md,
                end = MusifySpacing.md,
                top = MusifySpacing.md,
                bottom = MusifySpacing.xs
            ),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (!thumbnailUrl.isNullOrBlank()) {
            MusifyArtwork(
                imageUrl = thumbnailUrl,
                contentDescription = null,
                size = 44.dp,
                cornerRadius = 8.dp
            )
            Spacer(modifier = Modifier.width(12.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = eyebrow,
                style = MaterialTheme.typography.labelSmall.copy(
                    letterSpacing = 0.6.sp,
                    fontSize = 11.sp
                ),
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = title,
                style = MaterialTheme.typography.headlineMedium.copy(
                    fontWeight = FontWeight.Bold,
                    fontSize = 21.sp
                ),
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun ArrowSectionHeader(
    title: String,
    onArrowClick: () -> Unit
) {
    val colors = MusifyThemeTokens.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onArrowClick)
            .padding(
                start = MusifySpacing.md,
                end = MusifySpacing.md,
                top = MusifySpacing.md,
                bottom = MusifySpacing.xs
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.headlineMedium.copy(
                fontWeight = FontWeight.Bold,
                fontSize = 21.sp
            ),
            color = colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Icon(
            imageVector = Icons.AutoMirrored.Outlined.ArrowForward,
            contentDescription = "See all",
            tint = colors.textPrimary,
            modifier = Modifier.size(22.dp)
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RecentlyPlayedCarousel(
    tracks: List<Track>,
    currentTrackId: String?,
    onTrackClick: (Track) -> Unit,
    onMoreClick: (Track) -> Unit
) {
    val colors = MusifyThemeTokens.colors
    LazyRow(
        contentPadding = PaddingValues(horizontal = MusifySpacing.md, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        items(
            items = tracks,
            key = { t -> "recent_${t.id}" },
            contentType = { "recently_played_card" }
        ) { track ->
            val isCurrent = track.id == currentTrackId
            Column(
                modifier = Modifier
                    .width(148.dp)
                    .combinedClickable(
                        onClick = { onTrackClick(track) },
                        onLongClick = { onMoreClick(track) }
                    )
            ) {
                Box(modifier = Modifier.size(148.dp)) {
                    MusifyArtwork(
                        imageUrl = track.artwork.bestForFullScreen(),
                        contentDescription = track.displayTitle,
                        size = 148.dp,
                        cornerRadius = 12.dp,
                        modifier = if (isCurrent) {
                            Modifier.border(1.5.dp, colors.primaryAccent, RoundedCornerShape(12.dp))
                        } else {
                            Modifier
                        }
                    )
                    if (isCurrent) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(6.dp)
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(colors.primaryAccent)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = track.displayTitle,
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    ),
                    color = if (isCurrent) colors.primaryAccent else colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = track.artistName,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun YouTubeTrackCarousel(
    tracks: List<Track>,
    currentTrackId: String?,
    showRank: Boolean,
    onTrackClick: (Track) -> Unit
) {
    val colors = MusifyThemeTokens.colors
    LazyRow(
        contentPadding = PaddingValues(horizontal = MusifySpacing.md, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        itemsIndexed(tracks, key = { idx, t -> "yt_card_${idx}_${t.id}" }) { index, track ->
            val isCurrent = track.id == currentTrackId
            Column(
                modifier = Modifier
                    .width(154.dp)
                    .clickable { onTrackClick(track) }
            ) {
                Box(modifier = Modifier.size(154.dp)) {
                    MusifyArtwork(
                        imageUrl = track.artwork.bestForFullScreen(),
                        contentDescription = track.displayTitle,
                        size = 154.dp,
                        cornerRadius = 12.dp
                    )
                    if (showRank) {
                        Text(
                            text = "#${track.chartRank ?: (index + 1)}",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = colors.textPrimary,
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .padding(6.dp)
                                .background(colors.background.copy(alpha = 0.85f), RoundedCornerShape(6.dp))
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                    if (track.durationMs > 0L) {
                        Text(
                            text = formatDurationMs(track.durationMs),
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                            color = colors.textPrimary,
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(6.dp)
                                .background(colors.background.copy(alpha = 0.85f), RoundedCornerShape(6.dp))
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = track.displayTitle,
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp
                    ),
                    color = if (isCurrent) colors.primaryAccent else colors.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = track.artistName,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun ListShelfHeader(
    title: String,
    subtitle: String?,
    onPlayAll: () -> Unit,
    onSeeAll: (() -> Unit)?
) {
    val colors = MusifyThemeTokens.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = MusifySpacing.md,
                end = MusifySpacing.md,
                top = MusifySpacing.md,
                bottom = MusifySpacing.xs
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .then(if (onSeeAll != null) Modifier.clickable(onClick = onSeeAll) else Modifier)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.headlineMedium.copy(
                    fontWeight = FontWeight.Bold,
                    fontSize = 21.sp
                ),
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Spacer(modifier = Modifier.width(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (onSeeAll != null) {
                IconButton(onClick = onSeeAll, modifier = Modifier.size(36.dp)) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.ArrowForward,
                        contentDescription = "See all $title",
                        tint = colors.textSecondary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(colors.surfaceElevated)
                    .border(0.8.dp, colors.border, CircleShape)
                    .clickable(onClick = onPlayAll),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Outlined.PlayArrow,
                    contentDescription = "Play $title",
                    tint = colors.textPrimary,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

@Composable
private fun CompactShelfTrackRow(
    track: Track,
    rank: Int?,
    isCurrent: Boolean,
    onClick: () -> Unit,
    onMoreClick: () -> Unit
) {
    val colors = MusifyThemeTokens.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clickable(onClick = onClick)
            .padding(start = MusifySpacing.md, end = 6.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (rank != null) {
            Text(
                text = rank.toString(),
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                color = if (rank <= 3) colors.primaryAccent else colors.textSecondary,
                modifier = Modifier.width(24.dp)
            )
        }
        MusifyArtwork(
            imageUrl = track.artwork.bestForThumbnail(),
            contentDescription = track.displayTitle,
            size = 48.dp,
            cornerRadius = 8.dp
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = track.displayTitle,
                style = MaterialTheme.typography.titleSmall.copy(
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp
                ),
                color = if (isCurrent) colors.primaryAccent else colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(1.dp))
            val subtitleParts = buildList {
                add(track.artistName)
                if (track.durationMs > 0L) add(formatDurationMs(track.durationMs))
                track.playCount?.takeIf { it > 0L }?.let { add(formatPlayCountCompact(it)) }
            }
            Text(
                text = subtitleParts.joinToString(" · "),
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        IconButton(onClick = onMoreClick, modifier = Modifier.size(44.dp)) {
            Icon(
                imageVector = Icons.Outlined.MoreVert,
                contentDescription = "Track options",
                tint = colors.textSecondary,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

private fun formatPlayCountCompact(count: Long): String = when {
    count >= 1_000_000_000L -> "${(count / 100_000_000L) / 10.0}B plays"
    count >= 1_000_000L -> "${(count / 100_000L) / 10.0}M plays"
    count >= 1_000L -> "${count / 1_000L}k plays"
    else -> "$count plays"
}

@Composable
private fun SquareArtworkCarousel(
    tracks: List<Track>,
    currentTrackId: String?,
    onTrackClick: (Track) -> Unit
) {
    val colors = MusifyThemeTokens.colors
    LazyRow(
        contentPadding = PaddingValues(horizontal = MusifySpacing.md, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        items(tracks, key = { "sq_${it.id}" }, contentType = { "square_track_card" }) { track ->
            val isCurrent = currentTrackId == track.id
            Column(
                modifier = Modifier
                    .width(154.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { onTrackClick(track) }
            ) {
                MusifyArtwork(
                    imageUrl = track.artwork.bestForFullScreen(),
                    contentDescription = track.displayTitle,
                    size = 154.dp,
                    cornerRadius = 12.dp
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = track.displayTitle,
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp
                    ),
                    color = if (isCurrent) colors.primaryAccent else colors.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = track.artistName,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun TrendingHindiFullView(
    snapshot: ChartSnapshot?,
    fallbackTracks: List<Track>,
    isLoading: Boolean,
    errorMessage: String?,
    currentTrackId: String?,
    isPlaying: Boolean,
    likedIds: Set<String>,
    bottomContentPadding: PaddingValues,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onPlayAll: (List<Track>) -> Unit,
    onShuffle: (List<Track>) -> Unit,
    onTrackClick: (Track, List<Track>) -> Unit,
    onLikeClick: (Track) -> Unit,
    onMoreClick: (Track) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MusifyThemeTokens.colors
    val tracks = snapshot?.tracks?.takeIf { it.isNotEmpty() } ?: fallbackTracks

    LazyColumn(
        modifier = modifier.fillMaxSize().background(colors.background),
        contentPadding = PaddingValues(
            top = bottomContentPadding.calculateTopPadding(),
            bottom = bottomContentPadding.calculateBottomPadding() + MusifySpacing.lg
        )
    ) {
        item(key = "th_bar", contentType = "header") {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = MusifySpacing.xs, vertical = MusifySpacing.xs),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back", tint = colors.textPrimary)
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Trending Hindi Songs",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = colors.textPrimary
                    )
                    val subtitle = snapshot?.sourceLabel ?: "Ranked Hindi chart in India"
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary
                    )
                }
                IconButton(onClick = onRefresh, enabled = !isLoading, modifier = Modifier.size(44.dp)) {
                    if (isLoading) {
                        MusifyWaveLoader(size = 18.dp, color = colors.primaryAccent)
                    } else {
                        Icon(Icons.Outlined.Refresh, contentDescription = "Refresh chart", tint = colors.textPrimary)
                    }
                }
            }
            HorizontalDivider(color = colors.border, thickness = 0.5.dp)
        }

        if (tracks.isNotEmpty()) {
            item(key = "th_actions", contentType = "actions") {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = MusifySpacing.md, vertical = MusifySpacing.sm),
                    horizontalArrangement = Arrangement.spacedBy(MusifySpacing.sm)
                ) {
                    MusifyPrimaryButton(
                        label = "Play all",
                        onClick = { onPlayAll(tracks) },
                        modifier = Modifier.weight(1f),
                        icon = Icons.Outlined.PlayArrow
                    )
                    MusifySecondaryButton(
                        label = "Shuffle",
                        onClick = { onShuffle(tracks) },
                        modifier = Modifier.weight(1f),
                        icon = Icons.Outlined.Shuffle
                    )
                }
            }
        }

        when {
            isLoading && tracks.isEmpty() -> item(key = "th_loading") {
                MusifyLoadingState(message = "Loading Trending Hindi chart...")
            }
            errorMessage != null && tracks.isEmpty() -> item(key = "th_error") {
                MusifyErrorState(message = errorMessage, onRetry = onRefresh)
            }
            tracks.isEmpty() -> item(key = "th_empty") {
                MusifyEmptyState(title = "Chart unavailable", message = "Try refreshing when connected.")
            }
            else -> itemsIndexed(
                items = tracks,
                key = { idx, t -> "th_${idx}_${t.id}" },
                contentType = { _, _ -> "ranked_track_row" }
            ) { idx, track ->
                val rank = track.chartRank ?: (idx + 1)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "$rank",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                        color = if (rank <= 3) colors.primaryAccent else colors.textSecondary,
                        modifier = Modifier.padding(start = MusifySpacing.md).width(24.dp)
                    )
                    MusifyTrackRow(
                        track = track,
                        isCurrentTrack = currentTrackId == track.id,
                        isPlaying = currentTrackId == track.id && isPlaying,
                        isLiked = track.id in likedIds,
                        onClick = { onTrackClick(track, tracks) },
                        onLikeClick = { onLikeClick(track) },
                        onMoreClick = { onMoreClick(track) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
private fun ListeningHistoryView(
    tracks: List<Track>,
    currentTrackId: String?,
    isPlaying: Boolean,
    likedIds: Set<String>,
    bottomContentPadding: PaddingValues,
    onBack: () -> Unit,
    onTrackClick: (Track) -> Unit,
    onLikeClick: (Track) -> Unit,
    onMoreClick: (Track) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MusifyThemeTokens.colors
    LazyColumn(
        modifier = modifier.fillMaxSize().background(colors.background),
        contentPadding = PaddingValues(
            top = bottomContentPadding.calculateTopPadding(),
            bottom = bottomContentPadding.calculateBottomPadding() + MusifySpacing.lg
        )
    ) {
        item(key = "hist_bar", contentType = "header") {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = MusifySpacing.xs, vertical = MusifySpacing.xs),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back", tint = colors.textPrimary)
                }
                Text(
                    text = "Listening history",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = colors.textPrimary
                )
            }
            HorizontalDivider(color = colors.border, thickness = 0.5.dp)
        }
        if (tracks.isEmpty()) {
            item(key = "hist_empty") {
                MusifyEmptyState(
                    title = "No history yet",
                    message = "Songs you play will appear here and shape Top Songs For You."
                )
            }
        } else {
            items(tracks, key = { "hh_${it.id}" }, contentType = { "track_row" }) { track ->
                MusifyTrackRow(
                    track = track,
                    isCurrentTrack = currentTrackId == track.id,
                    isPlaying = currentTrackId == track.id && isPlaying,
                    isLiked = track.id in likedIds,
                    onClick = { onTrackClick(track) },
                    onLikeClick = { onLikeClick(track) },
                    onMoreClick = { onMoreClick(track) }
                )
            }
        }
    }
}

@Composable
private fun PlaylistDetailView(
    playlist: Playlist,
    isLoading: Boolean,
    currentTrackId: String?,
    isPlaying: Boolean,
    likedIds: Set<String>,
    bottomContentPadding: PaddingValues,
    onBack: () -> Unit,
    onPlayAll: () -> Unit,
    onShuffle: () -> Unit,
    onDownloadAll: () -> Unit,
    onTrackClick: (Track) -> Unit,
    onLikeClick: (Track) -> Unit,
    onMoreClick: (Track) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MusifyThemeTokens.colors
    val hasCustom = !playlist.customArtworkUri.isNullOrBlank()
    val effectiveUrls = if (hasCustom) emptyList() else playlist.trackArtworkUrls
    val paletteSourceUrl = playlist.customArtworkUri
        ?: effectiveUrls.firstOrNull()
        ?: playlist.artwork.bestForFullScreen()
    val extractedSwatch = rememberDominantArtworkColor(
        artworkUrl = paletteSourceUrl,
        fallbackColor = colors.primaryAccent
    )
    val animatedSwatch by animateColorAsState(
        targetValue = extractedSwatch,
        animationSpec = tween(durationMillis = 450),
        label = "home_playlist_swatch"
    )
    val washTopColor = animatedSwatch.copy(alpha = if (colors.isDark) 0.38f else 0.24f)
    val coverUrl = when {
        hasCustom -> playlist.customArtworkUri
        effectiveUrls.size >= 4 -> null
        else -> playlist.artwork.bestForFullScreen() ?: effectiveUrls.firstOrNull()
    }
    val fallbackIcon = if (playlist.id == DOWNLOADED_PLAYLIST_ID) Icons.Outlined.DownloadDone else Icons.Outlined.LibraryMusic

    LazyColumn(
        modifier = modifier.fillMaxSize().background(colors.background),
        contentPadding = PaddingValues(
            top = bottomContentPadding.calculateTopPadding(),
            bottom = bottomContentPadding.calculateBottomPadding() + MusifySpacing.lg
        )
    ) {
        item(key = "pl_header_wash", contentType = "playlist_hero") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(washTopColor, washTopColor.copy(alpha = 0.14f), colors.background)
                        )
                    )
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = MusifySpacing.xs, vertical = MusifySpacing.xs),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = "Back",
                            tint = colors.textPrimary
                        )
                    }
                    Text(
                        text = playlist.name,
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Column(
                    modifier = Modifier.fillMaxWidth().padding(MusifySpacing.md),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    MusifyArtwork(
                        imageUrl = coverUrl,
                        contentDescription = playlist.name,
                        size = 172.dp,
                        cornerRadius = 12.dp,
                        collageUrls = effectiveUrls,
                        fallbackIcon = fallbackIcon
                    )
                    Spacer(modifier = Modifier.height(MusifySpacing.sm))
                    Text(
                        text = playlist.name,
                        style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                        color = colors.textPrimary
                    )
                    Text(
                        text = "${playlist.ownerName} · ${playlist.trackCount} songs",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary
                    )
                    Spacer(modifier = Modifier.height(MusifySpacing.md))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(MusifySpacing.sm)
                    ) {
                        MusifyPrimaryButton(
                            label = "Play",
                            onClick = onPlayAll,
                            modifier = Modifier.weight(1f),
                            icon = Icons.Outlined.PlayArrow,
                            containerColor = animatedSwatch,
                            contentColor = contrastOnArtworkColor(animatedSwatch)
                        )
                        MusifySecondaryButton(
                            label = "Shuffle",
                            onClick = onShuffle,
                            modifier = Modifier.weight(1f),
                            icon = Icons.Outlined.Shuffle
                        )
                    }
                    if (playlist.tracks.any { it.isDownloadable }) {
                        Spacer(modifier = Modifier.height(MusifySpacing.xs))
                        MusifySecondaryButton(
                            label = "Download playlist",
                            onClick = onDownloadAll,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }

        if (isLoading) {
            item(key = "pl_loading") { MusifyLoadingState(message = "Loading tracks...") }
        } else if (playlist.tracks.isEmpty()) {
            item(key = "pl_empty") {
                MusifyEmptyState(title = "Playlist is empty", message = "No songs were found for this playlist.")
            }
        } else {
            items(playlist.tracks, key = { "plt_${it.id}" }, contentType = { "track_row" }) { track ->
                MusifyTrackRow(
                    track = track,
                    isCurrentTrack = currentTrackId == track.id,
                    isPlaying = currentTrackId == track.id && isPlaying,
                    isLiked = track.id in likedIds,
                    onClick = { onTrackClick(track) },
                    onLikeClick = { onLikeClick(track) },
                    onMoreClick = { onMoreClick(track) }
                )
            }
        }
    }
}
