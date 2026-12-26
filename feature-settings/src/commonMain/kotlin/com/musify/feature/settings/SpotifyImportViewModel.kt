package com.musify.feature.settings

import com.musify.core.result.AppResult
import com.musify.domain.model.SpotifyAuthState
import com.musify.domain.model.SpotifyAuthStatus
import com.musify.domain.model.SpotifyImportProgress
import com.musify.domain.model.SpotifyImportSummary
import com.musify.domain.model.SpotifyMatchConfidence
import com.musify.domain.model.SpotifyPlaylistSummary
import com.musify.domain.model.SpotifyTrackMatch
import com.musify.domain.model.Track
import com.musify.domain.repository.SpotifyImportRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SpotifyImportUiState(
    val authState: SpotifyAuthState = SpotifyAuthState(),
    val isLoadingPlaylists: Boolean = false,
    val playlists: List<SpotifyPlaylistSummary> = emptyList(),
    val selectedPlaylist: SpotifyPlaylistSummary? = null,
    val progress: SpotifyImportProgress? = null,
    val previewMatches: List<SpotifyTrackMatch> = emptyList(),
    val isCommitting: Boolean = false,
    val summary: SpotifyImportSummary? = null,
    val errorMessage: String? = null,
    val statusMessage: String? = null,
    val retryingSpotifyId: String? = null
)

