package com.musify.data.repository

import com.musify.core.logging.MusifyLogger
import com.musify.core.security.PlatformSecureRandom
import com.musify.core.time.currentTimeMillis
import com.musify.data.local.PlaybackSessionStore
import com.musify.data.local.SettingsStore
import com.musify.data.playback.AudioSourceResolverImpl
import com.musify.domain.dedup.TrackDeduplicator
import com.musify.domain.model.LanguageClassifier
import com.musify.domain.model.ListeningEvent
import com.musify.domain.model.ListeningEventType
import com.musify.domain.model.PlaybackAvailability
import com.musify.domain.model.PlaybackDurationPolicy
import com.musify.domain.model.PlaybackState
import com.musify.domain.model.PlaybackStatus
import com.musify.domain.model.RepeatMode
import com.musify.domain.model.SavedPlaybackSession
import com.musify.domain.model.Track
import com.musify.domain.model.identityKey
import com.musify.domain.provider.AudioSourceResolver
import com.musify.domain.provider.ConnectivityStatusProvider
import com.musify.domain.provider.LocalMusicProvider
import com.musify.domain.provider.PlaybackEngine
import com.musify.domain.provider.PlaybackStreamProvider
import com.musify.domain.provider.SearchProvider
import com.musify.domain.recommendation.RecommendationEngine
import com.musify.domain.repository.DownloadRepository
import com.musify.domain.repository.LibraryRepository
import com.musify.domain.repository.ListeningTelemetryRepository
import com.musify.domain.repository.PlaybackController
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.concurrent.Volatile

