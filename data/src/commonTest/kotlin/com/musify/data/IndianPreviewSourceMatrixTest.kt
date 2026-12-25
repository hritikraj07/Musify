package com.musify.data

import com.musify.core.result.AppError
import com.musify.core.result.AppResult
import com.musify.core.text.SearchNormalizer
import com.musify.core.text.TrackVersionTag
import com.musify.data.local.PlaybackSessionStore
import com.musify.data.local.SettingsStore
import com.musify.data.playback.AudioSourceResolverImpl
import com.musify.data.repository.PlaybackControllerImpl
import com.musify.domain.dedup.TrackDeduplicator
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
import com.musify.domain.model.RepeatMode
import com.musify.domain.model.SavedPlaybackSession
import com.musify.domain.model.SearchCategory
import com.musify.domain.model.Track
import com.musify.domain.provider.ConnectivityStatusProvider
import com.musify.domain.provider.PlaybackEngine
import com.musify.domain.provider.PlaybackStreamProvider
import com.musify.domain.provider.ProviderCapabilities
import com.musify.domain.provider.SearchProvider
import com.musify.domain.repository.LibraryRepository
import com.musify.domain.search.SearchRanker
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * End-to-end source-classification, matching, fallback, caching, and playback matrix
 * covering Hindi, Punjabi, Tamil, Telugu, Bengali, English, versions, expiry,
 * network reconnect non-downgrade, queue progression, and repeat-one.
 */
class IndianPreviewSourceMatrixTest {

    private val audiusFullCaps = ProviderCapabilities(
        source = ProviderSource.AUDIUS,
        isConfigured = true,
        supportsTrackSearch = true,
        supportsArtistSearch = false,
        supportsAlbumSearch = false,
        supportsPlaylistSearch = false,
        supportsPopularCharts = false,
        supportsNewReleases = false,
        supportsRelatedTracks = false,
        supportsFullStreaming = true,
        notes = ""
    )

    private val itunesPreviewCaps = ProviderCapabilities(
        source = ProviderSource.ITUNES,
        isConfigured = true,
        supportsTrackSearch = true,
        supportsArtistSearch = false,
        supportsAlbumSearch = false,
        supportsPlaylistSearch = false,
        supportsPopularCharts = false,
        supportsNewReleases = false,
        supportsRelatedTracks = false,
        supportsFullStreaming = false,
        notes = "30-second previews"
    )

    private fun fakeSearch(
        source: ProviderSource,
        caps: ProviderCapabilities,
        handler: (String) -> List<Track>
    ): Pair<SearchProvider, MutableList<String>> {
        val seenQueries = mutableListOf<String>()
        val provider = object : SearchProvider {
            override val source = source
            override fun capabilities() = caps
            override suspend fun searchTracks(
                query: String,
                category: SearchCategory,
                offset: Int,
                limit: Int
            ): AppResult<List<Track>> {
                seenQueries.add(query)
                return AppResult.Success(handler(query))
            }
            override suspend fun searchArtists(query: String, limit: Int) = AppResult.Success(emptyList<Artist>())
            override suspend fun searchAlbums(query: String, limit: Int) = AppResult.Success(emptyList<Album>())
            override suspend fun searchPlaylists(query: String, limit: Int) = AppResult.Success(emptyList<Playlist>())
            override suspend fun fetchSuggestions(query: String) = AppResult.Success(emptyList<String>())
        }
        return provider to seenQueries
    }

    // 1. Hindi: Devanagari + Romanised + spelling variants + remake vs original
    @Test
    fun hindiDevanagariQuery_isNeverDroppedAndUpgradesWhenFullMatchExists() = runTest {
        val devanagariYtm = Track(
            id = "ytm:tum_hi_ho",
            providerId = "tum_hi_ho",
            provider = ProviderSource.YOUTUBE_MUSIC,
            title = "तुम ही हो (From \"Aashiqui 2\")",
            displayTitle = "तुम ही हो",
            artistId = "a1",
            artistName = "Arijit Singh",
            albumName = "Aashiqui 2",
            durationMs = 262_000L,
            fullDurationMs = 262_000L,
            streamUrl = null,
            language = "Hindi"
        )
        val fullMatch = Track(
            id = "audius:thh",
            providerId = "thh",
            provider = ProviderSource.AUDIUS,
            title = "Tum Hi Ho",
            displayTitle = "Tum Hi Ho",
            artistId = "ar",
            artistName = "Arijit Singh",
            albumName = "Aashiqui 2",
            durationMs = 261_000L,
            streamUrl = "https://api.audius.co/v1/tracks/thh/stream?app_name=MUSIFY",
            isDownloadable = true,
            language = "Hindi"
        )
        val (fullProvider, queries) = fakeSearch(ProviderSource.AUDIUS, audiusFullCaps) { q ->
            if (q.contains("tum hi ho", ignoreCase = true) || q.contains("tum hee ho", ignoreCase = true)) listOf(fullMatch) else emptyList()
        }
        val resolver = AudioSourceResolverImpl(
            streamProviders = emptyList(),
            fullTrackSearchProviders = listOf(fullProvider)
        )
        val resolved = resolver.resolveForPlayback(devanagariYtm, AudioQualityPreference.HIGH_WHEN_AVAILABLE)
        assertTrue(
            queries.any { SearchNormalizer.containsIndicScript(it).not() },
            "Expected transliterated Latin query to be queried, got: $queries"
        )
        assertEquals(PlaybackAvailability.FULL_TRACK, resolved.availability)
        assertFalse(resolved.isPreview)
        assertEquals("audius:thh", resolved.matchedRecordingId)
    }