class SpotifyImportViewModel(
    private val repository: SpotifyImportRepository
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var matchJob: Job? = null

    private val _uiState = MutableStateFlow(SpotifyImportUiState())
    val uiState: StateFlow<SpotifyImportUiState> = _uiState.asStateFlow()

    init {
        scope.launch {
            repository.authState.collect { auth ->
                _uiState.update { it.copy(authState = auth) }
            }
        }
        scope.launch {
            repository.restoreSession()
            if (repository.authState.value.status == SpotifyAuthStatus.CONNECTED) {
                loadPlaylists()
            }
        }
    }

    fun startConnect(openBrowser: (String) -> Unit) {
        scope.launch {
            _uiState.update { it.copy(errorMessage = null, statusMessage = null) }
            when (val res = repository.beginAuthorizationUrl()) {
                is AppResult.Success -> openBrowser(res.data)
                is AppResult.Error -> _uiState.update { it.copy(errorMessage = res.error.message) }
            }
        }
    }

    fun handleAuthCallback(code: String?, state: String?, error: String?) {
        scope.launch {
            _uiState.update { it.copy(errorMessage = null, statusMessage = "Completing Spotify sign-in...") }
            when (val res = repository.handleAuthCallback(code, state, error)) {
                is AppResult.Success -> {
                    _uiState.update { it.copy(statusMessage = "Connected to Spotify.") }
                    loadPlaylists()
                }
                is AppResult.Error -> {
                    _uiState.update { it.copy(errorMessage = res.error.message, statusMessage = null) }
                }
            }
        }
    }

    fun disconnect() {
        matchJob?.cancel()
        scope.launch {
            repository.disconnect()
            _uiState.update {
                it.copy(
                    playlists = emptyList(),
                    selectedPlaylist = null,
                    previewMatches = emptyList(),
                    progress = null,
                    summary = null,
                    errorMessage = null,
                    statusMessage = "Disconnected from Spotify."
                )
            }
        }
    }

    fun loadPlaylists() {
        scope.launch {
            _uiState.update { it.copy(isLoadingPlaylists = true, errorMessage = null) }
            when (val res = repository.loadUserPlaylists()) {
                is AppResult.Success -> _uiState.update {
                    it.copy(
                        isLoadingPlaylists = false,
                        playlists = res.data,
                        statusMessage = if (res.data.isEmpty()) "No playlists found in this Spotify account." else null
                    )
                }
                is AppResult.Error -> _uiState.update {
                    it.copy(
                        isLoadingPlaylists = false,
                        errorMessage = res.error.message
                    )
                }
            }
        }
    }

    fun startPreviewImport(playlist: SpotifyPlaylistSummary) {
        matchJob?.cancel()
        _uiState.update {
            it.copy(
                selectedPlaylist = playlist,
                previewMatches = emptyList(),
                summary = null,
                errorMessage = null,
                statusMessage = null,
                progress = SpotifyImportProgress(
                    playlistName = playlist.name,
                    processed = 0,
                    total = playlist.trackCount,
                    isRunning = true
                )
            )
        }
        matchJob = scope.launch {
            try {
                when (val res = repository.previewAndMatchPlaylist(playlist) { p ->
                    _uiState.update { st -> st.copy(progress = p) }
                }) {
                    is AppResult.Success -> _uiState.update {
                        it.copy(
                            previewMatches = res.data,
                            progress = it.progress?.copy(isRunning = false)
                        )
                    }
                    is AppResult.Error -> _uiState.update {
                        it.copy(
                            progress = null,
                            errorMessage = res.error.message
                        )
                    }
                }
            } catch (_: CancellationException) {
                _uiState.update {
                    it.copy(
                        progress = null,
                        statusMessage = "Playlist matching cancelled."
                    )
                }
            }
        }
    }

    fun cancelMatching() {
        matchJob?.cancel()
    }

    fun selectCandidate(sourceSpotifyId: String, candidate: Track?) {
        _uiState.update { state ->
            val updated = state.previewMatches.map { match ->
                if (match.sourceTrack.spotifyId == sourceSpotifyId) {
                    match.copy(
                        selectedTrack = candidate,
                        confidence = if (candidate != null) match.confidence else match.confidence
                    )
                } else match
            }
            state.copy(previewMatches = updated)
        }
    }

    fun retryUnmatched(match: SpotifyTrackMatch) {
        if (_uiState.value.retryingSpotifyId != null) return
        scope.launch {
            _uiState.update { it.copy(retryingSpotifyId = match.sourceTrack.spotifyId) }
            val refreshed = repository.retryUnmatchedTrack(match)
            _uiState.update { state ->
                state.copy(
                    retryingSpotifyId = null,
                    previewMatches = state.previewMatches.map { item ->
                        if (item.sourceTrack.spotifyId == match.sourceTrack.spotifyId &&
                            item.sourceTrack.orderIndex == match.sourceTrack.orderIndex
                        ) refreshed else item
                    }
                )
            }
        }
    }

    fun retryAllUnmatched() {
        val pending = _uiState.value.previewMatches.filter {
            it.confidence == SpotifyMatchConfidence.UNMATCHED && it.selectedTrack == null
        }
        if (pending.isEmpty()) return
        matchJob?.cancel()
        matchJob = scope.launch {
            for (item in pending) {
                _uiState.update { it.copy(retryingSpotifyId = item.sourceTrack.spotifyId) }
                val refreshed = repository.retryUnmatchedTrack(item)
                _uiState.update { state ->
                    state.copy(
                        previewMatches = state.previewMatches.map { cur ->
                            if (cur.sourceTrack.spotifyId == item.sourceTrack.spotifyId &&
                                cur.sourceTrack.orderIndex == item.sourceTrack.orderIndex
                            ) refreshed else cur
                        }
                    )
                }
            }
            _uiState.update { it.copy(retryingSpotifyId = null) }
        }
    }

    fun commitImport() {
        val playlist = _uiState.value.selectedPlaylist ?: return
        val matches = _uiState.value.previewMatches
        if (matches.isEmpty() || _uiState.value.isCommitting) return
        scope.launch {
            _uiState.update { it.copy(isCommitting = true, errorMessage = null) }
            val summary = repository.commitPlaylist(playlist, matches)
            _uiState.update {
                it.copy(
                    isCommitting = false,
                    summary = summary,
                    statusMessage = if (summary.createdPlaylistId != null) {
                        "Created \"${summary.playlistName}\" with ${summary.importedCount} tracks."
                    } else {
                        "Failed to create playlist in your library."
                    }
                )
            }
        }
    }

    fun backToPlaylists() {
        matchJob?.cancel()
        _uiState.update {
            it.copy(
                selectedPlaylist = null,
                previewMatches = emptyList(),
                progress = null,
                summary = null,
                errorMessage = null
            )
        }
    }

    fun clearError() {
        _uiState.update { it.copy(errorMessage = null) }
    }
}
