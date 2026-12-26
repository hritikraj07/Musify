package com.musify.data

import com.musify.core.result.AppResult
import com.musify.data.local.PlaybackSessionStore
import com.musify.data.local.SettingsStore
import com.musify.data.repository.PlaybackControllerImpl
import com.musify.domain.model.Album
import com.musify.domain.model.AppSettings
import com.musify.domain.model.Artist
import com.musify.domain.model.AudioQualityPreference
import com.musify.domain.model.PlaybackAvailability
import com.musify.domain.model.PlaybackState
import com.musify.domain.model.PlaybackStatus
import com.musify.domain.model.Playlist
import com.musify.domain.model.ProviderSource
import com.musify.domain.model.QueueItem
import com.musify.domain.model.QueueItemOrigin
import com.musify.domain.model.RepeatMode
import com.musify.domain.model.ResolvedAudioSource
import com.musify.domain.model.SavedPlaybackSession
import com.musify.domain.model.Track
import com.musify.domain.model.TrackSourceType
import com.musify.domain.model.identityKey
import com.musify.domain.provider.AudioSourceResolver
import com.musify.domain.provider.PlaybackEngine
import com.musify.domain.repository.LibraryRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackSelectionAndQueueNavigationTest {

    private class FakeSettingsStore(initial: AppSettings = AppSettings(autoplayRadioEnabled = false)) : SettingsStore {
        override val settings: StateFlow<AppSettings> = MutableStateFlow(initial)
        override suspend fun updateSettings(transform: (AppSettings) -> AppSettings) {
            (settings as MutableStateFlow).value = transform(settings.value)
        }
    }

    private class FakeSessionStore : PlaybackSessionStore {
        var lastSaved: SavedPlaybackSession? = null
        override suspend fun loadSession(): SavedPlaybackSession? = lastSaved
        override suspend fun saveSession(session: SavedPlaybackSession) { lastSaved = session }
        override suspend fun clearSession() { lastSaved = null }
    }

    private class FakeLibraryRepository : LibraryRepository {
        val playedHistory = mutableListOf<Track>()
        override fun observeLikedTracks(): Flow<List<Track>> = emptyFlow()
        override fun observeLikedTrackIds(): Flow<Set<String>> = MutableStateFlow(emptySet())
        override fun observeUserPlaylists(): Flow<List<Playlist>> = MutableStateFlow(emptyList())
        override fun observeRecentlyPlayed(): Flow<List<Track>> = emptyFlow()
        override fun observeSearchHistory(): Flow<List<String>> = emptyFlow()
        override fun observeFollowedArtists(): Flow<List<Artist>> = emptyFlow()
        override fun observeSavedAlbums(): Flow<List<Album>> = emptyFlow()
        override suspend fun toggleLike(track: Track): Boolean = false
        override suspend fun toggleFollowArtist(artist: Artist): Boolean = false
        override suspend fun toggleSaveAlbum(album: Album): Boolean = false
        override suspend fun recordPlayHistory(track: Track) { playedHistory.add(track) }
        override suspend fun recordSearchQuery(query: String) {}
        override suspend fun removeSearchQuery(query: String) {}
        override suspend fun clearSearchHistory() {}
        override suspend fun createPlaylist(name: String, description: String?, isLocalOnly: Boolean): AppResult<Playlist> =
            AppResult.Success(Playlist(id = "pl1", name = name, description = description, ownerName = "Test", isLocalOnly = isLocalOnly))
        override suspend fun renamePlaylist(playlistId: String, newName: String): AppResult<Unit> = AppResult.Success(Unit)
        override suspend fun updatePlaylistArtwork(playlistId: String, artworkUri: String?): AppResult<Unit> = AppResult.Success(Unit)
        override suspend fun deletePlaylist(playlistId: String): AppResult<Unit> = AppResult.Success(Unit)
        override suspend fun addTrackToPlaylist(playlistId: String, track: Track): AppResult<Unit> = AppResult.Success(Unit)
        override suspend fun removeTrackFromPlaylist(playlistId: String, trackId: String): AppResult<Unit> = AppResult.Success(Unit)
        override suspend fun reorderPlaylistTracks(playlistId: String, fromIndex: Int, toIndex: Int): AppResult<Unit> = AppResult.Success(Unit)
        override suspend fun getPlaylistById(playlistId: String): Playlist? = null
        override suspend fun savePlaylistPlaybackPosition(playlistId: String, trackId: String?, positionMs: Long) {}
        override suspend fun prependTrackToDownloadedPlaylist(track: Track) {}
        override suspend fun prependTrackToCachedPlaylist(track: Track) {}
    }

    private class FakePlaybackEngine : PlaybackEngine {
        private val _state = MutableStateFlow(PlaybackState())
        override val state: StateFlow<PlaybackState> = _state

        private var idSeq = 0
        private var shuffleOrder: List<Int> = emptyList()
        var customShuffleOrder: List<Int>? = null
        var setQueueCalls = 0
        var lastRequestedTrack: Track? = null

        private fun nextId(): String = "q-${++idSeq}"

        private fun rebuildShuffleOrder(currentIdx: Int, size: Int) {
            if (size <= 0) {
                shuffleOrder = emptyList()
                return
            }
            val custom = customShuffleOrder?.filter { it in 0 until size }?.distinct()
            shuffleOrder = if (custom != null && custom.size == size) {
                custom
            } else {
                listOf(currentIdx.coerceIn(0, size - 1)) +
                    (0 until size).filter { it != currentIdx }.reversed()
            }
        }

        override suspend fun setQueueAndPlay(
            tracks: List<Track>,
            startIndex: Int,
            startPositionMs: Long,
            autoPlay: Boolean
        ) {
            setQueueCalls++
            val requested = tracks.getOrNull(startIndex)
            lastRequestedTrack = requested
            if (requested == null || requested.streamUrl.isNullOrBlank() || !requested.isStreamable) {
                // Mirror Media3PlaybackEngine fix: never silently play a different song.
                _state.value = _state.value.copy(
                    currentTrack = requested,
                    status = PlaybackStatus.ERROR,
                    errorMessage = "No playable audio stream URL available."
                )
                return
            }
            val requestedKey = requested.identityKey()
            val seen = HashSet<String>()
            val playable = ArrayList<Track>()
            var mappedStart = -1
            for (t in tracks) {
                if (t.streamUrl.isNullOrBlank() || !t.isStreamable) continue
                val key = t.identityKey()
                if (!seen.add(key)) continue
                if (key == requestedKey) {
                    mappedStart = playable.size
                    playable.add(requested)
                } else {
                    playable.add(t)
                }
            }
            val items = playable.map { QueueItem(queueItemId = nextId(), track = it) }
            val active = items[mappedStart]
            if (_state.value.shuffleEnabled) {
                rebuildShuffleOrder(mappedStart, items.size)
            }
            _state.value = _state.value.copy(
                currentTrack = active.track,
                queue = items,
                currentIndex = mappedStart,
                status = if (autoPlay) PlaybackStatus.PLAYING else PlaybackStatus.PAUSED,
                positionMs = startPositionMs,
                durationMs = active.track.durationMs,
                errorMessage = null,
                activeSessionTrackId = active.queueItemId
            )
        }

        override suspend fun play() {
            val s = _state.value
            if (s.currentTrack != null) _state.value = s.copy(status = PlaybackStatus.PLAYING)
        }

        override suspend fun pause() {
            val s = _state.value
            if (s.currentTrack != null) _state.value = s.copy(status = PlaybackStatus.PAUSED)
        }

        override suspend fun togglePlayPause() {
            if (_state.value.status == PlaybackStatus.PLAYING) pause() else play()
        }

        override suspend fun seekTo(positionMs: Long) {
            _state.value = _state.value.copy(positionMs = positionMs.coerceAtLeast(0L))
        }

        override suspend fun skipNext() {
            val s = _state.value
            if (s.queue.isEmpty()) return
            val nextIdx = computeNextIndex(s) ?: return
            val item = s.queue[nextIdx]
            _state.value = s.copy(
                currentTrack = item.track,
                currentIndex = nextIdx,
                status = PlaybackStatus.PLAYING,
                positionMs = 0L,
                durationMs = item.track.durationMs,
                activeSessionTrackId = item.queueItemId
            )
        }

        override suspend fun skipPrevious() {
            val s = _state.value
            if (s.queue.isEmpty()) return
            if (s.positionMs > 3_000L) {
                _state.value = s.copy(positionMs = 0L)
                return
            }
            val prevIdx = computePrevIndex(s)
            if (prevIdx == null) {
                _state.value = s.copy(positionMs = 0L)
                return
            }
            val item = s.queue[prevIdx]
            _state.value = s.copy(
                currentTrack = item.track,
                currentIndex = prevIdx,
                status = PlaybackStatus.PLAYING,
                positionMs = 0L,
                durationMs = item.track.durationMs,
                activeSessionTrackId = item.queueItemId
            )
        }

        private fun computeNextIndex(s: PlaybackState): Int? {
            if (s.queue.isEmpty()) return null
            if (s.repeatMode == RepeatMode.ONE) return s.currentIndex.coerceIn(0, s.queue.lastIndex)
            if (s.shuffleEnabled && shuffleOrder.size == s.queue.size) {
                val pos = shuffleOrder.indexOf(s.currentIndex)
                if (pos >= 0 && pos + 1 < shuffleOrder.size) return shuffleOrder[pos + 1]
                return if (s.repeatMode == RepeatMode.ALL) shuffleOrder.firstOrNull() else null
            }
            val next = s.currentIndex + 1
            return when {
                next in s.queue.indices -> next
                s.repeatMode == RepeatMode.ALL -> 0
                else -> null
            }
        }

        private fun computePrevIndex(s: PlaybackState): Int? {
            if (s.queue.isEmpty()) return null
            if (s.shuffleEnabled && shuffleOrder.size == s.queue.size) {
                val pos = shuffleOrder.indexOf(s.currentIndex)
                if (pos > 0) return shuffleOrder[pos - 1]
                return if (s.repeatMode == RepeatMode.ALL) shuffleOrder.lastOrNull() else null
            }
            val prev = s.currentIndex - 1
            return when {
                prev in s.queue.indices -> prev
                s.repeatMode == RepeatMode.ALL -> s.queue.lastIndex
                else -> null
            }
        }

        override suspend fun skipToQueueIndex(index: Int) {
            val s = _state.value
            val item = s.queue.getOrNull(index) ?: return
            _state.value = s.copy(
                currentTrack = item.track,
                currentIndex = index,
                status = PlaybackStatus.PLAYING,
                positionMs = 0L,
                durationMs = item.track.durationMs,
                activeSessionTrackId = item.queueItemId
            )
        }

        override suspend fun playNext(track: Track) {
            val s = _state.value
            val insertIdx = (s.currentIndex + 1).coerceIn(0, s.queue.size)
            val next = s.queue.toMutableList()
            next.add(insertIdx, QueueItem(nextId(), track, QueueItemOrigin.MANUAL))
            _state.value = s.copy(queue = next)
        }

        override suspend fun addToQueue(track: Track) {
            val s = _state.value
            val next = s.queue.toMutableList()
            next.add(QueueItem(nextId(), track, QueueItemOrigin.MANUAL))
            _state.value = s.copy(queue = next)
        }

        override suspend fun removeFromQueue(queueItemId: String) {
            val s = _state.value
            val idx = s.queue.indexOfFirst { it.queueItemId == queueItemId }
            if (idx !in s.queue.indices) return
            val next = s.queue.toMutableList().apply { removeAt(idx) }
            if (next.isEmpty()) {
                _state.value = s.copy(
                    currentTrack = null, queue = emptyList(), currentIndex = -1,
                    status = PlaybackStatus.IDLE, positionMs = 0L, activeSessionTrackId = null
                )
                return
            }
            val newActiveIdx = next.indexOfFirst { it.queueItemId == s.activeSessionTrackId }
                .takeIf { it >= 0 }
                ?: idx.coerceIn(0, next.lastIndex)
            val active = next[newActiveIdx]
            _state.value = s.copy(
                queue = next,
                currentIndex = newActiveIdx,
                currentTrack = active.track,
                activeSessionTrackId = active.queueItemId
            )
        }

        override suspend fun reorderQueue(fromUpcomingIndex: Int, toUpcomingIndex: Int) {
            val s = _state.value
            val base = (s.currentIndex + 1).coerceAtLeast(0)
            val from = base + fromUpcomingIndex
            val to = base + toUpcomingIndex
            if (from !in s.queue.indices || to !in s.queue.indices) return
            val next = s.queue.toMutableList()
            val moved = next.removeAt(from)
            next.add(to, moved)
            _state.value = s.copy(queue = next)
        }

        override suspend fun clearUpcoming() {
            val s = _state.value
            if (s.currentIndex < 0) return
            _state.value = s.copy(queue = s.queue.take(s.currentIndex + 1))
        }

        override suspend fun toggleShuffle() {
            val s = _state.value
            val enabled = !s.shuffleEnabled
            if (enabled) rebuildShuffleOrder(s.currentIndex, s.queue.size) else shuffleOrder = emptyList()
            _state.value = s.copy(shuffleEnabled = enabled)
        }

        override suspend fun setRepeatMode(mode: RepeatMode) {
            _state.value = _state.value.copy(repeatMode = mode)
        }

        override suspend fun setVolume(volume: Float) {
            _state.value = _state.value.copy(volume = volume)
        }

        override suspend fun restoreSession(
            tracks: List<Track>, currentIndex: Int, positionMs: Long,
            shuffleEnabled: Boolean, repeatMode: RepeatMode
        ) {}
    }

    private fun track(
        id: String,
        title: String,
        provider: ProviderSource = ProviderSource.AUDIUS,
        providerId: String = id,
        streamUrl: String? = "https://cdn.example/$providerId.mp3",
        durationMs: Long = 200_000L
    ) = Track(
        id = id,
        providerId = providerId,
        provider = provider,
        title = title,
        displayTitle = title,
        artistId = "artist:$providerId",
        artistName = "Artist $providerId",
        durationMs = durationMs,
        fullDurationMs = durationMs,
        streamUrl = streamUrl,
        isStreamable = streamUrl != null,
        isPreviewOnly = false,
        sourceType = TrackSourceType.STREAMING
    )

    private fun passthroughResolver(
        customResolve: (suspend (Track) -> ResolvedAudioSource)? = null
    ) = object : AudioSourceResolver {
        override suspend fun resolveForPlayback(track: Track, qualityPreference: AudioQualityPreference): ResolvedAudioSource {
            if (customResolve != null) return customResolve(track)
            val playable = !track.streamUrl.isNullOrBlank()
            return ResolvedAudioSource(
                trackId = track.id,
                matchedRecordingId = track.id,
                title = track.displayTitle,
                artistName = track.artistName,
                albumName = track.albumName,
                expectedDurationMs = track.durationMs,
                actualPlayableDurationMs = if (playable) track.durationMs else 0L,
                sourceType = track.sourceType,
                providerSource = track.provider,
                playbackUrl = track.streamUrl,
                isPreview = false,
                availability = if (playable) PlaybackAvailability.FULL_TRACK else PlaybackAvailability.UNAVAILABLE,
                resolvedTrack = track
            )
        }

        override suspend fun preResolveQueueTrack(track: Track): Track = track
        override suspend fun refreshExpiredSource(track: Track, qualityPreference: AudioQualityPreference): ResolvedAudioSource =
            resolveForPlayback(track, qualityPreference)
        override fun detectPreviewMismatch(track: Track, streamUrl: String?, measuredDurationMs: Long?): Boolean = false
    }

    @Test
    fun searchSelection_playsExactTrackAndReplacesOldQueueAndSwitchesImmediately() = runTest {
        val disp = StandardTestDispatcher(testScheduler)
        val engine = FakePlaybackEngine()
        val controller = PlaybackControllerImpl(
            engine = engine,
            streamProviders = emptyList(),
            libraryRepository = FakeLibraryRepository(),
            sessionStore = FakeSessionStore(),
            settingsStore = FakeSettingsStore(),
            sourceResolver = passthroughResolver(),
            backgroundDispatcher = disp
        )
        val a = track("a", "Song A")
        val b = track("b", "Song B")
        val c = track("c", "Song C")

        // Seed existing queue with B and C
        controller.playPlaylist(listOf(b, c), shuffle = false, startIndex = 0)
        advanceUntilIdle()
        assertEquals("b", controller.playbackState.value.currentTrack?.id)

        // Tap search result A while B and C are queued -> A plays
        controller.playTrack(a, listOf(a, b, c))
        advanceUntilIdle()
        assertEquals("a", controller.playbackState.value.currentTrack?.id)
        assertEquals(0, controller.playbackState.value.currentIndex)

        // Tap search result B while A is playing -> B plays immediately
        controller.playTrack(b, listOf(a, b, c))
        advanceUntilIdle()
        assertEquals("b", controller.playbackState.value.currentTrack?.id)
        assertEquals(1, controller.playbackState.value.currentIndex)
    }

    @Test
    fun previousAndNext_followStandardMusicPlayerBehaviorAndBoundaries() = runTest {
        val disp = StandardTestDispatcher(testScheduler)
        val engine = FakePlaybackEngine()
        val controller = PlaybackControllerImpl(
            engine = engine,
            streamProviders = emptyList(),
            libraryRepository = FakeLibraryRepository(),
            sessionStore = FakeSessionStore(),
            settingsStore = FakeSettingsStore(),
            sourceResolver = passthroughResolver(),
            backgroundDispatcher = disp
        )
        val a = track("a", "Song A")
        val b = track("b", "Song B")
        val c = track("c", "Song C")

        controller.playTrack(a, listOf(a, b, c))
        advanceUntilIdle()
        assertEquals("a", controller.playbackState.value.currentTrack?.id)

        // Previous at start of queue restarts track 0 without invalid index
        controller.seekTo(2_000L)
        controller.skipPrevious()
        advanceUntilIdle()
        assertEquals("a", controller.playbackState.value.currentTrack?.id)
        assertEquals(0L, controller.playbackState.value.positionMs)

        // Next while A is playing -> B plays
        controller.skipNext()
        advanceUntilIdle()
        assertEquals("b", controller.playbackState.value.currentTrack?.id)
        assertEquals(1, controller.playbackState.value.currentIndex)

        // Previous after B played > 3s -> B restarts
        controller.seekTo(5_000L)
        controller.skipPrevious()
        advanceUntilIdle()
        assertEquals("b", controller.playbackState.value.currentTrack?.id)
        assertEquals(0L, controller.playbackState.value.positionMs)

        // Previous shortly after B starts (<= 3s) -> A plays
        controller.seekTo(1_500L)
        controller.skipPrevious()
        advanceUntilIdle()
        assertEquals("a", controller.playbackState.value.currentTrack?.id)
        assertEquals(0, controller.playbackState.value.currentIndex)

        // Next at end of queue (Repeat OFF) stays at end cleanly
        controller.skipToQueueIndex(2)
        advanceUntilIdle()
        assertEquals("c", controller.playbackState.value.currentTrack?.id)
        controller.skipNext()
        advanceUntilIdle()
        assertEquals("c", controller.playbackState.value.currentTrack?.id)
        assertEquals(2, controller.playbackState.value.currentIndex)
    }

    @Test
    fun shuffleAndRepeatModes_navigateCorrectlyWithoutHijackingSelectedTrack() = runTest {
        val disp = StandardTestDispatcher(testScheduler)
        val engine = FakePlaybackEngine()
        val controller = PlaybackControllerImpl(
            engine = engine,
            streamProviders = emptyList(),
            libraryRepository = FakeLibraryRepository(),
            sessionStore = FakeSessionStore(),
            settingsStore = FakeSettingsStore(),
            sourceResolver = passthroughResolver(),
            backgroundDispatcher = disp
        )
        val a = track("a", "Song A")
        val b = track("b", "Song B")
        val c = track("c", "Song C")

        // Shuffle enabled with custom order [1 (B), 2 (C), 0 (A)]
        engine.customShuffleOrder = listOf(1, 2, 0)
        controller.playTrack(b, listOf(a, b, c))
        advanceUntilIdle()
        controller.toggleShuffle()
        advanceUntilIdle()
        assertEquals("b", controller.playbackState.value.currentTrack?.id)

        controller.skipNext()
        advanceUntilIdle()
        assertEquals("c", controller.playbackState.value.currentTrack?.id)
        controller.skipNext()
        advanceUntilIdle()
        assertEquals("a", controller.playbackState.value.currentTrack?.id)
        controller.skipPrevious()
        advanceUntilIdle()
        assertEquals("c", controller.playbackState.value.currentTrack?.id)

        // Repeat All wraps from end -> start and start -> end
        controller.toggleShuffle()
        controller.cycleRepeatMode() // OFF -> ALL
        advanceUntilIdle()
        controller.skipToQueueIndex(2)
        controller.skipNext()
        advanceUntilIdle()
        assertEquals("a", controller.playbackState.value.currentTrack?.id)
        controller.skipPrevious()
        advanceUntilIdle()
        assertEquals("c", controller.playbackState.value.currentTrack?.id)

        // Repeat One keeps current track
        controller.cycleRepeatMode() // ALL -> ONE
        advanceUntilIdle()
        controller.skipNext()
        advanceUntilIdle()
        assertEquals("c", controller.playbackState.value.currentTrack?.id)
    }

    @Test
    fun emptyAndSingleTrackQueues_neverCrashOrNavigateInvalidly() = runTest {
        val disp = StandardTestDispatcher(testScheduler)
        val engine = FakePlaybackEngine()
        val controller = PlaybackControllerImpl(
            engine = engine,
            streamProviders = emptyList(),
            libraryRepository = FakeLibraryRepository(),
            sessionStore = FakeSessionStore(),
            settingsStore = FakeSettingsStore(),
            sourceResolver = passthroughResolver(),
            backgroundDispatcher = disp
        )

        // Empty queue
        controller.skipNext()
        controller.skipPrevious()
        controller.skipToQueueIndex(0)
        advanceUntilIdle()
        assertNull(controller.playbackState.value.currentTrack)

        // Single-track queue
        val only = track("only", "Solo Song")
        controller.playTrack(only, listOf(only))
        advanceUntilIdle()
        controller.skipNext()
        controller.skipPrevious()
        advanceUntilIdle()
        assertEquals("only", controller.playbackState.value.currentTrack?.id)
        assertEquals(0, controller.playbackState.value.currentIndex)
    }

    @Test
    fun sameTitleOverlappingRawIdsAcrossProviders_playsExactSelectedTrack() = runTest {
        val disp = StandardTestDispatcher(testScheduler)
        val engine = FakePlaybackEngine()
        val controller = PlaybackControllerImpl(
            engine = engine,
            streamProviders = emptyList(),
            libraryRepository = FakeLibraryRepository(),
            sessionStore = FakeSessionStore(),
            settingsStore = FakeSettingsStore(),
            sourceResolver = passthroughResolver(),
            backgroundDispatcher = disp
        )
        val audiusVersion = track("101", "Soniyo", provider = ProviderSource.AUDIUS, providerId = "101", streamUrl = "https://audius.example/101.mp3")
        val jamendoVersion = track("101", "Soniyo", provider = ProviderSource.JAMENDO, providerId = "101", streamUrl = "https://jamendo.example/101.mp3")

        controller.playTrack(jamendoVersion, listOf(audiusVersion, jamendoVersion))
        advanceUntilIdle()
        assertEquals(ProviderSource.JAMENDO, controller.playbackState.value.currentTrack?.provider)
        assertEquals("https://jamendo.example/101.mp3", controller.playbackState.value.currentTrack?.streamUrl)
        assertEquals(1, controller.playbackState.value.currentIndex)
        assertEquals(2, controller.playbackState.value.queue.size)
    }

    @Test
    fun rapidSearchResultTaps_latestSelectionAlwaysWinsOverSlowEarlierResolution() = runTest {
        val disp = StandardTestDispatcher(testScheduler)
        val engine = FakePlaybackEngine()
        val slowGate = CompletableDeferred<Unit>()

        val controller = PlaybackControllerImpl(
            engine = engine,
            streamProviders = emptyList(),
            libraryRepository = FakeLibraryRepository(),
            sessionStore = FakeSessionStore(),
            settingsStore = FakeSettingsStore(),
            sourceResolver = passthroughResolver { t ->
                if (t.id == "slow-a") slowGate.await()
                ResolvedAudioSource(
                    trackId = t.id, matchedRecordingId = t.id, title = t.displayTitle,
                    artistName = t.artistName, albumName = null, expectedDurationMs = t.durationMs,
                    actualPlayableDurationMs = t.durationMs, sourceType = TrackSourceType.STREAMING,
                    providerSource = t.provider, playbackUrl = "https://cdn.example/${t.id}.mp3",
                    isPreview = false, availability = PlaybackAvailability.FULL_TRACK,
                    resolvedTrack = t.copy(streamUrl = "https://cdn.example/${t.id}.mp3")
                )
            },
            backgroundDispatcher = disp
        )
        val slowA = track("slow-a", "Slow Song A", streamUrl = null)
        val fastB = track("fast-b", "Fast Song B", streamUrl = "https://cdn.example/fast-b.mp3")

        val tap1 = launch { controller.playTrack(slowA, listOf(slowA, fastB)) }
        testScheduler.runCurrent()
        // Tap B while A is still resolving
        controller.playTrack(fastB, listOf(slowA, fastB))
        advanceUntilIdle()
        assertEquals("fast-b", controller.playbackState.value.currentTrack?.id)

        // Release slow A resolution -> must NOT overwrite B!
        slowGate.complete(Unit)
        tap1.join()
        advanceUntilIdle()
        assertEquals("fast-b", controller.playbackState.value.currentTrack?.id)
    }

    @Test
    fun queueModifiedDuringPlayback_preservesCurrentTrackIdentityAndHighlightIndex() = runTest {
        val disp = StandardTestDispatcher(testScheduler)
        val engine = FakePlaybackEngine()
        val controller = PlaybackControllerImpl(
            engine = engine,
            streamProviders = emptyList(),
            libraryRepository = FakeLibraryRepository(),
            sessionStore = FakeSessionStore(),
            settingsStore = FakeSettingsStore(),
            sourceResolver = passthroughResolver(),
            backgroundDispatcher = disp
        )
        val a = track("a", "Song A")
        val b = track("b", "Song B")
        val c = track("c", "Song C")
        val d = track("d", "Song D")

        controller.playTrack(b, listOf(a, b, c))
        advanceUntilIdle()
        val bQueueId = controller.playbackState.value.activeSessionTrackId
        val aQueueId = controller.playbackState.value.queue.first().queueItemId

        // Remove A (before active track B) -> B's index shifts from 1 to 0, identity stays B
        controller.removeFromQueue(aQueueId)
        advanceUntilIdle()
        assertEquals("b", controller.playbackState.value.currentTrack?.id)
        assertEquals(bQueueId, controller.playbackState.value.activeSessionTrackId)
        assertEquals(0, controller.playbackState.value.currentIndex)

        // Insert D as Play Next -> active track remains B at index 0, D at index 1
        controller.playNext(d)
        advanceUntilIdle()
        assertEquals("b", controller.playbackState.value.currentTrack?.id)
        assertEquals(0, controller.playbackState.value.currentIndex)
        assertEquals("d", controller.playbackState.value.queue[1].track.id)

        // Unplayable search result tapped while B is playing must NOT silently play C
        val unplayable = track("unplayable", "Unavailable Song", streamUrl = null)
        controller.playTrack(unplayable, listOf(unplayable, b, c))
        advanceUntilIdle()
        assertEquals(PlaybackStatus.ERROR, controller.playbackState.value.status)
        assertEquals("unplayable", controller.playbackState.value.currentTrack?.id)
        assertTrue(controller.playbackState.value.errorMessage != null)
    }
}
