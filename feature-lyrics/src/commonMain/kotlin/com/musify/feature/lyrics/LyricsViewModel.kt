package com.musify.feature.lyrics

import com.musify.domain.lyrics.LrcParser
import com.musify.domain.model.DownloadRecord
import com.musify.domain.model.DownloadStatus
import com.musify.domain.model.LyricsState
import com.musify.domain.model.PlaybackState
import com.musify.domain.model.Track
import com.musify.domain.repository.DownloadRepository
import com.musify.domain.repository.LibraryRepository
import com.musify.domain.repository.LyricsRepository
import com.musify.domain.repository.PlaybackController
import com.musify.domain.repository.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class LyricsUiState(
    val track: Track? = null,
    val lyricsTrackId: String? = null,
    val lyricsState: LyricsState = LyricsState.Idle,
    val activeLineIndex: Int = -1,
    val playback: PlaybackState = PlaybackState(),
    val isCurrentTrackLiked: Boolean = false,
    val likedTrackIds: Set<String> = emptySet(),
    val downloadsMap: Map<String, DownloadRecord> = emptyMap(),
    val crossfadeSeconds: Int = 0
) {
    val activeDownload: DownloadRecord?
        get() = track?.id?.let { downloadsMap[it] }
}

/**
 * ViewModel backing the complete synchronized Lyrics Player screen.
 * Subscribes strictly to the singleton global [PlaybackController] so navigating
 * between Now Playing and Lyrics never recreates ExoPlayer/AVFoundation or interrupts audio.
 */
