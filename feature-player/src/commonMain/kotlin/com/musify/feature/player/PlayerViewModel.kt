package com.musify.feature.player

import com.musify.core.result.AppResult
import com.musify.domain.model.DownloadRecord
import com.musify.domain.model.DownloadStatus
import com.musify.domain.model.PlaybackState
import com.musify.domain.model.Playlist
import com.musify.domain.model.Track
import com.musify.domain.repository.DownloadRepository
import com.musify.domain.repository.LibraryRepository
import com.musify.domain.repository.PlaybackController
import com.musify.domain.repository.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class PlayerUiState(
    val playback: PlaybackState = PlaybackState(),
    val isCurrentTrackLiked: Boolean = false,
    val likedTrackIds: Set<String> = emptySet(),
    val userPlaylists: List<Playlist> = emptyList(),
    val downloadsMap: Map<String, DownloadRecord> = emptyMap(),
    val crossfadeSeconds: Int = 0,
    val showOptionsSheet: Boolean = false,
    val showAddToPlaylistDialog: Boolean = false
)

class PlayerViewModel(
    private val playbackController: PlaybackController,
    private val libraryRepository: LibraryRepository,
    private val downloadRepository: DownloadRepository? = null,
    private val settingsRepository: SettingsRepository? = null
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _uiState = MutableStateFlow(PlayerUiState())
    val uiState: StateFlow<PlayerUiState> = _uiState.asStateFlow()

    init {
        scope.launch {
            combine(
                playbackController.playbackState,
                libraryRepository.observeLikedTrackIds(),
                libraryRepository.observeUserPlaylists()
            ) { playback, likedIds, playlists ->
                val currentId = playback.currentTrack?.id
                _uiState.update {
                    it.copy(
                        playback = playback,
                        likedTrackIds = likedIds,
                        isCurrentTrackLiked = currentId != null && currentId in likedIds,
                        userPlaylists = playlists
                    )
                }
            }.collect {}
        }

        downloadRepository?.let { repo ->
            scope.launch {
                repo.observeDownloads().collect { list ->
                    _uiState.update { it.copy(downloadsMap = list.associateBy { r -> r.track.id }) }
                }
            }
        }

        settingsRepository?.let { repo ->
            scope.launch {
                repo.settings.collect { settings ->
                    _uiState.update { it.copy(crossfadeSeconds = settings.crossfadeSeconds) }
                }
            }
        }
    }

    fun togglePlayPause() {
        scope.launch { playbackController.togglePlayPause() }
    }

    fun seekTo(positionMs: Long) {
        scope.launch { playbackController.seekTo(positionMs) }
    }

    fun skipNext() {
        scope.launch { playbackController.skipNext() }
    }

    fun skipPrevious() {
        scope.launch { playbackController.skipPrevious() }
    }

    fun skipToQueueIndex(index: Int) {
        scope.launch { playbackController.skipToQueueIndex(index) }
    }

    fun toggleShuffle() {
        scope.launch { playbackController.toggleShuffle() }
    }

    fun cycleRepeatMode() {
        scope.launch { playbackController.cycleRepeatMode() }
    }

    fun setVolume(volume: Float) {
        scope.launch { playbackController.setVolume(volume) }
    }

    fun toggleCurrentLike() {
        val track = _uiState.value.playback.currentTrack ?: return
        scope.launch { libraryRepository.toggleLike(track) }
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

    fun removeFromQueue(queueItemId: String) {
        scope.launch { playbackController.removeFromQueue(queueItemId) }
    }

    fun moveUpcomingItem(fromUpcomingIndex: Int, toUpcomingIndex: Int) {
        scope.launch { playbackController.reorderQueue(fromUpcomingIndex, toUpcomingIndex) }
    }

    fun clearUpcoming() {
        scope.launch { playbackController.clearUpcomingQueue() }
    }

    fun setShowOptionsSheet(show: Boolean) {
        _uiState.update { it.copy(showOptionsSheet = show) }
    }

    fun setShowAddToPlaylistDialog(show: Boolean) {
        _uiState.update { it.copy(showAddToPlaylistDialog = show) }
    }

    fun addTrackToPlaylist(playlistId: String, track: Track) {
        scope.launch { libraryRepository.addTrackToPlaylist(playlistId, track) }
    }

    fun createPlaylistAndAdd(name: String, track: Track) {
        scope.launch {
            val res = libraryRepository.createPlaylist(name)
            if (res is AppResult.Success) {
                libraryRepository.addTrackToPlaylist(res.data.id, track)
            }
        }
    }

    fun toggleAutoplayRadio() {
        val repo = settingsRepository
        val next = !_uiState.value.playback.autoplayRadioEnabled
        scope.launch {
            playbackController.setAutoplayRadioEnabled(next)
            repo?.setAutoplayRadioEnabled(next)
        }
    }

    fun togglePlaylistRadio() {
        scope.launch { playbackController.togglePlaylistRadio() }
    }

    fun disablePlaylistRadio() {
        scope.launch { playbackController.disablePlaylistRadio() }
    }

    fun downloadTrack(track: Track) {
        val repo = downloadRepository ?: return
        val existing = _uiState.value.downloadsMap[track.id]
        scope.launch {
            when (existing?.status) {
                DownloadStatus.FAILED -> repo.retryDownload(track.id)
                DownloadStatus.PAUSED -> repo.resumeDownload(track.id)
                else -> repo.downloadTrack(track)
            }
        }
    }

    fun pauseDownload(trackId: String) {
        val repo = downloadRepository ?: return
        scope.launch { repo.pauseDownload(trackId) }
    }

    fun resumeDownload(trackId: String) {
        val repo = downloadRepository ?: return
        scope.launch { repo.resumeDownload(trackId) }
    }

    fun cancelDownload(trackId: String) {
        val repo = downloadRepository ?: return
        scope.launch { repo.cancelDownload(trackId) }
    }

    fun deleteDownload(trackId: String) {
        val repo = downloadRepository ?: return
        scope.launch { repo.deleteDownload(trackId) }
    }
}
