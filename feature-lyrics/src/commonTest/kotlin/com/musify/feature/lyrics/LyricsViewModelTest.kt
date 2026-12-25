package com.musify.feature.lyrics

import com.musify.domain.model.LyricWordTiming
import com.musify.domain.model.LyricsState
import com.musify.domain.model.PlaybackState
import com.musify.domain.model.PlaybackStatus
import com.musify.domain.model.ProviderSource
import com.musify.domain.model.RepeatMode
import com.musify.domain.model.SyncedLyricLine
import com.musify.domain.model.Track
import com.musify.domain.repository.LyricsRepository
import com.musify.domain.repository.PlaybackController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

@OptIn(ExperimentalCoroutinesApi::class)
class LyricsViewModelTest {

    private val testDispatcher = StandardTestDispatcher()

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun lyricsViewModel_syncsPlayerControlsAndDropsStaleTrackResponses() = runTest(testDispatcher) {
        val trackA = Track("tA", "tA", ProviderSource.AUDIUS, "Slow Track", "Slow Track", null, "a1", "Artist A", durationMs = 180_000L)
        val trackB = Track("tB", "tB", ProviderSource.AUDIUS, "Fast Track", "Fast Track", null, "a2", "Artist B", durationMs = 200_000L)
        val playbackFlow = MutableStateFlow(
            PlaybackState(currentTrack = trackA, status = PlaybackStatus.PLAYING, durationMs = 180_000L, positionMs = 0L)
        )

        var toggledPlayPause = false
        var skippedNext = false
        var skippedPrevious = false
        var lastSeekMs = -1L

        val controller = object : PlaybackController {
            override val playbackState: StateFlow<PlaybackState> = playbackFlow.asStateFlow()
            override suspend fun playTrack(track: Track, contextTracks: List<Track>) {}
            override suspend fun playPlaylist(tracks: List<Track>, shuffle: Boolean, startIndex: Int) {}
            override suspend fun togglePlayPause() {
                toggledPlayPause = true
                playbackFlow.value = playbackFlow.value.copy(
                    status = if (playbackFlow.value.isPlaying) PlaybackStatus.PAUSED else PlaybackStatus.PLAYING
                )
            }
            override suspend fun pause() {}
            override suspend fun seekTo(positionMs: Long) {
                lastSeekMs = positionMs
                playbackFlow.value = playbackFlow.value.copy(positionMs = positionMs)
            }
            override suspend fun skipNext() { skippedNext = true }
            override suspend fun skipPrevious() { skippedPrevious = true }
            override suspend fun skipToQueueIndex(index: Int) {}
            override suspend fun playNext(track: Track) {}
            override suspend fun addToQueue(track: Track) {}
            override suspend fun removeFromQueue(queueItemId: String) {}
            override suspend fun reorderQueue(fromUpcomingIndex: Int, toUpcomingIndex: Int) {}
            override suspend fun clearUpcomingQueue() {}
            override suspend fun toggleShuffle() {
                playbackFlow.value = playbackFlow.value.copy(shuffleEnabled = !playbackFlow.value.shuffleEnabled)
            }
            override suspend fun cycleRepeatMode() {
                playbackFlow.value = playbackFlow.value.copy(repeatMode = RepeatMode.ALL)
            }
            override suspend fun setVolume(volume: Float) {}
            override suspend fun restorePreviousSessionIfEnabled() {}
        }

        val lyricsRepo = object : LyricsRepository {
            override suspend fun getLyricsForTrack(track: Track, forceRefresh: Boolean): LyricsState {
                if (track.id == "tA") {
                    delay(500L) // Slow stale response for track A
                    return LyricsState.Synced(
                        lines = listOf(SyncedLyricLine(0L, "Old line from A")),
                        source = "Synced lyrics",
                        trackName = track.title,
                        artistName = track.artistName
                    )
                }
                return LyricsState.Synced(
                    lines = listOf(
                        SyncedLyricLine(0L, "First B", words = listOf(LyricWordTiming(0L, 1_000L, "First"))),
                        SyncedLyricLine(5_000L, "Second B", words = listOf(LyricWordTiming(5_000L, 6_000L, "Second")))
                    ),
                    source = "Word-synced lyrics",
                    trackName = track.title,
                    artistName = track.artistName
                )
            }
        }

        val vm = LyricsViewModel(controller, lyricsRepo)
        advanceUntilIdle()

        // Switch quickly from track A to track B; A must never overwrite B
        playbackFlow.value = PlaybackState(currentTrack = trackB, status = PlaybackStatus.PLAYING, durationMs = 200_000L, positionMs = 5_200L)
        advanceUntilIdle()

        val synced = assertIs<LyricsState.Synced>(vm.uiState.value.lyricsState)
        assertEquals("Fast Track", synced.trackName)
        assertEquals(1, vm.uiState.value.activeLineIndex)

        // Transport controls wire cleanly into the single global PlaybackController
        vm.togglePlayPause()
        vm.skipNext()
        vm.skipPrevious()
        vm.seekTo(12_000L)
        vm.toggleShuffle()
        vm.cycleRepeatMode()
        advanceUntilIdle()

        assertEquals(true, toggledPlayPause)
        assertEquals(true, skippedNext)
        assertEquals(true, skippedPrevious)
        assertEquals(12_000L, lastSeekMs)
        assertEquals(true, vm.uiState.value.playback.shuffleEnabled)
        assertEquals(RepeatMode.ALL, vm.uiState.value.playback.repeatMode)
    }
}