class LyricsViewModel(
    private val playbackController: PlaybackController,
    private val lyricsRepository: LyricsRepository,
    private val libraryRepository: LibraryRepository? = null,
    settingsRepository: SettingsRepository? = null,
    private val downloadRepository: DownloadRepository? = null
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _uiState = MutableStateFlow(LyricsUiState())
    val uiState: StateFlow<LyricsUiState> = _uiState.asStateFlow()

    /**
     * Separate high-frequency playback position stream (~60ms ticks) so only the
     * active word-timed lyric line and progress slider update without recomposing the lyrics list.
     */
    private val _playbackPositionMs = MutableStateFlow(0L)
    val playbackPositionMs: StateFlow<Long> = _playbackPositionMs.asStateFlow()

    private var activeLyricsJob: Job? = null
    private var latestRequestToken: Long = 0L

    init {
        // Trigger fresh lyrics load cleanly whenever the active track changes
        scope.launch {
            playbackController.playbackState
                .map { it.currentTrack }
                .distinctUntilChanged { old, new -> old?.id == new?.id }
                .collect { track ->
                    activeLyricsJob?.cancel()
                    if (track == null) {
                        latestRequestToken += 1L
                        _playbackPositionMs.value = 0L
                        _uiState.update {
                            it.copy(
                                track = null,
                                lyricsTrackId = null,
                                lyricsState = LyricsState.Idle,
                                activeLineIndex = -1,
                                isCurrentTrackLiked = false
                            )
                        }
                    } else {
                        // Reset immediately before async load so previous track's final line never lingers
                        _playbackPositionMs.value = 0L
                        _uiState.update { prev ->
                            prev.copy(
                                track = track,
                                lyricsTrackId = track.id,
                                lyricsState = LyricsState.Loading,
                                activeLineIndex = -1,
                                isCurrentTrackLiked = track.id in prev.likedTrackIds
                            )
                        }
                        val token = ++latestRequestToken
                        activeLyricsJob = scope.launch {
                            loadLyrics(track = track, requestToken = token, forceRefresh = false)
                        }
                    }
                }
        }

        // Sync global playback controls & high-frequency position ticks
        scope.launch {
            playbackController.playbackState.collect { playback ->
                val currentId = playback.currentTrack?.id
                val prevState = _uiState.value
                val trackSwitched = currentId != prevState.lyricsTrackId
                if (trackSwitched) {
                    _playbackPositionMs.value = 0L
                } else {
                    _playbackPositionMs.value = playback.positionMs
                }
                val currentLyrics = if (trackSwitched) LyricsState.Loading else prevState.lyricsState
                val activeIdx = if (currentLyrics is LyricsState.Synced) {
                    LrcParser.findActiveLineIndex(currentLyrics.lines, playback.positionMs)
                } else {
                    -1
                }
                _uiState.update { prev ->
                    val liked = currentId != null && currentId in prev.likedTrackIds
                    val compactPlayback = playback.copy(positionMs = 0L)
                    val shouldUpdateState = prev.playback.currentTrack?.id != currentId ||
                        prev.playback.status != playback.status ||
                        prev.playback.durationMs != playback.durationMs ||
                        prev.playback.shuffleEnabled != playback.shuffleEnabled ||
                        prev.playback.repeatMode != playback.repeatMode ||
                        prev.playback.queue.size != playback.queue.size ||
                        prev.playback.errorMessage != playback.errorMessage ||
                        prev.activeLineIndex != activeIdx ||
                        prev.isCurrentTrackLiked != liked ||
                        (trackSwitched && prev.lyricsState !is LyricsState.Loading)
                    if (shouldUpdateState) {
                        prev.copy(
                            track = playback.currentTrack,
                            lyricsTrackId = if (trackSwitched) currentId else prev.lyricsTrackId,
                            lyricsState = if (trackSwitched) {
                                if (currentId == null) LyricsState.Idle else LyricsState.Loading
                            } else {
                                prev.lyricsState
                            },
                            activeLineIndex = activeIdx,
                            playback = compactPlayback,
                            isCurrentTrackLiked = liked
                        )
                    } else {
                        prev
                    }
                }
            }
        }

        libraryRepository?.let { repo ->
            scope.launch {
                repo.observeLikedTrackIds().collect { likedIds ->
                    _uiState.update { prev ->
                        val currentId = prev.track?.id
                        prev.copy(
                            likedTrackIds = likedIds,
                            isCurrentTrackLiked = currentId != null && currentId in likedIds
                        )
                    }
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

        downloadRepository?.let { repo ->
            scope.launch {
                repo.observeDownloads().collect { list ->
                    _uiState.update { it.copy(downloadsMap = list.associateBy { r -> r.track.id }) }
                }
            }
        }
    }

    fun retry() {
        val track = _uiState.value.track ?: return
        activeLyricsJob?.cancel()
        val token = ++latestRequestToken
        activeLyricsJob = scope.launch {
            loadLyrics(track = track, requestToken = token, forceRefresh = true)
        }
    }

    fun seekTo(positionMs: Long) {
        scope.launch {
            val clamped = positionMs.coerceAtLeast(0L)
            _playbackPositionMs.value = clamped
            playbackController.seekTo(clamped)
        }
    }

    fun seekToLine(timestampMs: Long) = seekTo(timestampMs)

    fun togglePlayPause() {
        scope.launch { playbackController.togglePlayPause() }
    }

    fun skipPrevious() {
        scope.launch { playbackController.skipPrevious() }
    }

    fun skipNext() {
        scope.launch { playbackController.skipNext() }
    }

    fun toggleShuffle() {
        scope.launch { playbackController.toggleShuffle() }
    }

    fun cycleRepeatMode() {
        scope.launch { playbackController.cycleRepeatMode() }
    }

    fun toggleLike() {
        val track = _uiState.value.track ?: return
        val repo = libraryRepository ?: return
        scope.launch { repo.toggleLike(track) }
    }

    fun downloadCurrentTrack() {
        val track = _uiState.value.track ?: return
        val repo = downloadRepository ?: return
        val existing = _uiState.value.activeDownload
        scope.launch {
            when (existing?.status) {
                DownloadStatus.FAILED -> repo.retryDownload(track.id)
                DownloadStatus.PAUSED -> repo.resumeDownload(track.id)
                else -> repo.downloadTrack(track)
            }
        }
    }

    fun pauseCurrentDownload() {
        val track = _uiState.value.track ?: return
        val repo = downloadRepository ?: return
        scope.launch { repo.pauseDownload(track.id) }
    }

    fun resumeCurrentDownload() {
        val track = _uiState.value.track ?: return
        val repo = downloadRepository ?: return
        scope.launch { repo.resumeDownload(track.id) }
    }

    fun cancelCurrentDownload() {
        val track = _uiState.value.track ?: return
        val repo = downloadRepository ?: return
        scope.launch { repo.cancelDownload(track.id) }
    }

    private suspend fun loadLyrics(
        track: Track,
        requestToken: Long,
        forceRefresh: Boolean
    ) {
        _uiState.update { prev ->
            prev.copy(
                track = track,
                lyricsTrackId = track.id,
                lyricsState = LyricsState.Loading,
                activeLineIndex = -1,
                isCurrentTrackLiked = track.id in prev.likedTrackIds
            )
        }

        val result = lyricsRepository.getLyricsForTrack(track, forceRefresh = forceRefresh)

        // Discard stale responses if playback already moved to another track
        if (requestToken != latestRequestToken || _uiState.value.track?.id != track.id) {
            return
        }

        val livePlayback = playbackController.playbackState.value
        val pos = if (livePlayback.currentTrack?.id == track.id) livePlayback.positionMs else 0L
        _playbackPositionMs.value = pos
        val activeIdx = if (result is LyricsState.Synced) {
            LrcParser.findActiveLineIndex(result.lines, pos)
        } else {
            -1
        }
        _uiState.update {
            it.copy(
                lyricsTrackId = track.id,
                lyricsState = result,
                activeLineIndex = activeIdx
            )
        }
    }
}
