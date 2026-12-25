package com.musify.data.repository

import com.musify.core.logging.MusifyLogger
import com.musify.core.result.AppError
import com.musify.core.text.SearchNormalizer
import com.musify.core.text.parseTrackTitle
import com.musify.core.time.currentTimeMillis
import com.musify.data.local.CachedLyricsRecord
import com.musify.data.local.LyricsCacheStore
import com.musify.data.remote.lyrics.MusixmatchProvider
import com.musify.data.remote.lyrics.YouLyPlusProvider
import com.musify.domain.model.LyricsState
import com.musify.domain.model.LyricsSyncType
import com.musify.domain.model.Track
import com.musify.domain.provider.ConnectivityStatusProvider
import com.musify.domain.provider.LyricsProvider
import com.musify.domain.repository.LyricsRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Centralized multi-provider Lyrics Service.
 *
 * Resolution pipeline:
 * 1. Check verified memory + persistent Room cache (keyed by track identity + normalized title/artist).
 * 2. Deduplicate concurrent in-flight lookups for the same recording.
 * 3. Query YouLyPlus and Musixmatch (when configured) concurrently / with smart fallback.
 * 4. Optional secondary LRCLIB fallback only if primary providers returned no suitable match.
 * 5. Evaluate and rank candidates by sync precision (`WORD_SYNC > LINE_SYNC > PLAIN`) and
 *    Unicode native-script preservation for Indian languages.
 */