    @Test
    fun hindiOriginalVsRemakeAndUnrelatedEnglish_rankingAndSelection() = runTest {
        val ranker = SearchRanker()
        val soniyoHindi = Track(
            id = "ytm:soniyo",
            providerId = "soniyo",
            provider = ProviderSource.YOUTUBE_MUSIC,
            title = "Soniyo (From \"Raaz 2\")",
            displayTitle = "Soniyo",
            artistId = "r1",
            artistName = "Raju Singh & Sonu Nigam",
            albumName = "Raaz - The Mystery Continues (Original Motion Picture Soundtrack)",
            durationMs = 325_000L,
            fullDurationMs = 325_000L,
            language = "Hindi"
        )
        val unrelatedEnglish = Track(
            id = "audius:eng",
            providerId = "eng",
            provider = ProviderSource.AUDIUS,
            title = "Personal Sunshine",
            displayTitle = "Personal Sunshine",
            artistId = "e1",
            artistName = "English Pop",
            durationMs = 210_000L,
            playCount = 50_000_000L,
            streamUrl = "https://api.audius.co/v1/tracks/eng/stream?app_name=MUSIFY",
            language = "English"
        )
        val ranked = ranker.rankTracks("सोनियो", listOf(unrelatedEnglish, soniyoHindi))
        assertEquals("ytm:soniyo", ranked.first().id)

        // Remake with different album and duration must not beat the original movie recording
        val target = soniyoHindi.copy(isPreviewOnly = true, durationMs = 30_000L)
        val wrongRemake = Track(
            id = "audius:remake",
            providerId = "remake",
            provider = ProviderSource.AUDIUS,
            title = "Soniyo",
            displayTitle = "Soniyo",
            artistId = "r2",
            artistName = "Sonu Nigam",
            albumName = "Recreated 2024",
            durationMs = 210_000L, // > 40s away from 325s original
            streamUrl = "https://api.audius.co/v1/tracks/remake/stream?app_name=MUSIFY",
            language = "Hindi"
        )
        val exactOriginal = wrongRemake.copy(
            id = "audius:orig",
            providerId = "orig",
            albumName = "Raaz - The Mystery Continues (Original Motion Picture Soundtrack)",
            durationMs = 324_000L
        )
        val resolver = AudioSourceResolverImpl(emptyList(), emptyList())
        assertEquals("audius:orig", resolver.selectBestMatchingCandidate(target, listOf(wrongRemake, exactOriginal))?.id)
        assertNull(resolver.selectBestMatchingCandidate(target, listOf(wrongRemake)))
    }

