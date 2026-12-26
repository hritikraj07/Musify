/*
 * Musify Search screen — layout patterns adapted from EchoMusicApp/Echo-Music
 * (ui/screens/search/SearchScreen.kt, v1.4.13, commit aacfe545e390a8354dfebd49951a813f8c6bb9ae, GPL-3.0).
 * Added Echo-style 24sp bold header, 56dp stadium-pill search bar, and full-width Charts banner
 * while preserving Musify's language picker, SearchRanker, and Top Matches / Related Songs.
 */
package com.musify.feature.search

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.musify.designsystem.components.AddToPlaylistDialog
import com.musify.designsystem.components.MusifyArtwork
import com.musify.designsystem.components.MusifyEmptyState
import com.musify.designsystem.components.MusifyErrorState
import com.musify.designsystem.components.MusifyLoadingState
import com.musify.designsystem.components.MusifyOfflineBanner
import com.musify.designsystem.components.MusifyPlaylistCard
import com.musify.designsystem.components.MusifySecondaryButton
import com.musify.designsystem.components.MusifySectionHeader
import com.musify.designsystem.components.MusifyTrackOptionsSheet
import com.musify.designsystem.components.MusifyTrackRow
import com.musify.designsystem.theme.MusifyRadii
import com.musify.designsystem.theme.MusifySearchSkeleton
import com.musify.designsystem.theme.MusifySpacing
import com.musify.designsystem.theme.MusifyThemeTokens
import com.musify.domain.model.Album
import com.musify.domain.model.Artist
import com.musify.domain.model.DownloadStatus
import com.musify.domain.model.Playlist
import com.musify.domain.model.SearchCategory
import com.musify.domain.model.Track

private data class MoodTile(
    val title: String,
    val query: String,
    val containerColorDark: Color,
    val containerColorLight: Color,
    val subtitle: String? = null
)

private val DEFAULT_MOOD_TILES = listOf(
    MoodTile("Chill", "chill hindi lo-fi songs", Color(0xFF3E4B8A), Color(0xFFDCE3FA), "Relaxed"),
    MoodTile("Commute", "bollywood road trip songs", Color(0xFF7D6217), Color(0xFFF6EBCB), "On the move"),
    MoodTile("Energize", "high energy bollywood dance", Color(0xFF735D3E), Color(0xFFF2E6D5), "Upbeat"),
    MoodTile("Feel-good", "feel good hindi songs", Color(0xFF3B6E52), Color(0xFFD7EFE2), "Bright"),
    MoodTile("Focus", "instrumental study focus music", Color(0xFF1A6D67), Color(0xFFCDEBE9), "Deep work"),
    MoodTile("Gaming", "electronic gaming music", Color(0xFF383E49), Color(0xFFE3E6EC), "Adrenaline"),
    MoodTile("Party", "punjabi party hits", Color(0xFF6B3A7D), Color(0xFFEFDFF5), "Club"),
    MoodTile("Romance", "romantic hindi songs arijit singh", Color(0xFF832828), Color(0xFFF8D8D8), "Love"),
    MoodTile("Bollywood", "trending bollywood songs", Color(0xFF7D4527), Color(0xFFF7E2D5), "Hindi"),
    MoodTile("Punjabi", "trending punjabi hits", Color(0xFF285573), Color(0xFFD5E8F5), "Regional")
)

