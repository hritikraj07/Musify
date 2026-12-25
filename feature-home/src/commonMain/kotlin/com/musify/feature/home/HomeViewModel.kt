package com.musify.feature.home

import com.musify.core.result.AppResult
import com.musify.domain.model.ChartSnapshot
import com.musify.domain.model.DownloadRecord
import com.musify.domain.model.HomeFeed
import com.musify.domain.model.Playlist
import com.musify.domain.model.Track
import com.musify.domain.model.YouTubeTrendingHomeFeed
import com.musify.domain.provider.ConnectivityStatusProvider
import com.musify.domain.repository.AccountAndEntitlementRepository
import com.musify.domain.repository.DownloadRepository
import com.musify.domain.repository.LibraryRepository
import com.musify.domain.repository.MusicCatalogRepository
import com.musify.domain.repository.PlaybackController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class HomeUiState(
    val isLoading: Boolean = true,
    val isRefreshing: Boolean = false,
    val isOnline: Boolean = true,
    val feed: HomeFeed = HomeFeed(),
    val errorMessage: String? = null,
    val likedTrackIds: Set<String> = emptySet(),
    val userPlaylists: List<Playlist> = emptyList(),
    val currentTrackId: String? = null,
    val isPlaying: Boolean = false,
    val isSignedIn: Boolean = false,
    val selectedPlaylist: Playlist? = null,
    val isLoadingPlaylist: Boolean = false,
    val showTrendingHindiFull: Boolean = false,
    val trendingChartSnapshot: ChartSnapshot? = null,
    val isLoadingTrendingChart: Boolean = false,
    val trendingChartError: String? = null,
    val showHistoryView: Boolean = false,
    val downloads: Map<String, DownloadRecord> = emptyMap(),
    val activeOptionsTrack: Track? = null,
    val addToPlaylistTrack: Track? = null,
    val ytFeed: YouTubeTrendingHomeFeed = YouTubeTrendingHomeFeed(),
    val isLoadingYtFeed: Boolean = false,
    val ytFeedError: String? = null
)

