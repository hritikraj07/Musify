package com.musify.feature.search

import com.musify.core.result.AppResult
import com.musify.domain.model.Album
import com.musify.domain.model.Artist
import com.musify.domain.model.DownloadRecord
import com.musify.domain.model.Playlist
import com.musify.domain.model.SearchCategory
import com.musify.domain.model.SearchResults
import com.musify.domain.model.Track
import com.musify.domain.provider.ConnectivityStatusProvider
import com.musify.domain.repository.DownloadRepository
import com.musify.domain.repository.LibraryRepository
import com.musify.domain.repository.MusicCatalogRepository
import com.musify.domain.repository.PlaybackController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class SearchResultFilter(val label: String) {
    ALL("All"),
    TRACKS("Songs"),
    ARTISTS("Artists"),
    ALBUMS("Albums"),
    PLAYLISTS("Playlists")
}

data class SearchUiState(
    val query: String = "",
    val selectedCategory: SearchCategory = SearchCategory.ALL,
    val selectedFilter: SearchResultFilter = SearchResultFilter.ALL,
    val suggestions: List<String> = emptyList(),
    val recentHistory: List<String> = emptyList(),
    val results: SearchResults? = null,
    val isLoading: Boolean = false,
    val isLoadingMore: Boolean = false,
    val isOnline: Boolean = true,
    val errorMessage: String? = null,
    val likedTrackIds: Set<String> = emptySet(),
    val userPlaylists: List<Playlist> = emptyList(),
    val currentTrackId: String? = null,
    val isPlaying: Boolean = false,
    val relatedBaseTrack: Track? = null,
    val relatedTracks: List<Track> = emptyList(),
    val isLoadingRelated: Boolean = false,
    val relatedError: String? = null,
    val selectedArtist: Artist? = null,
    val artistTracks: List<Track> = emptyList(),
    val isLoadingArtist: Boolean = false,
    val selectedPlaylist: Playlist? = null,
    val isLoadingPlaylist: Boolean = false,
    val downloads: Map<String, DownloadRecord> = emptyMap(),
    val activeOptionsTrack: Track? = null,
    val addToPlaylistTrack: Track? = null
)