class PlaybackControllerImpl(
    private val engine: PlaybackEngine,
    streamProviders: List<PlaybackStreamProvider>,
    private val libraryRepository: LibraryRepository,
    private val sessionStore: PlaybackSessionStore,
    private val settingsStore: SettingsStore,
    private val downloadRepository: DownloadRepository? = null,
    fullTrackSearchProviders: List<SearchProvider> = emptyList(),
    localMusicProvider: LocalMusicProvider? = null,
    previewFallbackSearchProvider: SearchProvider? = null,
    private val listeningTelemetry: ListeningTelemetryRepository? = null,
    private val radioCandidatesProvider: (suspend (Track) -> List<Track>)? = null,
    private val recommendationEngine: RecommendationEngine = RecommendationEngine(TrackDeduplicator()),
    private val sourceResolver: AudioSourceResolver = AudioSourceResolverImpl(
        streamProviders = streamProviders,
        fullTrackSearchProviders = fullTrackSearchProviders,
        downloadRepository = downloadRepository,
        localMusicProvider = localMusicProvider,
        previewFallbackSearchProvider = previewFallbackSearchProvider
    ),
    backgroundDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val connectivityStatusProvider: ConnectivityStatusProvider? = null
) : PlaybackController {

    private val scope = CoroutineScope(SupervisorJob() + backgroundDispatcher)
    private val deduplicator = TrackDeduplicator()

    override val playbackState: StateFlow<PlaybackState> = engine.state

    private var lastCountedSessionTrackId: String? = null
    private var lastTrackedTrack: Track? = null
    private var lastTrackedMaxPosMs: Long = 0L
    private var lastTrackedDurationMs: Long = 0L
    private var emittedMeaningfulForTrackId: String? = null
    private val sessionPlayedCanonicalKeys = HashSet<String>()
    private var lastSavedAtMs: Long = 0L
    private var prefetchJob: Job? = null
    private var playRequestJob: Job? = null
    private var radioFetchJob: Job? = null
    private val radioFailedSeedCooldown = HashMap<String, Long>()
    private val errorRetryCounts = HashMap<String, Int>()
    private val prematureCutoffRetries = HashMap<String, Int>()
    @Volatile
    private var selectionSeq: Long = 0L
    @Volatile
    private var verifiedUpcomingIds: Set<String> = emptySet()

    private fun nextSelectionSeq(): Long = ++selectionSeq

    private fun deduplicatePreservingSelection(
        selected: Track,
        contextTracks: List<Track>
    ): Pair<List<Track>, Int> {
        val selectedKey = selected.identityKey()
        val seenKeys = HashSet<String>()
        val result = ArrayList<Track>(contextTracks.size + 1)
        var selectedIndex = -1

        for (candidate in contextTracks) {
            val key = candidate.identityKey()
            if (!seenKeys.add(key)) continue
            if (key == selectedKey) {
                selectedIndex = result.size
                // Always keep the exact clicked Track instance (metadata/provider/ID/streamUrl).
                result.add(selected)
            } else {
                result.add(candidate)
            }
        }
        if (selectedIndex < 0) {
            selectedIndex = 0
            result.add(0, selected)
        }
        return result to selectedIndex
    }

    // Playlist context & Endless Playlist Radio state (separate from global Autoplay Radio)
    private var activePlaylistId: String? = null
    private var activePlaylistName: String? = null
    private var playlistRadioEnabled: Boolean = false
    private var playlistRadioPool: List<Track> = emptyList()
    private val playlistRadioCyclePlayedIds = HashSet<String>()
    private val playlistRadioUnavailableIds = HashSet<String>()
    private var lastSavedPlaylistPosAtMs: Long = 0L

    init {
        scope.launch {
            settingsStore.settings
                .map { it.crossfadeSeconds }
                .distinctUntilChanged()
                .collect { seconds ->
                    engine.setCrossfadeSeconds(seconds)
                }
        }
        scope.launch {
            settingsStore.settings
                .map { it.skipSilenceEnabled }
                .distinctUntilChanged()
                .collect { enabled ->
                    engine.setSkipSilenceEnabled(enabled)
                }
        }
        connectivityStatusProvider?.let { monitor ->
            scope.launch {
                var wasOnline = monitor.isOnline.value
                monitor.isOnline.collect { online ->
                    if (online && !wasOnline) {
                        // Hotspot/network reconnected: allow fresh recovery retries without recreating the player
                        MusifyLogger.i("MusifyNetwork", "Connectivity restored -> clearing stream retry counters")
                        errorRetryCounts.clear()
                        radioFailedSeedCooldown.clear()
                        val st = playbackState.value
                        val cur = st.currentTrack
                        if (cur != null && st.status == PlaybackStatus.ERROR) {
                            scope.launch {
                                recoverFromStreamError(cur, st.activeSessionTrackId, st.currentIndex, st.positionMs)
                            }
                        }
                    }
                    wasOnline = online
                }
            }
        }
        scope.launch {
            libraryRepository.observeUserPlaylists().collect { playlists ->
                val plId = activePlaylistId ?: return@collect
                val updated = playlists.firstOrNull { it.id == plId } ?: return@collect
                activePlaylistName = updated.name
                playlistRadioPool = updated.tracks
                if (playlistRadioEnabled) {
                    val liveIds = updated.tracks.map { it.id }.toSet()
                    playlistRadioCyclePlayedIds.retainAll(liveIds)
                    playlistRadioUnavailableIds.retainAll(liveIds)
                }
            }
        }
        scope.launch {
            settingsStore.settings
                .map { it.autoplayRadioEnabled }
                .distinctUntilChanged()
                .collect { enabled ->
                    engine.setAutoplayRadioState(enabled = enabled, fetching = false)
                    if (!enabled && !playlistRadioEnabled) {
                        radioFetchJob?.cancel()
                        engine.clearRadioUpcoming()
                    } else if (enabled || playlistRadioEnabled) {
                        val curState = playbackState.value
                        if (curState.currentTrack != null && curState.upcomingItems.size <= RADIO_LOW_WATERMARK) {
                            scheduleRadioReplenish(curState, autoPlayIfEnded = false)
                        }
                    }
                }
        }
        scope.launch {
            engine.state.collect { state ->
                val current = state.currentTrack
                val sessionKey = state.activeSessionTrackId ?: current?.identityKey()
                val trackKey = current?.identityKey()
                if (current != null && state.status == PlaybackStatus.PLAYING) {
                    if (lastCountedSessionTrackId != sessionKey) {
                        finalizePreviousTrackTelemetry(wasCompleted = false)
                        lastCountedSessionTrackId = sessionKey
                        lastTrackedTrack = current
                        lastTrackedMaxPosMs = state.positionMs
                        lastTrackedDurationMs = state.durationMs.takeIf { it > 0L } ?: current.durationMs
                        emittedMeaningfulForTrackId = null
                        val canon = deduplicator.canonicalKey(current)
                        val isReplay = !sessionPlayedCanonicalKeys.add(canon)
                        libraryRepository.recordPlayHistory(current)
                        emitTelemetry(
                            track = current,
                            type = if (isReplay) ListeningEventType.REPLAYED else ListeningEventType.PLAY_STARTED,
                            listenMs = 0L,
                            completion = 0f
                        )
                        scheduleUpcomingQueueResolution(state)
                        if (state.upcomingItems.size <= RADIO_LOW_WATERMARK) {
                            scheduleRadioReplenish(state, autoPlayIfEnded = false)
                        }
                    } else {
                        if (state.positionMs > lastTrackedMaxPosMs) lastTrackedMaxPosMs = state.positionMs
                        if (state.durationMs > 0L) lastTrackedDurationMs = state.durationMs
                        val dur = lastTrackedDurationMs
                        if (dur > 0L && lastTrackedMaxPosMs >= minOf(30_000L, (dur * 0.4f).toLong()) &&
                            emittedMeaningfulForTrackId != current.id
                        ) {
                            emittedMeaningfulForTrackId = current.id
                            val frac = (lastTrackedMaxPosMs.toFloat() / dur.toFloat()).coerceIn(0f, 1f)
                            emitTelemetry(current, ListeningEventType.MEANINGFUL_LISTEN, lastTrackedMaxPosMs, frac)
                            if (!current.isPreviewOnly && current.sourceType == com.musify.domain.model.TrackSourceType.STREAMING) {
                                scope.launch { libraryRepository.prependTrackToCachedPlaylist(current) }
                            }
                        }
                    }
                } else if (current != null && state.status == PlaybackStatus.ENDED &&
                    lastTrackedTrack?.identityKey() == trackKey
                ) {
                    val safePos = maxOf(state.positionMs, lastTrackedMaxPosMs)
                    val canonicalDur = current.fullDurationMs ?: current.durationMs
                    val retryKey = trackKey ?: current.id
                    val cutoffDecision = PlaybackDurationPolicy.evaluateCompletion(
                        currentPositionMs = safePos,
                        canonicalDurationMs = canonicalDur,
                        playerDurationMs = state.durationMs,
                        isPreviewOnly = current.isPreviewOnly,
                        retriesUsed = prematureCutoffRetries[retryKey] ?: 0
                    )
                    if (cutoffDecision is PlaybackDurationPolicy.CompletionDecision.RecoverPrematureCutoff) {
                        prematureCutoffRetries[retryKey] = cutoffDecision.retryAttempt
                        val expectedSeq = selectionSeq
                        val expectedQueueItemId = state.activeSessionTrackId
                        MusifyLogger.w(
                            "MusifySourceResolver",
                            "Premature cutoff detected for id=${current.id} at ${cutoffDecision.resumePositionMs}ms " +
                                "(canonical=${canonicalDur}ms player=${state.durationMs}ms), retry=${cutoffDecision.retryAttempt}"
                        )
                        scope.launch {
                            sourceResolver.markUrlRefused(current.id, current.streamUrl)
                            recoverFromStreamError(
                                failedTrack = current,
                                queueItemId = expectedQueueItemId,
                                currentIndex = state.currentIndex,
                                positionMs = cutoffDecision.resumePositionMs,
                                expectedSeq = expectedSeq
                            )
                        }
                    } else {
                        prematureCutoffRetries.remove(retryKey)
                        finalizePreviousTrackTelemetry(wasCompleted = true)
                        if (!current.isPreviewOnly && current.sourceType == com.musify.domain.model.TrackSourceType.STREAMING) {
                            scope.launch { libraryRepository.prependTrackToCachedPlaylist(current) }
                        }
                        lastTrackedTrack = null
                        activePlaylistId?.let { plId ->
                            scope.launch { libraryRepository.savePlaylistPlaybackPosition(plId, current.id, 0L) }
                        }
                        if (state.repeatMode == RepeatMode.OFF &&
                            state.upcomingItems.isEmpty() &&
                            (playlistRadioEnabled || settingsStore.settings.value.autoplayRadioEnabled)
                        ) {
                            scheduleRadioReplenish(state, autoPlayIfEnded = true)
                        }
                    }
                }
                if (current != null && state.status == PlaybackStatus.ERROR) {
                    val retryKey = trackKey ?: current.id
                    val attempts = errorRetryCounts[retryKey] ?: 0
                    val expectedSeq = selectionSeq
                    val expectedQueueItemId = state.activeSessionTrackId
                    if (attempts < MAX_ERROR_RETRIES) {
                        errorRetryCounts[retryKey] = attempts + 1
                        scope.launch {
                            recoverFromStreamError(
                                failedTrack = current,
                                queueItemId = expectedQueueItemId,
                                currentIndex = state.currentIndex,
                                positionMs = state.positionMs,
                                expectedSeq = expectedSeq
                            )
                        }
                    } else if (state.repeatMode != RepeatMode.ONE && state.upcomingItems.isNotEmpty()) {
                        errorRetryCounts[retryKey] = attempts + 1
                        MusifyLogger.w("MusifySourceResolver", "Skipping unrecoverable track id=${current.id} after $attempts retries")
                        scope.launch {
                            if (selectionSeq == expectedSeq &&
                                playbackState.value.activeSessionTrackId == expectedQueueItemId
                            ) {
                                engine.skipNext()
                            }
                        }
                    }
                }
                val now = currentTimeMillis()
                if (current != null && (now - lastSavedAtMs > 5_000L || state.status == PlaybackStatus.PAUSED)) {
                    lastSavedAtMs = now
                    saveCurrentSession(state)
                }
                val plId = activePlaylistId
                if (current != null && plId != null && (now - lastSavedPlaylistPosAtMs > 5_000L || state.status == PlaybackStatus.PAUSED)) {
                    val dur = state.durationMs.takeIf { it > 0L } ?: current.durationMs
                    val finished = dur > 0L && state.positionMs >= (dur * 0.92f).toLong()
                    lastSavedPlaylistPosAtMs = now
                    scope.launch {
                        libraryRepository.savePlaylistPlaybackPosition(
                            playlistId = plId,
                            trackId = current.id,
                            positionMs = if (finished) 0L else state.positionMs
                        )
                    }
                }
            }
        }
    }

    private fun finalizePreviousTrackTelemetry(wasCompleted: Boolean) {
        val prev = lastTrackedTrack ?: return
        val dur = lastTrackedDurationMs.coerceAtLeast(1L)
        val listened = lastTrackedMaxPosMs.coerceAtLeast(0L)
        val frac = (listened.toFloat() / dur.toFloat()).coerceIn(0f, 1f)
        when {
            wasCompleted || frac >= 0.80f -> emitTelemetry(prev, ListeningEventType.COMPLETED, listened, frac.coerceAtLeast(0.8f))
            listened < 25_000L && frac < 0.25f -> emitTelemetry(prev, ListeningEventType.SKIPPED, listened, frac)
            emittedMeaningfulForTrackId != prev.id && listened >= 15_000L ->
                emitTelemetry(prev, ListeningEventType.MEANINGFUL_LISTEN, listened, frac)
        }
    }

    private fun emitTelemetry(
        track: Track,
        type: ListeningEventType,
        listenMs: Long,
        completion: Float
    ) {
        val repo = listeningTelemetry ?: return
        val lang = track.language ?: LanguageClassifier.classify(
            track.title, track.artistName, track.albumName, track.genre, tags = track.tags
        )
        scope.launch {
            repo.recordEvent(
                ListeningEvent(
                    eventId = PlatformSecureRandom.nextHexBytes(8),
                    trackId = track.id,
                    canonicalKey = deduplicator.canonicalKey(track),
                    title = track.displayTitle,
                    artistName = track.artistName,
                    albumName = track.albumName,
                    language = lang,
                    genre = track.genre,
                    durationMs = track.fullDurationMs ?: track.durationMs,
                    listenDurationMs = listenMs,
                    completionFraction = completion,
                    eventType = type,
                    timestampMs = currentTimeMillis(),
                    trackSnapshot = track
                )
            )
        }
    }

    private suspend fun tryFastPathTrack(track: Track): Track? {
        if (!track.isStreamable || track.isPreviewOnly) return null
        val downloaded = downloadRepository?.getDownloadedTrack(track.id)
        if (downloaded?.status == com.musify.domain.model.DownloadStatus.DOWNLOADED &&
            !downloaded.localFilePath.isNullOrBlank()
        ) {
            return track.copy(
                sourceType = com.musify.domain.model.TrackSourceType.DOWNLOADED,
                localFilePath = downloaded.localFilePath,
                streamUrl = downloaded.localFilePath,
                isDownloadable = true,
                isPreviewOnly = false
            )
        }
        val url = track.streamUrl?.trim().orEmpty()
        if (url.isEmpty()) return null
        val expiresAt = track.streamExpiresAtMs
        if (expiresAt != null && expiresAt <= currentTimeMillis() + com.musify.domain.model.DownloadEligibility.STREAM_EXPIRY_LEEWAY_MS) {
            return null
        }
        if (com.musify.data.remote.custom.AuthorizedCustomCatalogProvider.isKnownPreviewUrl(url)) {
            return null
        }
        val isImmediateScheme = url.startsWith("file://", ignoreCase = true) ||
            url.startsWith("content://", ignoreCase = true) ||
            url.startsWith("https://", ignoreCase = true) ||
            url.startsWith("http://", ignoreCase = true)
        return if (isImmediateScheme) track else null
    }

    /**
     * Single centralized playback-selection operation shared by search results, playlists,
     * albums, and direct track taps. Prevents stale async resolutions, duplicate queue entries,
     * provider ID collisions, and shuffle overrides from ever hijacking the selected track.
     */
    private suspend fun playSelectedTrack(
        track: Track,
        contextTracks: List<Track>,
        startPositionMs: Long = 0L,
        shuffleContext: Boolean = false,
        sourcePlaylistId: String? = null,
        sourcePlaylistName: String? = null,
        playlistPool: List<Track> = emptyList()
    ) {
        val mySeq = nextSelectionSeq()
        playRequestJob?.cancel()
        prefetchJob?.cancel()
        radioFetchJob?.cancel()

        val (dedupedList, rawSelectedIndex) = deduplicatePreservingSelection(track, contextTracks)
        val (orderedList, startIndex) = if (shuffleContext && dedupedList.size > 1) {
            // Keep the explicitly selected track at index 0; shuffle only the remaining tracks.
            val selectedItem = dedupedList[rawSelectedIndex]
            val remaining = dedupedList.filterIndexed { i, _ -> i != rawSelectedIndex }.shuffled()
            (listOf(selectedItem) + remaining) to 0
        } else {
            dedupedList to rawSelectedIndex
        }
        val clickedTrack = orderedList[startIndex]
        val clickedKey = clickedTrack.identityKey()

        errorRetryCounts.remove(clickedKey)
        prematureCutoffRetries.remove(clickedKey)
        activePlaylistId = sourcePlaylistId
        activePlaylistName = sourcePlaylistName
        playlistRadioEnabled = false
        playlistRadioPool = playlistPool
        playlistRadioCyclePlayedIds.clear()
        playlistRadioUnavailableIds.clear()

        // Fast-path: start the exact clicked song immediately if it has an unexpired direct source.
        tryFastPathTrack(clickedTrack)?.let { immediate ->
            if (mySeq != selectionSeq) return
            val updatedList = orderedList.toMutableList().apply { this[startIndex] = immediate }
            engine.setQueueAndPlay(
                tracks = updatedList,
                startIndex = startIndex,
                startPositionMs = startPositionMs.coerceAtLeast(0L),
                autoPlay = true
            )
            engine.setPlaylistContext(sourcePlaylistId, sourcePlaylistName, playlistRadioEnabled = false)
            if (sourcePlaylistId != null) {
                libraryRepository.savePlaylistPlaybackPosition(
                    playlistId = sourcePlaylistId,
                    trackId = immediate.id,
                    positionMs = startPositionMs.coerceAtLeast(0L)
                )
            }
            return
        }

        // Slow-path: resolve ONLY the clicked track first, guarding against superseded selections.
        val job = scope.launch {
            val pref = settingsStore.settings.value.audioQualityPreference
            val resolved = sourceResolver.resolveForPlayback(clickedTrack, pref).resolvedTrack
            if (mySeq != selectionSeq) return@launch
            val updatedList = orderedList.toMutableList().apply { this[startIndex] = resolved }
            errorRetryCounts.remove(resolved.identityKey())
            prematureCutoffRetries.remove(resolved.identityKey())
            engine.setQueueAndPlay(
                tracks = updatedList,
                startIndex = startIndex,
                startPositionMs = startPositionMs.coerceAtLeast(0L),
                autoPlay = true
            )
            engine.setPlaylistContext(sourcePlaylistId, sourcePlaylistName, playlistRadioEnabled = false)
            if (sourcePlaylistId != null) {
                libraryRepository.savePlaylistPlaybackPosition(
                    playlistId = sourcePlaylistId,
                    trackId = resolved.id,
                    positionMs = startPositionMs.coerceAtLeast(0L)
                )
            }
        }
        playRequestJob = job
        job.join()
    }

    override suspend fun playTrack(track: Track, contextTracks: List<Track>) {
        playSelectedTrack(track = track, contextTracks = contextTracks)
    }

    override suspend fun playPlaylist(tracks: List<Track>, shuffle: Boolean, startIndex: Int) {
        playPlaylistWithContext(tracks = tracks, shuffle = shuffle, startIndex = startIndex)
    }

    override suspend fun playPlaylistWithContext(
        tracks: List<Track>,
        shuffle: Boolean,
        startIndex: Int,
        startPositionMs: Long,
        sourcePlaylistId: String?,
        sourcePlaylistName: String?
    ) {
        if (tracks.isEmpty()) return
        val clampedStart = startIndex.coerceIn(0, tracks.lastIndex)
        playSelectedTrack(
            track = tracks[clampedStart],
            contextTracks = tracks,
            startPositionMs = startPositionMs,
            shuffleContext = shuffle,
            sourcePlaylistId = sourcePlaylistId,
            sourcePlaylistName = sourcePlaylistName,
            playlistPool = if (sourcePlaylistId != null) tracks else emptyList()
        )
    }

    override suspend fun startPlaylistRadio(
        playlistId: String,
        playlistName: String,
        tracks: List<Track>
    ) {
        if (tracks.isEmpty()) return
        radioFetchJob?.cancel()
        activePlaylistId = playlistId
        activePlaylistName = playlistName
        playlistRadioEnabled = true
        playlistRadioPool = tracks
        playlistRadioCyclePlayedIds.clear()
        playlistRadioUnavailableIds.clear()

        val pref = settingsStore.settings.value.audioQualityPreference
        val shuffledCandidates = tracks.shuffled()
        var starter: Track? = null
        for (cand in shuffledCandidates) {
            val res = sourceResolver.resolveForPlayback(cand, pref)
            if ((res.availability == PlaybackAvailability.FULL_TRACK || res.availability == PlaybackAvailability.PREVIEW_ONLY) &&
                !res.playbackUrl.isNullOrBlank()
            ) {
                starter = res.resolvedTrack
                playlistRadioCyclePlayedIds.add(cand.id)
                break
            } else {
                playlistRadioUnavailableIds.add(cand.id)
            }
        }
        val first = starter ?: return
        errorRetryCounts.remove(first.id)
        engine.setQueueAndPlay(listOf(first), startIndex = 0, autoPlay = true)
        engine.setPlaylistContext(playlistId, playlistName, playlistRadioEnabled = true)
        MusifyLogger.i("MusifyAutoplay", "Started Endless Playlist Radio for \"$playlistName\" (${tracks.size} tracks)")
        // Seed initial upcoming tracks strictly from the selected playlist
        replenishPlaylistRadioNow()
    }

    override suspend fun togglePlaylistRadio() {
        val plId = activePlaylistId ?: return
        if (playlistRadioEnabled) {
            disablePlaylistRadio()
        } else {
            val pool = playlistRadioPool.ifEmpty { libraryRepository.getPlaylistById(plId)?.tracks.orEmpty() }
            if (pool.isNotEmpty()) {
                playlistRadioEnabled = true
                playlistRadioPool = pool
                playlistRadioCyclePlayedIds.clear()
                playbackState.value.currentTrack?.id?.let { playlistRadioCyclePlayedIds.add(it) }
                engine.clearRadioUpcoming()
                engine.setPlaylistContext(plId, activePlaylistName, playlistRadioEnabled = true)
                scheduleRadioReplenish(playbackState.value, autoPlayIfEnded = false)
            }
        }
    }

    override suspend fun disablePlaylistRadio() {
        if (!playlistRadioEnabled) return
        playlistRadioEnabled = false
        radioFetchJob?.cancel()
        engine.clearRadioUpcoming()
        engine.setPlaylistContext(activePlaylistId, activePlaylistName, playlistRadioEnabled = false)
    }

    override suspend fun addPlaylistToQueue(tracks: List<Track>): Int {
        if (tracks.isEmpty()) return 0
        val pref = settingsStore.settings.value.audioQualityPreference
        val prepared = tracks.mapIndexed { idx, track ->
            if (idx == 0 || track.streamUrl.isNullOrBlank() || track.isPreviewOnly || !track.provider.supportsFullStream) {
                val res = sourceResolver.resolveForPlayback(track, pref)
                if ((res.availability == PlaybackAvailability.FULL_TRACK || res.availability == PlaybackAvailability.PREVIEW_ONLY) &&
                    !res.playbackUrl.isNullOrBlank()
                ) {
                    res.resolvedTrack
                } else {
                    null
                }
            } else {
                sourceResolver.preResolveQueueTrack(track)
            }
        }.filterNotNull()
        if (prepared.isEmpty()) return 0
        return if (playbackState.value.currentTrack == null) {
            playPlaylist(prepared, shuffle = false, startIndex = 0)
            prepared.size
        } else {
            engine.addTracksToManualQueue(prepared)
        }
    }

    override suspend fun togglePlayPause() = engine.togglePlayPause()
    override suspend fun pause() = engine.pause()
    override suspend fun seekTo(positionMs: Long) = engine.seekTo(positionMs)

    override suspend fun skipNext() {
        val state = playbackState.value
        if (state.queue.isEmpty()) return
        val mySeq = nextSelectionSeq()
        playRequestJob?.cancel()

        // When shuffle or Repeat-All/Repeat-One is enabled, delegate directly to the engine so
        // ExoPlayer's ShuffleOrder and repeat wrap determine the real next track.
        if (state.shuffleEnabled || state.repeatMode == RepeatMode.ALL || state.repeatMode == RepeatMode.ONE) {
            engine.skipNext()
            return
        }

        val nextIdx = state.currentIndex + 1
        val current = state.currentTrack
        if (nextIdx in state.queue.indices) {
            ensureTrackResolvedAtIndex(nextIdx, expectedSeq = mySeq)
            if (mySeq == selectionSeq) {
                engine.skipNext()
            }
        } else if (playlistRadioEnabled) {
            val appended = replenishPlaylistRadioNow()
            if (appended && mySeq == selectionSeq) engine.skipNext()
        } else if (settingsStore.settings.value.autoplayRadioEnabled && current != null) {
            val appended = replenishRadioNow(current)
            if (appended && mySeq == selectionSeq) {
                engine.skipNext()
            }
        } else {
            engine.skipNext()
        }
    }

    override suspend fun skipPrevious() {
        val state = playbackState.value
        if (state.queue.isEmpty()) return
        val mySeq = nextSelectionSeq()
        playRequestJob?.cancel()

        if (state.positionMs > PREVIOUS_RESTART_THRESHOLD_MS) {
            engine.skipPrevious()
            return
        }
        if (!state.shuffleEnabled && state.repeatMode == RepeatMode.OFF &&
            state.currentIndex - 1 in state.queue.indices
        ) {
            ensureTrackResolvedAtIndex(state.currentIndex - 1, expectedSeq = mySeq)
        }
        if (mySeq == selectionSeq) {
            engine.skipPrevious()
        }
    }

    override suspend fun skipToQueueIndex(index: Int) {
        val targetItem = playbackState.value.queue.getOrNull(index) ?: return
        val mySeq = nextSelectionSeq()
        playRequestJob?.cancel()
        ensureTrackResolvedAtIndex(index, expectedSeq = mySeq)
        if (mySeq != selectionSeq) return
        val liveIndex = playbackState.value.queue.indexOfFirst { it.queueItemId == targetItem.queueItemId }
        if (liveIndex in playbackState.value.queue.indices) {
            engine.skipToQueueIndex(liveIndex)
        }
    }

    override suspend fun playNext(track: Track) {
        val resolved = sourceResolver.resolveForPlayback(
            track,
            settingsStore.settings.value.audioQualityPreference
        ).resolvedTrack
        if (playbackState.value.currentTrack == null) {
            playTrack(resolved, listOf(resolved))
        } else {
            engine.playNext(resolved)
        }
    }

    override suspend fun addToQueue(track: Track) {
        val resolved = sourceResolver.resolveForPlayback(
            track,
            settingsStore.settings.value.audioQualityPreference
        ).resolvedTrack
        if (playbackState.value.currentTrack == null) {
            playTrack(resolved, listOf(resolved))
        } else {
            engine.addToQueue(resolved)
        }
    }

    override suspend fun removeFromQueue(queueItemId: String) = engine.removeFromQueue(queueItemId)
    override suspend fun reorderQueue(fromUpcomingIndex: Int, toUpcomingIndex: Int) =
        engine.reorderQueue(fromUpcomingIndex, toUpcomingIndex)

    override suspend fun clearUpcomingQueue() = engine.clearUpcoming()
    override suspend fun toggleShuffle() = engine.toggleShuffle()

    override suspend fun cycleRepeatMode() {
        val next = when (playbackState.value.repeatMode) {
            RepeatMode.OFF -> RepeatMode.ALL
            RepeatMode.ALL -> RepeatMode.ONE
            RepeatMode.ONE -> RepeatMode.OFF
        }
        engine.setRepeatMode(next)
    }

    override suspend fun setAutoplayRadioEnabled(enabled: Boolean) {
        settingsStore.updateSettings { it.copy(autoplayRadioEnabled = enabled) }
    }

    private fun scheduleRadioReplenish(state: PlaybackState, autoPlayIfEnded: Boolean) {
        val seed = state.currentTrack ?: return
        if (state.repeatMode == RepeatMode.ONE) return
        if (!playlistRadioEnabled && (!settingsStore.settings.value.autoplayRadioEnabled || radioCandidatesProvider == null)) return
        if (radioFetchJob?.isActive == true) return
        if (!playlistRadioEnabled) {
            val lastFail = radioFailedSeedCooldown[seed.id]
            if (!autoPlayIfEnded && lastFail != null && currentTimeMillis() - lastFail < RADIO_COOLDOWN_MS) return
        }

        val expectedSeq = selectionSeq
        val expectedTrackItemId = state.activeSessionTrackId
        radioFetchJob = scope.launch {
            val appended = if (playlistRadioEnabled) {
                replenishPlaylistRadioNow()
            } else {
                replenishRadioNow(seed)
            }
            if (autoPlayIfEnded && appended &&
                selectionSeq == expectedSeq &&
                playbackState.value.activeSessionTrackId == expectedTrackItemId &&
                playbackState.value.status == PlaybackStatus.ENDED
            ) {
                engine.skipNext()
            }
        }
    }

    private suspend fun replenishPlaylistRadioNow(): Boolean {
        val pool = playlistRadioPool
        if (!playlistRadioEnabled || pool.isEmpty()) return false
        engine.setAutoplayRadioState(enabled = settingsStore.settings.value.autoplayRadioEnabled, fetching = true)
        return try {
            val pref = settingsStore.settings.value.audioQualityPreference
            val validPool = pool.filterNot { it.id in playlistRadioUnavailableIds }
            if (validPool.isEmpty()) return false
            val queuedUpcomingIds = playbackState.value.upcomingItems.map { it.track.id }.toSet()
            val curId = playbackState.value.currentTrack?.id

            var remaining = validPool.filter {
                it.id !in playlistRadioCyclePlayedIds && it.id !in queuedUpcomingIds && it.id != curId
            }
            if (remaining.isEmpty()) {
                // Start a fresh shuffled cycle across the selected playlist
                playlistRadioCyclePlayedIds.clear()
                curId?.let { playlistRadioCyclePlayedIds.add(it) }
                remaining = validPool.filter { it.id !in queuedUpcomingIds && it.id != curId }
                    .ifEmpty { validPool.filter { it.id != curId }.ifEmpty { validPool } }
            }
            val candidates = remaining.shuffled().take(6)
            val picks = mutableListOf<Track>()
            for (cand in candidates) {
                if (picks.size >= 3) break
                val res = sourceResolver.resolveForPlayback(cand, pref)
                if ((res.availability == PlaybackAvailability.FULL_TRACK || res.availability == PlaybackAvailability.PREVIEW_ONLY) &&
                    !res.playbackUrl.isNullOrBlank()
                ) {
                    picks.add(res.resolvedTrack)
                    playlistRadioCyclePlayedIds.add(cand.id)
                } else {
                    playlistRadioUnavailableIds.add(cand.id)
                }
            }
            if (picks.isEmpty()) return false
            engine.appendRadioTracks(picks)
            MusifyLogger.i("MusifyAutoplay", "Playlist Radio appended ${picks.size} tracks from \"${activePlaylistName ?: activePlaylistId}\"")
            true
        } finally {
            engine.setAutoplayRadioState(enabled = settingsStore.settings.value.autoplayRadioEnabled, fetching = false)
        }
    }

    private suspend fun replenishRadioNow(seedTrack: Track): Boolean {
        val provider = radioCandidatesProvider ?: return false
        if (!settingsStore.settings.value.autoplayRadioEnabled) return false

        engine.setAutoplayRadioState(enabled = true, fetching = true)
        return try {
            val rawCandidates = runCatching { provider(seedTrack) }.getOrDefault(emptyList())
            if (rawCandidates.isEmpty()) {
                radioFailedSeedCooldown[seedTrack.id] = currentTimeMillis()
                return false
            }
            val now = currentTimeMillis()
            val profile = listeningTelemetry?.getTasteProfile() ?: com.musify.domain.model.UserTasteProfile()
            val recentRecs = listeningTelemetry?.getRecentlyRecommendedKeys(sinceMs = now - 6 * 3_600_000L).orEmpty()
            val queuedKeys = playbackState.value.queue.map { deduplicator.canonicalKey(it.track) }.toSet()

            val ranked = recommendationEngine.rankAutoplayRadioCandidates(
                seedTrack = seedTrack,
                candidates = rawCandidates,
                providerRelatedIds = rawCandidates.map { it.id }.toSet(),
                profile = profile,
                sessionPlayedKeys = sessionPlayedCanonicalKeys.toSet(),
                recentlyRecommendedKeys = recentRecs,
                queuedKeys = queuedKeys,
                maxItems = 5,
                maxPerArtist = 2
            )
            if (ranked.isEmpty()) {
                radioFailedSeedCooldown[seedTrack.id] = now
                return false
            }

            val pref = settingsStore.settings.value.audioQualityPreference
            val playablePicks = mutableListOf<Track>()
            for ((idx, candidate) in ranked.withIndex()) {
                if (playablePicks.size >= 4) break
                val resolved = if (idx == 0 || candidate.streamUrl.isNullOrBlank() ||
                    candidate.isPreviewOnly || !candidate.provider.supportsFullStream
                ) {
                    val res = sourceResolver.resolveForPlayback(candidate, pref)
                    if ((res.availability == PlaybackAvailability.FULL_TRACK || res.availability == PlaybackAvailability.PREVIEW_ONLY) &&
                        !res.playbackUrl.isNullOrBlank()
                    ) {
                        res.resolvedTrack
                    } else {
                        null
                    }
                } else {
                    sourceResolver.preResolveQueueTrack(candidate)
                }
                if (resolved != null && !resolved.streamUrl.isNullOrBlank()) {
                    playablePicks.add(resolved)
                }
            }
            if (playablePicks.isEmpty()) {
                radioFailedSeedCooldown[seedTrack.id] = now
                return false
            }
            engine.appendRadioTracks(playablePicks)
            listeningTelemetry?.markRecommended(
                playablePicks.map { deduplicator.canonicalKey(it) },
                now
            )
            MusifyLogger.i(
                "MusifyAutoplay",
                "Appended ${playablePicks.size} radio picks seeded from \"${seedTrack.displayTitle}\""
            )
            true
        } catch (e: Throwable) {
            MusifyLogger.w("MusifyAutoplay", "Radio replenish failed: ${e.message}")
            radioFailedSeedCooldown[seedTrack.id] = currentTimeMillis()
            false
        } finally {
            engine.setAutoplayRadioState(
                enabled = settingsStore.settings.value.autoplayRadioEnabled,
                fetching = false
            )
        }
    }

    private companion object {
        const val RADIO_LOW_WATERMARK = 2
        const val RADIO_COOLDOWN_MS = 45_000L
        const val MAX_ERROR_RETRIES = 2
        const val PREVIOUS_RESTART_THRESHOLD_MS = 3_000L
    }

    override suspend fun setVolume(volume: Float) = engine.setVolume(volume.coerceIn(0f, 1f))

    override suspend fun restorePreviousSessionIfEnabled() {
        if (!settingsStore.settings.value.resumeLastSessionOnStart) return
        if (playbackState.value.currentTrack != null) return
        val saved = sessionStore.loadSession() ?: return
        if (saved.queueTracks.isEmpty()) return
        val currentIdx = saved.currentIndex.coerceIn(0, saved.queueTracks.lastIndex)
        val pref = settingsStore.settings.value.audioQualityPreference
        val preparedQueue = saved.queueTracks.mapIndexed { idx, item ->
            if (idx == currentIdx) {
                val res = sourceResolver.resolveForPlayback(item, pref)
                val wasFull = !item.isPreviewOnly && item.provider.supportsFullStream && !item.streamUrl.isNullOrBlank()
                // Never overwrite a previously full-track saved item with a preview during cold-start network issues
                if (wasFull && res.availability != PlaybackAvailability.FULL_TRACK) item else res.resolvedTrack
            } else {
                sourceResolver.preResolveQueueTrack(item)
            }
        }
        lastCountedSessionTrackId = preparedQueue.getOrNull(currentIdx)?.id
        activePlaylistId = saved.sourcePlaylistId
        activePlaylistName = saved.sourcePlaylistName
        playlistRadioEnabled = saved.playlistRadioEnabled && saved.sourcePlaylistId != null
        if (saved.sourcePlaylistId != null) {
            playlistRadioPool = libraryRepository.getPlaylistById(saved.sourcePlaylistId!!)?.tracks.orEmpty()
        }
        engine.restoreSession(
            tracks = preparedQueue,
            currentIndex = currentIdx,
            positionMs = saved.positionMs,
            shuffleEnabled = saved.shuffleEnabled,
            repeatMode = saved.repeatMode
        )
        engine.setPlaylistContext(activePlaylistId, activePlaylistName, playlistRadioEnabled)
    }

    private suspend fun ensureTrackResolvedAtIndex(index: Int, expectedSeq: Long = selectionSeq) {
        val item = playbackState.value.queue.getOrNull(index) ?: return
        val isVerifiedFull = !item.track.isPreviewOnly &&
            item.track.provider.supportsFullStream &&
            !item.track.streamUrl.isNullOrBlank() &&
            item.track.identityKey() in verifiedUpcomingIds
        if (isVerifiedFull) return

        val resolved = sourceResolver.resolveForPlayback(
            item.track,
            settingsStore.settings.value.audioQualityPreference
        )
        if (expectedSeq != selectionSeq) return
        if (resolved.availability == PlaybackAvailability.FULL_TRACK) {
            verifiedUpcomingIds = verifiedUpcomingIds + resolved.resolvedTrack.identityKey()
        }
        val wasFull = !item.track.isPreviewOnly && item.track.provider.supportsFullStream
        val safeToReplace = when {
            resolved.availability == PlaybackAvailability.FULL_TRACK -> true
            !wasFull && resolved.availability == PlaybackAvailability.PREVIEW_ONLY -> true
            else -> false
        }
        if (safeToReplace &&
            !resolved.playbackUrl.isNullOrBlank() &&
            (resolved.resolvedTrack.streamUrl != item.track.streamUrl ||
                resolved.resolvedTrack.identityKey() != item.track.identityKey())
        ) {
            val liveIdx = playbackState.value.queue.indexOfFirst { it.queueItemId == item.queueItemId }
            if (liveIdx >= 0) {
                engine.replaceQueueItem(liveIdx, resolved.resolvedTrack)
            }
        }
    }

    private fun scheduleUpcomingQueueResolution(state: PlaybackState) {
        val start = state.currentIndex
        if (start < 0) return
        val targets = ((start + 1)..minOf(start + 2, state.queue.lastIndex)).mapNotNull { state.queue.getOrNull(it) }
        if (targets.isEmpty()) return
        prefetchJob?.cancel()
        prefetchJob = scope.launch {
            val pref = settingsStore.settings.value.audioQualityPreference
            for (item in targets) {
                val isVerifiedFull = !item.track.isPreviewOnly &&
                    item.track.provider.supportsFullStream &&
                    !item.track.streamUrl.isNullOrBlank() &&
                    item.track.id in verifiedUpcomingIds
                if (isVerifiedFull) continue
                val res = sourceResolver.resolveForPlayback(item.track, pref)
                if (res.availability == PlaybackAvailability.FULL_TRACK) {
                    verifiedUpcomingIds = verifiedUpcomingIds + res.resolvedTrack.id
                }
                if (res.availability == PlaybackAvailability.FULL_TRACK &&
                    (res.resolvedTrack.streamUrl != item.track.streamUrl || res.resolvedTrack.id != item.track.id)
                ) {
                    val liveState = playbackState.value
                    val liveIdx = liveState.queue.indexOfFirst { it.queueItemId == item.queueItemId }
                    if (liveIdx >= 0 && liveIdx != liveState.currentIndex) {
                        engine.replaceQueueItem(liveIdx, res.resolvedTrack)
                    }
                }
            }
        }
    }

    private suspend fun recoverFromStreamError(
        failedTrack: Track,
        queueItemId: String?,
        currentIndex: Int,
        positionMs: Long,
        expectedSeq: Long = selectionSeq
    ) {
        val pref = settingsStore.settings.value.audioQualityPreference
        val wasFullTrack = !failedTrack.isPreviewOnly && failedTrack.provider.supportsFullStream
        if (!failedTrack.streamUrl.isNullOrBlank()) {
            sourceResolver.markUrlRefused(failedTrack.id, failedTrack.streamUrl)
        }
        val refreshed = sourceResolver.refreshExpiredSource(failedTrack, pref)
        if (selectionSeq != expectedSeq) return
        val liveState = playbackState.value
        val matchedItem = queueItemId?.let { qid -> liveState.queue.firstOrNull { it.queueItemId == qid } }
            ?: liveState.queue.firstOrNull { it.track.identityKey() == failedTrack.identityKey() }
            ?: liveState.queue.getOrNull(currentIndex)
        if (liveState.currentTrack?.identityKey() != failedTrack.identityKey() || matchedItem == null) return

        // Never downgrade a verified full-track source to a 30-second preview during reconnect/network switches
        val canResume = when {
            refreshed.availability == PlaybackAvailability.FULL_TRACK && !refreshed.playbackUrl.isNullOrBlank() -> true
            !wasFullTrack && refreshed.availability == PlaybackAvailability.PREVIEW_ONLY && !refreshed.playbackUrl.isNullOrBlank() -> true
            else -> false
        }
        if (canResume) {
            MusifyLogger.i(
                "MusifySourceResolver",
                "Recovered failed stream in-place for id=${failedTrack.id} -> ${refreshed.matchedRecordingId} avail=${refreshed.availability}"
            )
            // Replace only the errored queue item in place so manual/radio origins, shuffle,
            // repeat mode, and playlist context stay intact across hotspot reconnects.
            engine.replaceCurrentTrackAndResume(
                queueItemId = matchedItem.queueItemId,
                updatedTrack = refreshed.resolvedTrack,
                positionMs = positionMs
            )
        } else if (wasFullTrack && refreshed.availability == PlaybackAvailability.PREVIEW_ONLY) {
            MusifyLogger.w(
                "MusifySourceResolver",
                "Blocked downgrade of full-track id=${failedTrack.id} to preview during stream recovery"
            )
        }
    }

    private suspend fun saveCurrentSession(state: PlaybackState) {
        if (state.queue.isEmpty()) return
        sessionStore.saveSession(
            SavedPlaybackSession(
                queueTracks = state.queue.map { it.track },
                currentIndex = state.currentIndex.coerceAtLeast(0),
                positionMs = state.positionMs,
                shuffleEnabled = state.shuffleEnabled,
                repeatMode = state.repeatMode,
                savedAtMs = currentTimeMillis(),
                sourcePlaylistId = activePlaylistId,
                sourcePlaylistName = activePlaylistName,
                playlistRadioEnabled = playlistRadioEnabled
            )
        )
    }
}
