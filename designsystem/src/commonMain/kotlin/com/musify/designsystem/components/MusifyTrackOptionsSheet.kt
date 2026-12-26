package com.musify.designsystem.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.automirrored.outlined.PlaylistPlay
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material.icons.outlined.Album
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Favorite
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.PersonOutline
import androidx.compose.material.icons.outlined.QueuePlayNext
import androidx.compose.material.icons.outlined.Radio
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.musify.core.time.formatDurationMs
import com.musify.designsystem.theme.MusifyRadii
import com.musify.designsystem.theme.MusifySpacing
import com.musify.designsystem.theme.MusifyThemeTokens
import com.musify.domain.model.DownloadStatus
import com.musify.domain.model.Playlist
import com.musify.domain.model.Track
import com.musify.domain.model.TrackSourceType

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MusifyTrackOptionsSheet(
    track: Track,
    isLiked: Boolean,
    onDismiss: () -> Unit,
    onPlayNext: (Track) -> Unit,
    onAddToQueue: (Track) -> Unit,
    onToggleLike: (Track) -> Unit,
    onAddToPlaylistClick: (Track) -> Unit,
    onRelatedTracksClick: ((Track) -> Unit)? = null,
    downloadStatus: DownloadStatus? = null,
    downloadProgress: Int = 0,
    onDownloadClick: ((Track) -> Unit)? = null,
    onCancelDownloadClick: ((Track) -> Unit)? = null,
    onDeleteDownloadClick: ((Track) -> Unit)? = null,
    onOpenExternalStoreUrl: ((String) -> Unit)? = null,
    onOpenAlbumClick: ((Track) -> Unit)? = null,
    onOpenArtistClick: ((Track) -> Unit)? = null,
    onShareClick: ((Track) -> Unit)? = null
) {
    val colors = MusifyThemeTokens.colors
    var showDetailsDialog by rememberSaveable(track.id) { mutableStateOf(false) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = colors.surfaceElevated,
        contentColor = colors.textPrimary
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(bottom = MusifySpacing.lg)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = MusifySpacing.md, vertical = MusifySpacing.xs),
                verticalAlignment = Alignment.CenterVertically
            ) {
                MusifyArtwork(
                    imageUrl = track.artwork.bestForThumbnail(),
                    contentDescription = track.displayTitle,
                    size = 48.dp,
                    cornerRadius = MusifyRadii.artwork
                )
                Spacer(modifier = Modifier.width(MusifySpacing.sm))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = track.displayTitle,
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = buildList {
                            add(track.artistName)
                            if (!track.albumName.isNullOrBlank()) add(track.albumName!!)
                        }.joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            HorizontalDivider(color = colors.border, thickness = 0.5.dp, modifier = Modifier.padding(vertical = MusifySpacing.xs))

            SheetActionItem(
                icon = Icons.Outlined.QueuePlayNext,
                label = "Play next",
                onClick = {
                    onPlayNext(track)
                    onDismiss()
                }
            )
            SheetActionItem(
                icon = Icons.AutoMirrored.Outlined.QueueMusic,
                label = "Add to queue",
                onClick = {
                    onAddToQueue(track)
                    onDismiss()
                }
            )
            SheetActionItem(
                icon = if (isLiked) Icons.Outlined.Favorite else Icons.Outlined.FavoriteBorder,
                label = if (isLiked) "Remove from favorites" else "Add to favorites",
                onClick = {
                    onToggleLike(track)
                    onDismiss()
                }
            )
            SheetActionItem(
                icon = Icons.AutoMirrored.Outlined.PlaylistAdd,
                label = "Add to playlist",
                onClick = {
                    onDismiss()
                    onAddToPlaylistClick(track)
                }
            )
            if (track.sourceType != TrackSourceType.LOCAL) {
                val effectiveStatus = downloadStatus ?: when {
                    track.sourceType == TrackSourceType.DOWNLOADED -> DownloadStatus.DOWNLOADED
                    !track.isDownloadable || track.isPreviewOnly -> DownloadStatus.UNAVAILABLE
                    else -> DownloadStatus.NOT_DOWNLOADED
                }
                when (effectiveStatus) {
                    DownloadStatus.RESOLVING -> {
                        SheetActionItem(
                            icon = Icons.Outlined.Download,
                            label = "Resolving audio...",
                            enabled = false,
                            onClick = {}
                        )
                    }
                    DownloadStatus.WAITING, DownloadStatus.DOWNLOADING -> {
                        if (onCancelDownloadClick != null) {
                            SheetActionItem(
                                icon = Icons.Outlined.Cancel,
                                label = when {
                                    effectiveStatus == DownloadStatus.WAITING -> "Cancel download (Waiting...)"
                                    downloadProgress > 0 -> "Cancel download ($downloadProgress%)"
                                    else -> "Cancel download"
                                },
                                onClick = {
                                    onCancelDownloadClick(track)
                                    onDismiss()
                                }
                            )
                        }
                    }
                    DownloadStatus.PAUSED -> {
                        if (onDownloadClick != null) {
                            SheetActionItem(
                                icon = Icons.Outlined.Download,
                                label = if (downloadProgress > 0) "Resume download ($downloadProgress%)" else "Resume download",
                                onClick = {
                                    onDownloadClick(track)
                                    onDismiss()
                                }
                            )
                        }
                        if (onCancelDownloadClick != null) {
                            SheetActionItem(
                                icon = Icons.Outlined.Cancel,
                                label = "Cancel download",
                                onClick = {
                                    onCancelDownloadClick(track)
                                    onDismiss()
                                }
                            )
                        }
                    }
                    DownloadStatus.DOWNLOADED -> {
                        if (onDeleteDownloadClick != null) {
                            SheetActionItem(
                                icon = Icons.Outlined.DeleteOutline,
                                label = "Remove offline download",
                                onClick = {
                                    onDeleteDownloadClick(track)
                                    onDismiss()
                                }
                            )
                        }
                    }
                    DownloadStatus.UNAVAILABLE -> {
                        SheetActionItem(
                            icon = Icons.Outlined.CloudOff,
                            label = if (track.isPreviewOnly) "Preview only" else "Offline download unavailable",
                            subtitle = if (track.isPreviewOnly) {
                                "30-second promotional previews cannot be saved offline"
                            } else {
                                "This provider does not permit downloading this track"
                            },
                            enabled = false,
                            onClick = {}
                        )
                    }
                    DownloadStatus.FAILED, DownloadStatus.NOT_DOWNLOADED, DownloadStatus.CANCELLED -> {
                        if (onDownloadClick != null) {
                            SheetActionItem(
                                icon = Icons.Outlined.Download,
                                label = if (effectiveStatus == DownloadStatus.FAILED) "Retry offline download" else "Download for offline",
                                onClick = {
                                    onDownloadClick(track)
                                    onDismiss()
                                }
                            )
                        }
                    }
                }
            }
            if (onRelatedTracksClick != null) {
                SheetActionItem(
                    icon = Icons.Outlined.Radio,
                    label = "Related tracks",
                    onClick = {
                        onDismiss()
                        onRelatedTracksClick(track)
                    }
                )
            }
            if (onOpenAlbumClick != null && !track.albumId.isNullOrBlank()) {
                SheetActionItem(
                    icon = Icons.Outlined.Album,
                    label = "Open album",
                    onClick = {
                        onDismiss()
                        onOpenAlbumClick(track)
                    }
                )
            }
            if (onOpenArtistClick != null && track.artistId.isNotBlank()) {
                SheetActionItem(
                    icon = Icons.Outlined.PersonOutline,
                    label = "Open artist",
                    onClick = {
                        onDismiss()
                        onOpenArtistClick(track)
                    }
                )
            }
            SheetActionItem(
                icon = Icons.Outlined.Info,
                label = "View song details",
                onClick = { showDetailsDialog = true }
            )
            if (onShareClick != null) {
                SheetActionItem(
                    icon = Icons.Outlined.Share,
                    label = "Share",
                    onClick = {
                        onDismiss()
                        onShareClick(track)
                    }
                )
            }
            if (!track.externalStoreUrl.isNullOrBlank() && onOpenExternalStoreUrl != null) {
                SheetActionItem(
                    icon = Icons.AutoMirrored.Outlined.OpenInNew,
                    label = "Open full track",
                    onClick = {
                        onDismiss()
                        onOpenExternalStoreUrl(track.externalStoreUrl!!)
                    }
                )
            }
        }
    }

    if (showDetailsDialog) {
        AlertDialog(
            onDismissRequest = { showDetailsDialog = false },
            containerColor = colors.surfaceElevated,
            title = { Text(track.displayTitle, color = colors.textPrimary) },
            text = {
                Column {
                    val rows = buildList {
                        add("Artist" to track.artistName)
                        track.albumName?.takeIf { it.isNotBlank() }?.let { add("Album" to it) }
                        if (track.isPreviewOnly) {
                            add("Playable duration" to "${formatDurationMs(track.durationMs)} (30-second preview)")
                            val fullDur = track.fullDurationMs
                            if (fullDur != null && fullDur > 35_000L) {
                                add("Full track length" to formatDurationMs(fullDur))
                            }
                        } else {
                            add("Duration" to formatDurationMs(track.fullDurationMs ?: track.durationMs))
                        }
                        track.language?.takeIf { it.isNotBlank() }?.let { add("Language" to it) }
                        track.versionTag?.let { add("Version" to it.label) }
                        add(
                            "Availability" to when {
                                track.sourceType == TrackSourceType.DOWNLOADED -> "Downloaded"
                                track.sourceType == TrackSourceType.LOCAL -> "Local File"
                                track.isPreviewOnly || !track.provider.supportsFullStream -> "Preview Only"
                                !track.isStreamable -> "Temporarily Unavailable"
                                track.streamUrl.isNullOrBlank() -> "Temporarily Unavailable"
                                else -> "Full Track"
                            }
                        )
                        track.quality?.label?.takeIf { it.isNotBlank() }?.let { add("Audio" to it) }
                    }
                    rows.forEach { pair ->
                        Text(
                            text = "${pair.first}: ${pair.second}",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary,
                            modifier = Modifier.padding(vertical = 2.dp)
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showDetailsDialog = false }) {
                    Text("Close", color = colors.primaryAccent)
                }
            }
        )
    }
}

