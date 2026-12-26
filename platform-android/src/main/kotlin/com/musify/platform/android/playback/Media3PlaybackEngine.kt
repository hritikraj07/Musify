package com.musify.platform.android.playback

import android.content.ComponentName
import android.content.Context
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.musify.core.security.PlatformSecureRandom
import com.musify.domain.model.PlaybackState
import com.musify.domain.model.PlaybackStatus
import com.musify.domain.model.QueueItem
import com.musify.domain.model.QueueItemOrigin
import com.musify.domain.model.RepeatMode
import com.musify.domain.model.Track
import com.musify.domain.model.identityKey
import com.musify.domain.model.isYouTubeEmbedTrack
import com.musify.domain.model.youtubeVideoIdOrNull
import com.musify.domain.provider.ExternalVideoPlaybackDelegate
import com.musify.domain.provider.PlaybackEngine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class Media3PlaybackEngine(
    private val context: Context
) : PlaybackEngine {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow(PlaybackState())
    override val state: StateFlow<PlaybackState> = _state.asStateFlow()

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controllerDeferred = CompletableDeferred<MediaController>()
    private var queueItems: MutableList<QueueItem> = mutableListOf()
    private var positionTickerJob: Job? = null
    private var desiredCrossfadeSeconds: Int = 0
    private var desiredSkipSilenceEnabled: Boolean = true
    private var desiredUserVolume: Float = 1.0f
    private var externalVideoDelegate: ExternalVideoPlaybackDelegate? = null
    private var externalActiveIndex: Int = -1
    private var externalVideoPlaying: Boolean = false
    private var externalPendingVideoId: String? = null
    private var externalAutoPlayRequested: Boolean = false
    private var engineSelectionSeq: Long = 0L

    override fun attachExternalVideoDelegate(delegate: ExternalVideoPlaybackDelegate?) {
        externalVideoDelegate = delegate
        val pending = externalPendingVideoId
        if (delegate != null && pending != null && isExternalVideoActive() && externalAutoPlayRequested) {
            delegate.loadAndPlay(pending)
        }
    }

    override fun reportExternalVideoState(
        status: PlaybackStatus,
        positionMs: Long?,
        durationMs: Long?,
        errorMessage: String?
    ) {
        if (!isExternalVideoActive()) return
        externalVideoPlaying = status == PlaybackStatus.PLAYING
        val prev = _state.value
        val activeTrack = queueItems.getOrNull(externalActiveIndex)?.track ?: prev.currentTrack
        val nextDuration = durationMs?.takeIf { it > 0L } ?: prev.durationMs
        val updatedTrack = if (activeTrack != null && nextDuration > 0L && activeTrack.durationMs != nextDuration) {
            activeTrack.copy(durationMs = nextDuration, fullDurationMs = nextDuration).also {
                if (externalActiveIndex in queueItems.indices) {
                    queueItems[externalActiveIndex] = queueItems[externalActiveIndex].copy(track = it)
                }
            }
        } else {
            activeTrack
        }
        _state.value = prev.copy(
            currentTrack = updatedTrack,
            queue = queueItems.toList(),
            currentIndex = externalActiveIndex,
            status = status,
            positionMs = positionMs?.coerceAtLeast(0L) ?: prev.positionMs,
            durationMs = nextDuration,
            errorMessage = if (status == PlaybackStatus.PLAYING || status == PlaybackStatus.BUFFERING) null else errorMessage
        )
    }

    private fun isExternalVideoActive(): Boolean = false

    private fun activateExternalVideoAt(index: Int, autoPlay: Boolean) {
        val item = queueItems.getOrNull(index) ?: return
        val vid = item.track.youtubeVideoIdOrNull() ?: return
        stopPositionTicker()
        externalActiveIndex = index
        externalPendingVideoId = vid
        externalVideoPlaying = false
        externalAutoPlayRequested = autoPlay
        scope.launch {
            runCatching {
                val controller = controllerDeferred.await()
                cancelCrossfade(controller)
                controller.pause()
            }
        }
        if (externalVideoDelegate == null) {
            Log.w(
                "MusifyEngine",
                "Skipping yt://embed/ track id=${item.track.id}: no external video delegate attached"
            )
            _state.value = _state.value.copy(
                currentTrack = item.track,
                queue = queueItems.toList(),
                currentIndex = index,
                status = PlaybackStatus.ERROR,
                positionMs = 0L,
                durationMs = item.track.durationMs,
                errorMessage = "This track requires a direct audio stream to play here. Try another song or configure AUDIO_API_BASE_URL.",
                activeSessionTrackId = item.queueItemId
            )
            return
        }
        _state.value = _state.value.copy(
            currentTrack = item.track,
            queue = queueItems.toList(),
            currentIndex = index,
            status = if (autoPlay) PlaybackStatus.BUFFERING else PlaybackStatus.PAUSED,
            positionMs = 0L,
            durationMs = item.track.durationMs,
            errorMessage = null,
            activeSessionTrackId = item.queueItemId
        )
        if (autoPlay) {
            externalVideoDelegate?.loadAndPlay(vid)
        }
    }

    private fun deactivateExternalVideo() {
        if (externalActiveIndex != -1 || externalPendingVideoId != null) {
            externalVideoDelegate?.pause()
            externalActiveIndex = -1
            externalPendingVideoId = null
            externalVideoPlaying = false
            externalAutoPlayRequested = false
        }
    }

    init {
        connectController()
    }

    private fun connectController() {
        val token = SessionToken(context, ComponentName(context, MusifyMediaService::class.java))
        val future = MediaController.Builder(context, token).buildAsync()
        controllerFuture = future
        future.addListener(
            {
                runCatching { future.get() }
                    .onSuccess { controller ->
                        Log.i("MusifyEngine", "MediaController connected to MusifyMediaService")
                        attachListener(controller)
                        if (!controllerDeferred.isCompleted) {
                            controllerDeferred.complete(controller)
                        }
                        controller.volume = desiredUserVolume
                        sendCustomCommand(
                            controller,
                            MusifyMediaService.ACTION_SET_USER_VOLUME,
                            Bundle().apply { putFloat(MusifyMediaService.ARG_VOLUME, desiredUserVolume) }
                        )
                        sendCustomCommand(
                            controller,
                            MusifyMediaService.ACTION_SET_CROSSFADE,
                            Bundle().apply { putInt(MusifyMediaService.ARG_SECONDS, desiredCrossfadeSeconds) }
                        )
                        sendCustomCommand(
                            controller,
                            MusifyMediaService.ACTION_SET_SKIP_SILENCE,
                            Bundle().apply { putBoolean(MusifyMediaService.ARG_ENABLED, desiredSkipSilenceEnabled) }
                        )
                        syncFromController(controller)
                    }
                    .onFailure { err ->
                        Log.e("MusifyEngine", "Failed to connect MediaController", err)
                        _state.value = _state.value.copy(
                            status = PlaybackStatus.ERROR,
                            errorMessage = err.message ?: "Failed to connect playback service."
                        )
                    }
            },
            ContextCompat.getMainExecutor(context)
        )
    }

    private suspend inline fun <T> withController(crossinline block: (MediaController) -> T): T =
        withContext(Dispatchers.Main.immediate) {
            val controller = controllerDeferred.await()
            block(controller)
        }

    private fun attachListener(controller: MediaController) {
        controller.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (isExternalVideoActive()) return
                syncFromController(controller)
                managePositionTicker(controller)
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isExternalVideoActive()) return
                syncFromController(controller)
                managePositionTicker(controller)
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (isExternalVideoActive()) return
                syncFromController(controller)
            }

            override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
                syncFromController(controller)
            }

            override fun onRepeatModeChanged(repeatMode: Int) {
                syncFromController(controller)
            }

            override fun onPlayerError(error: PlaybackException) {
                if (isExternalVideoActive()) return
                val friendly = formatPlaybackError(error)
                Log.e("MusifyEngine", "ExoPlayer error code=${error.errorCodeName}: $friendly", error)
                _state.value = _state.value.copy(
                    status = PlaybackStatus.ERROR,
                    errorMessage = friendly
                )
                stopPositionTicker()
            }
        })
    }

    private fun managePositionTicker(controller: MediaController) {
        if (controller.isPlaying) {
            if (positionTickerJob?.isActive != true) {
                positionTickerJob = scope.launch {
                    while (isActive && controller.isPlaying) {
                        _state.value = _state.value.copy(
                            positionMs = controller.currentPosition.coerceAtLeast(0L),
                            durationMs = controller.duration.takeIf { it > 0L }
                                ?: _state.value.currentTrack?.durationMs
                                ?: 0L
                        )
                        delay(60L)
                    }
                }
            }
        } else {
            stopPositionTicker()
        }
    }

    private fun stopPositionTicker() {
        positionTickerJob?.cancel()
        positionTickerJob = null
    }

    private fun syncFromController(controller: MediaController) {
        if (isExternalVideoActive()) return
        // Resolve the active queue entry by stable mediaId first so metadata, artwork,
        // and lyrics never drift onto the wrong track during crossfade swaps or rapid skips.
        val activeMediaId = controller.currentMediaItem?.mediaId
        val matchedIndexById = if (!activeMediaId.isNullOrBlank()) {
            queueItems.indexOfFirst { it.queueItemId == activeMediaId }
        } else {
            -1
        }
        // Ignore stale transitional callbacks where Media3 still reports an old mediaId
        // that is no longer present in the newly installed queueItems.
        if (!activeMediaId.isNullOrBlank() && matchedIndexById !in queueItems.indices && queueItems.isNotEmpty()) {
            return
        }
        val currentIdx = when {
            matchedIndexById in queueItems.indices -> matchedIndexById
            activeMediaId.isNullOrBlank() && controller.currentMediaItemIndex in queueItems.indices -> controller.currentMediaItemIndex
            else -> -1
        }
        val activeItem = queueItems.getOrNull(currentIdx)
        val activeTrack = activeItem?.track

        val status = when {
            controller.playerError != null -> PlaybackStatus.ERROR
            controller.playbackState == Player.STATE_BUFFERING -> PlaybackStatus.BUFFERING
            controller.isPlaying -> PlaybackStatus.PLAYING
            controller.playbackState == Player.STATE_ENDED -> PlaybackStatus.ENDED
            activeTrack != null -> PlaybackStatus.PAUSED
            else -> PlaybackStatus.IDLE
        }

        if (status == PlaybackStatus.ENDED && activeTrack != null && !activeTrack.isPreviewOnly) {
            val expectedFull = activeTrack.fullDurationMs ?: activeTrack.durationMs
            val endPos = controller.currentPosition.coerceAtLeast(0L)
            if (expectedFull >= 60_000L && endPos > 0L && endPos < (expectedFull * 0.80f).toLong()) {
                Log.w(
                    "MusifySourceResolver",
                    "PLAYBACK_ENDED_EARLY reqId=${activeTrack.id} src=${activeTrack.provider} " +
                        "endPos=${endPos}ms expectedDur=${expectedFull}ms measuredDur=${controller.duration}ms"
                )
            }
        }

        val repeat = when (controller.repeatMode) {
            Player.REPEAT_MODE_ONE -> RepeatMode.ONE
            Player.REPEAT_MODE_ALL -> RepeatMode.ALL
            else -> RepeatMode.OFF
        }

        val measuredDur = controller.duration.takeIf { it > 0L }
        val normalizedTrack = if (
            activeTrack != null &&
            measuredDur != null &&
            !activeTrack.isPreviewOnly &&
            (activeTrack.fullDurationMs ?: 0L) >= 60_000L &&
            measuredDur in 1_000L..38_000L
        ) {
            Log.w(
                "MusifyEngine",
                "Runtime preview discrepancy detected: track=${activeTrack.id} expected=${activeTrack.fullDurationMs}ms actual=${measuredDur}ms"
            )
            val previewLabel = if (measuredDur in 28_000L..32_000L) "30-second preview" else "${measuredDur / 1000L}-second preview"
            val corrected = activeTrack.copy(
                isPreviewOnly = true,
                isDownloadable = false,
                durationMs = measuredDur,
                attributionNote = previewLabel
            )
            if (currentIdx in queueItems.indices) {
                queueItems[currentIdx] = queueItems[currentIdx].copy(track = corrected)
            }
            corrected
        } else {
            activeTrack
        }

        val resolvedDuration = when {
            measuredDur != null -> measuredDur
            normalizedTrack?.isPreviewOnly == true -> normalizedTrack.durationMs.coerceAtMost(35_000L).takeIf { it > 0L } ?: 30_000L
            else -> normalizedTrack?.durationMs ?: 0L
        }

        _state.value = _state.value.copy(
            currentTrack = normalizedTrack,
            queue = queueItems.toList(),
            currentIndex = if (currentIdx in queueItems.indices) currentIdx else -1,
            status = status,
            positionMs = controller.currentPosition.coerceAtLeast(0L),
            durationMs = resolvedDuration,
            shuffleEnabled = controller.shuffleModeEnabled,
            repeatMode = repeat,
            volume = desiredUserVolume,
            errorMessage = controller.playerError?.let { formatPlaybackError(it) },
            activeSessionTrackId = activeItem?.queueItemId
        )
    }

    private fun formatPlaybackError(error: PlaybackException): String {
        val code = error.errorCodeName
        val detail = error.message?.takeIf { it.isNotBlank() }
        return when (error.errorCode) {
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ->
                "Audio server rejected this stream ($code). Try another track."
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ->
                "Network error while streaming audio. Check your connection and retry."
            PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ->
                "Audio file is no longer available from the source."
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED ->
                "Unsupported audio format returned by provider ($code)."
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED ->
                "Device audio decoder couldn't play this stream ($code)."
            else -> detail?.let { "Playback failed ($code): $it" }
                ?: "Playback failed ($code). The stream may be unavailable."
        }
    }

    override suspend fun setQueueAndPlay(
        tracks: List<Track>,
        startIndex: Int,
        startPositionMs: Long,
        autoPlay: Boolean
    ) {
        val mySeq = withContext(Dispatchers.Main.immediate) { ++engineSelectionSeq }
        withContext(Dispatchers.Main.immediate) {
            if (mySeq != engineSelectionSeq) return@withContext
            val requestedTrack = tracks.getOrNull(startIndex)
            if (requestedTrack == null ||
                requestedTrack.streamUrl.isNullOrBlank() ||
                !requestedTrack.isStreamable ||
                requestedTrack.isYouTubeEmbedTrack()
            ) {
                // Never silently fall back to playing a different track from contextTracks!
                if (controllerDeferred.isCompleted) {
                    val controller = controllerDeferred.await()
                    if (mySeq == engineSelectionSeq) {
                        cancelCrossfade(controller)
                        controller.pause()
                    }
                }
                if (mySeq == engineSelectionSeq) {
                    _state.value = _state.value.copy(
                        currentTrack = requestedTrack ?: _state.value.currentTrack,
                        status = PlaybackStatus.ERROR,
                        errorMessage = "No playable audio stream URL is available for \"${requestedTrack?.displayTitle ?: "this track"}\"."
                    )
                }
                return@withContext
            }

            val requestedKey = requestedTrack.identityKey()
            val seenKeys = HashSet<String>()
            val playable = ArrayList<Track>(tracks.size)
            var matchedPlayableIndex = -1
            for (item in tracks) {
                val u = item.streamUrl
                if (u.isNullOrBlank() || !item.isStreamable || item.isYouTubeEmbedTrack()) continue
                val key = item.identityKey()
                if (!seenKeys.add(key)) continue
                if (key == requestedKey) {
                    matchedPlayableIndex = playable.size
                    playable.add(requestedTrack)
                } else {
                    playable.add(item)
                }
            }
            if (matchedPlayableIndex < 0) {
                matchedPlayableIndex = 0
                playable.add(0, requestedTrack)
            }

            queueItems = playable.map { QueueItem(queueItemId = newQueueId(), track = it) }.toMutableList()
            val selectedItem = queueItems[matchedPlayableIndex]
            deactivateExternalVideo()
            // Publish the exact selected track immediately on the Main thread before awaiting controller.
            _state.value = _state.value.copy(
                currentTrack = selectedItem.track,
                queue = queueItems.toList(),
                currentIndex = matchedPlayableIndex,
                status = if (autoPlay) PlaybackStatus.BUFFERING else PlaybackStatus.PAUSED,
                positionMs = startPositionMs.coerceAtLeast(0L),
                durationMs = selectedItem.track.durationMs,
                errorMessage = null,
                activeSessionTrackId = selectedItem.queueItemId
            )

            val controller = controllerDeferred.await()
            if (mySeq != engineSelectionSeq) return@withContext
            cancelCrossfade(controller)
            val mediaItems = queueItems.map { it.toMediaItem() }
            val targetTrack = selectedItem.track
            val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            val sysVol = audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: -1
            val sysMax = audioManager?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: -1
            Log.i(
                "MusifyEngine",
                "Preparing track id=${targetTrack.id} key=${targetTrack.identityKey()} sourceType=${targetTrack.sourceType} url=${MusifyMediaService.sanitizeUriForLog(targetTrack.streamUrl)} dur=${targetTrack.durationMs}ms sysMusicVol=$sysVol/$sysMax userVol=$desiredUserVolume"
            )

            controller.volume = desiredUserVolume
            sendCustomCommand(
                controller,
                MusifyMediaService.ACTION_SET_USER_VOLUME,
                Bundle().apply { putFloat(MusifyMediaService.ARG_VOLUME, desiredUserVolume) }
            )
            controller.setMediaItems(mediaItems, matchedPlayableIndex, startPositionMs.coerceAtLeast(0L))
            controller.playWhenReady = autoPlay
            controller.prepare()
            syncFromController(controller)
            managePositionTicker(controller)
        }
    }

    override suspend fun play() {
        if (isExternalVideoActive()) {
            val vid = externalPendingVideoId
            externalAutoPlayRequested = true
            if ((_state.value.status == PlaybackStatus.ERROR || _state.value.status == PlaybackStatus.ENDED) && vid != null) {
                _state.value = _state.value.copy(status = PlaybackStatus.BUFFERING, errorMessage = null)
                externalVideoDelegate?.loadAndPlay(vid)
            } else {
                externalVideoDelegate?.play()
            }
            return
        }
        withController { controller ->
            controller.play()
            syncFromController(controller)
            managePositionTicker(controller)
        }
    }

    override suspend fun pause() {
        if (isExternalVideoActive()) {
            externalAutoPlayRequested = false
            externalVideoDelegate?.pause()
            _state.value = _state.value.copy(status = PlaybackStatus.PAUSED)
            return
        }
        withController { controller ->
            controller.pause()
            syncFromController(controller)
        }
    }

    override suspend fun togglePlayPause() {
        if (isExternalVideoActive()) {
            if (externalVideoPlaying || _state.value.status == PlaybackStatus.PLAYING) {
                externalAutoPlayRequested = false
                externalVideoDelegate?.pause()
            } else {
                val vid = externalPendingVideoId
                externalAutoPlayRequested = true
                if ((_state.value.status == PlaybackStatus.ENDED || _state.value.status == PlaybackStatus.ERROR) && vid != null) {
                    _state.value = _state.value.copy(status = PlaybackStatus.BUFFERING, errorMessage = null)
                    externalVideoDelegate?.loadAndPlay(vid)
                } else {
                    externalVideoDelegate?.play()
                }
            }
            return
        }
        withController { controller ->
            if (controller.isPlaying) {
                controller.pause()
            } else {
                if (controller.playbackState == Player.STATE_IDLE && controller.mediaItemCount > 0) {
                    controller.prepare()
                }
                if (controller.playbackState == Player.STATE_ENDED) {
                    controller.seekTo(0L)
                }
                controller.play()
            }
            syncFromController(controller)
            managePositionTicker(controller)
        }
    }

    override suspend fun seekTo(positionMs: Long) {
        val clamped = positionMs.coerceAtLeast(0L)
        if (isExternalVideoActive()) {
            externalVideoDelegate?.seekToSeconds(clamped / 1000f)
            _state.value = _state.value.copy(positionMs = clamped)
            return
        }
        withController { controller ->
            cancelCrossfade(controller)
            controller.seekTo(clamped)
            _state.value = _state.value.copy(positionMs = clamped)
        }
    }

    override suspend fun skipNext() {
        withController { controller ->
            if (queueItems.isEmpty()) return@withController
            engineSelectionSeq++
            cancelCrossfade(controller)
            if (controller.hasNextMediaItem()) {
                controller.seekToNextMediaItem()
                controller.play()
            }
            syncFromController(controller)
        }
    }

    override suspend fun skipPrevious() {
        withController { controller ->
            if (queueItems.isEmpty()) return@withController
            engineSelectionSeq++
            cancelCrossfade(controller)
            if (controller.currentPosition > PREVIOUS_RESTART_THRESHOLD_MS) {
                controller.seekTo(0L)
            } else if (controller.hasPreviousMediaItem()) {
                controller.seekToPreviousMediaItem()
            } else {
                controller.seekTo(0L)
            }
            syncFromController(controller)
        }
    }

    override suspend fun skipToQueueIndex(index: Int) {
        withController { controller ->
            if (index in queueItems.indices) {
                engineSelectionSeq++
                cancelCrossfade(controller)
                controller.seekToDefaultPosition(index)
                controller.play()
                syncFromController(controller)
            }
        }
    }

    override suspend fun playNext(track: Track) {
        if (track.streamUrl.isNullOrBlank()) return
        withController { controller ->
            val insertIndex = (controller.currentMediaItemIndex + 1).coerceIn(0, queueItems.size)
            val newItem = QueueItem(queueItemId = newQueueId(), track = track, origin = QueueItemOrigin.MANUAL)
            queueItems.add(insertIndex, newItem)
            controller.addMediaItem(insertIndex, newItem.toMediaItem())
            syncFromController(controller)
        }
    }

    override suspend fun addToQueue(track: Track) {
        if (track.streamUrl.isNullOrBlank()) return
        withController { controller ->
            // Insert manually added items AFTER existing manual items, ALWAYS ahead of radio autoplay picks
            val cur = controller.currentMediaItemIndex.coerceAtLeast(-1)
            val firstRadioIdx = queueItems.withIndex()
                .firstOrNull { (idx, item) -> idx > cur && item.origin == QueueItemOrigin.RADIO_AUTOPLAY }
                ?.index
            val insertIndex = firstRadioIdx ?: queueItems.size
            val newItem = QueueItem(queueItemId = newQueueId(), track = track, origin = QueueItemOrigin.MANUAL)
            queueItems.add(insertIndex, newItem)
            controller.addMediaItem(insertIndex, newItem.toMediaItem())
            syncFromController(controller)
        }
    }

    override suspend fun appendRadioTracks(tracks: List<Track>) {
        val playable = tracks.filter { !it.streamUrl.isNullOrBlank() && it.isStreamable }
        if (playable.isEmpty()) return
        withController { controller ->
            val existingKeys = queueItems.map { it.track.identityKey() }.toSet()
            val unique = playable.filterNot { it.identityKey() in existingKeys }
            if (unique.isEmpty()) return@withController
            val newItems = unique.map {
                QueueItem(queueItemId = newQueueId(), track = it, origin = QueueItemOrigin.RADIO_AUTOPLAY)
            }
            queueItems.addAll(newItems)
            controller.addMediaItems(newItems.map { it.toMediaItem() })
            syncFromController(controller)
        }
    }

    override suspend fun clearRadioUpcoming() = withController { controller ->
        val cur = controller.currentMediaItemIndex
        var idx = queueItems.lastIndex
        while (idx > cur) {
            if (queueItems[idx].origin == QueueItemOrigin.RADIO_AUTOPLAY) {
                queueItems.removeAt(idx)
                controller.removeMediaItem(idx)
            }
            idx--
        }
        syncFromController(controller)
    }

    override suspend fun setAutoplayRadioState(enabled: Boolean, fetching: Boolean) {
        _state.value = _state.value.copy(
            autoplayRadioEnabled = enabled,
            isRadioFetching = fetching
        )
    }

    override suspend fun removeFromQueue(queueItemId: String) = withController { controller ->
        val index = queueItems.indexOfFirst { it.queueItemId == queueItemId }
        if (index !in queueItems.indices) return@withController
        queueItems.removeAt(index)
        controller.removeMediaItem(index)
        if (queueItems.isEmpty()) {
            controller.stop()
            _state.value = _state.value.copy(
                currentTrack = null,
                queue = emptyList(),
                currentIndex = -1,
                status = PlaybackStatus.IDLE,
                positionMs = 0L,
                durationMs = 0L,
                activeSessionTrackId = null
            )
            return@withController
        }
        syncFromController(controller)
    }

    override suspend fun reorderQueue(fromUpcomingIndex: Int, toUpcomingIndex: Int) = withController { controller ->
        val baseOffset = (controller.currentMediaItemIndex + 1).coerceAtLeast(0)
        val fromAbs = baseOffset + fromUpcomingIndex
        val toAbs = baseOffset + toUpcomingIndex
        if (fromAbs !in queueItems.indices || toAbs !in queueItems.indices || fromAbs == toAbs) return@withController

        val moved = queueItems.removeAt(fromAbs)
        queueItems.add(toAbs, moved)
        controller.moveMediaItem(fromAbs, toAbs)
        syncFromController(controller)
    }

    override suspend fun clearUpcoming() = withController { controller ->
        val currentIdx = controller.currentMediaItemIndex
        if (currentIdx + 1 >= queueItems.size) return@withController
        val removeStart = (currentIdx + 1).coerceAtLeast(0)
        val removeCount = queueItems.size - removeStart
        if (removeCount > 0) {
            queueItems.subList(removeStart, queueItems.size).clear()
            controller.removeMediaItems(removeStart, removeStart + removeCount)
            syncFromController(controller)
        }
    }

    override suspend fun toggleShuffle() = withController { controller ->
        controller.shuffleModeEnabled = !controller.shuffleModeEnabled
        syncFromController(controller)
    }

    override suspend fun setRepeatMode(mode: RepeatMode) = withController { controller ->
        if (mode == RepeatMode.ONE) {
            cancelCrossfade(controller)
        }
        controller.repeatMode = when (mode) {
            RepeatMode.OFF -> Player.REPEAT_MODE_OFF
            RepeatMode.ONE -> Player.REPEAT_MODE_ONE
            RepeatMode.ALL -> Player.REPEAT_MODE_ALL
        }
        syncFromController(controller)
    }

    override suspend fun setVolume(volume: Float) = withController { controller ->
        val clamped = volume.coerceIn(0f, 1f)
        desiredUserVolume = clamped
        controller.volume = clamped
        sendCustomCommand(
            controller,
            MusifyMediaService.ACTION_SET_USER_VOLUME,
            Bundle().apply { putFloat(MusifyMediaService.ARG_VOLUME, clamped) }
        )
        syncFromController(controller)
    }

    override suspend fun setCrossfadeSeconds(seconds: Int) = withController { controller ->
        desiredCrossfadeSeconds = seconds.coerceIn(0, 12)
        sendCustomCommand(
            controller,
            MusifyMediaService.ACTION_SET_CROSSFADE,
            Bundle().apply { putInt(MusifyMediaService.ARG_SECONDS, desiredCrossfadeSeconds) }
        )
    }

    override suspend fun setSkipSilenceEnabled(enabled: Boolean) = withController { controller ->
        desiredSkipSilenceEnabled = enabled
        sendCustomCommand(
            controller,
            MusifyMediaService.ACTION_SET_SKIP_SILENCE,
            Bundle().apply { putBoolean(MusifyMediaService.ARG_ENABLED, enabled) }
        )
    }

    override suspend fun replaceQueueItem(index: Int, updatedTrack: Track) = withController { controller ->
        if (index !in queueItems.indices) return@withController
        val isActivePlaying = index == controller.currentMediaItemIndex && controller.isPlaying
        if (isActivePlaying) return@withController
        val oldItem = queueItems[index]
        val newItem = oldItem.copy(track = updatedTrack)
        queueItems[index] = newItem
        controller.replaceMediaItem(index, newItem.toMediaItem())
        syncFromController(controller)
    }

    override suspend fun replaceCurrentTrackAndResume(
        queueItemId: String,
        updatedTrack: Track,
        positionMs: Long
    ) = withController { controller ->
        val index = queueItems.indexOfFirst { it.queueItemId == queueItemId }
        if (index !in queueItems.indices) return@withController
        cancelCrossfade(controller)
        val oldItem = queueItems[index]
        val newItem = oldItem.copy(track = updatedTrack)
        queueItems[index] = newItem
        controller.replaceMediaItem(index, newItem.toMediaItem())
        controller.seekTo(index, positionMs.coerceAtLeast(0L))
        controller.prepare()
        controller.play()
        syncFromController(controller)
        managePositionTicker(controller)
    }

    override suspend fun setPlaylistContext(
        playlistId: String?,
        playlistName: String?,
        playlistRadioEnabled: Boolean
    ) {
        _state.value = _state.value.copy(
            sourcePlaylistId = playlistId,
            sourcePlaylistName = playlistName,
            playlistRadioEnabled = playlistRadioEnabled
        )
    }

    override suspend fun addTracksToManualQueue(tracks: List<Track>): Int {
        val playable = tracks.filter { !it.streamUrl.isNullOrBlank() && it.isStreamable }
        if (playable.isEmpty()) return 0
        return withController { controller ->
            val cur = controller.currentMediaItemIndex.coerceAtLeast(-1)
            val existingUpcomingManualKeys = queueItems
                .drop((cur + 1).coerceAtLeast(0))
                .filter { it.origin == QueueItemOrigin.MANUAL }
                .map { it.track.identityKey() }
                .toSet()
            val toAdd = playable.filterNot { it.identityKey() in existingUpcomingManualKeys }
            if (toAdd.isEmpty()) return@withController 0
            val firstRadioIdx = queueItems.withIndex()
                .firstOrNull { (idx, item) -> idx > cur && item.origin == QueueItemOrigin.RADIO_AUTOPLAY }
                ?.index
            val insertIndex = firstRadioIdx ?: queueItems.size
            val newItems = toAdd.map {
                QueueItem(queueItemId = newQueueId(), track = it, origin = QueueItemOrigin.MANUAL)
            }
            queueItems.addAll(insertIndex, newItems)
            controller.addMediaItems(insertIndex, newItems.map { it.toMediaItem() })
            syncFromController(controller)
            newItems.size
        }
    }

    private fun cancelCrossfade(controller: MediaController) {
        sendCustomCommand(controller, MusifyMediaService.ACTION_CANCEL_CROSSFADE, Bundle.EMPTY)
    }

    private fun sendCustomCommand(controller: MediaController, action: String, args: Bundle) {
        runCatching {
            controller.sendCustomCommand(SessionCommand(action, Bundle.EMPTY), args)
        }.onFailure { err ->
            Log.w("MusifyEngine", "Custom command $action failed", err)
        }
    }

    override suspend fun restoreSession(
        tracks: List<Track>,
        currentIndex: Int,
        positionMs: Long,
        shuffleEnabled: Boolean,
        repeatMode: RepeatMode
    ) {
        if (tracks.isEmpty()) return
        val hasExistingSession = withController { controller ->
            if (controller.mediaItemCount > 0) {
                syncFromController(controller)
                true
            } else {
                false
            }
        }
        if (hasExistingSession) return

        setQueueAndPlay(
            tracks = tracks,
            startIndex = currentIndex,
            startPositionMs = positionMs,
            autoPlay = false
        )
        withController { controller ->
            controller.shuffleModeEnabled = shuffleEnabled
        }
        setRepeatMode(repeatMode)
    }

    private fun QueueItem.toMediaItem(): MediaItem {
        val artUri = track.artwork.bestForFullScreen()?.let { Uri.parse(it) }
        val metadata = MediaMetadata.Builder()
            .setTitle(track.displayTitle)
            .setArtist(track.artistName)
            .setAlbumTitle(track.albumName)
            .setArtworkUri(artUri)
            .setIsBrowsable(false)
            .setIsPlayable(true)
            .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
            .build()
        return MediaItem.Builder()
            .setMediaId(queueItemId)
            .setUri(Uri.parse(track.streamUrl.orEmpty()))
            .setMediaMetadata(metadata)
            .build()
    }

    private fun newQueueId(): String = PlatformSecureRandom.nextHexBytes(8)

    private companion object {
        const val PREVIOUS_RESTART_THRESHOLD_MS = 3_000L
    }
}
