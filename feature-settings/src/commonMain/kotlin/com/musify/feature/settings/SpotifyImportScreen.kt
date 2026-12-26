package com.musify.feature.settings

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.musify.designsystem.components.MusifyArtwork
import com.musify.designsystem.components.MusifyEmptyState
import com.musify.designsystem.components.MusifyPrimaryButton
import com.musify.designsystem.components.MusifySecondaryButton
import com.musify.designsystem.theme.MusifyRadii
import com.musify.designsystem.theme.MusifySpacing
import com.musify.designsystem.theme.MusifyThemeTokens
import com.musify.domain.model.SpotifyAuthStatus
import com.musify.domain.model.SpotifyMatchConfidence
import com.musify.domain.model.SpotifyTrackMatch

private enum class MatchFilterTab(val label: String) {
    ALL("All"),
    MATCHED("Matched"),
    UNCERTAIN("Uncertain"),
    UNMATCHED("Unmatched"),
    DUPLICATE("Duplicates")
}

@Composable
fun SpotifyImportScreen(
    viewModel: SpotifyImportViewModel,
    onBack: () -> Unit,
    onOpenBrowser: (String) -> Unit,
    onOpenLibrary: () -> Unit,
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsState()
    val colors = MusifyThemeTokens.colors
    var matchFilter by remember { mutableStateOf(MatchFilterTab.ALL) }
    var candidatePickerItem by remember { mutableStateOf<SpotifyTrackMatch?>(null) }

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
                IconButton(
                    onClick = {
                        if (state.selectedPlaylist != null) viewModel.backToPlaylists() else onBack()
                    },
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                        contentDescription = "Back",
                        tint = colors.textPrimary
                    )
                }
                Text(
                    text = state.selectedPlaylist?.name ?: "Import from Spotify",
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (state.authState.status == SpotifyAuthStatus.CONNECTED && state.selectedPlaylist == null) {
                    IconButton(onClick = { viewModel.loadPlaylists() }, modifier = Modifier.size(48.dp)) {
                        Icon(
                            imageVector = Icons.Outlined.Refresh,
                            contentDescription = "Refresh playlists",
                            tint = colors.textPrimary
                        )
                    }
                }
            }

            state.errorMessage?.let { err ->
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = MusifySpacing.md, vertical = MusifySpacing.xs),
                    shape = RoundedCornerShape(MusifyRadii.control),
                    color = colors.surfaceElevated,
                    border = BorderStroke(1.dp, colors.error.copy(alpha = 0.5f))
                ) {
                    Row(
                        modifier = Modifier.padding(MusifySpacing.sm),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Outlined.WarningAmber, contentDescription = null, tint = colors.error)
                        Spacer(modifier = Modifier.width(MusifySpacing.xs))
                        Text(
                            text = err,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textPrimary,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = viewModel::clearError, modifier = Modifier.size(40.dp)) {
                            Icon(Icons.Outlined.Close, contentDescription = "Dismiss", tint = colors.textMuted)
                        }
                    }
                }
            }

            when {
                state.authState.status == SpotifyAuthStatus.NOT_CONFIGURED -> {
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
                                Column(
                                    modifier = Modifier.padding(MusifySpacing.md),
                                    verticalArrangement = Arrangement.spacedBy(MusifySpacing.sm)
                                ) {
                                    Text(
                                        text = "External configuration required",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = colors.textPrimary
                                    )
                                    Text(
                                        text = "Spotify playlist import uses the official OAuth 2.0 PKCE flow (no client secret is stored in the app, and no Spotify audio is ever downloaded).",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = colors.textSecondary
                                    )
                                    Text(
                                        text = "To enable it:\n" +
                                            "1. Create an app in the Spotify Developer Dashboard.\n" +
                                            "2. Add redirect URI: musify://spotify-callback\n" +
                                            "3. Add SPOTIFY_CLIENT_ID=<your_client_id> to local.properties\n" +
                                            "4. Rebuild and install Musify.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.textPrimary
                                    )
                                }
                            }
                        }
                    }
                }

                state.authState.status != SpotifyAuthStatus.CONNECTED -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(MusifySpacing.lg),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(MusifySpacing.md)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Link,
                                contentDescription = null,
                                tint = colors.primaryAccent,
                                modifier = Modifier.size(56.dp)
                            )
                            Text(
                                text = "Connect your Spotify account",
                                style = MaterialTheme.typography.titleLarge,
                                color = colors.textPrimary
                            )
                            Text(
                                text = "Import playlist titles, artists, and track order securely via official OAuth 2.0 PKCE. Tracks are matched strictly against Musify's authorized playable providers.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.textSecondary
                            )
                            MusifyPrimaryButton(
                                label = if (state.authState.status == SpotifyAuthStatus.AUTHENTICATING) {
                                    "Waiting for browser..."
                                } else {
                                    "Connect Spotify"
                                },
                                onClick = { viewModel.startConnect(onOpenBrowser) },
                                enabled = state.authState.status != SpotifyAuthStatus.AUTHENTICATING,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }

                state.summary != null -> {
                    val summary = state.summary!!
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
                                Column(
                                    modifier = Modifier.padding(MusifySpacing.md),
                                    verticalArrangement = Arrangement.spacedBy(MusifySpacing.sm)
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Outlined.CheckCircle, contentDescription = null, tint = colors.primaryAccent)
                                        Spacer(modifier = Modifier.width(MusifySpacing.xs))
                                        Text(
                                            text = "Import summary",
                                            style = MaterialTheme.typography.titleMedium,
                                            color = colors.textPrimary
                                        )
                                    }
                                    Text(
                                        text = "\"${summary.playlistName}\" — ${summary.importedCount} of ${summary.totalSourceTracks} tracks added to your Musify Library in original order.",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = colors.textPrimary
                                    )
                                    Text(
                                        text = "Uncertain skipped: ${summary.uncertainCount} · Unmatched: ${summary.unmatchedCount} · Duplicates: ${summary.duplicateCount} · Failed writes: ${summary.failedCount}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.textSecondary
                                    )
                                    Spacer(modifier = Modifier.height(MusifySpacing.xs))
                                    MusifyPrimaryButton(
                                        label = "Open Library",
                                        onClick = onOpenLibrary,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    MusifySecondaryButton(
                                        label = "Import another playlist",
                                        onClick = viewModel::backToPlaylists,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }
                        }
                    }
                }

                state.selectedPlaylist != null -> {
                    val progress = state.progress
                    val allMatches = state.previewMatches
                    val selectedCount = allMatches.count { it.selectedTrack != null }
                    val unmatchedCount = allMatches.count { it.confidence == SpotifyMatchConfidence.UNMATCHED && it.selectedTrack == null }
                    val filtered = when (matchFilter) {
                        MatchFilterTab.ALL -> allMatches
                        MatchFilterTab.MATCHED -> allMatches.filter { it.selectedTrack != null }
                        MatchFilterTab.UNCERTAIN -> allMatches.filter { it.confidence == SpotifyMatchConfidence.UNCERTAIN && it.selectedTrack == null }
                        MatchFilterTab.UNMATCHED -> allMatches.filter { it.confidence == SpotifyMatchConfidence.UNMATCHED && it.selectedTrack == null }
                        MatchFilterTab.DUPLICATE -> allMatches.filter { it.confidence == SpotifyMatchConfidence.DUPLICATE }
                    }

                    Column(modifier = Modifier.fillMaxSize()) {
                        if (progress != null && progress.isRunning) {
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = MusifySpacing.md, vertical = MusifySpacing.xs),
                                shape = RoundedCornerShape(MusifyRadii.control),
                                color = colors.surface,
                                border = BorderStroke(1.dp, colors.border)
                            ) {
                                Column(
                                    modifier = Modifier.padding(MusifySpacing.sm),
                                    verticalArrangement = Arrangement.spacedBy(MusifySpacing.xs)
                                ) {
                                    val fraction = if (progress.total > 0) progress.processed.toFloat() / progress.total else 0f
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = "Matching ${progress.processed} / ${progress.total}",
                                            style = MaterialTheme.typography.labelLarge,
                                            color = colors.textPrimary,
                                            modifier = Modifier.weight(1f)
                                        )
                                        TextButton(onClick = viewModel::cancelMatching) {
                                            Text("Cancel")
                                        }
                                    }
                                    LinearProgressIndicator(
                                        progress = { fraction.coerceIn(0f, 1f) },
                                        modifier = Modifier.fillMaxWidth(),
                                        color = colors.primaryAccent
                                    )
                                    Text(
                                        text = "Matched ${progress.matchedCount} · Uncertain ${progress.uncertainCount} · Unmatched ${progress.unmatchedCount} · Duplicates ${progress.duplicateCount}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.textSecondary
                                    )
                                }
                            }
                        } else if (allMatches.isNotEmpty()) {
                            Column(
                                modifier = Modifier.padding(horizontal = MusifySpacing.md, vertical = MusifySpacing.xs),
                                verticalArrangement = Arrangement.spacedBy(MusifySpacing.xs)
                            ) {
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    MatchFilterTab.entries.forEach { tab ->
                                        FilterChip(
                                            selected = matchFilter == tab,
                                            onClick = { matchFilter = tab },
                                            label = { Text(tab.label, maxLines = 1) }
                                        )
                                    }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(MusifySpacing.xs)
                                ) {
                                    MusifyPrimaryButton(
                                        label = if (state.isCommitting) "Importing..." else "Import $selectedCount tracks",
                                        onClick = viewModel::commitImport,
                                        enabled = selectedCount > 0 && !state.isCommitting,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (unmatchedCount > 0) {
                                        MusifySecondaryButton(
                                            label = "Retry unmatched",
                                            onClick = viewModel::retryAllUnmatched
                                        )
                                    }
                                }
                            }
                        }

                        LazyColumn(
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(MusifySpacing.md),
                            verticalArrangement = Arrangement.spacedBy(MusifySpacing.xs)
                        ) {
                            items(
                                items = filtered,
                                key = { "${it.sourceTrack.spotifyId}_${it.sourceTrack.orderIndex}" }
                            ) { item ->
                                SpotifyMatchRow(
                                    item = item,
                                    isRetrying = state.retryingSpotifyId == item.sourceTrack.spotifyId,
                                    onPickCandidate = { candidatePickerItem = item },
                                    onRetry = { viewModel.retryUnmatched(item) }
                                )
                            }
                        }
                    }
                }

                else -> {
                    LazyColumn(
                        contentPadding = PaddingValues(MusifySpacing.md),
                        verticalArrangement = Arrangement.spacedBy(MusifySpacing.sm)
                    ) {
                        item {
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(MusifyRadii.control),
                                color = colors.surface,
                                border = BorderStroke(1.dp, colors.border)
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(MusifySpacing.sm),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = state.authState.userDisplayName?.let { "Connected as $it" } ?: "Spotify connected",
                                            style = MaterialTheme.typography.titleSmall,
                                            color = colors.textPrimary
                                        )
                                        Text(
                                            text = "Tap any playlist to preview matches before importing.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = colors.textSecondary
                                        )
                                    }
                                    TextButton(onClick = viewModel::disconnect) {
                                        Text("Disconnect", color = colors.error)
                                    }
                                }
                            }
                        }
                        if (state.isLoadingPlaylists) {
                            item {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(MusifySpacing.lg),
                                    contentAlignment = Alignment.Center
                                ) {
                                    CircularProgressIndicator(color = colors.primaryAccent)
                                }
                            }
                        } else if (state.playlists.isEmpty()) {
                            item {
                                MusifyEmptyState(
                                    title = "No playlists loaded",
                                    message = state.statusMessage ?: "Tap refresh to load playlists from your Spotify account."
                                )
                            }
                        } else {
                            items(items = state.playlists, key = { it.id }) { pl ->
                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 68.dp)
                                        .clickable { viewModel.startPreviewImport(pl) },
                                    shape = RoundedCornerShape(MusifyRadii.control),
                                    color = colors.surface,
                                    border = BorderStroke(1.dp, colors.border)
                                ) {
                                    Row(
                                        modifier = Modifier.padding(MusifySpacing.sm),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        MusifyArtwork(
                                            imageUrl = pl.imageUrl,
                                            contentDescription = pl.name,
                                            size = 52.dp,
                                            cornerRadius = 8.dp,
                                            fallbackIcon = Icons.Outlined.LibraryMusic
                                        )
                                        Spacer(modifier = Modifier.width(MusifySpacing.sm))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = pl.name,
                                                style = MaterialTheme.typography.bodyLarge,
                                                fontWeight = FontWeight.Medium,
                                                color = colors.textPrimary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = "${pl.trackCount} tracks${pl.ownerName?.let { " · $it" }.orEmpty()}",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = colors.textSecondary,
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
        }
    }

    candidatePickerItem?.let { item ->
        AlertDialog(
            onDismissRequest = { candidatePickerItem = null },
            containerColor = colors.surfaceElevated,
            title = { Text("Select match for \"${item.sourceTrack.title}\"", color = colors.textPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                viewModel.selectCandidate(item.sourceTrack.spotifyId, null)
                                candidatePickerItem = null
                            }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = item.selectedTrack == null, onClick = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Skip this track", color = colors.textPrimary)
                    }
                    item.candidates.forEach { cand ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    viewModel.selectCandidate(item.sourceTrack.spotifyId, cand)
                                    candidatePickerItem = null
                                }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(selected = item.selectedTrack?.id == cand.id, onClick = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = cand.displayTitle,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${cand.artistName} · ${cand.provider.displayName}" +
                                        if (cand.isPreviewOnly) " (preview)" else "",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.textSecondary,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { candidatePickerItem = null }) {
                    Text("Close")
                }
            }
        )
    }
}

