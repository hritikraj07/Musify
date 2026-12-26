package com.musify.feature.library

import com.musify.core.result.AppResult
import com.musify.domain.model.Album
import com.musify.domain.model.Artist
import com.musify.domain.model.DownloadRecord
import com.musify.domain.model.DownloadStatus
import com.musify.domain.model.Playlist
import com.musify.domain.model.PlaylistPlaybackState
import com.musify.domain.model.PlaylistSortOption
import com.musify.domain.model.Track
import com.musify.domain.repository.DownloadRepository
import com.musify.domain.repository.LibraryRepository
import com.musify.domain.repository.MusicCatalogRepository
import com.musify.domain.repository.PlaybackController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class LibrarySection {
    OVERVIEW,
    LIKED,
    PLAYLIST_DETAIL,
    ALBUM_DETAIL,
    ARTIST_DETAIL,
    DOWNLOADS,
    LOCAL_MUSIC
}

data class LibraryUiState(
    val activeSection: LibrarySection = LibrarySection.OVERVIEW,
    val likedTracks: List<Track> = emptyList(),
    val likedTrackIds: Set<String> = emptySet(),
    val playlists: List<Playlist> = emptyList(),
    val savedAlbums: List<Album> = emptyList(),
    val followedArtists: List<Artist> = emptyList(),
    val downloads: List<DownloadRecord> = emptyList(),
    val downloadsMap: Map<String, DownloadRecord> = emptyMap(),
    val totalDownloadedBytes: Long = 0L,
    val localTracks: List<Track> = emptyList(),
    val hasLocalPermission: Boolean = false,
    val isScanningLocal: Boolean = false,
    val localError: String? = null,
    val currentTrackId: String? = null,
    val isPlaying: Boolean = false,
    val openedPlaylistId: String? = null,
    val openedPlaylistPlaybackState: PlaylistPlaybackState? = null,
    val isPlaylistRadioActiveForOpened: Boolean = false,
    val playlistFeedbackMessage: String? = null,
    val openedAlbum: Album? = null,
    val openedArtist: Artist? = null,
    val artistTracks: List<Track> = emptyList(),
    val isLoadingArtistTracks: Boolean = false,
    val showCreatePlaylistDialog: Boolean = false,
    val createLocalPlaylistMode: Boolean = false,
    val renamingPlaylist: Playlist? = null,
    val addSongsToPlaylistTargetId: String? = null,
    val activeOptionsTrack: Track? = null,
    val addToPlaylistTrack: Track? = null
) {
    val standardPlaylists: List<Playlist>
        get() = playlists.filterNot { it.isLocalOnly }

    val localPlaylists: List<Playlist>
        get() = playlists.filter { it.isLocalOnly }

    val openedPlaylist: Playlist?
        get() = openedPlaylistId?.let { id -> playlists.firstOrNull { it.id == id } }

    val addSongsToPlaylistTarget: Playlist?
        get() = addSongsToPlaylistTargetId?.let { id -> playlists.firstOrNull { it.id == id } }

    val completedDownloadsCount: Int
        get() = downloads.count { it.status == DownloadStatus.DOWNLOADED }

    val downloadedTracks: List<Track>
        get() = downloads.filter { it.status == DownloadStatus.DOWNLOADED }.map { it.track }
}