@Composable
private fun SheetActionItem(
    icon: ImageVector,
    label: String,
    subtitle: String? = null,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val colors = MusifyThemeTokens.colors
    val contentColor = if (enabled) colors.textPrimary else colors.textMuted
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = MusifySpacing.md, vertical = MusifySpacing.sm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = contentColor,
            modifier = Modifier.size(22.dp)
        )
        Spacer(modifier = Modifier.width(MusifySpacing.md))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge,
                color = contentColor
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted
                )
            }
        }
    }
}

@Composable
fun AddToPlaylistDialog(
    track: Track,
    playlists: List<Playlist>,
    onDismiss: () -> Unit,
    onSelectPlaylist: (String, Track) -> Unit,
    onCreatePlaylistAndAdd: (String, Track) -> Unit
) {
    val colors = MusifyThemeTokens.colors
    var showCreateField by rememberSaveable { mutableStateOf(false) }
    var newName by rememberSaveable { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surfaceElevated,
        titleContentColor = colors.textPrimary,
        textContentColor = colors.textSecondary,
        title = {
            Text(
                text = "Add to playlist",
                style = MaterialTheme.typography.headlineSmall
            )
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                if (showCreateField) {
                    OutlinedTextField(
                        value = newName,
                        onValueChange = { newName = it },
                        label = { Text("Playlist name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                } else if (playlists.isEmpty()) {
                    Text(
                        text = "You have no playlists yet. Create one to save \"${track.displayTitle}\".",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textSecondary
                    )
                } else {
                    LazyColumn(modifier = Modifier.heightIn(max = 260.dp)) {
                        items(playlists, key = { it.id }) { playlist ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .clickable {
                                        onSelectPlaylist(playlist.id, track)
                                        onDismiss()
                                    }
                                    .padding(vertical = MusifySpacing.xs),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Outlined.PlaylistPlay,
                                    contentDescription = null,
                                    tint = colors.primaryAccent
                                )
                                Spacer(modifier = Modifier.width(MusifySpacing.sm))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = playlist.name,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = colors.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${playlist.trackCount} tracks",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.textSecondary
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (showCreateField) {
                TextButton(
                    onClick = {
                        val trimmed = newName.trim()
                        if (trimmed.isNotEmpty()) {
                            onCreatePlaylistAndAdd(trimmed, track)
                            onDismiss()
                        }
                    },
                    enabled = newName.trim().isNotEmpty()
                ) {
                    Text("Create & Add")
                }
            } else {
                TextButton(onClick = { showCreateField = true }) {
                    Text("New playlist")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}