class HomeViewModel(
    private val catalogRepository: MusicCatalogRepository,
    private val libraryRepository: LibraryRepository,
    private val playbackController: PlaybackController,
    private val accountRepository: AccountAndEntitlementRepository,
    private val connectivityStatusProvider: ConnectivityStatusProvider,
    private val downloadRepository: DownloadRepository? = null,
    private val youtubeHomeLoader: (suspend (Boolean) -> AppResult<YouTubeTrendingHomeFeed>)? = null
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _uiState = MutableStateFlow(HomeUiState())
    val uiState: StateFlow<HomeUiState> = _uiState.asStateFlow()

    init {
        observeReactiveSources()
        loadHome(forceRefresh = false)
    }

    private fun observeReactiveSources() {
        scope.launch {
            combine(
                libraryRepository.observeLikedTrackIds(),
                libraryRepository.observeRecentlyPlayed(),
                libraryRepository.observeUserPlaylists(),
                playbackController.playbackState,
                connectivityStatusProvider.isOnline
            ) { likedIds, recent, userPlaylists, playback, online ->
                _uiState.update { state ->
                    state.copy(
                        likedTrackIds = likedIds,
                        userPlaylists = userPlaylists,
                        currentTrackId = playback.currentTrack?.id,
                        isPlaying = playback.isPlaying,
                        isOnline = online,
                        feed = state.feed.copy(
                            recentlyPlayed = recent
                        )
                    )
                }
            }.collect {}
        }

        scope.launch {
            accountRepository.currentUser.collect { user ->
                _uiState.update {
                    it.copy(isSignedIn = user != null && user.isSignedIn)
                }
            }
        }

        downloadRepository?.let { repo ->
            scope.launch {
                repo.observeDownloads().collect { list ->
                    _uiState.update { it.copy(downloads = list.associateBy { r -> r.track.id }) }
                }
            }
        }
    }

    fun loadHome(forceRefresh: Boolean = true) {
        scope.launch {
            _uiState.update {
                val empty = it.feed.popularTracks.isEmpty() && it.feed.trendingHindiTracks.isEmpty() && it.feed.topSongsForYou.isEmpty()
                it.copy(
                    isLoading = empty,
                    isRefreshing = forceRefresh && !empty,
                    errorMessage = null
                )
            }
            if (youtubeHomeLoader != null) {
                loadYouTubeTrending(forceRefresh)
            }
            try {
                when (val result = catalogRepository.loadHomeFeed(forceRefresh)) {
                    is AppResult.Success -> {
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                isRefreshing = false,
                                feed = result.data,
                                errorMessage = null
                            )
                        }
                    }
                    is AppResult.Error -> {
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                isRefreshing = false,
                                errorMessage = result.error.message
                            )
                        }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        isRefreshing = false,
                        errorMessage = t.message ?: "Unable to load home feed."
                    )
                }
            }
        }
    }

    fun loadYouTubeTrending(forceRefresh: Boolean = true) {
        val loader = youtubeHomeLoader ?: return
        scope.launch {
            _uiState.update {
                it.copy(
                    isLoadingYtFeed = it.ytFeed.isEmpty,
                    ytFeedError = null
                )
            }
            try {
                when (val res = loader(forceRefresh)) {
                    is AppResult.Success -> _uiState.update {
                        it.copy(
                            isLoadingYtFeed = false,
                            ytFeed = res.data,
                            ytFeedError = null
                        )
                    }
                    is AppResult.Error -> _uiState.update {
                        it.copy(
                            isLoadingYtFeed = false,
                            ytFeedError = res.error.message
                        )
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(
                        isLoadingYtFeed = false,
                        ytFeedError = t.message ?: "Unable to load trending songs."
                    )
                }
            }
        }
    }

    fun openTrendingHindi(forceRefresh: Boolean = false) {
        _uiState.update { it.copy(showTrendingHindiFull = true, showHistoryView = false) }
        if (forceRefresh || _uiState.value.trendingChartSnapshot == null) {
            refreshTrendingHindi(forceRefresh = forceRefresh)
        }
    }

    fun closeTrendingHindi() {
        _uiState.update { it.copy(showTrendingHindiFull = false) }
    }

    fun refreshTrendingHindi(forceRefresh: Boolean = true) {
        scope.launch {
            _uiState.update { it.copy(isLoadingTrendingChart = true, trendingChartError = null) }
            try {
                when (val res = catalogRepository.loadTrendingHindiChart(forceRefresh)) {
                    is AppResult.Success -> _uiState.update {
                        it.copy(
                            isLoadingTrendingChart = false,
                            trendingChartSnapshot = res.data,
                            trendingChartError = null
                        )
                    }
                    is AppResult.Error -> _uiState.update {
                        it.copy(
                            isLoadingTrendingChart = false,
                            trendingChartError = res.error.message
                        )
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(
                        isLoadingTrendingChart = false,
                        trendingChartError = t.message ?: "Unable to load trending Hindi chart."
                    )
                }
            }
        }
    }

    fun openHistoryView() {
        _uiState.update { it.copy(showHistoryView = true, showTrendingHindiFull = false) }
    }

    fun closeHistoryView() {
        _uiState.update { it.copy(showHistoryView = false) }
    }

    fun playTrack(track: Track, contextTracks: List<Track>) {
        scope.launch {
            playbackController.playTrack(track, contextTracks)
        }
    }

    fun playTracks(tracks: List<Track>, shuffle: Boolean = false) {
        if (tracks.isEmpty()) return
        scope.launch {
            playbackController.playPlaylist(tracks, shuffle = shuffle, startIndex = 0)
        }
    }

    fun togglePlayPause() {
        scope.launch { playbackController.togglePlayPause() }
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

    fun openPlaylist(playlist: Playlist) {
        scope.launch {
            _uiState.update {
                it.copy(
                    selectedPlaylist = playlist,
                    isLoadingPlaylist = playlist.tracks.isEmpty(),
                    showTrendingHindiFull = false,
                    showHistoryView = false
                )
            }
            if (playlist.tracks.isEmpty()) {
                when (val res = catalogRepository.getPlaylistOrAlbumDetails(playlist.id)) {
                    is AppResult.Success -> _uiState.update {
                        it.copy(selectedPlaylist = res.data, isLoadingPlaylist = false)
                    }
                    is AppResult.Error -> _uiState.update {
                        it.copy(isLoadingPlaylist = false)
                    }
                }
            }
        }
    }

    fun closePlaylist() {
        _uiState.update { it.copy(selectedPlaylist = null, isLoadingPlaylist = false) }
    }

    fun playPlaylist(playlist: Playlist, shuffle: Boolean = false) {
        if (playlist.tracks.isEmpty()) return
        scope.launch {
            playbackController.playPlaylist(playlist.tracks, shuffle = shuffle, startIndex = 0)
        }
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
            val res = libraryRepository.createPlaylist(name)
            if (res is AppResult.Success) {
                libraryRepository.addTrackToPlaylist(res.data.id, track)
            }
        }
    }

    fun downloadTrack(track: Track) {
        val repo = downloadRepository ?: return
        scope.launch { repo.downloadTrack(track) }
    }

    fun retryDownload(trackId: String) {
        val repo = downloadRepository ?: return
        scope.launch { repo.retryDownload(trackId) }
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

    fun deleteDownload(trackId: String) {
        val repo = downloadRepository ?: return
        scope.launch { repo.deleteDownload(trackId) }
    }
}