    // 2. Punjabi vs Hindi same-title distinction + Gurmukhi transliteration
    @Test
    fun punjabiAndHindiSameTitle_neverCrossMatchOrCollapse() = runTest {
        assertTrue(SearchNormalizer.containsIndicScript("ਬ੍ਰਾਊਨ ਮੁੰਡੇ"))
        assertEquals("Punjabi", SearchNormalizer.detectScriptLanguageHint("ਬ੍ਰਾਊਨ ਮੁੰਡੇ"))
        assertTrue(SearchNormalizer.transliterateIndicToLatin("ਬ੍ਰਾਊਨ ਮੁੰਡੇ").isNotBlank())

        val punjabiTarget = Track(
            id = "ytm:pb_mahi",
            providerId = "pb_mahi",
            provider = ProviderSource.YOUTUBE_MUSIC,
            title = "Mahi",
            displayTitle = "Mahi",
            artistId = "ap",
            artistName = "Diljit Dosanjh",
            albumName = "Punjabi Hits",
            durationMs = 210_000L,
            fullDurationMs = 210_000L,
            isPreviewOnly = true,
            language = "Punjabi"
        )
        val hindiSameTitle = punjabiTarget.copy(
            id = "audius:hi_mahi",
            providerId = "hi_mahi",
            provider = ProviderSource.AUDIUS,
            artistName = "Diljit Dosanjh",
            albumName = "Hindi Film OST",
            streamUrl = "https://api.audius.co/v1/tracks/hi_mahi/stream?app_name=MUSIFY",
            isPreviewOnly = false,
            language = "Hindi"
        )

        val resolver = AudioSourceResolverImpl(emptyList(), emptyList())
        assertNull(resolver.selectBestMatchingCandidate(punjabiTarget, listOf(hindiSameTitle)))

        val dedup = TrackDeduplicator().deduplicate(listOf(punjabiTarget, hindiSameTitle))
        assertEquals(2, dedup.size, "Hindi and Punjabi songs sharing a title must stay distinct")
    }

    // 3. Tamil, Telugu, Bengali native script support + honest preview-only fallback
    @Test
    fun tamilTeluguBengali_honestPreviewFallbackWhenNoFullTrackExists() = runTest {
        val cases = listOf(
            Triple("நாட்டு", "Tamil", "Tamil"),
            Triple("నాటు నాటు", "Telugu", "Telugu"),
            Triple("আমার সোনার বাংলা", "Bengali", "Bengali")
        )
        for ((nativeTitle, expectedLang, langTag) in cases) {
            assertEquals(expectedLang, SearchNormalizer.detectScriptLanguageHint(nativeTitle))
            assertTrue(SearchNormalizer.transliterateIndicToLatin(nativeTitle).isNotBlank())

            val romanized = SearchNormalizer.transliterateIndicToLatin(nativeTitle)
            val catalogTrack = Track(
                id = "ytm:$langTag",
                providerId = langTag,
                provider = ProviderSource.YOUTUBE_MUSIC,
                title = nativeTitle,
                displayTitle = nativeTitle,
                artistId = "art_$langTag",
                artistName = "Regional Artist",
                durationMs = 240_000L,
                fullDurationMs = 240_000L,
                streamUrl = null,
                language = langTag
            )
            val itunesPreview = Track(
                id = "itunes:$langTag",
                providerId = "it_$langTag",
                provider = ProviderSource.ITUNES,
                title = romanized,
                displayTitle = romanized,
                artistId = "art_$langTag",
                artistName = "Regional Artist",
                durationMs = 30_000L,
                fullDurationMs = 240_000L,
                streamUrl = "https://audio-ssl.itunes.apple.com/itunes-assets/AudioPreview/$langTag.m4a",
                isPreviewOnly = true,
                isDownloadable = false,
                language = langTag
            )
            val (emptyFull, _) = fakeSearch(ProviderSource.AUDIUS, audiusFullCaps) { emptyList() }
            val (previewProvider, _) = fakeSearch(ProviderSource.ITUNES, itunesPreviewCaps) { listOf(itunesPreview) }
            val resolver = AudioSourceResolverImpl(
                streamProviders = emptyList(),
                fullTrackSearchProviders = listOf(emptyFull),
                previewFallbackSearchProvider = previewProvider
            )
            val resolved = resolver.resolveForPlayback(catalogTrack, AudioQualityPreference.HIGH_WHEN_AVAILABLE)
            assertEquals(PlaybackAvailability.PREVIEW_ONLY, resolved.availability, "Failed for $langTag")
            assertTrue(resolved.isPreview)
            assertEquals(30_000L, resolved.actualPlayableDurationMs)
            assertFalse(resolved.resolvedTrack.isDownloadable)
            assertEquals("30-second preview", resolved.resolvedTrack.attributionNote)
        }
    }

