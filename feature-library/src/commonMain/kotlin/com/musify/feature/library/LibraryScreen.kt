package com.musify.feature.library

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Album
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.DownloadDone
import androidx.compose.material.icons.outlined.DragHandle
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Favorite
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Radio
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.Shuffle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.musify.core.time.formatDurationMs
import com.musify.designsystem.components.AddToPlaylistDialog
import com.musify.designsystem.components.MusifyArtwork
import com.musify.designsystem.components.MusifyDownloadButton
import com.musify.designsystem.components.MusifyEmptyState
import com.musify.designsystem.components.MusifyErrorState
import com.musify.designsystem.components.MusifyLoadingState
import com.musify.designsystem.components.MusifyPrimaryButton
import com.musify.designsystem.components.MusifySecondaryButton
import com.musify.designsystem.components.MusifySectionHeader
import com.musify.designsystem.components.MusifyTrackOptionsSheet
import com.musify.designsystem.components.MusifyTrackRow
import androidx.compose.ui.graphics.Brush
import com.musify.designsystem.theme.MusifyRadii
import com.musify.designsystem.theme.MusifySpacing
import com.musify.designsystem.theme.MusifyThemeTokens
import com.musify.designsystem.theme.MusifyWaveLoader
import com.musify.designsystem.theme.contrastOnArtworkColor
import com.musify.designsystem.theme.rememberDominantArtworkColor
import com.musify.domain.model.Album
import com.musify.domain.model.Artist
import com.musify.domain.model.DOWNLOADED_PLAYLIST_ID
import com.musify.domain.model.DownloadRecord
import com.musify.domain.model.DownloadStatus
import com.musify.domain.model.Playlist
import com.musify.domain.model.PlaylistPlaybackState
import com.musify.domain.model.PlaylistSortOption
import com.musify.domain.model.Track
import com.musify.domain.model.TrackSourceType
import kotlinx.coroutines.delay