class LibraryViewModel(
    private val libraryRepository: LibraryRepository,
    private val catalogRepository: MusicCatalogRepository,
    private val playbackController: PlaybackController,
    private val downloadRepository: DownloadRepository? = null
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var playlistStateJob: Job? = null

    private val _uiState = MutableStateFlow(LibraryUiState())
    val uiState: StateFlow<LibraryUiState> = _uiState.asStateFlow()

    init {
        observeLibrary()
        observeDownloads()
        refreshLocalAudioIfPermitted()
    }

    private fun observeLibrary() {
        scope.launch {
            combine(
                libraryRepository.observeLikedTracks(),
                libraryRepository.observeUserPlaylists(),
                libraryRepository.observeSavedAlbums(),
                libraryRepository.observeFollowedArtists()
            ) { liked, playlists, albums, artists ->
                _uiState.update {
                    it.copy(
                        likedTracks = liked,
                        likedTrackIds = liked.map { t -> t.id }.toSet(),
                        playlists = playlists,
                        savedAlbums = albums,
                        followedArtists = artists
                    )
                }
            }.collect {}
        }

        scope.launch {
            playbackController.playbackState.collect { playback ->
                _uiState.update { prev ->
                    prev.copy(
                        currentTrackId = playback.currentTrack?.id,
                        isPlaying = playback.isPlaying,
                        isPlaylistRadioActiveForOpened = playback.playlistRadioEnabled &&
                            prev.openedPlaylistId != null &&
                            playback.sourcePlaylistId == prev.openedPlaylistId
                    )
                }
            }
        }
    }

    private fun observeDownloads() {
        val repo = downloadRepository ?: return
        scope.launch {
            repo.observeDownloads().collect { records ->
                val bytes = repo.getTotalDownloadedBytes()
                _uiState.update {
                    it.copy(
                        downloads = records,
                        downloadsMap = records.associateBy { r -> r.track.id },
                        totalDownloadedBytes = bytes
                    )
                }
            }
        }
    }

    fun openSection(section: LibrarySection) {
        _uiState.update { it.copy(activeSection = section) }
        if (section == LibrarySection.LOCAL_MUSIC) {
            refreshLocalAudioIfPermitted()
        }
    }

    fun navigateBack() {
        playlistStateJob?.cancel()
        playlistStateJob = null
        _uiState.update {
            it.copy(
                activeSection = LibrarySection.OVERVIEW,
                openedPlaylistId = null,
                openedPlaylistPlaybackState = null,
                isPlaylistRadioActiveForOpened = false,
                playlistFeedbackMessage = null,
                openedAlbum = null,
                openedArtist = null,
                artistTracks = emptyList(),
                addSongsToPlaylistTargetId = null
            )
        }
    }

    fun refreshLocalAudioIfPermitted() {
        scope.launch {
            val granted = catalogRepository.hasLocalAudioPermission()
            _uiState.update { it.copy(hasLocalPermission = granted, localError = null) }
            if (granted) {
                _uiState.update { it.copy(isScanningLocal = true) }
                when (val res = catalogRepository.getLocalTracks()) {
                    is AppResult.Success -> _uiState.update {
                        it.copy(localTracks = res.data, isScanningLocal = false, localError = null)
                    }
                    is AppResult.Error -> _uiState.update {
                        it.copy(isScanningLocal = false, localError = res.error.message)
                    }
                }
            }
        }
    }

    fun openPlaylist(playlist: Playlist) {
        val pb = playbackController.playbackState.value
        _uiState.update {
            it.copy(
                openedPlaylistId = playlist.id,
                openedPlaylistPlaybackState = null,
                playlistFeedbackMessage = null,
                isPlaylistRadioActiveForOpened = pb.playlistRadioEnabled && pb.sourcePlaylistId == playlist.id,
                activeSection = LibrarySection.PLAYLIST_DETAIL
            )
        }
        playlistStateJob?.cancel()
        playlistStateJob = scope.launch {
            libraryRepository.observePlaylistPlaybackState(playlist.id).collect { saved ->
                _uiState.update { prev ->
                    if (prev.openedPlaylistId == playlist.id) {
                        prev.copy(openedPlaylistPlaybackState = saved)
                    } else {
                        prev
                    }
                }
            }
        }
    }

    fun closePlaylist() {
        navigateBack()
    }

    fun openAlbum(album: Album) {
        _uiState.update {
            it.copy(
                openedAlbum = album,
                activeSection = LibrarySection.ALBUM_DETAIL
            )
        }
        if (album.tracks.isEmpty()) {
            scope.launch {
                val res = catalogRepository.getPlaylistOrAlbumDetails(album.id)
                if (res is AppResult.Success && res.data.tracks.isNotEmpty()) {
                    _uiState.update { state ->
                        if (state.openedAlbum?.id == album.id) {
                            state.copy(openedAlbum = album.copy(tracks = res.data.tracks))
                        } else {
                            state
                        }
                    }
                }
            }
        }
    }

    fun openArtist(artist: Artist) {
        _uiState.update {
            it.copy(
                openedArtist = artist,
                artistTracks = emptyList(),
                isLoadingArtistTracks = true,
                activeSection = LibrarySection.ARTIST_DETAIL
            )
        }
        scope.launch {
            when (val res = catalogRepository.getArtistTracks(artist.id)) {
                is AppResult.Success -> _uiState.update {
                    it.copy(artistTracks = res.data, isLoadingArtistTracks = false)
                }
                is AppResult.Error -> _uiState.update {
                    it.copy(isLoadingArtistTracks = false)
                }
            }
        }
    }

    fun setShowCreatePlaylist(show: Boolean, isLocalOnly: Boolean = false) {
        _uiState.update {
            it.copy(
                showCreatePlaylistDialog = show,
                createLocalPlaylistMode = isLocalOnly
            )
        }
    }

    fun setRenamingPlaylist(playlist: Playlist?) {
        _uiState.update { it.copy(renamingPlaylist = playlist) }
    }

    fun setAddSongsToPlaylistTarget(playlist: Playlist?) {
        _uiState.update { it.copy(addSongsToPlaylistTargetId = playlist?.id) }
        if (playlist?.isLocalOnly == true) {
            refreshLocalAudioIfPermitted()
        }
    }

    fun createPlaylist(name: String, isLocalOnly: Boolean = _uiState.value.createLocalPlaylistMode) {
        scope.launch {
            libraryRepository.createPlaylist(name = name, isLocalOnly = isLocalOnly)
        }
    }

    fun renamePlaylist(playlistId: String, newName: String) {
        scope.launch { libraryRepository.renamePlaylist(playlistId, newName) }
    }

    fun updatePlaylistArtwork(playlistId: String, artworkUri: String?) {
        scope.launch { libraryRepository.updatePlaylistArtwork(playlistId, artworkUri) }
    }

    fun deletePlaylist(playlistId: String) {
        scope.launch {
            libraryRepository.deletePlaylist(playlistId)
            if (_uiState.value.openedPlaylistId == playlistId) {
                navigateBack()
            }
        }
    }

    fun removeTrackFromPlaylist(playlistId: String, trackId: String) {
        scope.launch { libraryRepository.removeTrackFromPlaylist(playlistId, trackId) }
    }

    fun reorderPlaylistTrack(playlistId: String, fromIndex: Int, toIndex: Int) {
        scope.launch { libraryRepository.reorderPlaylistTracks(playlistId, fromIndex, toIndex) }
    }

    fun playPlaylist(playlist: Playlist, shuffle: Boolean = false, orderedTracks: List<Track> = playlist.tracks) {
        if (orderedTracks.isEmpty()) return
        scope.launch {
            playbackController.playPlaylistWithContext(
                tracks = orderedTracks,
                shuffle = shuffle,
                startIndex = 0,
                startPositionMs = 0L,
                sourcePlaylistId = playlist.id,
                sourcePlaylistName = playlist.name
            )
        }
    }

    fun playTrackInPlaylist(playlist: Playlist, track: Track, orderedTracks: List<Track> = playlist.tracks) {
        val idx = orderedTracks.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
        scope.launch {
            playbackController.playPlaylistWithContext(
                tracks = orderedTracks,
                shuffle = false,
                startIndex = idx,
                startPositionMs = 0L,
                sourcePlaylistId = playlist.id,
                sourcePlaylistName = playlist.name
            )
        }
    }

    fun resumePlaylist(playlist: Playlist, saved: PlaylistPlaybackState?) {
        if (playlist.tracks.isEmpty()) return
        val idx = saved?.lastTrackId?.let { id -> playlist.tracks.indexOfFirst { it.id == id } }
            ?.takeIf { it >= 0 } ?: 0
        val startPos = if (saved?.lastTrackId == playlist.tracks[idx].id) saved.lastPositionMs else 0L
        scope.launch {
            playbackController.playPlaylistWithContext(
                tracks = playlist.tracks,
                shuffle = false,
                startIndex = idx,
                startPositionMs = startPos,
                sourcePlaylistId = playlist.id,
                sourcePlaylistName = playlist.name
            )
        }
    }

    fun togglePlaylistRadioFor(playlist: Playlist) {
        if (playlist.tracks.isEmpty()) return
        scope.launch {
            val pb = playbackController.playbackState.value
            if (pb.playlistRadioEnabled && pb.sourcePlaylistId == playlist.id) {
                playbackController.disablePlaylistRadio()
                _uiState.update { it.copy(playlistFeedbackMessage = "Playlist Radio turned off") }
            } else {
                playbackController.startPlaylistRadio(playlist.id, playlist.name, playlist.tracks)
                _uiState.update { it.copy(playlistFeedbackMessage = "Playlist Radio started for ${playlist.name}") }
            }
        }
    }

    fun addPlaylistToQueue(tracks: List<Track>) {
        if (tracks.isEmpty()) return
        scope.launch {
            val added = playbackController.addPlaylistToQueue(tracks)
            val msg = when {
                added == 1 -> "Added 1 song to queue"
                added > 1 -> "Added $added songs to queue"
                else -> "Songs are already queued or unavailable"
            }
            _uiState.update { it.copy(playlistFeedbackMessage = msg) }
        }
    }

    fun setPlaylistSortOption(playlistId: String, sortOption: PlaylistSortOption) {
        scope.launch {
            libraryRepository.savePlaylistSortOption(playlistId, sortOption)
        }
    }

    fun clearPlaylistFeedback() {
        _uiState.update { it.copy(playlistFeedbackMessage = null) }
    }

    fun downloadAllInPlaylist(tracks: List<Track>) {
        val repo = downloadRepository ?: return
        val existingMap = _uiState.value.downloadsMap
        val downloadable = tracks.filter { it.isDownloadable }
        val pending = downloadable.filter { t -> existingMap[t.id]?.status != DownloadStatus.DOWNLOADED }
        val unavailableCount = tracks.size - downloadable.size
        when {
            downloadable.isEmpty() -> {
                _uiState.update { it.copy(playlistFeedbackMessage = "No tracks in this playlist allow offline download.") }
            }
            pending.isEmpty() -> {
                _uiState.update { it.copy(playlistFeedbackMessage = "All downloadable songs are already saved offline.") }
            }
            else -> {
                val note = if (unavailableCount > 0) " ($unavailableCount unavailable)" else ""
                _uiState.update {
                    it.copy(playlistFeedbackMessage = "Downloading ${pending.size} ${if (pending.size == 1) "song" else "songs"}$note")
                }
                scope.launch {
                    pending.forEach { repo.downloadTrack(it) }
                }
            }
        }
    }

    fun cancelActivePlaylistDownloads(tracks: List<Track>) {
        val repo = downloadRepository ?: return
        val map = _uiState.value.downloadsMap
        scope.launch {
            tracks.forEach { t ->
                val st = map[t.id]?.status
                if (st == DownloadStatus.WAITING || st == DownloadStatus.DOWNLOADING || st == DownloadStatus.RESOLVING || st == DownloadStatus.PAUSED) {
                    repo.cancelDownload(t.id)
                }
            }
            _uiState.update { it.copy(playlistFeedbackMessage = "Canceled active playlist downloads") }
        }
    }

    fun playTracks(tracks: List<Track>, shuffle: Boolean = false) {
        if (tracks.isEmpty()) return
        scope.launch { playbackController.playPlaylist(tracks, shuffle = shuffle) }
    }

    fun playTrack(track: Track, contextTracks: List<Track>) {
        scope.launch { playbackController.playTrack(track, contextTracks) }
    }

    fun toggleLike(track: Track) {
        scope.launch { libraryRepository.toggleLike(track) }
    }

    fun playNext(track: Track) {
        scope.launch { playbackController.playNext(track) }
    }

    fun addToQueue(track: Track) {
        scope.launch { playbackController.addToQueue(track) }
    }

    fun toggleFollowArtist(artist: Artist) {
        scope.launch { libraryRepository.toggleFollowArtist(artist) }
    }

    fun toggleSaveAlbum(album: Album) {
        scope.launch { libraryRepository.toggleSaveAlbum(album) }
    }

    fun openTrackOptions(track: Track?) {
        _uiState.update { it.copy(activeOptionsTrack = track) }
    }

    fun openAddToPlaylist(track: Track?) {
        _uiState.update { it.copy(addToPlaylistTrack = track) }
    }

    fun addTrackToPlaylist(playlistId: String, track: Track) {
        scope.launch { libraryRepository.addTrackToPlaylist(playlistId, track) }
    }

    fun createPlaylistAndAdd(name: String, track: Track) {
        scope.launch {
            val isLocal = track.sourceType == com.musify.domain.model.TrackSourceType.LOCAL
            val res = libraryRepository.createPlaylist(name = name, isLocalOnly = isLocal)
            if (res is AppResult.Success) {
                libraryRepository.addTrackToPlaylist(res.data.id, track)
            }
        }
    }

    fun downloadTrack(track: Track) {
        val repo = downloadRepository ?: return
        scope.launch { repo.downloadTrack(track) }
    }

    fun downloadTracks(tracks: List<Track>) {
        val repo = downloadRepository ?: return
        scope.launch {
            tracks.filter { it.isDownloadable }.forEach { repo.downloadTrack(it) }
        }
    }

    fun cancelDownload(trackId: String) {
        val repo = downloadRepository ?: return
        scope.launch { repo.cancelDownload(trackId) }
    }

    fun pauseDownload(trackId: String) {
        val repo = downloadRepository ?: return
        scope.launch { repo.pauseDownload(trackId) }
    }

    fun resumeDownload(trackId: String) {
        val repo = downloadRepository ?: return
        scope.launch { repo.resumeDownload(trackId) }
    }

    fun retryDownload(trackId: String) {
        val repo = downloadRepository ?: return
        scope.launch { repo.retryDownload(trackId) }
    }

    fun deleteDownload(trackId: String) {
        val repo = downloadRepository ?: return
        scope.launch { repo.deleteDownload(trackId) }
    }

    fun retryAllFailedDownloads() {
        val repo = downloadRepository ?: return
        scope.launch {
            val count = repo.retryAllFailed()
            _uiState.update {
                it.copy(
                    playlistFeedbackMessage = if (count > 0) "Retrying $count download${if (count == 1) "" else "s"}" else "No failed or paused downloads to retry"
                )
            }
        }
    }

    fun verifyDownloadedFiles() {
        val repo = downloadRepository ?: return
        scope.launch {
            val report = repo.verifyAllDownloads()
            val msg = buildString {
                append("Checked ${report.checkedCount} offline file${if (report.checkedCount == 1) "" else "s"}")
                if (report.repairedOrFlaggedCount > 0) append(" · ${report.repairedOrFlaggedCount} flagged for re-download")
                if (report.orphanTempFilesRemoved > 0) append(" · cleaned ${report.orphanTempFilesRemoved} temp file${if (report.orphanTempFilesRemoved == 1) "" else "s"}")
            }
            _uiState.update { it.copy(playlistFeedbackMessage = msg) }
        }
    }
}