    // 4. English exact match + ISRC priority matching
    @Test
    fun englishExactMatchAndIsrcPriority_workWithoutHurtingIndianCatalog() = runTest {
        val englishTarget = Track(
            id = "itunes:iwby",
            providerId = "iwby",
            provider = ProviderSource.ITUNES,
            title = "I Wanna Be Yours",
            displayTitle = "I Wanna Be Yours",
            artistId = "am",
            artistName = "Arctic Monkeys",
            albumName = "AM",
            durationMs = 30_000L,
            fullDurationMs = 184_000L,
            isrc = "GBCEL1300370",
            isPreviewOnly = true,
            language = "English"
        )
        val fullIsrcMatch = englishTarget.copy(
            id = "audius:iwby_full",
            providerId = "iwby_full",
            provider = ProviderSource.AUDIUS,
            durationMs = 184_000L,
            streamUrl = "https://api.audius.co/v1/tracks/iwby_full/stream?app_name=MUSIFY",
            isPreviewOnly = false,
            isDownloadable = true
        )
        val (fullProvider, _) = fakeSearch(ProviderSource.AUDIUS, audiusFullCaps) { listOf(fullIsrcMatch) }
        val resolver = AudioSourceResolverImpl(emptyList(), listOf(fullProvider))
        val res = resolver.resolveForPlayback(englishTarget, AudioQualityPreference.HIGH_WHEN_AVAILABLE)
        assertEquals(PlaybackAvailability.FULL_TRACK, res.availability)
        assertEquals("GBCEL1300370", res.resolvedTrack.isrc)
        assertEquals("audius:iwby_full", res.matchedRecordingId)

        // Deduplicator preserves ISRC & full duration when full track beats preview
        val merged = TrackDeduplicator().deduplicate(listOf(englishTarget, fullIsrcMatch.copy(isrc = null, fullDurationMs = null)))
        assertEquals(1, merged.size)
        assertFalse(merged.first().isPreviewOnly)
        assertEquals("GBCEL1300370", merged.first().isrc)
        assertEquals(184_000L, merged.first().fullDurationMs)
    }

    // 5. Preview fallback rejects remix, live, cover, and slowed+reverb substitutes
    @Test
    fun previewFallback_rejectsRemixLiveAndCoverSubstitutes() = runTest {
        val studioTarget = Track(
            id = "ytm:kesariya",
            providerId = "kesariya",
            provider = ProviderSource.YOUTUBE_MUSIC,
            title = "Kesariya",
            displayTitle = "Kesariya",
            artistId = "ar",
            artistName = "Arijit Singh",
            durationMs = 268_000L,
            fullDurationMs = 268_000L,
            language = "Hindi"
        )
        val badRemix = Track(
            id = "it:rmx",
            providerId = "rmx",
            provider = ProviderSource.ITUNES,
            title = "Kesariya (Club Remix)",
            displayTitle = "Kesariya (Club Remix)",
            versionTag = TrackVersionTag.REMIX,
            artistId = "ar",
            artistName = "Arijit Singh",
            durationMs = 30_000L,
            fullDurationMs = 268_000L,
            streamUrl = "https://audio-ssl.itunes.apple.com/AudioPreview/rmx.m4a",
            isPreviewOnly = true
        )
        val badLive = badRemix.copy(
            id = "it:live",
            providerId = "live",
            title = "Kesariya (Live)",
            displayTitle = "Kesariya (Live)",
            versionTag = TrackVersionTag.LIVE
        )
        val badCover = badRemix.copy(
            id = "it:cover",
            providerId = "cover",
            title = "Kesariya (Acoustic Cover)",
            displayTitle = "Kesariya (Acoustic Cover)",
            versionTag = TrackVersionTag.ACOUSTIC
        )
        val (emptyFull, _) = fakeSearch(ProviderSource.AUDIUS, audiusFullCaps) { emptyList() }
        val (previewProvider, _) = fakeSearch(ProviderSource.ITUNES, itunesPreviewCaps) {
            listOf(badRemix, badLive, badCover)
        }
        val resolver = AudioSourceResolverImpl(emptyList(), listOf(emptyFull), previewFallbackSearchProvider = previewProvider)
        val res = resolver.resolveForPlayback(studioTarget, AudioQualityPreference.HIGH_WHEN_AVAILABLE)
        assertEquals(PlaybackAvailability.UNAVAILABLE, res.availability)
    }