@Composable
fun LibraryScreen(
    viewModel: LibraryViewModel,
    onRequestAudioPermission: () -> Unit,
    onOpenRelatedTracks: (Track) -> Unit,
    bottomContentPadding: PaddingValues,
    modifier: Modifier = Modifier,
    onPickPlaylistArtwork: ((String) -> Unit)? = null
) {
    val state by viewModel.uiState.collectAsState()
    val uriHandler = LocalUriHandler.current
    val openedPlaylist = state.openedPlaylist
    val openedAlbum = state.openedAlbum
    val openedArtist = state.openedArtist

    when {
        state.activeSection == LibrarySection.PLAYLIST_DETAIL && openedPlaylist != null -> {
            UserPlaylistDetailView(
                playlist = openedPlaylist,
                savedPlaybackState = state.openedPlaylistPlaybackState,
                isPlaylistRadioActive = state.isPlaylistRadioActiveForOpened,
                downloadsMap = state.downloadsMap,
                feedbackMessage = state.playlistFeedbackMessage,
                currentTrackId = state.currentTrackId,
                isPlaying = state.isPlaying,
                likedIds = state.likedTrackIds,
                bottomContentPadding = bottomContentPadding,
                onBack = viewModel::navigateBack,
                onRename = { viewModel.setRenamingPlaylist(openedPlaylist) },
                onPickArtwork = onPickPlaylistArtwork?.let { picker -> { picker(openedPlaylist.id) } },
                onClearCustomArtwork = if (!openedPlaylist.customArtworkUri.isNullOrBlank()) {
                    { viewModel.updatePlaylistArtwork(openedPlaylist.id, null) }
                } else null,
                onDelete = { viewModel.deletePlaylist(openedPlaylist.id) },
                onAddSongs = { viewModel.setAddSongsToPlaylistTarget(openedPlaylist) },
                onPlayAll = { ordered -> viewModel.playPlaylist(openedPlaylist, shuffle = false, orderedTracks = ordered) },
                onShuffle = { ordered -> viewModel.playPlaylist(openedPlaylist, shuffle = true, orderedTracks = ordered) },
                onResume = { viewModel.resumePlaylist(openedPlaylist, state.openedPlaylistPlaybackState) },
                onTogglePlaylistRadio = { viewModel.togglePlaylistRadioFor(openedPlaylist) },
                onAddPlaylistToQueue = { ordered -> viewModel.addPlaylistToQueue(ordered) },
                onDownloadAll = { viewModel.downloadAllInPlaylist(openedPlaylist.tracks) },
                onCancelActiveDownloads = { viewModel.cancelActivePlaylistDownloads(openedPlaylist.tracks) },
                onSelectSort = { opt -> viewModel.setPlaylistSortOption(openedPlaylist.id, opt) },
                onDismissFeedback = viewModel::clearPlaylistFeedback,
                onPlayTrack = { t, ordered -> viewModel.playTrackInPlaylist(openedPlaylist, t, ordered) },
                onDownloadTrack = viewModel::downloadTrack,
                onPauseDownload = viewModel::pauseDownload,
                onResumeDownload = viewModel::resumeDownload,
                onCancelDownload = viewModel::cancelDownload,
                onMoveTrack = { from, to -> viewModel.reorderPlaylistTrack(openedPlaylist.id, from, to) },
                onRemoveTrack = { t -> viewModel.removeTrackFromPlaylist(openedPlaylist.id, t.id) },
                onMoreClick = { viewModel.openTrackOptions(it) },
                modifier = modifier
            )
        }
        state.activeSection == LibrarySection.ALBUM_DETAIL && openedAlbum != null -> {
            SavedAlbumDetailView(
                album = openedAlbum,
                currentTrackId = state.currentTrackId,
                isPlaying = state.isPlaying,
                likedIds = state.likedTrackIds,
                bottomContentPadding = bottomContentPadding,
                onBack = viewModel::navigateBack,
                onUnsaveAlbum = {
                    viewModel.toggleSaveAlbum(openedAlbum)
                    viewModel.navigateBack()
                },
                onPlayAll = { viewModel.playTracks(openedAlbum.tracks, shuffle = false) },
                onShuffle = { viewModel.playTracks(openedAlbum.tracks, shuffle = true) },
                onDownloadAll = { viewModel.downloadTracks(openedAlbum.tracks) },
                onTrackClick = { t -> viewModel.playTrack(t, openedAlbum.tracks) },
                onLikeClick = viewModel::toggleLike,
                onMoreClick = viewModel::openTrackOptions,
                modifier = modifier
            )
        }
        state.activeSection == LibrarySection.ARTIST_DETAIL && openedArtist != null -> {
            FollowedArtistDetailView(
                artist = openedArtist,
                tracks = state.artistTracks,
                isLoading = state.isLoadingArtistTracks,
                currentTrackId = state.currentTrackId,
                isPlaying = state.isPlaying,
                likedIds = state.likedTrackIds,
                bottomContentPadding = bottomContentPadding,
                onBack = viewModel::navigateBack,
                onUnfollow = {
                    viewModel.toggleFollowArtist(openedArtist)
                    viewModel.navigateBack()
                },
                onTrackClick = { t -> viewModel.playTrack(t, state.artistTracks) },
                onLikeClick = viewModel::toggleLike,
                onMoreClick = viewModel::openTrackOptions,
                modifier = modifier
            )
        }
        state.activeSection == LibrarySection.LIKED -> {
            CollectionTrackListView(
                title = "Liked Songs",
                subtitle = "${state.likedTracks.size} tracks",
                tracks = state.likedTracks,
                emptyTitle = "No liked songs yet",
                emptyMessage = "Tap the heart icon on any song to keep it in Liked Songs.",
                currentTrackId = state.currentTrackId,
                isPlaying = state.isPlaying,
                likedIds = state.likedTrackIds,
                bottomContentPadding = bottomContentPadding,
                onBack = viewModel::navigateBack,
                onPlayAll = { viewModel.playTracks(state.likedTracks, shuffle = false) },
                onShuffle = { viewModel.playTracks(state.likedTracks, shuffle = true) },
                onTrackClick = { t -> viewModel.playTrack(t, state.likedTracks) },
                onLikeClick = viewModel::toggleLike,
                onMoreClick = viewModel::openTrackOptions,
                modifier = modifier
            )
        }
        state.activeSection == LibrarySection.DOWNLOADS -> {
            DownloadsSectionView(
                downloads = state.downloads,
                downloadedTracks = state.downloadedTracks,
                totalBytes = state.totalDownloadedBytes,
                currentTrackId = state.currentTrackId,
                isPlaying = state.isPlaying,
                bottomContentPadding = bottomContentPadding,
                onBack = viewModel::navigateBack,
                onPlayAll = { viewModel.playTracks(state.downloadedTracks, shuffle = false) },
                onShuffle = { viewModel.playTracks(state.downloadedTracks, shuffle = true) },
                onPlayTrack = { t -> viewModel.playTrack(t, state.downloadedTracks) },
                onPause = viewModel::pauseDownload,
                onResume = viewModel::resumeDownload,
                onCancel = viewModel::cancelDownload,
                onRetry = viewModel::retryDownload,
                onRetryAll = viewModel::retryAllFailedDownloads,
                onVerifyFiles = viewModel::verifyDownloadedFiles,
                onDelete = viewModel::deleteDownload,
                onMoreClick = viewModel::openTrackOptions,
                modifier = modifier
            )
        }
        state.activeSection == LibrarySection.LOCAL_MUSIC -> {
            LocalMusicSectionView(
                localTracks = state.localTracks,
                localPlaylists = state.localPlaylists,
                hasPermission = state.hasLocalPermission,
                isScanning = state.isScanningLocal,
                localError = state.localError,
                currentTrackId = state.currentTrackId,
                isPlaying = state.isPlaying,
                likedIds = state.likedTrackIds,
                bottomContentPadding = bottomContentPadding,
                onBack = viewModel::navigateBack,
                onRequestPermission = onRequestAudioPermission,
                onRescan = viewModel::refreshLocalAudioIfPermitted,
                onCreateLocalPlaylist = { viewModel.setShowCreatePlaylist(true, isLocalOnly = true) },
                onOpenLocalPlaylist = viewModel::openPlaylist,
                onPlayAll = { viewModel.playTracks(state.localTracks, shuffle = false) },
                onShuffle = { viewModel.playTracks(state.localTracks, shuffle = true) },
                onPlayTrack = { t -> viewModel.playTrack(t, state.localTracks) },
                onLikeClick = viewModel::toggleLike,
                onMoreClick = viewModel::openTrackOptions,
                modifier = modifier
            )
        }
        else -> {
            LibraryOverview(
                state = state,
                bottomContentPadding = bottomContentPadding,
                onCreatePlaylist = { viewModel.setShowCreatePlaylist(true, isLocalOnly = false) },
                onCreateLocalPlaylist = { viewModel.setShowCreatePlaylist(true, isLocalOnly = true) },
                onOpenSection = viewModel::openSection,
                onOpenPlaylist = viewModel::openPlaylist,
                onOpenAlbum = viewModel::openAlbum,
                onOpenArtist = viewModel::openArtist,
                modifier = modifier
            )
        }
    }

    if (state.showCreatePlaylistDialog) {
        PlaylistNameDialog(
            title = if (state.createLocalPlaylistMode) "Create local playlist" else "Create playlist",
            initialName = "",
            confirmLabel = "Create",
            onDismiss = { viewModel.setShowCreatePlaylist(false) },
            onConfirm = { name ->
                viewModel.createPlaylist(name, isLocalOnly = state.createLocalPlaylistMode)
                viewModel.setShowCreatePlaylist(false)
            }
        )
    }

    state.renamingPlaylist?.let { pl ->
        PlaylistNameDialog(
            title = "Rename playlist",
            initialName = pl.name,
            confirmLabel = "Save",
            onDismiss = { viewModel.setRenamingPlaylist(null) },
            onConfirm = { newName ->
                viewModel.renamePlaylist(pl.id, newName)
                viewModel.setRenamingPlaylist(null)
            }
        )
    }

    state.addSongsToPlaylistTarget?.let { targetPlaylist ->
        val candidateTracks = if (targetPlaylist.isLocalOnly) {
            state.localTracks
        } else {
            (state.likedTracks + state.downloadedTracks + state.localTracks)
                .distinctBy { it.id }
        }
        val existingIds = targetPlaylist.tracks.map { it.id }.toSet()
        AddTracksToPlaylistDialog(
            playlist = targetPlaylist,
            availableTracks = candidateTracks,
            existingTrackIds = existingIds,
            onDismiss = { viewModel.setAddSongsToPlaylistTarget(null) },
            onAddTrack = { track -> viewModel.addTrackToPlaylist(targetPlaylist.id, track) }
        )
    }

    state.activeOptionsTrack?.let { track ->
        val dlRecord = state.downloadsMap[track.id]
        MusifyTrackOptionsSheet(
            track = track,
            isLiked = track.id in state.likedTrackIds,
            onDismiss = { viewModel.openTrackOptions(null) },
            onPlayNext = viewModel::playNext,
            onAddToQueue = viewModel::addToQueue,
            onToggleLike = viewModel::toggleLike,
            onAddToPlaylistClick = { viewModel.openAddToPlaylist(it) },
            onRelatedTracksClick = if (track.sourceType == TrackSourceType.LOCAL) null else onOpenRelatedTracks,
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
        val eligiblePlaylists = if (track.sourceType == TrackSourceType.LOCAL) {
            state.playlists
        } else {
            state.standardPlaylists
        }
        AddToPlaylistDialog(
            track = track,
            playlists = eligiblePlaylists,
            onDismiss = { viewModel.openAddToPlaylist(null) },
            onSelectPlaylist = viewModel::addTrackToPlaylist,
            onCreatePlaylistAndAdd = viewModel::createPlaylistAndAdd
        )
    }
}

@Composable
private fun LibraryOverview(
    state: LibraryUiState,
    bottomContentPadding: PaddingValues,
    onCreatePlaylist: () -> Unit,
    onCreateLocalPlaylist: () -> Unit,
    onOpenSection: (LibrarySection) -> Unit,
    onOpenPlaylist: (Playlist) -> Unit,
    onOpenAlbum: (Album) -> Unit,
    onOpenArtist: (Artist) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MusifyThemeTokens.colors
    val listState = rememberLazyListState()

    val likedArtworks = state.likedTracks.mapNotNull { it.artwork.bestForThumbnail() }.distinct().take(4)
    val downloadArtworks = state.downloadedTracks.mapNotNull { it.artwork.bestForThumbnail() }.distinct().take(4)
    val localArtworks = state.localTracks.mapNotNull { it.artwork.bestForThumbnail() }.distinct().take(4)

    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize().background(colors.background),
        contentPadding = PaddingValues(
            top = bottomContentPadding.calculateTopPadding(),
            bottom = bottomContentPadding.calculateBottomPadding() + MusifySpacing.lg
        )
    ) {
        item(key = "lib_header") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = MusifySpacing.md, vertical = MusifySpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "Your Library",
                    style = MaterialTheme.typography.headlineMedium,
                    color = colors.textPrimary
                )
                TextButton(
                    onClick = onCreatePlaylist,
                    modifier = Modifier.heightIn(min = 44.dp)
                ) {
                    Icon(
                        Icons.Outlined.Add,
                        contentDescription = null,
                        tint = colors.primaryAccent,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("New playlist", color = colors.primaryAccent)
                }
            }
        }

        item(key = "collection_tiles") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = MusifySpacing.md, vertical = MusifySpacing.xs),
                verticalArrangement = Arrangement.spacedBy(MusifySpacing.sm)
            ) {
                LibraryCollectionTile(
                    title = "Liked Songs",
                    subtitle = "${state.likedTracks.size} songs",
                    collageUrls = likedArtworks,
                    fallbackIcon = Icons.Outlined.Favorite,
                    onClick = { onOpenSection(LibrarySection.LIKED) },
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(MusifySpacing.sm)
                ) {
                    LibraryCollectionTile(
                        title = "Downloads",
                        subtitle = if (state.completedDownloadsCount > 0) {
                            "${state.completedDownloadsCount} offline · ${formatBytesMb(state.totalDownloadedBytes)}"
                        } else if (state.downloads.any { it.status == DownloadStatus.DOWNLOADING || it.status == DownloadStatus.WAITING }) {
                            "Downloading..."
                        } else {
                            "Offline music"
                        },
                        collageUrls = downloadArtworks,
                        fallbackIcon = Icons.Outlined.Download,
                        onClick = { onOpenSection(LibrarySection.DOWNLOADS) },
                        modifier = Modifier.weight(1f)
                    )
                    LibraryCollectionTile(
                        title = "Local Music",
                        subtitle = when {
                            !state.hasLocalPermission -> "Grant audio access"
                            state.isScanningLocal -> "Scanning..."
                            else -> "${state.localTracks.size} device tracks"
                        },
                        collageUrls = localArtworks,
                        fallbackIcon = Icons.Outlined.Folder,
                        onClick = { onOpenSection(LibrarySection.LOCAL_MUSIC) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
            Spacer(modifier = Modifier.height(MusifySpacing.sm))
        }

        item(key = "playlists_header") {
            MusifySectionHeader(
                title = "Playlists",
                subtitle = if (state.standardPlaylists.isNotEmpty()) {
                    val c = state.standardPlaylists.size
                    if (c == 1) "1 playlist" else "$c playlists"
                } else null,
                actionLabel = "Create",
                onActionClick = onCreatePlaylist
            )
        }

        if (state.standardPlaylists.isEmpty()) {
            item(key = "playlists_empty") {
                MusifyEmptyState(
                    title = "No playlists yet",
                    message = "Create a playlist and its cover artwork will build automatically from your tracks.",
                    actionLabel = "Create playlist",
                    onActionClick = onCreatePlaylist
                )
            }
        } else {
            items(state.standardPlaylists.chunked(2), key = { row -> "pl_row_${row.first().id}" }) { rowPlaylists ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = MusifySpacing.md, vertical = MusifySpacing.xs),
                    horizontalArrangement = Arrangement.spacedBy(MusifySpacing.md)
                ) {
                    for (pl in rowPlaylists) {
                        PlaylistArtworkGridItem(
                            playlist = pl,
                            onClick = { onOpenPlaylist(pl) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                    if (rowPlaylists.size == 1) {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }
        }

        item(key = "local_playlists_header") {
            Spacer(modifier = Modifier.height(MusifySpacing.sm))
            MusifySectionHeader(
                title = "Local Playlists",
                subtitle = "Works offline with device audio",
                actionLabel = "New local",
                onActionClick = onCreateLocalPlaylist
            )
        }

        if (state.localPlaylists.isEmpty()) {
            item(key = "local_pl_empty") {
                Text(
                    text = "Create a local playlist for MP3, M4A, or FLAC files stored on your device.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onOpenSection(LibrarySection.LOCAL_MUSIC) }
                        .padding(horizontal = MusifySpacing.md, vertical = MusifySpacing.xs)
                )
            }
        } else {
            items(state.localPlaylists.chunked(2), key = { row -> "lpl_row_${row.first().id}" }) { rowPlaylists ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = MusifySpacing.md, vertical = MusifySpacing.xs),
                    horizontalArrangement = Arrangement.spacedBy(MusifySpacing.md)
                ) {
                    for (pl in rowPlaylists) {
                        PlaylistArtworkGridItem(
                            playlist = pl,
                            onClick = { onOpenPlaylist(pl) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                    if (rowPlaylists.size == 1) {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }
        }

        if (state.savedAlbums.isNotEmpty()) {
            item(key = "albums_header") {
                Spacer(modifier = Modifier.height(MusifySpacing.sm))
                MusifySectionHeader(
                    title = "Albums",
                    subtitle = "${state.savedAlbums.size} saved"
                )
            }
            items(state.savedAlbums.chunked(2), key = { row -> "alb_row_${row.first().id}" }) { rowAlbums ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = MusifySpacing.md, vertical = MusifySpacing.xs),
                    horizontalArrangement = Arrangement.spacedBy(MusifySpacing.md)
                ) {
                    for (album in rowAlbums) {
                        AlbumArtworkGridItem(
                            album = album,
                            onClick = { onOpenAlbum(album) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                    if (rowAlbums.size == 1) {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }
        }

        if (state.followedArtists.isNotEmpty()) {
            item(key = "artists_header") {
                Spacer(modifier = Modifier.height(MusifySpacing.sm))
                MusifySectionHeader(
                    title = "Artists",
                    subtitle = "${state.followedArtists.size} followed"
                )
            }
            item(key = "artists_row") {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = MusifySpacing.md, vertical = MusifySpacing.xs),
                    horizontalArrangement = Arrangement.spacedBy(MusifySpacing.md)
                ) {
                    items(state.followedArtists, key = { "art_${it.id}" }) { artist ->
                        Column(
                            modifier = Modifier
                                .width(104.dp)
                                .clip(RoundedCornerShape(MusifyRadii.control))
                                .clickable { onOpenArtist(artist) }
                                .padding(vertical = MusifySpacing.xxs),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            MusifyArtwork(
                                imageUrl = artist.artwork.bestForThumbnail(),
                                contentDescription = artist.name,
                                size = 88.dp,
                                cornerRadius = 44.dp
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = artist.name,
                                style = MaterialTheme.typography.titleSmall,
                                color = colors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LibraryCollectionTile(
    title: String,
    subtitle: String,
    collageUrls: List<String>,
    fallbackIcon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MusifyThemeTokens.colors
    Row(
        modifier = modifier
            .heightIn(min = 64.dp)
            .clip(RoundedCornerShape(MusifyRadii.artwork))
            .background(colors.surface)
            .clickable(onClick = onClick)
            .padding(MusifySpacing.xs),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (collageUrls.isNotEmpty()) {
            MusifyArtwork(
                imageUrl = if (collageUrls.size >= 4) null else collageUrls.first(),
                collageUrls = collageUrls,
                contentDescription = title,
                size = 48.dp,
                cornerRadius = MusifyRadii.artwork
            )
        } else {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(MusifyRadii.artwork))
                    .background(colors.surfaceElevated),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = fallbackIcon,
                    contentDescription = null,
                    tint = colors.primaryAccent,
                    modifier = Modifier.size(22.dp)
                )
            }
        }
        Spacer(modifier = Modifier.width(MusifySpacing.sm))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun PlaylistArtworkGridItem(
    playlist: Playlist,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MusifyThemeTokens.colors
    val hasCustom = !playlist.customArtworkUri.isNullOrBlank()
    val effectiveUrls = if (hasCustom) emptyList() else playlist.trackArtworkUrls
    val coverUrl = when {
        hasCustom -> playlist.customArtworkUri
        effectiveUrls.size >= 4 -> null
        else -> playlist.artwork.bestForThumbnail() ?: effectiveUrls.firstOrNull()
    }
    val fallbackIcon = if (playlist.id == DOWNLOADED_PLAYLIST_ID) Icons.Outlined.DownloadDone else Icons.Outlined.LibraryMusic
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
    ) {
        MusifyArtwork(
            imageUrl = coverUrl,
            collageUrls = effectiveUrls,
            contentDescription = playlist.name,
            modifier = Modifier.fillMaxWidth().aspectRatio(1f),
            cornerRadius = 12.dp,
            isAlbumPlaceholder = false,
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
        val meta = buildString {
            append("${playlist.trackCount} ")
            append(if (playlist.trackCount == 1) "song" else "songs")
            if (playlist.isLocalOnly) append(" · Local")
        }
        Text(
            text = meta,
            style = MaterialTheme.typography.bodySmall,
            color = colors.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (!playlist.description.isNullOrBlank()) {
            Text(
                text = playlist.description!!,
                style = MaterialTheme.typography.labelSmall,
                color = colors.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun AlbumArtworkGridItem(
    album: Album,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MusifyThemeTokens.colors
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(MusifyRadii.artwork))
            .clickable(onClick = onClick)
    ) {
        MusifyArtwork(
            imageUrl = album.artwork.bestForThumbnail(),
            contentDescription = album.title,
            modifier = Modifier.fillMaxWidth().aspectRatio(1f),
            cornerRadius = MusifyRadii.artwork,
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
        val subtitle = buildList {
            add(album.artistName)
            album.releaseDate?.take(4)?.takeIf { it.isNotBlank() }?.let { add(it) }
        }.joinToString(" · ")
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = colors.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun CollectionTrackListView(
    title: String,
    subtitle: String,
    tracks: List<Track>,
    emptyTitle: String,
    emptyMessage: String,
    currentTrackId: String?,
    isPlaying: Boolean,
    likedIds: Set<String>,
    bottomContentPadding: PaddingValues,
    onBack: () -> Unit,
    onPlayAll: () -> Unit,
    onShuffle: () -> Unit,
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
        item(key = "col_top") {
            Row(
                modifier = Modifier.fillMaxWidth().padding(MusifySpacing.xs),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back", tint = colors.textPrimary)
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleLarge, color = colors.textPrimary)
                    Text(subtitle, style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
                }
            }
            if (tracks.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = MusifySpacing.md, vertical = MusifySpacing.xs),
                    horizontalArrangement = Arrangement.spacedBy(MusifySpacing.sm)
                ) {
                    MusifyPrimaryButton(label = "Play all", onClick = onPlayAll, modifier = Modifier.weight(1f))
                    MusifySecondaryButton(label = "Shuffle", onClick = onShuffle, modifier = Modifier.weight(1f))
                }
            }
            HorizontalDivider(color = colors.border, thickness = 0.5.dp)
        }

        if (tracks.isEmpty()) {
            item(key = "col_empty") {
                MusifyEmptyState(title = emptyTitle, message = emptyMessage)
            }
        } else {
            items(tracks, key = { "col_${it.id}" }) { track ->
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

private enum class DownloadFilterTab(val label: String) {
    ALL("All"),
    ACTIVE("Active"),
    PAUSED("Paused"),
    COMPLETED("Completed"),
    FAILED("Failed")
}

@Composable
private fun DownloadsSectionView(
    downloads: List<DownloadRecord>,
    downloadedTracks: List<Track>,
    totalBytes: Long,
    currentTrackId: String?,
    isPlaying: Boolean,
    bottomContentPadding: PaddingValues,
    onBack: () -> Unit,
    onPlayAll: () -> Unit,
    onShuffle: () -> Unit,
    onPlayTrack: (Track) -> Unit,
    onPause: (String) -> Unit,
    onResume: (String) -> Unit,
    onCancel: (String) -> Unit,
    onRetry: (String) -> Unit,
    onRetryAll: () -> Unit,
    onVerifyFiles: () -> Unit,
    onDelete: (String) -> Unit,
    onMoreClick: (Track) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MusifyThemeTokens.colors
    var selectedTab by rememberSaveable { mutableStateOf(DownloadFilterTab.ALL) }
    val filteredDownloads = remember(downloads, selectedTab) {
        when (selectedTab) {
            DownloadFilterTab.ALL -> downloads
            DownloadFilterTab.ACTIVE -> downloads.filter {
                it.status == DownloadStatus.DOWNLOADING || it.status == DownloadStatus.WAITING || it.status == DownloadStatus.RESOLVING
            }
            DownloadFilterTab.PAUSED -> downloads.filter { it.status == DownloadStatus.PAUSED }
            DownloadFilterTab.COMPLETED -> downloads.filter { it.status == DownloadStatus.DOWNLOADED }
            DownloadFilterTab.FAILED -> downloads.filter {
                it.status == DownloadStatus.FAILED || it.status == DownloadStatus.UNAVAILABLE || it.status == DownloadStatus.CANCELLED
            }
        }
    }
    val hasRetryable = remember(downloads) {
        downloads.any { it.status == DownloadStatus.FAILED || it.status == DownloadStatus.PAUSED }
    }
    LazyColumn(
        modifier = modifier.fillMaxSize().background(colors.background),
        contentPadding = PaddingValues(
            top = bottomContentPadding.calculateTopPadding(),
            bottom = bottomContentPadding.calculateBottomPadding() + MusifySpacing.lg
        )
    ) {
        item(key = "dl_top") {
            Row(
                modifier = Modifier.fillMaxWidth().padding(MusifySpacing.xs),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back", tint = colors.textPrimary)
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text("Download Manager", style = MaterialTheme.typography.titleLarge, color = colors.textPrimary)
                    Text(
                        text = if (downloadedTracks.isNotEmpty()) {
                            val noun = if (downloadedTracks.size == 1) "track" else "tracks"
                            "${downloadedTracks.size} $noun offline · ${formatBytesMb(totalBytes)}"
                        } else {
                            "Offline tracks saved for playback without internet"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary
                    )
                }
            }
            if (downloadedTracks.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = MusifySpacing.md, vertical = MusifySpacing.xs),
                    horizontalArrangement = Arrangement.spacedBy(MusifySpacing.sm)
                ) {
                    MusifyPrimaryButton(label = "Play offline", onClick = onPlayAll, modifier = Modifier.weight(1f))
                    MusifySecondaryButton(label = "Shuffle", onClick = onShuffle, modifier = Modifier.weight(1f))
                }
            }
            if (downloads.isNotEmpty()) {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = MusifySpacing.md, vertical = MusifySpacing.xs),
                    horizontalArrangement = Arrangement.spacedBy(MusifySpacing.xs)
                ) {
                    items(DownloadFilterTab.entries, key = { it.name }) { tab ->
                        val active = selectedTab == tab
                        Surface(
                            modifier = Modifier.clip(CircleShape).clickable { selectedTab = tab },
                            shape = CircleShape,
                            color = if (active) colors.textPrimary else colors.surface,
                            border = if (active) null else BorderStroke(0.8.dp, colors.border)
                        ) {
                            Text(
                                text = tab.label,
                                style = MaterialTheme.typography.labelLarge.copy(
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium
                                ),
                                color = if (active) colors.background else colors.textSecondary,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = MusifySpacing.md, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(MusifySpacing.sm)
                ) {
                    TextButton(onClick = onVerifyFiles) {
                        Text("Verify files", color = colors.primaryAccent)
                    }
                    if (hasRetryable) {
                        TextButton(onClick = onRetryAll) {
                            Text("Retry failed", color = colors.textPrimary)
                        }
                    }
                }
            }
            HorizontalDivider(color = colors.border, thickness = 0.5.dp)
        }

        if (downloads.isEmpty()) {
            item(key = "dl_empty") {
                MusifyEmptyState(
                    title = "No downloaded music yet",
                    message = "Tracks from sources that explicitly allow offline downloads (such as Free To Use, Jamendo Creative Commons, Internet Archive, or Audius downloadable tracks) can be saved here for offline playback."
                )
            }
        } else if (filteredDownloads.isEmpty()) {
            item(key = "dl_tab_empty") {
                MusifyEmptyState(
                    title = "No ${selectedTab.label.lowercase()} downloads",
                    message = "Switch tabs above to view other download states."
                )
            }
        } else {
            items(filteredDownloads, key = { "dl_${it.track.id}" }) { record ->
                DownloadRecordRow(
                    record = record,
                    isCurrentTrack = currentTrackId == record.track.id,
                    isPlaying = currentTrackId == record.track.id && isPlaying,
                    onPlay = { onPlayTrack(record.track) },
                    onPause = { onPause(record.track.id) },
                    onResume = { onResume(record.track.id) },
                    onCancel = { onCancel(record.track.id) },
                    onRetry = { onRetry(record.track.id) },
                    onDelete = { onDelete(record.track.id) },
                    onMoreClick = { onMoreClick(record.track) }
                )
            }
        }
    }
}

@Composable
private fun DownloadRecordRow(
    record: DownloadRecord,
    isCurrentTrack: Boolean,
    isPlaying: Boolean,
    onPlay: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
    onDelete: () -> Unit,
    onMoreClick: () -> Unit
) {
    val colors = MusifyThemeTokens.colors
    val track = record.track
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = record.status == DownloadStatus.DOWNLOADED, onClick = onPlay)
            .padding(horizontal = MusifySpacing.md, vertical = MusifySpacing.xs)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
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
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontWeight = if (isCurrentTrack) FontWeight.SemiBold else FontWeight.Medium
                    ),
                    color = if (isCurrentTrack) colors.primaryAccent else colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val statusText = when (record.status) {
                    DownloadStatus.RESOLVING -> "${track.artistName} · Resolving audio..."
                    DownloadStatus.WAITING -> "${track.artistName} · Waiting..."
                    DownloadStatus.DOWNLOADING -> if (record.isIndeterminate) {
                        "${track.artistName} · Downloading..."
                    } else {
                        "${track.artistName} · Downloading ${record.progressPercent}%"
                    }
                    DownloadStatus.PAUSED -> if (record.progressPercent > 0) {
                        "${track.artistName} · Paused (${record.progressPercent}%)"
                    } else {
                        "${track.artistName} · Download paused"
                    }
                    DownloadStatus.DOWNLOADED -> {
                        val sizePart = if (record.totalBytes > 0L) " · ${formatBytesMb(record.totalBytes)}" else ""
                        "${track.artistName}$sizePart" + if (isCurrentTrack && isPlaying) " · Playing" else ""
                    }
                    DownloadStatus.FAILED -> record.errorMessage ?: "Download failed — tap to retry"
                    DownloadStatus.CANCELLED -> "${track.artistName} · Cancelled"
                    DownloadStatus.UNAVAILABLE -> record.errorMessage ?: "Offline download unavailable"
                    DownloadStatus.NOT_DOWNLOADED -> track.artistName
                }
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (record.status == DownloadStatus.FAILED) colors.error else colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            MusifyDownloadButton(
                status = record.status,
                progressPercent = record.progressPercent,
                isIndeterminate = record.isIndeterminate,
                isDownloadable = track.isDownloadable && !track.isPreviewOnly,
                sourceType = track.sourceType,
                onDownloadClick = onRetry,
                onPauseClick = onPause,
                onResumeClick = onResume,
                onRetryClick = onRetry,
                onCancelClick = onCancel,
                onDownloadedClick = onPlay,
                size = 44.dp,
                iconSize = 22.dp
            )
            when (record.status) {
                DownloadStatus.RESOLVING,
                DownloadStatus.WAITING,
                DownloadStatus.DOWNLOADING,
                DownloadStatus.PAUSED -> {
                    IconButton(onClick = onCancel) {
                        Icon(Icons.Outlined.Close, contentDescription = "Cancel download", tint = colors.textSecondary)
                    }
                }
                DownloadStatus.FAILED, DownloadStatus.UNAVAILABLE, DownloadStatus.CANCELLED -> {
                    IconButton(onClick = onDelete) {
                        Icon(Icons.Outlined.DeleteOutline, contentDescription = "Remove item", tint = colors.textSecondary)
                    }
                }
                DownloadStatus.DOWNLOADED -> {
                    IconButton(onClick = onDelete) {
                        Icon(Icons.Outlined.DeleteOutline, contentDescription = "Delete download", tint = colors.textSecondary)
                    }
                    IconButton(onClick = onMoreClick) {
                        Icon(Icons.Outlined.MoreVert, contentDescription = "Track options", tint = colors.textPrimary)
                    }
                }
                DownloadStatus.NOT_DOWNLOADED -> {}
            }
        }
        if (record.status == DownloadStatus.DOWNLOADING) {
            Spacer(modifier = Modifier.height(6.dp))
            if (record.isIndeterminate) {
                androidx.compose.material3.LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().height(2.dp),
                    color = colors.primaryAccent,
                    trackColor = colors.surfaceElevated
                )
            } else {
                val fraction = (record.progressPercent / 100f).coerceIn(0.02f, 1f)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp)
                        .background(colors.surfaceElevated)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(fraction)
                            .height(2.dp)
                            .background(colors.primaryAccent)
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        HorizontalDivider(color = colors.border, thickness = 0.5.dp)
    }
}

@Composable
private fun LocalMusicSectionView(
    localTracks: List<Track>,
    localPlaylists: List<Playlist>,
    hasPermission: Boolean,
    isScanning: Boolean,
    localError: String?,
    currentTrackId: String?,
    isPlaying: Boolean,
    likedIds: Set<String>,
    bottomContentPadding: PaddingValues,
    onBack: () -> Unit,
    onRequestPermission: () -> Unit,
    onRescan: () -> Unit,
    onCreateLocalPlaylist: () -> Unit,
    onOpenLocalPlaylist: (Playlist) -> Unit,
    onPlayAll: () -> Unit,
    onShuffle: () -> Unit,
    onPlayTrack: (Track) -> Unit,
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
        item(key = "loc_top") {
            Row(
                modifier = Modifier.fillMaxWidth().padding(MusifySpacing.xs),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back", tint = colors.textPrimary)
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text("Local Music", style = MaterialTheme.typography.titleLarge, color = colors.textPrimary)
                    Text(
                        text = if (hasPermission) "${localTracks.size} device tracks" else "Permission required",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary
                    )
                }
                IconButton(onClick = onCreateLocalPlaylist) {
                    Icon(Icons.Outlined.Add, contentDescription = "New local playlist", tint = colors.primaryAccent)
                }
                IconButton(onClick = onRescan) {
                    Icon(Icons.Outlined.Refresh, contentDescription = "Rescan device audio", tint = colors.textSecondary)
                }
            }
            HorizontalDivider(color = colors.border, thickness = 0.5.dp)
        }

        if (localPlaylists.isNotEmpty()) {
            item(key = "loc_pl_header") {
                MusifySectionHeader(
                    title = "Local Playlists",
                    actionLabel = "New",
                    onActionClick = onCreateLocalPlaylist
                )
            }
            item(key = "loc_pl_row") {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = MusifySpacing.md, vertical = MusifySpacing.xs),
                    horizontalArrangement = Arrangement.spacedBy(MusifySpacing.sm)
                ) {
                    items(localPlaylists, key = { "loc_pl_${it.id}" }) { pl ->
                        Box(modifier = Modifier.width(132.dp)) {
                            PlaylistArtworkGridItem(
                                playlist = pl,
                                onClick = { onOpenLocalPlaylist(pl) }
                            )
                        }
                    }
                }
            }
        }

        when {
            !hasPermission -> {
                item(key = "loc_perm") {
                    MusifyEmptyState(
                        title = "Allow device audio access",
                        message = "MUSIFY uses read-only audio access to find MP3, M4A, WAV, or FLAC songs stored on this device for offline playback and local playlists. Unrelated folders are never scanned.",
                        actionLabel = "Grant audio access",
                        onActionClick = onRequestPermission
                    )
                }
            }
            isScanning -> {
                item(key = "loc_scan") {
                    MusifyLoadingState("Scanning device audio files...")
                }
            }
            localError != null -> {
                item(key = "loc_err") {
                    MusifyErrorState(localError, onRescan)
                }
            }
            localTracks.isEmpty() -> {
                item(key = "loc_empty") {
                    MusifyEmptyState(
                        title = "No local audio files found",
                        message = "Copy audio files into Music or Downloads on this device, then tap Rescan.",
                        actionLabel = "Rescan",
                        onActionClick = onRescan
                    )
                }
            }
            else -> {
                item(key = "loc_actions") {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = MusifySpacing.md, vertical = MusifySpacing.sm),
                        horizontalArrangement = Arrangement.spacedBy(MusifySpacing.sm)
                    ) {
                        MusifyPrimaryButton(label = "Play all", onClick = onPlayAll, modifier = Modifier.weight(1f))
                        MusifySecondaryButton(label = "Shuffle", onClick = onShuffle, modifier = Modifier.weight(1f))
                    }
                }
                items(localTracks, key = { "loc_trk_${it.id}" }) { track ->
                    MusifyTrackRow(
                        track = track,
                        isCurrentTrack = currentTrackId == track.id,
                        isPlaying = currentTrackId == track.id && isPlaying,
                        isLiked = track.id in likedIds,
                        onClick = { onPlayTrack(track) },
                        onLikeClick = { onLikeClick(track) },
                        onMoreClick = { onMoreClick(track) }
                    )
                }
            }
        }
    }
}

@Composable
private fun UserPlaylistDetailView(
    playlist: Playlist,
    savedPlaybackState: PlaylistPlaybackState?,
    isPlaylistRadioActive: Boolean,
    downloadsMap: Map<String, DownloadRecord>,
    feedbackMessage: String?,
    currentTrackId: String?,
    isPlaying: Boolean,
    likedIds: Set<String>,
    bottomContentPadding: PaddingValues,
    onBack: () -> Unit,
    onRename: () -> Unit,
    onPickArtwork: (() -> Unit)?,
    onClearCustomArtwork: (() -> Unit)?,
    onDelete: () -> Unit,
    onAddSongs: () -> Unit,
    onPlayAll: (List<Track>) -> Unit,
    onShuffle: (List<Track>) -> Unit,
    onResume: () -> Unit,
    onTogglePlaylistRadio: () -> Unit,
    onAddPlaylistToQueue: (List<Track>) -> Unit,
    onDownloadAll: () -> Unit,
    onCancelActiveDownloads: () -> Unit,
    onSelectSort: (PlaylistSortOption) -> Unit,
    onDismissFeedback: () -> Unit,
    onPlayTrack: (Track, List<Track>) -> Unit,
    onDownloadTrack: (Track) -> Unit,
    onPauseDownload: (String) -> Unit,
    onResumeDownload: (String) -> Unit,
    onCancelDownload: (String) -> Unit,
    onMoveTrack: (Int, Int) -> Unit,
    onRemoveTrack: (Track) -> Unit,
    onMoreClick: (Track) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MusifyThemeTokens.colors
    val sortOption = savedPlaybackState?.sortOption ?: PlaylistSortOption.CUSTOM
    val sortedTracks = remember(playlist.tracks, sortOption) {
        when (sortOption) {
            PlaylistSortOption.CUSTOM -> playlist.tracks
            PlaylistSortOption.TITLE_ASC -> playlist.tracks.sortedBy { it.displayTitle.lowercase() }
            PlaylistSortOption.TITLE_DESC -> playlist.tracks.sortedByDescending { it.displayTitle.lowercase() }
            PlaylistSortOption.ARTIST -> playlist.tracks.sortedBy { it.artistName.lowercase() }
            PlaylistSortOption.ALBUM -> playlist.tracks.sortedBy { (it.albumName ?: "").lowercase() }
            PlaylistSortOption.RECENTLY_ADDED -> playlist.tracks.asReversed()
            PlaylistSortOption.DURATION -> playlist.tracks.sortedByDescending { it.fullDurationMs ?: it.durationMs }
        }
    }
    val resumableTrack = savedPlaybackState?.lastTrackId?.let { id ->
        playlist.tracks.firstOrNull { it.id == id }
    }
    val isCustomOrder = sortOption == PlaylistSortOption.CUSTOM
    var sortMenuExpanded by remember { mutableStateOf(false) }

    val downloadableCount = playlist.tracks.count { it.isDownloadable }
    val downloadedCount = playlist.tracks.count { downloadsMap[it.id]?.status == DownloadStatus.DOWNLOADED }
    val activeDownloadCount = playlist.tracks.count { t ->
        val st = downloadsMap[t.id]?.status
        st == DownloadStatus.WAITING || st == DownloadStatus.DOWNLOADING || st == DownloadStatus.RESOLVING
    }
    val failedDownloadCount = playlist.tracks.count { downloadsMap[it.id]?.status == DownloadStatus.FAILED }
    val unavailableCount = (playlist.tracks.size - downloadableCount).coerceAtLeast(0)

    LaunchedEffect(feedbackMessage) {
        if (!feedbackMessage.isNullOrBlank()) {
            delay(3_200L)
            onDismissFeedback()
        }
    }

    val rowHeightPx = with(LocalDensity.current) { 68.dp.toPx() }
    var draggingTrackId by remember { mutableStateOf<String?>(null) }
    var dragOffsetY by remember { mutableFloatStateOf(0f) }

    val isDownloadedPlaylist = playlist.id == DOWNLOADED_PLAYLIST_ID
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
        label = "lib_playlist_swatch"
    )
    val washTopColor = animatedSwatch.copy(alpha = if (colors.isDark) 0.38f else 0.24f)
    val coverUrl = when {
        hasCustom -> playlist.customArtworkUri
        effectiveUrls.size >= 4 -> null
        else -> playlist.artwork.bestForFullScreen() ?: effectiveUrls.firstOrNull()
    }
    val fallbackIcon = if (isDownloadedPlaylist) Icons.Outlined.DownloadDone else Icons.Outlined.LibraryMusic

    LazyColumn(
        modifier = modifier.fillMaxSize().background(colors.background),
        contentPadding = PaddingValues(
            top = bottomContentPadding.calculateTopPadding(),
            bottom = bottomContentPadding.calculateBottomPadding() + MusifySpacing.lg
        )
    ) {
        item(key = "upd_header_wash") {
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
                    modifier = Modifier.fillMaxWidth().padding(MusifySpacing.xs),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back", tint = colors.textPrimary)
                    }
                    Spacer(modifier = Modifier.weight(1f))
                    if (onPickArtwork != null) {
                        IconButton(onClick = onPickArtwork) {
                            Icon(Icons.Outlined.Image, contentDescription = "Change playlist artwork", tint = colors.textSecondary)
                        }
                    }
                    if (onClearCustomArtwork != null) {
                        IconButton(onClick = onClearCustomArtwork) {
                            Icon(Icons.Outlined.Restore, contentDescription = "Use song collage artwork", tint = colors.textSecondary)
                        }
                    }
                    if (!isDownloadedPlaylist) {
                        IconButton(onClick = onRename) {
                            Icon(Icons.Outlined.Edit, contentDescription = "Rename", tint = colors.textSecondary)
                        }
                        IconButton(onClick = onDelete) {
                            Icon(Icons.Outlined.DeleteOutline, contentDescription = "Delete playlist", tint = colors.textSecondary)
                        }
                    }
                }
                Column(modifier = Modifier.fillMaxWidth().padding(horizontal = MusifySpacing.md, vertical = MusifySpacing.xs)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        MusifyArtwork(
                            imageUrl = coverUrl,
                            collageUrls = effectiveUrls,
                            contentDescription = playlist.name,
                            size = 112.dp,
                            cornerRadius = 12.dp,
                            fallbackIcon = fallbackIcon
                        )
                        Spacer(modifier = Modifier.width(MusifySpacing.md))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(playlist.name, style = MaterialTheme.typography.headlineSmall, color = colors.textPrimary)
                            Spacer(modifier = Modifier.height(4.dp))
                            val subtitle = buildString {
                                append("${playlist.trackCount} ")
                                append(if (playlist.trackCount == 1) "song" else "songs")
                                append(" · ${playlist.ownerName}")
                            }
                            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = colors.textSecondary)
                            if (!playlist.description.isNullOrBlank()) {
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(playlist.description!!, style = MaterialTheme.typography.bodySmall, color = colors.textMuted)
                            }
                        }
                    }

                    if (resumableTrack != null) {
                        Spacer(modifier = Modifier.height(MusifySpacing.sm))
                        val savedPos = savedPlaybackState.lastPositionMs
                        val resumeSubtitle = if (savedPos > 5_000L) {
                            "${resumableTrack.displayTitle} · ${formatDurationMs(savedPos)}"
                        } else {
                            resumableTrack.displayTitle
                        }
                        Surface(
                            onClick = onResume,
                            shape = RoundedCornerShape(MusifyRadii.control),
                            color = colors.surface.copy(alpha = 0.9f),
                            border = BorderStroke(0.6.dp, colors.border),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = MusifySpacing.sm, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Outlined.PlayArrow, contentDescription = null, tint = animatedSwatch, modifier = Modifier.size(20.dp))
                                Spacer(modifier = Modifier.width(MusifySpacing.xs))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("Resume last song", style = MaterialTheme.typography.labelMedium, color = animatedSwatch)
                                    Text(resumeSubtitle, style = MaterialTheme.typography.bodySmall, color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                Text("Resume", style = MaterialTheme.typography.labelLarge, color = animatedSwatch)
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(MusifySpacing.md))
                    Row(horizontalArrangement = Arrangement.spacedBy(MusifySpacing.sm)) {
                        MusifyPrimaryButton(
                            label = "Play all",
                            onClick = { onPlayAll(sortedTracks) },
                            enabled = sortedTracks.isNotEmpty(),
                            modifier = Modifier.weight(1f),
                            containerColor = animatedSwatch,
                            contentColor = contrastOnArtworkColor(animatedSwatch)
                        )
                        MusifySecondaryButton(
                            label = "Shuffle",
                            onClick = { onShuffle(sortedTracks) },
                            enabled = sortedTracks.isNotEmpty(),
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }
        item(key = "upd_actions") {
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = MusifySpacing.md, vertical = MusifySpacing.xs)) {

                Spacer(modifier = Modifier.height(MusifySpacing.xs))
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(MusifySpacing.xs),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    item(key = "act_radio") {
                        Surface(
                            onClick = onTogglePlaylistRadio,
                            enabled = playlist.tracks.isNotEmpty(),
                            shape = RoundedCornerShape(MusifyRadii.control),
                            color = if (isPlaylistRadioActive) colors.primaryAccent.copy(alpha = 0.16f) else colors.surface,
                            border = BorderStroke(
                                1.dp,
                                if (isPlaylistRadioActive) colors.primaryAccent else colors.border
                            )
                        ) {
                            Row(
                                modifier = Modifier.heightIn(min = 40.dp).padding(horizontal = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    Icons.Outlined.Radio,
                                    contentDescription = null,
                                    tint = if (isPlaylistRadioActive) colors.primaryAccent else colors.textPrimary,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = if (isPlaylistRadioActive) "Radio on" else "Playlist Radio",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = if (isPlaylistRadioActive) colors.primaryAccent else colors.textPrimary
                                )
                            }
                        }
                    }
                    item(key = "act_queue") {
                        Surface(
                            onClick = { onAddPlaylistToQueue(sortedTracks) },
                            enabled = sortedTracks.isNotEmpty(),
                            shape = RoundedCornerShape(MusifyRadii.control),
                            color = colors.surface,
                            border = BorderStroke(1.dp, colors.border)
                        ) {
                            Row(
                                modifier = Modifier.heightIn(min = 40.dp).padding(horizontal = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(Icons.AutoMirrored.Outlined.QueueMusic, contentDescription = null, tint = colors.textPrimary, modifier = Modifier.size(16.dp))
                                Text("Add to Queue", style = MaterialTheme.typography.labelLarge, color = colors.textPrimary)
                            }
                        }
                    }
                    if (!playlist.isLocalOnly && playlist.tracks.isNotEmpty()) {
                        item(key = "act_dl") {
                            Surface(
                                onClick = {
                                    if (activeDownloadCount > 0) onCancelActiveDownloads() else onDownloadAll()
                                },
                                shape = RoundedCornerShape(MusifyRadii.control),
                                color = colors.surface,
                                border = BorderStroke(1.dp, if (activeDownloadCount > 0) colors.primaryAccent else colors.border)
                            ) {
                                Row(
                                    modifier = Modifier.heightIn(min = 40.dp).padding(horizontal = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        imageVector = if (activeDownloadCount > 0) Icons.Outlined.Close else Icons.Outlined.Download,
                                        contentDescription = null,
                                        tint = if (activeDownloadCount > 0) colors.primaryAccent else colors.textPrimary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = when {
                                            activeDownloadCount > 0 -> "Cancel ($activeDownloadCount)"
                                            failedDownloadCount > 0 -> "Retry failed"
                                            else -> "Download All"
                                        },
                                        style = MaterialTheme.typography.labelLarge,
                                        color = if (activeDownloadCount > 0) colors.primaryAccent else colors.textPrimary
                                    )
                                }
                            }
                        }
                    }
                    item(key = "act_sort") {
                        Box {
                            Surface(
                                onClick = { sortMenuExpanded = true },
                                shape = RoundedCornerShape(MusifyRadii.control),
                                color = colors.surface,
                                border = BorderStroke(1.dp, colors.border)
                            ) {
                                Row(
                                    modifier = Modifier.heightIn(min = 40.dp).padding(horizontal = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(Icons.AutoMirrored.Outlined.Sort, contentDescription = null, tint = colors.textPrimary, modifier = Modifier.size(16.dp))
                                    Text(sortOption.label, style = MaterialTheme.typography.labelLarge, color = colors.textPrimary)
                                }
                            }
                            DropdownMenu(
                                expanded = sortMenuExpanded,
                                onDismissRequest = { sortMenuExpanded = false }
                            ) {
                                PlaylistSortOption.entries.forEach { opt ->
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = if (opt == sortOption) "✓ ${opt.label}" else opt.label,
                                                fontWeight = if (opt == sortOption) FontWeight.SemiBold else FontWeight.Normal
                                            )
                                        },
                                        onClick = {
                                            sortMenuExpanded = false
                                            onSelectSort(opt)
                                        }
                                    )
                                }
                            }
                        }
                    }
                }

                if (!playlist.isLocalOnly && playlist.tracks.isNotEmpty() && (downloadedCount > 0 || activeDownloadCount > 0 || failedDownloadCount > 0 || unavailableCount > 0)) {
                    Spacer(modifier = Modifier.height(6.dp))
                    val dlParts = buildList {
                        if (downloadedCount > 0) add("$downloadedCount saved offline")
                        if (activeDownloadCount > 0) add("$activeDownloadCount downloading")
                        if (failedDownloadCount > 0) add("$failedDownloadCount failed")
                        if (unavailableCount > 0) add("$unavailableCount unavailable")
                    }
                    Text(
                        text = dlParts.joinToString(" · "),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (failedDownloadCount > 0) colors.error else colors.textMuted
                    )
                }

                if (!feedbackMessage.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = feedbackMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.primaryAccent
                    )
                }

                Spacer(modifier = Modifier.height(MusifySpacing.xs))
                MusifySecondaryButton(
                    label = if (playlist.isLocalOnly) "Add local songs" else "Add songs",
                    onClick = onAddSongs,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            HorizontalDivider(color = colors.border, thickness = 0.5.dp, modifier = Modifier.padding(top = MusifySpacing.sm))
        }

        if (sortedTracks.isEmpty()) {
            item(key = "upd_empty") {
                MusifyEmptyState(
                    title = "Playlist is empty",
                    message = "Tap Add songs above or use the track menu on any song to add it here.",
                    actionLabel = if (playlist.isLocalOnly) "Add local songs" else "Add songs",
                    onActionClick = onAddSongs
                )
            }
        } else {
            itemsIndexed(sortedTracks, key = { _, t -> "updt_${t.id}" }) { index, track ->
                val isDragging = isCustomOrder && draggingTrackId == track.id
                val dl = downloadsMap[track.id]
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .zIndex(if (isDragging) 1f else 0f)
                        .graphicsLayer {
                            translationY = if (isDragging) dragOffsetY else 0f
                            shadowElevation = if (isDragging) 8f else 0f
                            scaleX = if (isDragging) 1.015f else 1f
                            scaleY = if (isDragging) 1.015f else 1f
                        }
                        .background(if (isDragging) colors.surfaceElevated else colors.background)
                        .then(
                            if (isDragging) Modifier.border(0.8.dp, colors.primaryAccent.copy(alpha = 0.7f)) else Modifier
                        )
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (isCustomOrder) {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .padding(start = 6.dp)
                                    .pointerInput(track.id) {
                                        detectVerticalDragGestures(
                                            onDragStart = {
                                                draggingTrackId = track.id
                                                dragOffsetY = 0f
                                            },
                                            onDragCancel = {
                                                draggingTrackId = null
                                                dragOffsetY = 0f
                                            },
                                            onDragEnd = {
                                                draggingTrackId = null
                                                dragOffsetY = 0f
                                            },
                                            onVerticalDrag = { change, dy ->
                                                change.consume()
                                                dragOffsetY += dy
                                                if (dragOffsetY > rowHeightPx && index < sortedTracks.lastIndex) {
                                                    onMoveTrack(index, index + 1)
                                                    dragOffsetY -= rowHeightPx
                                                } else if (dragOffsetY < -rowHeightPx && index > 0) {
                                                    onMoveTrack(index, index - 1)
                                                    dragOffsetY += rowHeightPx
                                                }
                                            }
                                        )
                                    }
                                    .semantics { contentDescription = "Drag to reorder ${track.displayTitle}" },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    Icons.Outlined.DragHandle,
                                    contentDescription = null,
                                    tint = if (isDragging) colors.primaryAccent else colors.textMuted,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                        Box(modifier = Modifier.weight(1f)) {
                            MusifyTrackRow(
                                track = track,
                                isCurrentTrack = currentTrackId == track.id,
                                isPlaying = currentTrackId == track.id && isPlaying,
                                isLiked = track.id in likedIds,
                                onClick = { if (!isDragging) onPlayTrack(track, sortedTracks) },
                                downloadStatus = dl?.status ?: DownloadStatus.NOT_DOWNLOADED,
                                downloadProgress = dl?.progressPercent ?: 0,
                                isDownloadIndeterminate = dl?.isIndeterminate == true,
                                onDownloadClick = { onDownloadTrack(track) },
                                onPauseDownloadClick = { onPauseDownload(track.id) },
                                onResumeDownloadClick = { onResumeDownload(track.id) },
                                onCancelDownloadClick = { onCancelDownload(track.id) },
                                onMoreClick = { onMoreClick(track) },
                                showDivider = false
                            )
                        }
                        if (isCustomOrder) {
                            IconButton(
                                onClick = { if (index > 0) onMoveTrack(index, index - 1) },
                                enabled = index > 0 && !isDragging,
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(
                                    Icons.Outlined.ArrowUpward,
                                    contentDescription = "Move up",
                                    tint = if (index > 0) colors.textSecondary else colors.textMuted,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                            IconButton(
                                onClick = { if (index < sortedTracks.lastIndex) onMoveTrack(index, index + 1) },
                                enabled = index < sortedTracks.lastIndex && !isDragging,
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(
                                    Icons.Outlined.ArrowDownward,
                                    contentDescription = "Move down",
                                    tint = if (index < sortedTracks.lastIndex) colors.textSecondary else colors.textMuted,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                        IconButton(onClick = { onRemoveTrack(track) }, enabled = !isDragging, modifier = Modifier.size(34.dp)) {
                            Icon(Icons.Outlined.Close, contentDescription = "Remove from playlist", tint = colors.textSecondary, modifier = Modifier.size(17.dp))
                        }
                    }
                    HorizontalDivider(color = colors.border, thickness = 0.5.dp, modifier = Modifier.padding(start = 76.dp, end = MusifySpacing.md))
                }
            }
        }
    }
}

@Composable
private fun SavedAlbumDetailView(
    album: Album,
    currentTrackId: String?,
    isPlaying: Boolean,
    likedIds: Set<String>,
    bottomContentPadding: PaddingValues,
    onBack: () -> Unit,
    onUnsaveAlbum: () -> Unit,
    onPlayAll: () -> Unit,
    onShuffle: () -> Unit,
    onDownloadAll: () -> Unit,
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
        item(key = "alb_top") {
            Row(
                modifier = Modifier.fillMaxWidth().padding(MusifySpacing.xs),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back", tint = colors.textPrimary)
                }
                TextButton(onClick = onUnsaveAlbum) {
                    Text("Remove album", color = colors.textSecondary)
                }
            }
        }
        item(key = "alb_header") {
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = MusifySpacing.md, vertical = MusifySpacing.xs)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    MusifyArtwork(
                        imageUrl = album.artwork.bestForFullScreen(),
                        contentDescription = album.title,
                        size = 112.dp,
                        cornerRadius = MusifyRadii.artwork,
                        isAlbumPlaceholder = true
                    )
                    Spacer(modifier = Modifier.width(MusifySpacing.md))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(album.title, style = MaterialTheme.typography.headlineSmall, color = colors.textPrimary)
                        Spacer(modifier = Modifier.height(4.dp))
                        val meta = buildList {
                            add(album.artistName)
                            album.releaseDate?.take(4)?.takeIf { it.isNotBlank() }?.let { add(it) }
                        }.joinToString(" · ")
                        Text(meta, style = MaterialTheme.typography.bodyMedium, color = colors.textSecondary)
                    }
                }
                if (album.tracks.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(MusifySpacing.md))
                    Row(horizontalArrangement = Arrangement.spacedBy(MusifySpacing.sm)) {
                        MusifyPrimaryButton(label = "Play all", onClick = onPlayAll, modifier = Modifier.weight(1f))
                        MusifySecondaryButton(label = "Shuffle", onClick = onShuffle, modifier = Modifier.weight(1f))
                    }
                    val downloadable = album.tracks.count { it.isDownloadable }
                    if (downloadable > 0) {
                        Spacer(modifier = Modifier.height(MusifySpacing.xs))
                        MusifySecondaryButton(
                            label = "Download eligible tracks ($downloadable)",
                            onClick = onDownloadAll,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
            HorizontalDivider(color = colors.border, thickness = 0.5.dp, modifier = Modifier.padding(top = MusifySpacing.sm))
        }
        if (album.tracks.isEmpty()) {
            item(key = "alb_empty") {
                MusifyEmptyState("No tracks loaded", "Tracks from this album will appear when available.")
            }
        } else {
            items(album.tracks, key = { "alb_trk_${it.id}" }) { track ->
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
private fun FollowedArtistDetailView(
    artist: Artist,
    tracks: List<Track>,
    isLoading: Boolean,
    currentTrackId: String?,
    isPlaying: Boolean,
    likedIds: Set<String>,
    bottomContentPadding: PaddingValues,
    onBack: () -> Unit,
    onUnfollow: () -> Unit,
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
        item(key = "art_top") {
            Row(
                modifier = Modifier.fillMaxWidth().padding(MusifySpacing.xs),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back", tint = colors.textPrimary)
                }
                MusifyArtwork(
                    imageUrl = artist.artwork.bestForThumbnail(),
                    contentDescription = artist.name,
                    size = 44.dp,
                    cornerRadius = 22.dp
                )
                Spacer(modifier = Modifier.width(MusifySpacing.sm))
                Text(artist.name, style = MaterialTheme.typography.titleMedium, color = colors.textPrimary, modifier = Modifier.weight(1f))
                TextButton(onClick = onUnfollow) {
                    Text("Unfollow", color = colors.textSecondary)
                }
            }
            HorizontalDivider(color = colors.border, thickness = 0.5.dp)
        }
        when {
            isLoading -> item(key = "art_loading") { MusifyLoadingState("Loading tracks...") }
            tracks.isEmpty() -> item(key = "art_empty") { MusifyEmptyState("No tracks found", "No streamable tracks available right now.") }
            else -> items(tracks, key = { "art_trk_${it.id}" }) { track ->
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
private fun AddTracksToPlaylistDialog(
    playlist: Playlist,
    availableTracks: List<Track>,
    existingTrackIds: Set<String>,
    onDismiss: () -> Unit,
    onAddTrack: (Track) -> Unit
) {
    val colors = MusifyThemeTokens.colors
    val remaining = availableTracks.filterNot { it.id in existingTrackIds }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surfaceElevated,
        title = {
            Text(
                text = if (playlist.isLocalOnly) "Add local songs" else "Add songs to ${playlist.name}",
                style = MaterialTheme.typography.titleLarge,
                color = colors.textPrimary
            )
        },
        text = {
            if (remaining.isEmpty()) {
                Text(
                    text = if (playlist.isLocalOnly) {
                        "All scanned local tracks are already in this playlist, or no local tracks were found."
                    } else {
                        "Play, download, or like songs first — or use the track menu on Search/Home to add any song here."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.textSecondary
                )
            } else {
                LazyColumn(modifier = Modifier.heightIn(max = 320.dp)) {
                    items(remaining, key = { "pick_${it.id}" }) { track ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onAddTrack(track) }
                                .padding(vertical = MusifySpacing.xs),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            MusifyArtwork(
                                imageUrl = track.artwork.bestForThumbnail(),
                                contentDescription = track.displayTitle,
                                size = 40.dp,
                                cornerRadius = MusifyRadii.artwork
                            )
                            Spacer(modifier = Modifier.width(MusifySpacing.sm))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(track.displayTitle, style = MaterialTheme.typography.bodyMedium, color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${track.artistName} · ${formatDurationMs(track.durationMs)}", style = MaterialTheme.typography.bodySmall, color = colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Icon(Icons.Outlined.Add, contentDescription = "Add", tint = colors.primaryAccent)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Done", color = colors.primaryAccent) }
        }
    )
}

@Composable
private fun PlaylistNameDialog(
    title: String,
    initialName: String,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    val colors = MusifyThemeTokens.colors
    var name by rememberSaveable(initialName) { mutableStateOf(initialName) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surfaceElevated,
        title = { Text(title, style = MaterialTheme.typography.titleLarge, color = colors.textPrimary) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Playlist name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            TextButton(
                onClick = { if (name.isNotBlank()) onConfirm(name.trim()) },
                enabled = name.isNotBlank()
            ) {
                Text(confirmLabel, color = colors.primaryAccent)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel", color = colors.textSecondary) }
        }
    )
}

private fun formatBytesMb(bytes: Long): String {
    if (bytes <= 0L) return "0 MB"
    val tenths = ((bytes * 10L) / (1024L * 1024L)).coerceAtLeast(1L)
    return "${tenths / 10}.${tenths % 10} MB"
}