class LyricsRepositoryImpl(
    private val lyricsProvider: LyricsProvider,
    private val connectivityStatusProvider: ConnectivityStatusProvider,
    private val lyricsCacheStore: LyricsCacheStore? = null,
    private val secondaryProviders: List<LyricsProvider> = emptyList()
) : LyricsRepository {

    private val memoryCache = LinkedHashMap<String, LyricsState>(48)
    private val unavailableCacheTimestamps = LinkedHashMap<String, Long>(64)
    private val inFlightMutex = Mutex()
    private val inFlightRequests = HashMap<String, CompletableDeferred<LyricsState>>()

    override suspend fun getLyricsForTrack(track: Track, forceRefresh: Boolean): LyricsState {
        val normalizedKey = buildStableKey(track)

        if (!forceRefresh) {
            memoryCache[normalizedKey]?.let { cached ->
                if (cached !is LyricsState.Error && cached !is LyricsState.Unavailable) {
                    MusifyLogger.i("MusifyLyricsService", "Memory cache hit track=${track.id} key=$normalizedKey")
                    return cached
                }
            }

            lyricsCacheStore?.getLyrics(normalizedKey)?.let { persisted ->
                val state = persisted.toLyricsState()
                if (state != null) {
                    MusifyLogger.i("MusifyLyricsService", "Persistent cache hit track=${track.id} key=$normalizedKey")
                    memoryCache[normalizedKey] = state
                    return state
                }
            }

            unavailableCacheTimestamps[normalizedKey]?.let { failedAt ->
                if (currentTimeMillis() - failedAt < NEGATIVE_CACHE_TTL_MS) {
                    return LyricsState.Unavailable("Lyrics aren't available for this track yet.")
                } else {
                    unavailableCacheTimestamps.remove(normalizedKey)
                }
            }
        } else {
            unavailableCacheTimestamps.remove(normalizedKey)
        }

        if (!connectivityStatusProvider.isOnline.value) {
            return LyricsState.Error(
                AppError.NetworkUnavailable("Offline: connect to the internet to load lyrics for this track.")
            )
        }

        // Deduplicate concurrent requests for the same recording key
        var ownedDeferred: CompletableDeferred<LyricsState>? = null
        val waitForExisting = inFlightMutex.withLock {
            val existing = inFlightRequests[normalizedKey]
            if (existing != null) {
                existing
            } else {
                val created = CompletableDeferred<LyricsState>()
                inFlightRequests[normalizedKey] = created
                ownedDeferred = created
                null
            }
        }
        if (waitForExisting != null) {
            return waitForExisting.await()
        }

        return try {
            val resolved = resolveAcrossProviders(track)
            if (resolved !is LyricsState.Error && resolved !is LyricsState.Unavailable) {
                if (memoryCache.size >= 48) {
                    memoryCache.keys.firstOrNull()?.let { memoryCache.remove(it) }
                }
                unavailableCacheTimestamps.remove(normalizedKey)
                memoryCache[normalizedKey] = resolved
                persistIfCacheable(normalizedKey, resolved)
            } else if (resolved is LyricsState.Unavailable) {
                if (unavailableCacheTimestamps.size >= 64) {
                    unavailableCacheTimestamps.keys.firstOrNull()?.let { unavailableCacheTimestamps.remove(it) }
                }
                unavailableCacheTimestamps[normalizedKey] = currentTimeMillis()
            }
            ownedDeferred?.complete(resolved)
            resolved
        } catch (t: Throwable) {
            val fallbackErr = LyricsState.Error(AppError.ProviderUnavailable("Lyrics service", t.message ?: "Lookup failed."))
            ownedDeferred?.complete(fallbackErr)
            fallbackErr
        } finally {
            inFlightMutex.withLock {
                inFlightRequests.remove(normalizedKey)
            }
        }
    }

    private suspend fun resolveAcrossProviders(track: Track): LyricsState = coroutineScope {
        val allProviders = (listOf(lyricsProvider) + secondaryProviders).distinct()

        // Query primary YouLyPlus + configured Musixmatch concurrently so both are evaluated together
        val primaryBatch = allProviders.filter { p ->
            when (p) {
                is YouLyPlusProvider -> true
                is MusixmatchProvider -> p.isConfigured()
                else -> secondaryProviders.isEmpty()
            }
        }.ifEmpty { allProviders }

        val primaryOutcomes = primaryBatch.map { provider ->
            async { runCatching { provider.fetchLyrics(track) }.getOrNull() }
        }.mapNotNull { it.await() }

        val bestPrimary = selectHighestQualityState(primaryOutcomes, track)
        if (bestPrimary != null) {
            // If primary only gave Plain lyrics, check remaining fallback (e.g., LRCLIB synced) silently
            val needsUpgrade = bestPrimary is LyricsState.Plain
            if (!needsUpgrade) {
                return@coroutineScope bestPrimary
            }
            val fallbackOnly = allProviders.filterNot { it in primaryBatch }
            if (fallbackOnly.isNotEmpty()) {
                val extraOutcomes = fallbackOnly.map { p -> async { runCatching { p.fetchLyrics(track) }.getOrNull() } }
                    .mapNotNull { it.await() }
                val combined = selectHighestQualityState(primaryOutcomes + extraOutcomes, track)
                if (combined != null) return@coroutineScope combined
            }
            return@coroutineScope bestPrimary
        }

        // Try secondary providers if primary YouLyPlus/Musixmatch yielded no match
        val fallbackProviders = allProviders.filterNot { it in primaryBatch }
        for (provider in fallbackProviders) {
            val outcome = runCatching { provider.fetchLyrics(track) }.getOrNull()
            if (outcome != null && outcome !is LyricsState.Unavailable && outcome !is LyricsState.Error) {
                return@coroutineScope outcome
            }
        }

        val networkError = primaryOutcomes.filterIsInstance<LyricsState.Error>().firstOrNull {
            it.error is AppError.NetworkUnavailable
        }
        return@coroutineScope networkError ?: LyricsState.Unavailable("Lyrics aren't available for this track yet.")
    }

    private fun selectHighestQualityState(outcomes: List<LyricsState>, targetTrack: Track): LyricsState? {
        val valid = outcomes.filter { it !is LyricsState.Unavailable && it !is LyricsState.Error && it !is LyricsState.Idle }
        if (valid.isEmpty()) return null

        val indicLanguages = setOf(
            "hindi", "punjabi", "bhojpuri", "haryanvi", "tamil", "telugu",
            "malayalam", "kannada", "bengali", "marathi", "gujarati", "urdu"
        )
        val targetLang = targetTrack.language?.trim()?.lowercase().orEmpty()
        val targetIsNativeIndic = containsIndicScript(targetTrack.title) || targetLang in indicLanguages
        return valid.maxByOrNull { state ->
            when (state) {
                is LyricsState.Synced -> {
                    var score = if (state.hasWordTimings) 300 else 200
                    val sampleText = state.lines.take(6).joinToString(" ") { it.text }
                    if (containsIndicScript(sampleText)) {
                        // Strongly prefer Devanagari / native Indic scripts over Romanised lyrics
                        score += if (targetIsNativeIndic) 90 else 25
                    }
                    // Prefer fuller lyrics sets
                    score += (state.lines.size.coerceAtMost(40))
                    score
                }
                is LyricsState.Instrumental -> 150
                is LyricsState.Plain -> 100 + if (containsIndicScript(state.text)) {
                    if (targetIsNativeIndic) 45 else 15
                } else 0
                else -> 0
            }
        }?.also { winner ->
            val internal = when (winner) {
                is LyricsState.Synced -> winner.internalProvider
                is LyricsState.Plain -> winner.internalProvider
                is LyricsState.Instrumental -> winner.internalProvider
                else -> null
            }
            MusifyLogger.i(
                "MusifyLyricsService",
                "Selected lyrics track=${targetTrack.id} internalProvider=${internal ?: "primary"} sync=${winner::class.simpleName}"
            )
        }
    }

    private fun containsIndicScript(text: String): Boolean {
        return text.any { ch ->
            ch in '\u0900'..'\u0D7F' || ch in '\u0600'..'\u06FF'
        }
    }

    private fun buildStableKey(track: Track): String {
        val stripped = SearchNormalizer.stripSoundtrackSuffixes(track.title)
        val parsed = parseTrackTitle(stripped)
        val normTitle = SearchNormalizer.normalizeForSearch(parsed.normalizedBaseTitle)
        val normArtist = SearchNormalizer.normalizeForSearch(
            SearchNormalizer.extractArtistCandidates(track.artistName).firstOrNull() ?: track.artistName
        )
        val versionSuffix = parsed.versionTag?.name ?: "STD"
        return "$normTitle|$normArtist|$versionSuffix"
    }

    private suspend fun persistIfCacheable(key: String, state: LyricsState) {
        val store = lyricsCacheStore ?: return
        val record = when (state) {
            is LyricsState.Synced -> CachedLyricsRecord(
                cacheKey = key,
                trackName = state.trackName,
                artistName = state.artistName,
                source = state.source,
                albumName = state.albumName,
                language = state.language,
                syncedLines = state.lines,
                copyrightAttribution = state.copyrightAttribution,
                internalProvider = state.internalProvider,
                cachedAtMs = currentTimeMillis()
            )
            is LyricsState.Plain -> CachedLyricsRecord(
                cacheKey = key,
                trackName = state.trackName,
                artistName = state.artistName,
                source = state.source,
                albumName = state.albumName,
                language = state.language,
                plainText = state.text,
                copyrightAttribution = state.copyrightAttribution,
                internalProvider = state.internalProvider,
                cachedAtMs = currentTimeMillis()
            )
            is LyricsState.Instrumental -> CachedLyricsRecord(
                cacheKey = key,
                trackName = state.trackName,
                artistName = state.artistName,
                source = "Instrumental",
                isInstrumental = true,
                internalProvider = state.internalProvider,
                cachedAtMs = currentTimeMillis()
            )
            else -> return
        }
        store.saveLyrics(record)
    }

    private fun CachedLyricsRecord.toLyricsState(): LyricsState? = when {
        isInstrumental -> LyricsState.Instrumental(
            trackName = trackName,
            artistName = artistName,
            internalProvider = internalProvider
        )
        syncedLines.isNotEmpty() -> {
            val wordTimed = syncedLines.any { it.words.isNotEmpty() }
            LyricsState.Synced(
                lines = syncedLines,
                source = if (wordTimed) "Word-synced lyrics" else "Synced lyrics",
                trackName = trackName,
                artistName = artistName,
                albumName = albumName,
                language = language,
                isFromCache = true,
                hasWordTimings = wordTimed,
                syncType = if (wordTimed) LyricsSyncType.WORD_SYNC else LyricsSyncType.LINE_SYNC,
                copyrightAttribution = copyrightAttribution,
                internalProvider = internalProvider
            )
        }
        !plainText.isNullOrBlank() -> LyricsState.Plain(
            text = plainText,
            source = "Plain lyrics",
            trackName = trackName,
            artistName = artistName,
            albumName = albumName,
            language = language,
            isFromCache = true,
            copyrightAttribution = copyrightAttribution,
            internalProvider = internalProvider
        )
        else -> null
    }

    private companion object {
        const val NEGATIVE_CACHE_TTL_MS = 10 * 60 * 1000L
    }
}