    // 6. Expired / invalid source classification & authorized refresh
    @Test
    fun expiredOrInvalidStream_isClassifiedHonestlyAndRefreshesViaProvider() = runTest {
        var calls = 0
        val streamProvider = object : PlaybackStreamProvider {
            override val source = ProviderSource.AUDIUS
            override suspend fun resolveStreamUrl(track: Track, qualityPreference: AudioQualityPreference): AppResult<String> {
                calls++
                return if (calls == 1) {
                    AppResult.Error(AppError.Unauthorized("Token expired"))
                } else {
                    AppResult.Success("https://api.audius.co/v1/tracks/${track.providerId}/stream?app_name=MUSIFY&refreshed=1")
                }
            }
        }
        val track = Track(
            id = "audius:exp1",
            providerId = "exp1",
            provider = ProviderSource.AUDIUS,
            title = "Apna Bana Le",
            displayTitle = "Apna Bana Le",
            artistId = "ar",
            artistName = "Arijit Singh",
            durationMs = 261_000L,
            streamUrl = "https://stale.example/expired.mp3"
        )
        val resolver = AudioSourceResolverImpl(listOf(streamProvider), emptyList())
        val first = resolver.resolveForPlayback(track, AudioQualityPreference.HIGH_WHEN_AVAILABLE)
        assertEquals(PlaybackAvailability.EXPIRED_OR_INVALID, first.availability)
        assertNull(first.playbackUrl)

        val refreshed = resolver.refreshExpiredSource(track, AudioQualityPreference.HIGH_WHEN_AVAILABLE)
        assertEquals(PlaybackAvailability.FULL_TRACK, refreshed.availability)
        assertTrue(refreshed.playbackUrl!!.contains("refreshed=1"))
    }

    // 7. Network reconnect NEVER downgrades a full-track source to a 30-second preview
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun networkDropDuringPlayback_neverDowngradesFullTrackToPreview() = runTest {
        val fullTrack = Track(
            id = "audius:raataan",
            providerId = "raataan",
            provider = ProviderSource.AUDIUS,
            title = "Raataan Lambiyan",
            displayTitle = "Raataan Lambiyan",
            artistId = "jn",
            artistName = "Jubin Nautiyal",
            durationMs = 230_000L,
            fullDurationMs = 230_000L,
            streamUrl = "https://api.audius.co/v1/tracks/raataan/stream?app_name=MUSIFY",
            isPreviewOnly = false,
            language = "Hindi"
        )
        val previewAlt = fullTrack.copy(
            id = "itunes:raataan",
            providerId = "raataan_it",
            provider = ProviderSource.ITUNES,
            durationMs = 30_000L,
            streamUrl = "https://audio-ssl.itunes.apple.com/AudioPreview/raataan.m4a",
            isPreviewOnly = true
        )
        val (previewSearch, _) = fakeSearch(ProviderSource.ITUNES, itunesPreviewCaps) { listOf(previewAlt) }
        val failingAudiusStream = object : PlaybackStreamProvider {
            override val source = ProviderSource.AUDIUS
            override suspend fun resolveStreamUrl(track: Track, qualityPreference: AudioQualityPreference) =
                AppResult.Error(AppError.StreamUnavailable("Temporary network drop"))
        }
        val stateFlow = MutableStateFlow(PlaybackState())
        var replacedWith: Track? = null
        val engine = object : PlaybackEngine {
            override val state: StateFlow<PlaybackState> = stateFlow.asStateFlow()
            override suspend fun setQueueAndPlay(tracks: List<Track>, startIndex: Int, startPositionMs: Long, autoPlay: Boolean) {
                stateFlow.value = PlaybackState(
                    currentTrack = tracks[startIndex],
                    queue = tracks.mapIndexed { i, t -> QueueItem("q$i", t) },
                    currentIndex = startIndex,
                    status = PlaybackStatus.PLAYING,
                    activeSessionTrackId = "q$startIndex"
                )
            }
            override suspend fun play() {}
            override suspend fun pause() {}
            override suspend fun togglePlayPause() {}
            override suspend fun seekTo(positionMs: Long) {}
            override suspend fun skipNext() {}
            override suspend fun skipPrevious() {}
            override suspend fun skipToQueueIndex(index: Int) {}
            override suspend fun playNext(track: Track) {}
            override suspend fun addToQueue(track: Track) {}
            override suspend fun appendRadioTracks(tracks: List<Track>) {}
            override suspend fun clearRadioUpcoming() {}
            override suspend fun setAutoplayRadioState(enabled: Boolean, fetching: Boolean) {}
            override suspend fun removeFromQueue(queueItemId: String) {}
            override suspend fun reorderQueue(fromUpcomingIndex: Int, toUpcomingIndex: Int) {}
            override suspend fun clearUpcoming() {}
            override suspend fun toggleShuffle() {}
            override suspend fun setRepeatMode(mode: RepeatMode) {
                stateFlow.value = stateFlow.value.copy(repeatMode = mode)
            }
            override suspend fun setVolume(volume: Float) {}
            override suspend fun setCrossfadeSeconds(seconds: Int) {}
            override suspend fun setSkipSilenceEnabled(enabled: Boolean) {}
            override suspend fun replaceQueueItem(index: Int, updatedTrack: Track) {}
            override suspend fun replaceCurrentTrackAndResume(queueItemId: String, updatedTrack: Track, positionMs: Long) {
                replacedWith = updatedTrack
                stateFlow.value = stateFlow.value.copy(currentTrack = updatedTrack, status = PlaybackStatus.PLAYING)
            }
            override suspend fun setPlaylistContext(playlistId: String?, playlistName: String?, playlistRadioEnabled: Boolean) {}
            override suspend fun addTracksToManualQueue(tracks: List<Track>) = 0
            override suspend fun restoreSession(tracks: List<Track>, currentIndex: Int, positionMs: Long, shuffleEnabled: Boolean, repeatMode: RepeatMode) {}
        }

        val onlineFlow = MutableStateFlow(true)
        val conn = object : ConnectivityStatusProvider { override val isOnline = onlineFlow.asStateFlow() }
        val controller = PlaybackControllerImpl(
            engine = engine,
            streamProviders = listOf(failingAudiusStream),
            libraryRepository = NoOpLibrary(),
            sessionStore = NoOpSession(),
            settingsStore = InMemorySettings(),
            previewFallbackSearchProvider = previewSearch,
            backgroundDispatcher = UnconfinedTestDispatcher(testScheduler),
            connectivityStatusProvider = conn
        )

        // Start with verified full-track item already loaded
        engine.setQueueAndPlay(listOf(fullTrack), startIndex = 0, autoPlay = true)
        advanceUntilIdle()
        // Trigger stream error -> reconnect
        stateFlow.value = stateFlow.value.copy(status = PlaybackStatus.ERROR, positionMs = 42_000L)
        advanceUntilIdle()
        onlineFlow.value = false
        advanceUntilIdle()
        onlineFlow.value = true
        advanceUntilIdle()

        assertNull(replacedWith, "Full-track source must never be silently replaced by a 30-second preview")
        assertFalse(controller.playbackState.value.currentTrack?.isPreviewOnly ?: true)
    }

