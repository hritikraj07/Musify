package com.musify.feature.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.musify.designsystem.components.MusifyArtwork
import com.musify.designsystem.components.MusifyEmptyState
import com.musify.designsystem.components.MusifyPrimaryButton
import com.musify.designsystem.theme.MusifyRadii
import com.musify.designsystem.theme.MusifySpacing
import com.musify.designsystem.theme.MusifyThemeTokens
import com.musify.domain.analytics.AnalyticsDateRange
import com.musify.domain.analytics.ListeningSummary
import com.musify.domain.analytics.PeriodBucket
import com.musify.domain.analytics.RankedStatItem

@Composable
fun StatsAndWrappedScreen(
    viewModel: StatsAndWrappedViewModel,
    onBack: () -> Unit,
    onShareSummaryCard: (ListeningSummary) -> Unit,
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsState()
    val colors = MusifyThemeTokens.colors
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var showDeleteDialog by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        viewModel.refresh()
    }

    Surface(modifier = modifier.fillMaxSize(), color = colors.background) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = MusifySpacing.xs, vertical = MusifySpacing.xs),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back", tint = colors.textPrimary)
                }
                Text(
                    text = "Listening & Wrapped",
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.textPrimary,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = viewModel::refresh, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Outlined.Refresh, contentDescription = "Refresh statistics", tint = colors.textPrimary)
                }
                if (state.totalRecordedEvents > 0) {
                    IconButton(onClick = { showDeleteDialog = true }, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Outlined.DeleteOutline, contentDescription = "Delete history", tint = colors.error)
                    }
                }
            }

            PrimaryTabRow(
                selectedTabIndex = selectedTab,
                containerColor = colors.background,
                contentColor = colors.primaryAccent
            ) {
                Tab(selected = selectedTab == 0, onClick = { selectedTab = 0 }, text = { Text("Statistics") })
                Tab(selected = selectedTab == 1, onClick = { selectedTab = 1 }, text = { Text("Wrapped") })
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = MusifySpacing.md, vertical = MusifySpacing.xs),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                AnalyticsDateRange.entries.forEach { range ->
                    FilterChip(
                        selected = state.selectedRange == range,
                        onClick = { viewModel.selectRange(range) },
                        label = { Text(range.label, maxLines = 1) }
                    )
                }
            }

            state.statusMessage?.let { msg ->
                Text(
                    text = msg,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.primaryAccent,
                    modifier = Modifier.padding(horizontal = MusifySpacing.md, vertical = 4.dp)
                )
            }

            when {
                state.isLoading -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = colors.primaryAccent)
                    }
                }
                !state.summary.hasEnoughData -> {
                    Box(modifier = Modifier.fillMaxSize().padding(MusifySpacing.lg), contentAlignment = Alignment.Center) {
                        MusifyEmptyState(
                            title = "Not enough listening history yet",
                            message = "Play a few songs in Musify during \"${state.summary.rangeLabel}\" and your real stats and Wrapped story will appear here. No fake data is ever shown."
                        )
                    }
                }
                selectedTab == 0 -> StatisticsDashboard(
                    summary = state.summary,
                    onShareCard = { onShareSummaryCard(state.summary) }
                )
                else -> WrappedStoryPager(
                    summary = state.summary,
                    onShareCard = { onShareSummaryCard(state.summary) }
                )
            }
        }
    }

    if (showDeleteDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            containerColor = colors.surfaceElevated,
            title = { Text("Delete listening history?", color = colors.textPrimary) },
            text = {
                Text(
                    "This removes all recorded listening events used for Statistics and Wrapped from this device. Your playlists and liked songs are kept.",
                    color = colors.textSecondary
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteDialog = false
                        viewModel.deleteAllListeningHistory()
                    }
                ) {
                    Text("Delete", color = colors.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun StatisticsDashboard(
    summary: ListeningSummary,
    onShareCard: () -> Unit
) {
    val colors = MusifyThemeTokens.colors
    LazyColumn(
        contentPadding = PaddingValues(MusifySpacing.md),
        verticalArrangement = Arrangement.spacedBy(MusifySpacing.md)
    ) {
        item {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(MusifyRadii.container),
                color = colors.surface,
                border = BorderStroke(1.dp, colors.border)
            ) {
                Column(modifier = Modifier.padding(MusifySpacing.md), verticalArrangement = Arrangement.spacedBy(MusifySpacing.sm)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        StatMetricTile("Minutes", "${summary.totalListenMs / 60_000L}", Modifier.weight(1f))
                        StatMetricTile("Plays", "${summary.totalPlays}", Modifier.weight(1f))
                        StatMetricTile("Streak", "${summary.longestStreakDays}d", Modifier.weight(1f))
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        StatMetricTile("Tracks", "${summary.uniqueTracks}", Modifier.weight(1f))
                        StatMetricTile("Artists", "${summary.uniqueArtists}", Modifier.weight(1f))
                        StatMetricTile("Active days", "${summary.activeDays}", Modifier.weight(1f))
                    }
                    summary.peakTimeOfDayLabel?.let { peak ->
                        Text(
                            text = "Peak listening window: $peak · Replays: ${summary.replayCount} · Discoveries: ${summary.distinctNewDiscoveries}",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary
                        )
                    }
                    MusifyPrimaryButton(
                        label = "Share summary card",
                        icon = Icons.Outlined.Share,
                        onClick = onShareCard,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }

        if (summary.dailyActivity.isNotEmpty()) {
            item {
                ActivityBarCard(
                    title = "Daily activity (${summary.rangeLabel})",
                    buckets = summary.dailyActivity.takeLast(14)
                )
            }
        }
        if (summary.weeklyActivity.size >= 2) {
            item {
                ActivityBarCard(
                    title = "Weekly activity",
                    buckets = summary.weeklyActivity.takeLast(10)
                )
            }
        }
        if (summary.monthlyActivity.size >= 2) {
            item {
                ActivityBarCard(
                    title = "Monthly activity",
                    buckets = summary.monthlyActivity.takeLast(12)
                )
            }
        }

        if (summary.topTracks.isNotEmpty()) {
            item { RankedListCard("Top tracks", summary.topTracks.take(10)) }
        }
        if (summary.topArtists.isNotEmpty()) {
            item { RankedListCard("Top artists", summary.topArtists.take(10)) }
        }
        if (summary.topAlbums.isNotEmpty()) {
            item { RankedListCard("Top albums", summary.topAlbums.take(6)) }
        }
        if (summary.topGenres.isNotEmpty()) {
            item { RankedListCard("Top genres & languages", summary.topGenres.take(6)) }
        }
    }
}

@Composable
private fun StatMetricTile(label: String, value: String, modifier: Modifier = Modifier) {
    val colors = MusifyThemeTokens.colors
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text = value, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, color = colors.textPrimary)
        Text(text = label, style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
    }
}

@Composable
private fun ActivityBarCard(title: String, buckets: List<PeriodBucket>) {
    val colors = MusifyThemeTokens.colors
    val maxVal = buckets.maxOfOrNull { it.totalListenMs }?.coerceAtLeast(1L) ?: 1L
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(MusifyRadii.container),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.border)
    ) {
        Column(modifier = Modifier.padding(MusifySpacing.md), verticalArrangement = Arrangement.spacedBy(MusifySpacing.sm)) {
            Text(text = title, style = MaterialTheme.typography.titleSmall, color = colors.primaryAccent)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(104.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.Bottom
            ) {
                buckets.forEach { bucket ->
                    val ratio = (bucket.totalListenMs.toFloat() / maxVal.toFloat()).coerceIn(0.06f, 1f)
                    Column(
                        modifier = Modifier.weight(1f),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Bottom
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height((72f * ratio).dp)
                                .clip(RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp))
                                .background(colors.primaryAccent)
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = bucket.label,
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.textMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Clip
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RankedListCard(title: String, items: List<RankedStatItem>) {
    val colors = MusifyThemeTokens.colors
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(MusifyRadii.container),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.border)
    ) {
        Column(modifier = Modifier.padding(MusifySpacing.md), verticalArrangement = Arrangement.spacedBy(MusifySpacing.sm)) {
            Text(text = title, style = MaterialTheme.typography.titleSmall, color = colors.primaryAccent)
            items.forEachIndexed { idx, item ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "${idx + 1}",
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.textMuted,
                        modifier = Modifier.width(24.dp)
                    )
                    if (item.artworkUrl != null) {
                        MusifyArtwork(
                            imageUrl = item.artworkUrl,
                            contentDescription = item.title,
                            size = 40.dp,
                            cornerRadius = 6.dp,
                            fallbackIcon = Icons.Outlined.LibraryMusic
                        )
                        Spacer(modifier = Modifier.width(MusifySpacing.xs))
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = item.title,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        item.subtitle?.takeIf { it.isNotBlank() }?.let { sub ->
                            Text(
                                text = sub,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    val mins = (item.totalListenMs / 60_000L).coerceAtLeast(0L)
                    Text(
                        text = "${item.playCount}x · ${mins}m",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textMuted
                    )
                }
            }
        }
    }
}

@Composable
private fun WrappedStoryPager(
    summary: ListeningSummary,
    onShareCard: () -> Unit
) {
    val colors = MusifyThemeTokens.colors
    val slideCount = 5
    val pagerState = rememberPagerState(pageCount = { slideCount })

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(MusifySpacing.md),
        verticalArrangement = Arrangement.spacedBy(MusifySpacing.sm)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            repeat(slideCount) { i ->
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(
                            if (i <= pagerState.currentPage) colors.primaryAccent else colors.border
                        )
                )
            }
        }

        HorizontalPager(
            state = pagerState,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) { page ->
            val gradient = Brush.verticalGradient(
                listOf(colors.surfaceElevated, colors.surface, colors.background)
            )
            Surface(
                modifier = Modifier.fillMaxSize(),
                shape = RoundedCornerShape(MusifyRadii.sheet),
                color = colors.surface,
                border = BorderStroke(1.dp, colors.border)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(gradient)
                        .padding(MusifySpacing.lg),
                    contentAlignment = Alignment.Center
                ) {
                    when (page) {
                        0 -> StoryTextSlide(
                            eyebrow = "MUSIFY WRAPPED · ${summary.rangeLabel.uppercase()}",
                            headline = "${summary.totalListenMs / 60_000L} minutes",
                            detail = "Across ${summary.totalPlays} real plays, ${summary.uniqueTracks} tracks, and ${summary.uniqueArtists} artists."
                        )
                        1 -> {
                            val topTrack = summary.topTracks.firstOrNull()
                            StoryArtworkSlide(
                                eyebrow = "YOUR #1 TRACK",
                                headline = topTrack?.title ?: "Keep listening",
                                detail = topTrack?.let { "${it.subtitle.orEmpty()} · ${it.playCount} plays" }
                                    ?: "Play a song to unlock your top track.",
                                artworkUrl = topTrack?.artworkUrl
                            )
                        }
                        2 -> {
                            val topArtist = summary.topArtists.firstOrNull()
                            StoryArtworkSlide(
                                eyebrow = "YOUR #1 ARTIST",
                                headline = topArtist?.title ?: "Keep exploring",
                                detail = topArtist?.let { "${it.playCount} plays · ${it.totalListenMs / 60_000L} minutes" }
                                    ?: "More plays reveal your top artist.",
                                artworkUrl = topArtist?.artworkUrl
                            )
                        }
                        3 -> StoryTextSlide(
                            eyebrow = "LISTENING RHYTHM",
                            headline = "${summary.longestStreakDays}-day streak",
                            detail = buildString {
                                summary.peakTimeOfDayLabel?.let { append("Peak period: $it. ") }
                                append("${summary.activeDays} active days recorded · ${summary.replayCount} replays.")
                            }
                        )
                        else -> Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(MusifySpacing.md)
                        ) {
                            Text(
                                text = "LISTENING STYLE",
                                style = MaterialTheme.typography.labelLarge,
                                color = colors.primaryAccent
                            )
                            Text(
                                text = summary.personalityTitle ?: "Still Getting to Know You",
                                style = MaterialTheme.typography.headlineMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.textPrimary,
                                textAlign = TextAlign.Center
                            )
                            Text(
                                text = summary.personalityDetail
                                    ?: "Play at least 3 tracks in this range to unlock your honest, data-backed listening style.",
                                style = MaterialTheme.typography.bodyLarge,
                                color = colors.textSecondary,
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(MusifySpacing.sm))
                            MusifyPrimaryButton(
                                label = "Share Wrapped card",
                                icon = Icons.Outlined.Share,
                                onClick = onShareCard,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StoryTextSlide(eyebrow: String, headline: String, detail: String) {
    val colors = MusifyThemeTokens.colors
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(MusifySpacing.sm)
    ) {
        Text(text = eyebrow, style = MaterialTheme.typography.labelLarge, color = colors.primaryAccent, textAlign = TextAlign.Center)
        Text(text = headline, style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold, color = colors.textPrimary, textAlign = TextAlign.Center)
        Text(text = detail, style = MaterialTheme.typography.bodyLarge, color = colors.textSecondary, textAlign = TextAlign.Center)
    }
}

@Composable
private fun StoryArtworkSlide(eyebrow: String, headline: String, detail: String, artworkUrl: String?) {
    val colors = MusifyThemeTokens.colors
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(MusifySpacing.md)
    ) {
        Text(text = eyebrow, style = MaterialTheme.typography.labelLarge, color = colors.primaryAccent, textAlign = TextAlign.Center)
        MusifyArtwork(
            imageUrl = artworkUrl,
            contentDescription = headline,
            size = 180.dp,
            cornerRadius = 16.dp,
            fallbackIcon = Icons.Outlined.LibraryMusic
        )
        Text(text = headline, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, color = colors.textPrimary, textAlign = TextAlign.Center)
        Text(text = detail, style = MaterialTheme.typography.bodyMedium, color = colors.textSecondary, textAlign = TextAlign.Center)
    }
}