@OptIn(FlowPreview::class)
class SearchViewModel(
    private val catalogRepository: MusicCatalogRepository,
    private val libraryRepository: LibraryRepository,
    private val playbackController: PlaybackController,
    private val connectivityStatusProvider: ConnectivityStatusProvider,
    private val downloadRepository: DownloadRepository? = null
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _uiState = MutableStateFlow(SearchUiState())
    val uiState: StateFlow<SearchUiState> = _uiState.asStateFlow()

    private val queryFlow = MutableStateFlow("")
    private val categoryFlow = MutableStateFlow(SearchCategory.ALL)
    private var suggestionsJob: Job? = null

    init {
        observeState()
        observeDebouncedSearch()
    }

    private fun observeState() {
        scope.launch {
            combine(
                libraryRepository.observeSearchHistory(),
                libraryRepository.observeLikedTrackIds(),
                libraryRepository.observeUserPlaylists(),
                playbackController.playbackState,
                connectivityStatusProvider.isOnline
            ) { history, liked, playlists, playback, online ->
                _uiState.update {
                    it.copy(
                        recentHistory = history,
                        likedTrackIds = liked,
                        userPlaylists = playlists,
                        currentTrackId = playback.currentTrack?.id,
                        isPlaying = playback.isPlaying,
                        isOnline = online
                    )
                }
            }.collect {}
        }

        downloadRepository?.let { repo ->
            scope.launch {
                repo.observeDownloads().collect { list ->
                    _uiState.update { it.copy(downloads = list.associateBy { r -> r.track.id }) }
                }
            }
        }
    }

    private fun observeDebouncedSearch() {
        scope.launch {
            combine(queryFlow, categoryFlow) { q, cat -> q.trim() to cat }
                .debounce(320L)
                .distinctUntilChanged()
                .collectLatest { (q, cat) ->
                    if (q.isEmpty() && cat == SearchCategory.ALL) {
                        _uiState.update {
                            it.copy(results = null, suggestions = emptyList(), isLoading = false, errorMessage = null)
                        }
                    } else {
                        executeSearch(query = q, category = cat, offset = 0, append = false)
                    }
                }
        }
    }

    fun onQueryChanged(newQuery: String) {
        _uiState.update { it.copy(query = newQuery) }
        queryFlow.value = newQuery
        suggestionsJob?.cancel()
        val trimmed = newQuery.trim()
        if (trimmed.length >= 2) {
            suggestionsJob = scope.launch {
                delay(160L)
                val sugg = catalogRepository.getSearchSuggestions(trimmed)
                // Prevent older slow responses from overwriting suggestions for a newer query
                if (_uiState.value.query.trim() == trimmed) {
                    _uiState.update { it.copy(suggestions = sugg) }
                }
            }
        } else {
            _uiState.update { it.copy(suggestions = emptyList()) }
        }
    }

    fun clearQuery() {
        onQueryChanged("")
        _uiState.update { it.copy(selectedCategory = SearchCategory.ALL, results = null, errorMessage = null) }
        categoryFlow.value = SearchCategory.ALL
    }

    fun selectCategory(category: SearchCategory) {
        _uiState.update { it.copy(selectedCategory = category) }
        categoryFlow.value = category
    }

    fun selectFilter(filter: SearchResultFilter) {
        _uiState.update { it.copy(selectedFilter = filter) }
    }

    fun submitSearch(queryOverride: String? = null) {
        val q = (queryOverride ?: _uiState.value.query).trim()
        if (queryOverride != null) {
            _uiState.update { it.copy(query = q, suggestions = emptyList()) }
            queryFlow.value = q
        }
        if (q.isNotEmpty()) {
            scope.launch { libraryRepository.recordSearchQuery(q) }
        }
        scope.launch {
            executeSearch(q, _uiState.value.selectedCategory, offset = 0, append = false)
        }
    }

    fun removeHistoryQuery(query: String) {
        scope.launch { libraryRepository.removeSearchQuery(query) }
    }

    fun clearSearchHistory() {
        scope.launch { libraryRepository.clearSearchHistory() }
    }

    fun loadMoreTracks() {
        val current = _uiState.value
        val existing = current.results ?: return
        if (current.isLoadingMore || !existing.hasMoreTracks) return
        scope.launch {
            executeSearch(
                query = current.query.trim(),
                category = current.selectedCategory,
                offset = existing.nextOffset,
                append = true
            )
        }
    }

    private suspend fun executeSearch(
        query: String,
        category: SearchCategory,
        offset: Int,
        append: Boolean
    ) {
        _uiState.update {
            if (append) it.copy(isLoadingMore = true, errorMessage = null)
            else it.copy(isLoading = true, errorMessage = null)
        }
        val existingKeys = if (append) (_uiState.value.results?.seenDedupeKeys ?: emptySet()) else emptySet()
        val outcome = try {
            catalogRepository.search(query, category, offset, limit = 20, seenDedupeKeys = existingKeys)
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (t: Throwable) {
            _uiState.update {
                it.copy(isLoading = false, isLoadingMore = false, errorMessage = t.message ?: "Unable to complete search.")
            }
            return
        }
        when (outcome) {
            is AppResult.Success -> {
                val merged = if (append && _uiState.value.results != null) {
                    val prev = _uiState.value.results!!
                    val prevKeys = prev.seenDedupeKeys
                    val newRelated = outcome.data.relatedTracks.ifEmpty { outcome.data.tracks }
                    prev.copy(
                        tracks = (prev.tracks + newRelated).distinctBy { it.id },
                        relatedTracks = (prev.relatedTracks + newRelated).distinctBy { it.id },
                        seenDedupeKeys = prevKeys + outcome.data.seenDedupeKeys,
                        hasMoreTracks = outcome.data.hasMoreTracks,
                        nextOffset = outcome.data.nextOffset
                    )
                } else {
                    outcome.data
                }
                if (!append && query.isNotBlank()) {
                    libraryRepository.recordSearchQuery(query)
                }
                _uiState.update {
                    it.copy(isLoading = false, isLoadingMore = false, results = merged, errorMessage = null)
                }
            }
            is AppResult.Error -> {
                _uiState.update {
                    it.copy(isLoading = false, isLoadingMore = false, errorMessage = outcome.error.message)
                }
            }
        }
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

    fun openRelatedTracks(track: Track) {
        scope.launch {
            _uiState.update {
                it.copy(
                    relatedBaseTrack = track,
                    relatedTracks = emptyList(),
                    isLoadingRelated = true,
                    relatedError = null
                )
            }
            when (val res = catalogRepository.getRelatedTracks(track)) {
                is AppResult.Success -> _uiState.update {
                    it.copy(relatedTracks = res.data, isLoadingRelated = false)
                }
                is AppResult.Error -> _uiState.update {
                    it.copy(isLoadingRelated = false, relatedError = res.error.message)
                }
            }
        }
    }

    fun closeRelatedTracks() {
        _uiState.update { it.copy(relatedBaseTrack = null, relatedTracks = emptyList(), relatedError = null) }
    }

    fun openArtist(artist: Artist) {
        scope.launch {
            _uiState.update { it.copy(selectedArtist = artist, artistTracks = emptyList(), isLoadingArtist = true) }
            when (val res = catalogRepository.getArtistTracks(artist.id)) {
                is AppResult.Success -> _uiState.update { it.copy(artistTracks = res.data, isLoadingArtist = false) }
                is AppResult.Error -> _uiState.update { it.copy(isLoadingArtist = false) }
            }
        }
    }

    fun closeArtist() {
        _uiState.update { it.copy(selectedArtist = null, artistTracks = emptyList()) }
    }

    fun toggleFollowArtist(artist: Artist) {
        scope.launch { libraryRepository.toggleFollowArtist(artist) }
    }

    fun openAlbum(album: Album) {
        val asPlaylist = Playlist(
            id = album.id,
            providerId = album.providerId,
            provider = album.provider,
            name = album.title,
            ownerName = album.artistName,
            isAlbum = true,
            artwork = album.artwork,
            trackCount = album.trackCount,
            tracks = album.tracks
        )
        openPlaylist(asPlaylist)
    }

    fun openPlaylist(playlist: Playlist) {
        scope.launch {
            _uiState.update { it.copy(selectedPlaylist = playlist, isLoadingPlaylist = playlist.tracks.isEmpty()) }
            if (playlist.tracks.isEmpty()) {
                when (val res = catalogRepository.getPlaylistOrAlbumDetails(playlist.id)) {
                    is AppResult.Success -> _uiState.update {
                        it.copy(selectedPlaylist = res.data, isLoadingPlaylist = false)
                    }
                    is AppResult.Error -> _uiState.update { it.copy(isLoadingPlaylist = false) }
                }
            }
        }
    }

    fun closePlaylist() {
        _uiState.update { it.copy(selectedPlaylist = null) }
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