    // 8. Queue progression & Repeat-One work properly alongside preview & full tracks
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun queueProgressionAndRepeatOne_preserveModesAndResolveQueuedPreviews() = runTest {
        val track1 = Track(
            id = "audius:t1",
            providerId = "t1",
            provider = ProviderSource.AUDIUS,
            title = "Track 1",
            displayTitle = "Track 1",
            artistId = "a1",
            artistName = "Artist 1",
            durationMs = 200_000L,
            streamUrl = "https://api.audius.co/v1/tracks/t1/stream?app_name=MUSIFY"
        )
        val track2Preview = Track(
            id = "itunes:t2",
            providerId = "t2",
            provider = ProviderSource.ITUNES,
            title = "Channa Mereya",
            displayTitle = "Channa Mereya",
            artistId = "ar",
            artistName = "Arijit Singh",
            durationMs = 30_000L,
            fullDurationMs = 289_000L,
            streamUrl = "https://audio-ssl.itunes.apple.com/AudioPreview/t2.m4a",
            isPreviewOnly = true
        )
        val track2Upgraded = track2Preview.copy(
            id = "audius:t2_full",
            providerId = "t2_full",
            provider = ProviderSource.AUDIUS,
            durationMs = 289_000L,
            streamUrl = "https://api.audius.co/v1/tracks/t2_full/stream?app_name=MUSIFY",
            isPreviewOnly = false
        )
        val (fullSearch, _) = fakeSearch(ProviderSource.AUDIUS, audiusFullCaps) { listOf(track2Upgraded) }

        val stateFlow = MutableStateFlow(PlaybackState())
        var skippedNext = false
        val engine = object : PlaybackEngine {
            override val state: StateFlow<PlaybackState> = stateFlow.asStateFlow()
            override suspend fun setQueueAndPlay(tracks: List<Track>, startIndex: Int, startPositionMs: Long, autoPlay: Boolean) {
                stateFlow.value = PlaybackState(
                    currentTrack = tracks[startIndex],
                    queue = tracks.mapIndexed { i, t -> QueueItem("q$i", t) },
                    currentIndex = startIndex,
                    status = PlaybackStatus.PLAYING,
                    activeSessionTrackId = "q$startIndex"
                )
            }
            override suspend fun play() {}
            override suspend fun pause() {}
            override suspend fun togglePlayPause() {}
            override suspend fun seekTo(positionMs: Long) {}
            override suspend fun skipNext() {
                skippedNext = true
                val nextIdx = (stateFlow.value.currentIndex + 1).coerceAtMost(stateFlow.value.queue.lastIndex)
                stateFlow.value = stateFlow.value.copy(
                    currentIndex = nextIdx,
                    currentTrack = stateFlow.value.queue[nextIdx].track
                )
            }
            override suspend fun skipPrevious() {}
            override suspend fun skipToQueueIndex(index: Int) {}
            override suspend fun playNext(track: Track) {}
            override suspend fun addToQueue(track: Track) {}
            override suspend fun appendRadioTracks(tracks: List<Track>) {}
            override suspend fun clearRadioUpcoming() {}
            override suspend fun setAutoplayRadioState(enabled: Boolean, fetching: Boolean) {}
            override suspend fun removeFromQueue(queueItemId: String) {}
            override suspend fun reorderQueue(fromUpcomingIndex: Int, toUpcomingIndex: Int) {}
            override suspend fun clearUpcoming() {}
            override suspend fun toggleShuffle() {}
            override suspend fun setRepeatMode(mode: RepeatMode) {
                stateFlow.value = stateFlow.value.copy(repeatMode = mode)
            }
            override suspend fun setVolume(volume: Float) {}
            override suspend fun setCrossfadeSeconds(seconds: Int) {}
            override suspend fun setSkipSilenceEnabled(enabled: Boolean) {}
            override suspend fun replaceQueueItem(index: Int, updatedTrack: Track) {
                val updated = stateFlow.value.queue.toMutableList()
                updated[index] = updated[index].copy(track = updatedTrack)
                stateFlow.value = stateFlow.value.copy(queue = updated)
            }
            override suspend fun replaceCurrentTrackAndResume(queueItemId: String, updatedTrack: Track, positionMs: Long) {}
            override suspend fun setPlaylistContext(playlistId: String?, playlistName: String?, playlistRadioEnabled: Boolean) {}
            override suspend fun addTracksToManualQueue(tracks: List<Track>): Int {
                val items = tracks.mapIndexed { i, t -> QueueItem("m$i", t) }
                stateFlow.value = stateFlow.value.copy(queue = stateFlow.value.queue + items)
                return items.size
            }
            override suspend fun restoreSession(tracks: List<Track>, currentIndex: Int, positionMs: Long, shuffleEnabled: Boolean, repeatMode: RepeatMode) {}
        }

        val controller = PlaybackControllerImpl(
            engine = engine,
            streamProviders = emptyList(),
            libraryRepository = NoOpLibrary(),
            sessionStore = NoOpSession(),
            settingsStore = InMemorySettings(),
            fullTrackSearchProviders = listOf(fullSearch),
            backgroundDispatcher = UnconfinedTestDispatcher(testScheduler)
        )
        controller.playTrack(track1, listOf(track1, track2Preview))
        advanceUntilIdle()
        controller.addPlaylistToQueue(listOf(track1, track2Preview))
        advanceUntilIdle()
        // Queued preview entry must have been upgraded to full-length
        assertTrue(stateFlow.value.queue.drop(1).all { !it.track.isPreviewOnly })
        assertNotEquals("itunes:t2", stateFlow.value.queue.last().track.id)

        controller.skipNext()
        advanceUntilIdle()
        assertTrue(skippedNext)
        assertEquals("audius:t2_full", stateFlow.value.currentTrack?.id)

        // Repeat cycle OFF -> ALL -> ONE -> OFF
        controller.cycleRepeatMode()
        assertEquals(RepeatMode.ALL, stateFlow.value.repeatMode)
        controller.cycleRepeatMode()
        assertEquals(RepeatMode.ONE, stateFlow.value.repeatMode)
        controller.cycleRepeatMode()
        assertEquals(RepeatMode.OFF, stateFlow.value.repeatMode)
    }