@Composable
fun SearchScreen(
    viewModel: SearchViewModel,
    bottomContentPadding: PaddingValues,
    modifier: Modifier = Modifier,
    focusTrigger: Int = 0
) {
    val state by viewModel.uiState.collectAsState()
    val colors = MusifyThemeTokens.colors
    val uriHandler = LocalUriHandler.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val searchFocusRequester = remember { FocusRequester() }
    val listState = rememberLazyListState()
    var showLanguageMenu by remember { mutableStateOf(false) }

    LaunchedEffect(focusTrigger) {
        if (focusTrigger > 0) {
            listState.scrollToItem(0)
            runCatching { searchFocusRequester.requestFocus() }
            keyboardController?.show()
        }
    }

    val relatedBase = state.relatedBaseTrack
    val selectedArtist = state.selectedArtist
    val selectedPlaylist = state.selectedPlaylist

    when {
        relatedBase != null -> {
            RelatedTracksView(
                baseTrack = relatedBase,
                tracks = state.relatedTracks,
                isLoading = state.isLoadingRelated,
                error = state.relatedError,
                currentTrackId = state.currentTrackId,
                isPlaying = state.isPlaying,
                likedIds = state.likedTrackIds,
                bottomContentPadding = bottomContentPadding,
                onBack = viewModel::closeRelatedTracks,
                onRetry = { viewModel.openRelatedTracks(relatedBase) },
                onTrackClick = { t -> viewModel.playTrack(t, state.relatedTracks) },
                onLikeClick = viewModel::toggleLike,
                onMoreClick = viewModel::openTrackOptions,
                modifier = modifier
            )
        }
        selectedArtist != null -> {
            ArtistDetailView(
                artist = selectedArtist,
                tracks = state.artistTracks,
                isLoading = state.isLoadingArtist,
                currentTrackId = state.currentTrackId,
                isPlaying = state.isPlaying,
                likedIds = state.likedTrackIds,
                bottomContentPadding = bottomContentPadding,
                onBack = viewModel::closeArtist,
                onTrackClick = { t -> viewModel.playTrack(t, state.artistTracks) },
                onLikeClick = viewModel::toggleLike,
                onMoreClick = viewModel::openTrackOptions,
                modifier = modifier
            )
        }
        selectedPlaylist != null -> {
            SearchPlaylistDetailView(
                playlist = selectedPlaylist,
                isLoading = state.isLoadingPlaylist,
                currentTrackId = state.currentTrackId,
                isPlaying = state.isPlaying,
                likedIds = state.likedTrackIds,
                bottomContentPadding = bottomContentPadding,
                onBack = viewModel::closePlaylist,
                onTrackClick = { t -> viewModel.playTrack(t, selectedPlaylist.tracks) },
                onLikeClick = viewModel::toggleLike,
                onMoreClick = viewModel::openTrackOptions,
                modifier = modifier
            )
        }
        else -> {
            LazyColumn(
                state = listState,
                modifier = modifier
                    .fillMaxSize()
                    .background(colors.background),
                contentPadding = PaddingValues(
                    top = bottomContentPadding.calculateTopPadding(),
                    bottom = bottomContentPadding.calculateBottomPadding() + MusifySpacing.lg
                )
            ) {
                item(key = "search_header", contentType = "header") {
                    Text(
                        text = "Search",
                        style = MaterialTheme.typography.headlineMedium.copy(
                            fontWeight = FontWeight.Bold,
                            fontSize = 24.sp
                        ),
                        color = colors.textPrimary,
                        modifier = Modifier.padding(
                            start = 20.dp,
                            end = 20.dp,
                            top = 12.dp,
                            bottom = 10.dp
                        )
                    )
                }

                // Echo-style 56dp stadium-pill search bar with globe language picker
                item(key = "search_bar", contentType = "search_bar") {
                    Box(modifier = Modifier.padding(horizontal = MusifySpacing.md)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(56.dp)
                                .clip(CircleShape)
                                .background(colors.surfaceElevated)
                                .border(0.8.dp, colors.border, CircleShape)
                                .padding(start = 16.dp, end = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Search,
                                contentDescription = null,
                                tint = colors.textPrimary,
                                modifier = Modifier.size(22.dp)
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                                if (state.query.isEmpty()) {
                                    Text(
                                        text = if (state.selectedCategory == SearchCategory.ALL) {
                                            "Artists, Songs, Lyrics & ..."
                                        } else {
                                            "Search in ${state.selectedCategory.label}..."
                                        },
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = colors.textSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                BasicTextField(
                                    value = state.query,
                                    onValueChange = viewModel::onQueryChanged,
                                    singleLine = true,
                                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.textPrimary),
                                    cursorBrush = SolidColor(colors.primaryAccent),
                                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                    keyboardActions = KeyboardActions(onSearch = { viewModel.submitSearch() }),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .focusRequester(searchFocusRequester)
                                        .semantics { contentDescription = "Search artists, songs, lyrics" }
                                )
                            }
                            if (state.query.isNotEmpty()) {
                                IconButton(
                                    onClick = viewModel::clearQuery,
                                    modifier = Modifier.size(40.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Close,
                                        contentDescription = "Clear search",
                                        tint = colors.textSecondary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                            Box {
                                IconButton(
                                    onClick = { showLanguageMenu = true },
                                    modifier = Modifier.size(42.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Language,
                                        contentDescription = "Filter by language or genre",
                                        tint = if (state.selectedCategory != SearchCategory.ALL) {
                                            colors.primaryAccent
                                        } else {
                                            colors.textPrimary
                                        },
                                        modifier = Modifier.size(21.dp)
                                    )
                                }
                                DropdownMenu(
                                    expanded = showLanguageMenu,
                                    onDismissRequest = { showLanguageMenu = false },
                                    containerColor = colors.surfaceElevated
                                ) {
                                    SearchCategory.entries.forEach { cat ->
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    text = cat.label,
                                                    color = if (state.selectedCategory == cat) {
                                                        colors.primaryAccent
                                                    } else {
                                                        colors.textPrimary
                                                    },
                                                    fontWeight = if (state.selectedCategory == cat) {
                                                        FontWeight.SemiBold
                                                    } else {
                                                        FontWeight.Normal
                                                    }
                                                )
                                            },
                                            onClick = {
                                                showLanguageMenu = false
                                                viewModel.selectCategory(cat)
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                if (!state.isOnline) {
                    item(key = "search_offline", contentType = "banner") {
                        MusifyOfflineBanner(
                            modifier = Modifier.padding(horizontal = MusifySpacing.md, vertical = MusifySpacing.xs)
                        )
                    }
                }

                if (state.selectedCategory != SearchCategory.ALL && state.results != null) {
                    item(key = "active_cat_badge", contentType = "badge") {
                        Row(
                            modifier = Modifier.padding(horizontal = MusifySpacing.md, vertical = MusifySpacing.xs),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = colors.surfaceElevated,
                                border = BorderStroke(1.dp, colors.primaryAccent),
                                onClick = { viewModel.selectCategory(SearchCategory.ALL) }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text(
                                        text = state.selectedCategory.label,
                                        style = MaterialTheme.typography.labelLarge,
                                        color = colors.primaryAccent
                                    )
                                    Icon(
                                        imageVector = Icons.Outlined.Close,
                                        contentDescription = "Clear filter",
                                        tint = colors.primaryAccent,
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                if (state.suggestions.isNotEmpty() && state.results == null) {
                    item(key = "suggestions_header", contentType = "section_header") {
                        MusifySectionHeader(title = "Suggestions")
                    }
                    items(state.suggestions, key = { "sugg_$it" }, contentType = { "suggestion" }) { suggestion ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clickable { viewModel.submitSearch(suggestion) }
                                .padding(horizontal = MusifySpacing.md, vertical = MusifySpacing.xs),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Search,
                                contentDescription = null,
                                tint = colors.textMuted,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(MusifySpacing.sm))
                            Text(
                                text = suggestion,
                                style = MaterialTheme.typography.bodyLarge,
                                color = colors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                val results = state.results
                if (state.query.isBlank() && state.selectedCategory == SearchCategory.ALL && results == null) {
                    // Reference discovery home: Recent searches (if any) + 2-column Moods & moments grid
                    if (state.recentHistory.isNotEmpty()) {
                        item(key = "recent_search_header", contentType = "section_header") {
                            Spacer(modifier = Modifier.height(MusifySpacing.xs))
                            MusifySectionHeader(
                                title = "Recent searches",
                                actionLabel = "Clear",
                                onActionClick = viewModel::clearSearchHistory
                            )
                        }
                        item(key = "recent_chips", contentType = "chip_row") {
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = MusifySpacing.md, vertical = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(state.recentHistory.take(8), key = { "rh_$it" }, contentType = { "history_chip" }) { item ->
                                    Surface(
                                        shape = CircleShape,
                                        color = colors.surface,
                                        border = BorderStroke(0.6.dp, colors.border),
                                        modifier = Modifier.clickable { viewModel.submitSearch(item) }
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(start = 12.dp, end = 6.dp, top = 7.dp, bottom = 7.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Icon(
                                                imageVector = Icons.Outlined.History,
                                                contentDescription = null,
                                                tint = colors.textMuted,
                                                modifier = Modifier.size(15.dp)
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text(
                                                text = item,
                                                style = MaterialTheme.typography.labelLarge,
                                                color = colors.textPrimary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Icon(
                                                imageVector = Icons.Outlined.Close,
                                                contentDescription = "Remove $item",
                                                tint = colors.textMuted,
                                                modifier = Modifier
                                                    .size(18.dp)
                                                    .clip(CircleShape)
                                                    .clickable { viewModel.removeHistoryQuery(item) }
                                                    .padding(2.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Echo-style full-width Charts banner above the 2-column Moods & genres grid
                    item(key = "echo_charts_banner", contentType = "charts_banner") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = MusifySpacing.md, vertical = 10.dp)
                                .height(104.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .background(
                                    androidx.compose.ui.graphics.Brush.horizontalGradient(
                                        colors = listOf(Color(0xFFE11D48), Color(0xFF7C3AED))
                                    )
                                )
                                .clickable { viewModel.submitSearch("trending hindi songs") }
                                .padding(horizontal = 20.dp, vertical = 16.dp),
                            contentAlignment = Alignment.BottomStart
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = "Charts",
                                    style = MaterialTheme.typography.headlineSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White
                                )
                                Text(
                                    text = "Trending Hindi, Punjabi & global hits",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color.White.copy(alpha = 0.88f)
                                )
                            }
                        }
                    }

                    item(key = "moods_header", contentType = "moods_header") {
                        Text(
                            text = "Moods and moments",
                            style = MaterialTheme.typography.titleLarge.copy(
                                fontWeight = FontWeight.Bold
                            ),
                            color = colors.textPrimary,
                            modifier = Modifier.padding(
                                start = MusifySpacing.md,
                                end = MusifySpacing.md,
                                top = MusifySpacing.sm,
                                bottom = MusifySpacing.xs
                            )
                        )
                    }

                    val moodPairs = DEFAULT_MOOD_TILES.chunked(2)
                    items(moodPairs, key = { pair -> "mood_${pair.first().title}" }, contentType = { "mood_row" }) { pair ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = MusifySpacing.md, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            pair.forEach { tile ->
                                MoodCard(
                                    tile = tile,
                                    onClick = { viewModel.submitSearch(tile.query) },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            if (pair.size == 1) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                } else if (state.isLoading) {
                    item(key = "search_loading", contentType = "loading") {
                        MusifySearchSkeleton()
                    }
                } else if (state.errorMessage != null && results == null) {
                    item(key = "search_error", contentType = "error") {
                        MusifyErrorState(
                            message = state.errorMessage ?: "Search failed.",
                            onRetry = { viewModel.submitSearch() }
                        )
                    }
                } else if (results != null) {
                    val topMatches = results.topMatches.ifEmpty {
                        if (results.relatedTracks.isEmpty()) results.tracks.take(5) else emptyList()
                    }
                    val relatedSongs = results.relatedTracks.ifEmpty {
                        if (results.topMatches.isEmpty()) results.tracks.drop(5) else emptyList()
                    }
                    val isEmptyResults = topMatches.isEmpty() &&
                        relatedSongs.isEmpty() &&
                        results.artists.isEmpty() &&
                        results.albums.isEmpty() &&
                        results.playlists.isEmpty()

                    if (isEmptyResults) {
                        item(key = "no_results", contentType = "empty") {
                            MusifyEmptyState(
                                title = "No matching results",
                                message = "Try a different spelling or switch language filter using the globe button."
                            )
                        }
                    } else {
                        item(key = "result_filters", contentType = "filter_row") {
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = MusifySpacing.md, vertical = MusifySpacing.sm),
                                horizontalArrangement = Arrangement.spacedBy(MusifySpacing.xs)
                            ) {
                                items(SearchResultFilter.entries, key = { it.name }, contentType = { "filter_chip" }) { filter ->
                                    val active = state.selectedFilter == filter
                                    Surface(
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .clickable { viewModel.selectFilter(filter) },
                                        shape = CircleShape,
                                        color = if (active) colors.textPrimary else colors.surface,
                                        border = if (active) null else BorderStroke(0.8.dp, colors.border)
                                    ) {
                                        Text(
                                            text = filter.label,
                                            style = MaterialTheme.typography.labelLarge.copy(
                                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium
                                            ),
                                            color = if (active) colors.background else colors.textSecondary,
                                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                                        )
                                    }
                                }
                            }
                        }

                        // Section 1: Top Matches (best 4–5 unique exact/relevant recordings)
                        if ((state.selectedFilter == SearchResultFilter.ALL || state.selectedFilter == SearchResultFilter.TRACKS) && topMatches.isNotEmpty()) {
                            item(key = "top_matches_header", contentType = "section_header") {
                                MusifySectionHeader(
                                    title = "Top Matches",
                                    subtitle = "${topMatches.size} best unique match${if (topMatches.size == 1) "" else "es"}"
                                )
                            }
                            items(topMatches, key = { "top_${it.id}" }, contentType = { "track_row" }) { track ->
                                val dl = state.downloads[track.id]
                                MusifyTrackRow(
                                    track = track,
                                    isCurrentTrack = state.currentTrackId == track.id,
                                    isPlaying = state.currentTrackId == track.id && state.isPlaying,
                                    isLiked = track.id in state.likedTrackIds,
                                    downloadStatus = dl?.status ?: DownloadStatus.NOT_DOWNLOADED,
                                    downloadProgress = dl?.progressPercent ?: 0,
                                    isDownloadIndeterminate = dl?.isIndeterminate == true,
                                    onDownloadClick = { viewModel.downloadTrack(track) },
                                    onPauseDownloadClick = { viewModel.pauseDownload(track.id) },
                                    onResumeDownloadClick = { viewModel.resumeDownload(track.id) },
                                    onRetryDownloadClick = { viewModel.retryDownload(track.id) },
                                    onCancelDownloadClick = { viewModel.cancelDownload(track.id) },
                                    onClick = { viewModel.playTrack(track, topMatches + relatedSongs) },
                                    onLikeClick = { viewModel.toggleLike(track) },
                                    onMoreClick = { viewModel.openTrackOptions(track) }
                                )
                            }
                        }

                        // Section 2: Related Songs (never duplicating Top Matches)
                        if ((state.selectedFilter == SearchResultFilter.ALL || state.selectedFilter == SearchResultFilter.TRACKS) && relatedSongs.isNotEmpty()) {
                            item(key = "related_songs_header", contentType = "section_header") {
                                Spacer(modifier = Modifier.height(MusifySpacing.xs))
                                MusifySectionHeader(
                                    title = "Related Songs",
                                    subtitle = "Discover similar tracks & artists"
                                )
                            }
                            items(relatedSongs, key = { "rel_${it.id}" }, contentType = { "track_row" }) { track ->
                                val dl = state.downloads[track.id]
                                MusifyTrackRow(
                                    track = track,
                                    isCurrentTrack = state.currentTrackId == track.id,
                                    isPlaying = state.currentTrackId == track.id && state.isPlaying,
                                    isLiked = track.id in state.likedTrackIds,
                                    downloadStatus = dl?.status ?: DownloadStatus.NOT_DOWNLOADED,
                                    downloadProgress = dl?.progressPercent ?: 0,
                                    isDownloadIndeterminate = dl?.isIndeterminate == true,
                                    onDownloadClick = { viewModel.downloadTrack(track) },
                                    onPauseDownloadClick = { viewModel.pauseDownload(track.id) },
                                    onResumeDownloadClick = { viewModel.resumeDownload(track.id) },
                                    onRetryDownloadClick = { viewModel.retryDownload(track.id) },
                                    onCancelDownloadClick = { viewModel.cancelDownload(track.id) },
                                    onClick = { viewModel.playTrack(track, topMatches + relatedSongs) },
                                    onLikeClick = { viewModel.toggleLike(track) },
                                    onMoreClick = { viewModel.openTrackOptions(track) }
                                )
                            }
                            if (results.hasMoreTracks) {
                                item(key = "load_more", contentType = "load_more") {
                                    if (state.isLoadingMore) {
                                        MusifyLoadingState(
                                            message = "Loading more tracks...",
                                            showSkeleton = false
                                        )
                                    } else {
                                        BoxButtonLoadMore(onClick = viewModel::loadMoreTracks)
                                    }
                                }
                            }
                        }

                        if ((state.selectedFilter == SearchResultFilter.ALL || state.selectedFilter == SearchResultFilter.ARTISTS) && results.artists.isNotEmpty()) {
                            item(key = "artists_header", contentType = "section_header") { MusifySectionHeader(title = "Artists") }
                            item(key = "artists_row", contentType = "carousel") {
                                LazyRow(
                                    contentPadding = PaddingValues(horizontal = MusifySpacing.md),
                                    horizontalArrangement = Arrangement.spacedBy(MusifySpacing.sm)
                                ) {
                                    items(results.artists, key = { it.id }, contentType = { "artist_card" }) { artist ->
                                        ArtistCard(artist = artist, onClick = { viewModel.openArtist(artist) })
                                    }
                                }
                            }
                        }

                        if ((state.selectedFilter == SearchResultFilter.ALL || state.selectedFilter == SearchResultFilter.ALBUMS) && results.albums.isNotEmpty()) {
                            item(key = "albums_header", contentType = "section_header") { MusifySectionHeader(title = "Albums") }
                            item(key = "albums_row", contentType = "carousel") {
                                LazyRow(
                                    contentPadding = PaddingValues(horizontal = MusifySpacing.md),
                                    horizontalArrangement = Arrangement.spacedBy(MusifySpacing.sm)
                                ) {
                                    items(results.albums, key = { it.id }, contentType = { "album_card" }) { album ->
                                        AlbumCard(album = album, onClick = { viewModel.submitSearch("${album.title} ${album.artistName}") })
                                    }
                                }
                            }
                        }

                        if ((state.selectedFilter == SearchResultFilter.ALL || state.selectedFilter == SearchResultFilter.PLAYLISTS) && results.playlists.isNotEmpty()) {
                            item(key = "playlists_header", contentType = "section_header") { MusifySectionHeader(title = "Playlists") }
                            item(key = "playlists_row", contentType = "carousel") {
                                LazyRow(
                                    contentPadding = PaddingValues(horizontal = MusifySpacing.md),
                                    horizontalArrangement = Arrangement.spacedBy(MusifySpacing.sm)
                                ) {
                                    items(results.playlists, key = { it.id }, contentType = { "playlist_card" }) { pl ->
                                        MusifyPlaylistCard(playlist = pl, onClick = { viewModel.openPlaylist(pl) })
                                    }
                                }
                            }
                        }
                    }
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
            onRelatedTracksClick = viewModel::openRelatedTracks,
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
private fun MoodCard(
    tile: MoodTile,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MusifyThemeTokens.colors
    val bg = if (colors.isDark) tile.containerColorDark else tile.containerColorLight
    val fg = if (colors.isDark) Color(0xFFF6F7FA) else Color(0xFF171A1F)
    val sub = if (colors.isDark) Color(0xFFD6DAE4) else Color(0xFF424852)

    Box(
        modifier = modifier
            .height(98.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp)
    ) {
        if (!tile.subtitle.isNullOrBlank()) {
            Text(
                text = tile.subtitle.uppercase(),
                style = MaterialTheme.typography.labelSmall.copy(
                    letterSpacing = 0.6.sp,
                    fontWeight = FontWeight.Medium
                ),
                color = sub.copy(alpha = 0.78f),
                maxLines = 1,
                modifier = Modifier.align(Alignment.TopStart)
            )
        }
        Text(
            text = tile.title,
            style = MaterialTheme.typography.titleMedium.copy(
                fontWeight = FontWeight.Bold,
                fontSize = 18.sp
            ),
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.align(Alignment.BottomStart)
        )
    }
}

@Composable
private fun BoxButtonLoadMore(onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(MusifySpacing.md),
        horizontalArrangement = Arrangement.Center
    ) {
        MusifySecondaryButton(label = "Load more songs", onClick = onClick)
    }
}

@Composable
private fun ArtistCard(artist: Artist, onClick: () -> Unit) {
    val colors = MusifyThemeTokens.colors
    Column(
        modifier = Modifier
            .width(120.dp)
            .clip(RoundedCornerShape(MusifyRadii.control))
            .clickable(onClick = onClick)
            .padding(MusifySpacing.xxs),
        horizontalAlignment = Alignment.Start
    ) {
        MusifyArtwork(
            imageUrl = artist.artwork.bestForThumbnail(),
            contentDescription = artist.name,
            size = 112.dp,
            cornerRadius = 56.dp
        )
        Spacer(modifier = Modifier.height(MusifySpacing.xs))
        Text(
            text = artist.name,
            style = MaterialTheme.typography.titleSmall,
            color = colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun AlbumCard(album: Album, onClick: () -> Unit) {
    val colors = MusifyThemeTokens.colors
    Column(
        modifier = Modifier
            .width(142.dp)
            .clip(RoundedCornerShape(MusifyRadii.control))
            .clickable(onClick = onClick)
            .padding(MusifySpacing.xxs)
    ) {
        MusifyArtwork(
            imageUrl = album.artwork.bestForFullScreen(),
            contentDescription = album.title,
            size = 134.dp,
            cornerRadius = MusifyRadii.control,
            isAlbumPlaceholder = true
        )
        Spacer(modifier = Modifier.height(MusifySpacing.xs))
        Text(
            text = album.title,
            style = MaterialTheme.typography.titleSmall,
            color = colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = listOfNotNull(album.artistName, album.releaseDate).joinToString(" · "),
            style = MaterialTheme.typography.bodySmall,
            color = colors.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun RelatedTracksView(
    baseTrack: Track,
    tracks: List<Track>,
    isLoading: Boolean,
    error: String?,
    currentTrackId: String?,
    isPlaying: Boolean,
    likedIds: Set<String>,
    bottomContentPadding: PaddingValues,
    onBack: () -> Unit,
    onRetry: () -> Unit,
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
        item(key = "rel_bar", contentType = "header") {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = MusifySpacing.xs, vertical = MusifySpacing.xs),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back", tint = colors.textPrimary)
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text("Related songs", style = MaterialTheme.typography.titleMedium, color = colors.textPrimary)
                    Text(
                        "Based on ${baseTrack.displayTitle} · ${baseTrack.artistName}",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            HorizontalDivider(color = colors.border, thickness = 0.5.dp)
        }
        when {
            isLoading -> item(key = "rel_loading") { MusifyLoadingState(message = "Finding related tracks...") }
            error != null -> item(key = "rel_error") { MusifyErrorState(message = error, onRetry = onRetry) }
            tracks.isEmpty() -> item(key = "rel_empty") {
                MusifyEmptyState(title = "No related tracks found", message = "Try exploring another artist or song.")
            }
            else -> items(tracks, key = { "relv_${it.id}" }, contentType = { "track_row" }) { track ->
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
private fun ArtistDetailView(
    artist: Artist,
    tracks: List<Track>,
    isLoading: Boolean,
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
        item(key = "art_bar", contentType = "header") {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = MusifySpacing.xs, vertical = MusifySpacing.xs),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back", tint = colors.textPrimary)
                }
                Text(artist.name, style = MaterialTheme.typography.titleMedium, color = colors.textPrimary)
            }
            HorizontalDivider(color = colors.border, thickness = 0.5.dp)
        }
        if (isLoading) {
            item(key = "art_loading") { MusifyLoadingState(message = "Loading artist tracks...") }
        } else if (tracks.isEmpty()) {
            item(key = "art_empty") { MusifyEmptyState(title = "No tracks found", message = "No songs available for ${artist.name}.") }
        } else {
            items(tracks, key = { "artt_${it.id}" }, contentType = { "track_row" }) { track ->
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
private fun SearchPlaylistDetailView(
    playlist: Playlist,
    isLoading: Boolean,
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
        item(key = "pl_bar", contentType = "header") {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = MusifySpacing.xs, vertical = MusifySpacing.xs),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back", tint = colors.textPrimary)
                }
                Text(playlist.name, style = MaterialTheme.typography.titleMedium, color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            HorizontalDivider(color = colors.border, thickness = 0.5.dp)
        }
        if (isLoading) {
            item(key = "pl_loading") { MusifyLoadingState(message = "Loading playlist tracks...") }
        } else if (playlist.tracks.isEmpty()) {
            item(key = "pl_empty") { MusifyEmptyState(title = "Playlist empty", message = "No songs were returned for this playlist.") }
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