@Composable
private fun SpotifyMatchRow(
    item: SpotifyTrackMatch,
    isRetrying: Boolean,
    onPickCandidate: () -> Unit,
    onRetry: () -> Unit
) {
    val colors = MusifyThemeTokens.colors
    val badgeText = when {
        item.confidence == SpotifyMatchConfidence.DUPLICATE -> "Duplicate"
        item.selectedTrack != null -> "Matched (${item.selectedTrack!!.provider.displayName})"
        item.confidence == SpotifyMatchConfidence.UNCERTAIN -> "Needs review"
        else -> "Unmatched"
    }
    val badgeColor = when {
        item.selectedTrack != null -> colors.primaryAccent
        item.confidence == SpotifyMatchConfidence.UNCERTAIN -> colors.textPrimary
        else -> colors.textMuted
    }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = item.candidates.isNotEmpty(), onClick = onPickCandidate),
        shape = RoundedCornerShape(MusifyRadii.control),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.border)
    ) {
        Row(
            modifier = Modifier.padding(MusifySpacing.sm),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.sourceTrack.title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = item.sourceTrack.artistDisplay,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = badgeText + (item.errorMessage?.takeIf { item.selectedTrack == null }?.let { " · $it" }.orEmpty()),
                    style = MaterialTheme.typography.labelSmall,
                    color = badgeColor,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (isRetrying) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = colors.primaryAccent)
            } else if (item.confidence == SpotifyMatchConfidence.UNMATCHED && item.selectedTrack == null) {
                IconButton(onClick = onRetry, modifier = Modifier.size(44.dp)) {
                    Icon(Icons.Outlined.Refresh, contentDescription = "Retry match", tint = colors.primaryAccent)
                }
            }
        }
    }
}