    // 9. Cache TTL and non-overwrite guarantee in AudioSourceResolverImpl
    @Test
    fun resolverCache_expiresByTtlAndNeverCachesPreviewAsFullTrack() = runTest {
        var now = 1_000L
        var searchCount = 0
        var allowFullTrack = false
        val itunesTrack = Track(
            id = "itunes:cache_t",
            providerId = "cache_t",
            provider = ProviderSource.ITUNES,
            title = "Malare",
            displayTitle = "Malare",
            artistId = "v1",
            artistName = "Vijay Yesudas",
            durationMs = 30_000L,
            fullDurationMs = 310_000L,
            streamUrl = "https://audio-ssl.itunes.apple.com/AudioPreview/malare.m4a",
            isPreviewOnly = true
        )
        val fullTrack = itunesTrack.copy(
            id = "audius:malare",
            providerId = "malare",
            provider = ProviderSource.AUDIUS,
            durationMs = 310_000L,
            streamUrl = "https://api.audius.co/v1/tracks/malare/stream?app_name=MUSIFY",
            isPreviewOnly = false
        )
        val (fullProvider, _) = fakeSearch(ProviderSource.AUDIUS, audiusFullCaps) {
            searchCount++
            if (allowFullTrack) listOf(fullTrack) else emptyList()
        }
        val resolver = AudioSourceResolverImpl(
            streamProviders = emptyList(),
            fullTrackSearchProviders = listOf(fullProvider),
            clockMs = { now }
        )
        // First lookup: only preview exists -> must NOT poison upgradedTrackCache
        val previewRes = resolver.resolveForPlayback(itunesTrack, AudioQualityPreference.HIGH_WHEN_AVAILABLE)
        assertEquals(PlaybackAvailability.PREVIEW_ONLY, previewRes.availability)

        // Second lookup: full track appears -> upgrades immediately
        allowFullTrack = true
        val fullRes = resolver.resolveForPlayback(itunesTrack, AudioQualityPreference.HIGH_WHEN_AVAILABLE)
        assertEquals(PlaybackAvailability.FULL_TRACK, fullRes.availability)
        val countAfterUpgrade = searchCount

        // Third lookup within TTL -> cache hit, no extra search
        val cachedRes = resolver.resolveForPlayback(itunesTrack, AudioQualityPreference.HIGH_WHEN_AVAILABLE)
        assertEquals(PlaybackAvailability.FULL_TRACK, cachedRes.availability)
        assertEquals(countAfterUpgrade, searchCount)

        // Fourth lookup past 30-minute TTL -> re-validates
        now += 31L * 60L * 1000L
        resolver.resolveForPlayback(itunesTrack, AudioQualityPreference.HIGH_WHEN_AVAILABLE)
        assertTrue(searchCount > countAfterUpgrade)
    }

