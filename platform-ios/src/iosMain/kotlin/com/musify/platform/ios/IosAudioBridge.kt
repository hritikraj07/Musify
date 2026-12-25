package com.musify.platform.ios

import com.musify.core.security.PlatformSecureRandom
import com.musify.domain.model.PlaybackState
import com.musify.domain.model.PlaybackStatus
import com.musify.domain.model.QueueItem
import com.musify.domain.model.RepeatMode
import com.musify.domain.model.Track
import com.musify.domain.provider.PlaybackEngine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Native Swift AVFoundation delegate implemented in iosApp/AVFoundationPlaybackEngine.swift
 * and registered into KMP on app launch.
 */
interface NativeIosAudioDriver {
    fun loadAndPlay(
        streamUrl: String,
        title: String,
        artist: String,
        album: String?,
        artworkUrl: String?,
        startPositionMs: Long,
        autoPlay: Boolean
    )
    fun play()
    fun pause()
    fun seekTo(positionMs: Long)
    fun setVolume(volume: Float)
}

/**
 * KMP PlaybackEngine implementation for iOS backed by Swift AVFoundation driver.
 */
class IosPlaybackEngine(
    private val driver: NativeIosAudioDriver
) : PlaybackEngine {

    private val _state = MutableStateFlow(PlaybackState())
    override val state: StateFlow<PlaybackState> = _state.asStateFlow()

    private var queueItems: MutableList<QueueItem> = mutableListOf()

    fun onNativePlaybackUpdate(
        isPlaying: Boolean,
        isBuffering: Boolean,
        positionMs: Long,
        durationMs: Long,
        didFinishTrack: Boolean,
        errorMessage: String?
    ) {
        val current = _state.value
        val status = when {
            errorMessage != null -> PlaybackStatus.ERROR
            isBuffering -> PlaybackStatus.BUFFERING
            isPlaying -> PlaybackStatus.PLAYING
            didFinishTrack -> PlaybackStatus.ENDED
            current.currentTrack != null -> PlaybackStatus.PAUSED
            else -> PlaybackStatus.IDLE
        }
        _state.value = current.copy(
            status = status,
            positionMs = positionMs.coerceAtLeast(0L),
            durationMs = durationMs.takeIf { it > 0L } ?: current.currentTrack?.durationMs ?: 0L,
            errorMessage = errorMessage
        )
        if (didFinishTrack) {
            handleTrackFinished()
        }
    }

    private fun handleTrackFinished() {
        val current = _state.value
        when (current.repeatMode) {
            RepeatMode.ONE -> {
                val track = current.currentTrack ?: return
                loadTrackIntoDriver(track, 0L, autoPlay = true)
            }
            RepeatMode.ALL -> {
                val nextIdx = if (current.currentIndex + 1 < queueItems.size) current.currentIndex + 1 else 0
                val nextTrack = queueItems.getOrNull(nextIdx)?.track ?: return
                _state.value = current.copy(currentIndex = nextIdx, currentTrack = nextTrack, activeSessionTrackId = nextTrack.id)
                loadTrackIntoDriver(nextTrack, 0L, autoPlay = true)
            }
            RepeatMode.OFF -> {
                val nextIdx = current.currentIndex + 1
                val nextTrack = queueItems.getOrNull(nextIdx)?.track
                if (nextTrack != null) {
                    _state.value = current.copy(currentIndex = nextIdx, currentTrack = nextTrack, activeSessionTrackId = nextTrack.id)
                    loadTrackIntoDriver(nextTrack, 0L, autoPlay = true)
                }
            }
        }
    }

    override suspend fun setQueueAndPlay(
        tracks: List<Track>,
        startIndex: Int,
        startPositionMs: Long,
        autoPlay: Boolean
    ) {
        val playable = tracks.filter { !it.streamUrl.isNullOrBlank() && it.isStreamable }
        if (playable.isEmpty()) return
        val clamped = startIndex.coerceIn(0, playable.lastIndex)
        queueItems = playable.map { QueueItem(PlatformSecureRandom.nextHexBytes(8), it) }.toMutableList()
        val active = queueItems[clamped].track
        _state.value = _state.value.copy(
            currentTrack = active,
            queue = queueItems.toList(),
            currentIndex = clamped,
            positionMs = startPositionMs,
            durationMs = active.durationMs,
            status = if (autoPlay) PlaybackStatus.BUFFERING else PlaybackStatus.PAUSED,
            activeSessionTrackId = active.id,
            errorMessage = null
        )
        loadTrackIntoDriver(active, startPositionMs, autoPlay)
    }

    private fun loadTrackIntoDriver(track: Track, positionMs: Long, autoPlay: Boolean) {
        driver.loadAndPlay(
            streamUrl = track.streamUrl.orEmpty(),
            title = track.displayTitle,
            artist = track.artistName,
            album = track.albumName,
            artworkUrl = track.artwork.bestForFullScreen(),
            startPositionMs = positionMs,
            autoPlay = autoPlay
        )
    }

    override suspend fun play() = driver.play()
    override suspend fun pause() = driver.pause()

    override suspend fun togglePlayPause() {
        if (_state.value.isPlaying) driver.pause() else driver.play()
    }

    override suspend fun seekTo(positionMs: Long) {
        driver.seekTo(positionMs.coerceAtLeast(0L))
        _state.value = _state.value.copy(positionMs = positionMs.coerceAtLeast(0L))
    }

    override suspend fun skipNext() {
        val current = _state.value
        val nextIdx = current.currentIndex + 1
        if (nextIdx in queueItems.indices) {
            skipToQueueIndex(nextIdx)
        } else if (current.repeatMode == RepeatMode.ALL && queueItems.isNotEmpty()) {
            skipToQueueIndex(0)
        }
    }

    override suspend fun skipPrevious() {
        val current = _state.value
        if (current.positionMs > 3_500L) {
            seekTo(0L)
        } else {
            val prevIdx = (current.currentIndex - 1).coerceAtLeast(0)
            if (prevIdx in queueItems.indices) {
                skipToQueueIndex(prevIdx)
            }
        }
    }

    override suspend fun skipToQueueIndex(index: Int) {
        val track = queueItems.getOrNull(index)?.track ?: return
        _state.value = _state.value.copy(
            currentTrack = track,
            currentIndex = index,
            positionMs = 0L,
            durationMs = track.durationMs,
            activeSessionTrackId = track.id
        )
        loadTrackIntoDriver(track, 0L, autoPlay = true)
    }

    override suspend fun playNext(track: Track) {
        val idx = (_state.value.currentIndex + 1).coerceIn(0, queueItems.size)
        queueItems.add(idx, QueueItem(PlatformSecureRandom.nextHexBytes(8), track))
        _state.value = _state.value.copy(queue = queueItems.toList())
    }

    override suspend fun addToQueue(track: Track) {
        queueItems.add(QueueItem(PlatformSecureRandom.nextHexBytes(8), track))
        _state.value = _state.value.copy(queue = queueItems.toList())
    }

    override suspend fun removeFromQueue(queueItemId: String) {
        val idx = queueItems.indexOfFirst { it.queueItemId == queueItemId }
        if (idx !in queueItems.indices) return
        queueItems.removeAt(idx)
        _state.value = _state.value.copy(queue = queueItems.toList())
    }

    override suspend fun reorderQueue(fromUpcomingIndex: Int, toUpcomingIndex: Int) {
        val base = (_state.value.currentIndex + 1).coerceAtLeast(0)
        val fromAbs = base + fromUpcomingIndex
        val toAbs = base + toUpcomingIndex
        if (fromAbs !in queueItems.indices || toAbs !in queueItems.indices) return
        val moved = queueItems.removeAt(fromAbs)
        queueItems.add(toAbs, moved)
        _state.value = _state.value.copy(queue = queueItems.toList())
    }

    override suspend fun clearUpcoming() {
        val start = (_state.value.currentIndex + 1).coerceAtLeast(0)
        if (start < queueItems.size) {
            queueItems.subList(start, queueItems.size).clear()
            _state.value = _state.value.copy(queue = queueItems.toList())
        }
    }

    override suspend fun toggleShuffle() {
        _state.value = _state.value.copy(shuffleEnabled = !_state.value.shuffleEnabled)
    }

    override suspend fun setRepeatMode(mode: RepeatMode) {
        _state.value = _state.value.copy(repeatMode = mode)
    }

    override suspend fun setVolume(volume: Float) {
        val v = volume.coerceIn(0f, 1f)
        driver.setVolume(v)
        _state.value = _state.value.copy(volume = v)
    }

    override suspend fun setCrossfadeSeconds(seconds: Int) {
        // iOS single-AVPlayer bridge stores crossfade preference; dual-AVPlayer fade planned on macOS.
    }

    override suspend fun restoreSession(
        tracks: List<Track>,
        currentIndex: Int,
        positionMs: Long,
        shuffleEnabled: Boolean,
        repeatMode: RepeatMode
    ) {
        if (tracks.isEmpty()) return
        setQueueAndPlay(tracks, currentIndex, positionMs, autoPlay = false)
        _state.value = _state.value.copy(shuffleEnabled = shuffleEnabled, repeatMode = repeatMode)
    }
}