    private class InMemorySettings : SettingsStore {
        private val flow = MutableStateFlow(AppSettings(autoplayRadioEnabled = false, resumeLastSessionOnStart = false))
        override val settings: StateFlow<AppSettings> = flow.asStateFlow()
        override suspend fun updateSettings(transform: (AppSettings) -> AppSettings) {
            flow.value = transform(flow.value)
        }
    }

    private class NoOpSession : PlaybackSessionStore {
        override suspend fun loadSession(): SavedPlaybackSession? = null
        override suspend fun saveSession(session: SavedPlaybackSession) {}
        override suspend fun clearSession() {}
    }

    private class NoOpLibrary : LibraryRepository {
        override fun observeLikedTracks(): Flow<List<Track>> = MutableStateFlow(emptyList())
        override fun observeLikedTrackIds(): Flow<Set<String>> = MutableStateFlow(emptySet())
        override fun observeRecentlyPlayed(): Flow<List<Track>> = MutableStateFlow(emptyList())
        override fun observeUserPlaylists(): Flow<List<Playlist>> = MutableStateFlow(emptyList())
        override fun observeFollowedArtists(): Flow<List<Artist>> = MutableStateFlow(emptyList())
        override fun observeSavedAlbums(): Flow<List<Album>> = MutableStateFlow(emptyList())
        override fun observeSearchHistory(): Flow<List<String>> = MutableStateFlow(emptyList())
        override suspend fun toggleLike(track: Track) = true
        override suspend fun recordPlayHistory(track: Track) {}
        override suspend fun createPlaylist(name: String, description: String?, isLocalOnly: Boolean) =
            AppResult.Success(Playlist("p", name = name, ownerName = "You"))
        override suspend fun renamePlaylist(playlistId: String, newName: String) = AppResult.Success(Unit)
        override suspend fun updatePlaylistArtwork(playlistId: String, artworkUri: String?) = AppResult.Success(Unit)
        override suspend fun deletePlaylist(playlistId: String) = AppResult.Success(Unit)
        override suspend fun addTrackToPlaylist(playlistId: String, track: Track) = AppResult.Success(Unit)
        override suspend fun removeTrackFromPlaylist(playlistId: String, trackId: String) = AppResult.Success(Unit)
        override suspend fun reorderPlaylistTracks(playlistId: String, fromIndex: Int, toIndex: Int) = AppResult.Success(Unit)
        override suspend fun getPlaylistById(playlistId: String): Playlist? = null
        override suspend fun toggleFollowArtist(artist: Artist) = true
        override suspend fun toggleSaveAlbum(album: Album) = true
        override suspend fun recordSearchQuery(query: String) {}
        override suspend fun removeSearchQuery(query: String) {}
        override suspend fun clearSearchHistory() {}
    }
}
