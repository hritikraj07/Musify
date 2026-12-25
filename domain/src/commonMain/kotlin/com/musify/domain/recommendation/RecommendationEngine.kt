package com.musify.domain.recommendation

import com.musify.core.text.SearchNormalizer
import com.musify.domain.dedup.TrackDeduplicator
import com.musify.domain.model.LanguageClassifier
import com.musify.domain.model.ListeningEvent
import com.musify.domain.model.ListeningEventType
import com.musify.domain.model.Track
import com.musify.domain.model.UserTasteProfile
import kotlin.math.exp

/**
 * Pure KMP personalization engine learning strictly from real user listening behavior:
 * - Builds [UserTasteProfile] from playback duration, completions, replays, skips, likes, and playlist adds.
 * - Scores recommendation candidates with transparent weights:
 *   25% completion/duration, 20% artist, 15% language, 15% genre/style,
 *   10% likes & playlist adds, 10% recency, 5% discovery freshness.
 * - Enforces skip penalties, artist diversity caps, cooldowns, and cross-section deduplication.
 */
class RecommendationEngine(
    private val deduplicator: TrackDeduplicator = TrackDeduplicator()
) {

    fun buildTasteProfile(
        events: List<ListeningEvent>,
        likedTrackIds: Set<String>,
        nowMs: Long
    ): UserTasteProfile {
        if (events.isEmpty() && likedTrackIds.isEmpty()) {
            return UserTasteProfile(updatedAtMs = nowMs)
        }

        val artistScores = HashMap<String, Float>()
        val languageScores = HashMap<String, Float>()
        val genreScores = HashMap<String, Float>()
        val albumScores = HashMap<String, Float>()
        val trackScores = HashMap<String, Float>()
        val skippedCounts = HashMap<String, Int>()
        val distinctDays = HashSet<Long>()
        val recentArtistOrder = LinkedHashSet<String>()

        var meaningfulCount = 0

        val sorted = events.sortedByDescending { it.timestampMs }
        for (ev in sorted) {
            val ageDays = ((nowMs - ev.timestampMs).coerceAtLeast(0L) / DAY_MS.toDouble())
            // Smooth exponential decay (half-life ~21 days) so evolving tastes stay fresh
            val recencyWeight = exp(-ageDays / 30.0).toFloat().coerceIn(0.15f, 1.0f)

            val delta = when (ev.eventType) {
                ListeningEventType.PLAY_STARTED -> 0.1f
                ListeningEventType.MEANINGFUL_LISTEN -> {
                    meaningfulCount++
                    0.8f + (ev.completionFraction.coerceIn(0f, 1f) * 1.2f)
                }
                ListeningEventType.COMPLETED -> {
                    meaningfulCount++
                    2.5f
                }
                ListeningEventType.REPLAYED -> {
                    meaningfulCount++
                    2.0f
                }
                ListeningEventType.LIKED -> {
                    meaningfulCount++
                    3.0f
                }
                ListeningEventType.ADDED_TO_PLAYLIST -> {
                    meaningfulCount++
                    2.4f
                }
                ListeningEventType.UNLIKED -> -1.5f
                ListeningEventType.SKIPPED -> {
                    skippedCounts[ev.canonicalKey] = (skippedCounts[ev.canonicalKey] ?: 0) + 1
                    -1.4f
                }
            } * recencyWeight

            if (ev.eventType != ListeningEventType.SKIPPED && ev.eventType != ListeningEventType.UNLIKED) {
                distinctDays.add(ev.timestampMs / DAY_MS)
            }

            trackScores[ev.canonicalKey] = (trackScores[ev.canonicalKey] ?: 0f) + delta

            val primaryArtist = SearchNormalizer.extractArtistCandidates(ev.artistName).firstOrNull()
                ?.let { it.trim() }
                ?.takeIf { it.length >= 2 }
            if (primaryArtist != null) {
                val key = primaryArtist.lowercase()
                artistScores[key] = (artistScores[key] ?: 0f) + delta
                if (delta > 0.4f && recentArtistOrder.size < 8) {
                    recentArtistOrder.add(primaryArtist)
                }
            }

            val resolvedLang = ev.language ?: LanguageClassifier.classify(
                title = ev.title,
                artistName = ev.artistName,
                albumName = ev.albumName,
                genre = ev.genre
            )
            if (!resolvedLang.isNullOrBlank()) {
                val lKey = resolvedLang.lowercase()
                languageScores[lKey] = (languageScores[lKey] ?: 0f) + delta
            }

            ev.genre?.trim()?.lowercase()?.takeIf { it.isNotBlank() }?.let { gKey ->
                genreScores[gKey] = (genreScores[gKey] ?: 0f) + delta
            }

            ev.albumName?.trim()?.lowercase()?.takeIf { it.isNotBlank() }?.let { aKey ->
                albumScores[aKey] = (albumScores[aKey] ?: 0f) + (delta * 0.6f)
            }
        }

        // Normalize positive signals into clean 0..1 affinity weights
        return UserTasteProfile(
            topArtists = normalizeWeights(artistScores),
            topLanguages = normalizeWeights(languageScores),
            topGenres = normalizeWeights(genreScores),
            topAlbums = normalizeWeights(albumScores),
            preferredTrackKeys = normalizeWeights(trackScores),
            skippedTrackKeys = skippedCounts,
            recentArtists = recentArtistOrder.toList(),
            meaningfulEventCount = meaningfulCount,
            distinctDaysCount = distinctDays.size,
            updatedAtMs = nowMs
        )
    }

    fun rankPersonalizedRecommendations(
        profile: UserTasteProfile,
        candidates: List<Track>,
        events: List<ListeningEvent>,
        likedKeys: Set<String> = emptySet(),
        recentlyRecommendedKeys: Set<String> = emptySet(),
        excludedKeys: Set<String> = emptySet(),
        maxItems: Int = 12,
        maxPerArtist: Int = 2
    ): List<Track> {
        val deduped = deduplicator.deduplicate(candidates)
            .filter { track ->
                val key = deduplicator.canonicalKey(track)
                key !in excludedKeys
            }
            .distinctBy { deduplicator.canonicalKey(it) }
        if (deduped.isEmpty()) return emptyList()

        // Cold-start fallback: preserve chart/popularity order without pretending personalization
        if (!profile.isPersonalizedReady) {
            return applyDiversityCap(
                sorted = deduped.sortedByDescending { coldStartScore(it) },
                maxItems = maxItems,
                maxPerArtist = maxPerArtist
            )
        }

        val eventByKey = events.groupBy { it.canonicalKey }
        val recentArtistsLower = profile.recentArtists.map { it.lowercase() }.toSet()

        val scored = deduped.map { track ->
            val key = deduplicator.canonicalKey(track)
            val trackEvents = eventByKey[key].orEmpty()

            // 25% — completion & meaningful listen duration
            val maxCompletion = trackEvents
                .filter { it.eventType == ListeningEventType.MEANINGFUL_LISTEN || it.eventType == ListeningEventType.COMPLETED }
                .maxOfOrNull { it.completionFraction.coerceIn(0f, 1f) } ?: 0f
            val replayBonus = if (trackEvents.any { it.eventType == ListeningEventType.REPLAYED }) 0.2f else 0f
            val completionScore = (maxCompletion * 0.8f + replayBonus).coerceIn(0f, 1f)

            // 20% — artist affinity
            val artistCandidates = SearchNormalizer.extractArtistCandidates(track.artistName)
                .map { it.lowercase() }
            val artistAffinity = artistCandidates.maxOfOrNull { profile.topArtists[it] ?: 0f } ?: 0f

            // 15% — language affinity
            val lang = (track.language ?: LanguageClassifier.classify(
                track.title, track.artistName, track.albumName, track.genre, tags = track.tags
            ))?.lowercase()
            val languageAffinity = if (lang != null) profile.topLanguages[lang] ?: 0f else 0f

            // 15% — genre / style affinity
            val genreAffinity = track.genre?.lowercase()?.let { g ->
                profile.topGenres[g] ?: profile.topGenres.entries.firstOrNull { g.contains(it.key) || it.key.contains(g) }?.value
            } ?: 0f

            // 10% — likes & playlist additions
            val isLikedOrSaved = key in likedKeys ||
                trackEvents.any { it.eventType == ListeningEventType.LIKED || it.eventType == ListeningEventType.ADDED_TO_PLAYLIST }
            val explicitScore = if (isLikedOrSaved) 1f else 0f

            // 10% — recent listening interest
            val recentScore = if (artistCandidates.any { it in recentArtistsLower }) 1f else 0f

            // 5% — discovery & freshness (slightly boost unheard tracks and chart hits)
            val isUnheard = trackEvents.isEmpty()
            val discoveryScore = when {
                isUnheard && track.chartRank != null -> 1f
                isUnheard -> 0.8f
                else -> 0.25f
            }

            var total = (completionScore * 0.25f) +
                (artistAffinity * 0.20f) +
                (languageAffinity * 0.15f) +
                (genreAffinity * 0.15f) +
                (explicitScore * 0.10f) +
                (recentScore * 0.10f) +
                (discoveryScore * 0.05f)

            // Penalize repeated skips
            val skipCount = profile.skippedTrackKeys[key] ?: 0
            if (skipCount > 0) {
                total -= (0.28f * skipCount).coerceAtMost(0.75f)
            }

            // Cooldown for recently recommended tracks to keep Home fresh
            if (key in recentlyRecommendedKeys) {
                total -= 0.18f
            }

            // Prefer full playable streams gently on close ties
            if (!track.isPreviewOnly && track.provider.supportsFullStream) {
                total += 0.04f
            }

            track to total
        }.sortedByDescending { it.second }.map { it.first }

        return applyDiversityCap(scored, maxItems = maxItems, maxPerArtist = maxPerArtist)
    }

    /**
     * Ranks continuous autoplay radio candidates relative to [seedTrack] and user taste:
     * - 25% similarity to current track (provider-related signal, album/movie, mood/tags)
     * - 20% artist & related-artist similarity
     * - 15% language compatibility (strongly discourages jarring language jumps)
     * - 15% genre & musical-style similarity
     * - 10% established user taste profile
     * - 10% recent listening behaviour
     * -  5% freshness & discovery
     */
    fun rankAutoplayRadioCandidates(
        seedTrack: Track,
        candidates: List<Track>,
        providerRelatedIds: Set<String> = emptySet(),
        profile: UserTasteProfile = UserTasteProfile(),
        sessionPlayedKeys: Set<String> = emptySet(),
        recentlyRecommendedKeys: Set<String> = emptySet(),
        queuedKeys: Set<String> = emptySet(),
        maxItems: Int = 6,
        maxPerArtist: Int = 1
    ): List<Track> {
        val seedKey = deduplicator.canonicalKey(seedTrack)
        val seedArtists = SearchNormalizer.extractArtistCandidates(seedTrack.artistName)
            .map { it.lowercase() }
            .toSet()
        val seedLang = (seedTrack.language ?: LanguageClassifier.classify(
            seedTrack.title, seedTrack.artistName, seedTrack.albumName, seedTrack.genre, tags = seedTrack.tags
        ))?.lowercase()
        val seedGenre = seedTrack.genre?.trim()?.lowercase()
        val seedMood = seedTrack.mood?.trim()?.lowercase()
        val seedAlbum = seedTrack.albumName?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
        val seedTags = seedTrack.tags.map { it.lowercase() }.toSet()
        val recentArtistsLower = profile.recentArtists.map { it.lowercase() }.toSet()

        val filtered = deduplicator.deduplicate(candidates)
            .distinctBy { deduplicator.canonicalKey(it) }
            .filter { cand ->
                val key = deduplicator.canonicalKey(cand)
                cand.isStreamable &&
                    key != seedKey &&
                    key !in sessionPlayedKeys &&
                    key !in queuedKeys
            }
        if (filtered.isEmpty()) return emptyList()

        val scored = filtered.map { cand ->
            val key = deduplicator.canonicalKey(cand)
            val candArtists = SearchNormalizer.extractArtistCandidates(cand.artistName)
                .map { it.lowercase() }
            val candLang = (cand.language ?: LanguageClassifier.classify(
                cand.title, cand.artistName, cand.albumName, cand.genre, tags = cand.tags
            ))?.lowercase()
            val candGenre = cand.genre?.trim()?.lowercase()
            val candMood = cand.mood?.trim()?.lowercase()
            val candAlbum = cand.albumName?.trim()?.lowercase()
            val candTags = cand.tags.map { it.lowercase() }.toSet()

            // 25% — similarity to current track
            var trackSim = 0f
            if (cand.id in providerRelatedIds) trackSim += 0.65f
            if (seedAlbum != null && candAlbum == seedAlbum) trackSim += 0.25f
            if (seedMood != null && candMood != null && seedMood == candMood) trackSim += 0.25f
            if (seedTags.isNotEmpty() && candTags.isNotEmpty()) {
                val overlap = seedTags.intersect(candTags).size.toFloat() / seedTags.size.coerceAtLeast(1)
                trackSim += (overlap * 0.25f)
            }
            trackSim = trackSim.coerceIn(0f, 1f)

            // 20% — artist & related-artist similarity
            val artistSim = when {
                candArtists.any { it in seedArtists } -> 0.85f
                cand.id in providerRelatedIds -> 0.65f
                else -> candArtists.maxOfOrNull { profile.topArtists[it] ?: 0f } ?: 0f
            }

            // 15% — language compatibility
            val langSim = when {
                seedLang != null && candLang == seedLang -> 1f
                seedLang == null || candLang == null -> 0.4f
                else -> 0f
            }

            // 15% — genre & style similarity
            val genreSim = when {
                seedGenre != null && candGenre == seedGenre -> 1f
                seedGenre != null && candGenre != null &&
                    (candGenre.contains(seedGenre) || seedGenre.contains(candGenre)) -> 0.7f
                seedMood != null && candMood == seedMood -> 0.6f
                else -> 0.15f
            }

            // 10% — established user taste profile
            val profileSim = (
                (candArtists.maxOfOrNull { profile.topArtists[it] ?: 0f } ?: 0f) * 0.5f +
                    (if (candLang != null) profile.topLanguages[candLang] ?: 0f else 0f) * 0.3f +
                    (if (candGenre != null) profile.topGenres[candGenre] ?: 0f else 0f) * 0.2f
                ).coerceIn(0f, 1f)

            // 10% — recent listening behaviour
            val recentSim = if (candArtists.any { it in recentArtistsLower }) 0.9f else 0.2f

            // 5% — freshness & discovery
            val freshness = if (key in recentlyRecommendedKeys) 0.1f else 0.95f

            var total = (trackSim * 0.25f) +
                (artistSim * 0.20f) +
                (langSim * 0.15f) +
                (genreSim * 0.15f) +
                (profileSim * 0.10f) +
                (recentSim * 0.10f) +
                (freshness * 0.05f)

            // Strongly avoid jarring language mismatch (e.g., Hindi romantic -> English EDM)
            if (seedLang != null && candLang != null && seedLang != candLang && cand.id !in providerRelatedIds) {
                total -= 0.30f
            }

            // Penalize skipped tracks & recently recommended tracks
            val skipCount = profile.skippedTrackKeys[key] ?: 0
            if (skipCount > 0) total -= (0.30f * skipCount).coerceAtMost(0.80f)
            if (key in recentlyRecommendedKeys) total -= 0.20f

            // Slight preference for full-length open streams over previews on close ties
            if (!cand.isPreviewOnly && cand.provider.supportsFullStream) total += 0.05f

            cand to total
        }.sortedByDescending { it.second }.map { it.first }

        return applyDiversityCap(scored, maxItems = maxItems, maxPerArtist = maxPerArtist)
    }

    private fun coldStartScore(track: Track): Float {
        var score = 0f
        track.chartRank?.let { rank -> score += (101 - rank.coerceIn(1, 100)).toFloat() }
        if (!track.isPreviewOnly && track.provider.supportsFullStream) score += 8f
        if (track.artwork.bestForThumbnail() != null) score += 4f
        val lang = track.language ?: LanguageClassifier.classify(track.title, track.artistName, track.albumName, track.genre)
        if (lang == "Hindi") score += 12f
        return score
    }

    private fun applyDiversityCap(
        sorted: List<Track>,
        maxItems: Int,
        maxPerArtist: Int
    ): List<Track> {
        val selected = mutableListOf<Track>()
        val artistCount = HashMap<String, Int>()
        val deferred = mutableListOf<Track>()

        for (track in sorted) {
            if (selected.size >= maxItems) break
            val primary = SearchNormalizer.extractArtistCandidates(track.artistName)
                .firstOrNull()?.lowercase() ?: track.artistName.lowercase()
            val count = artistCount[primary] ?: 0
            if (count < maxPerArtist) {
                selected.add(track)
                artistCount[primary] = count + 1
            } else {
                deferred.add(track)
            }
        }
        // Only backfill from deferred if catalog truly lacks enough distinct artists
        if (selected.size < maxItems) {
            for (t in deferred) {
                if (selected.size >= maxItems) break
                selected.add(t)
            }
        }
        return selected
    }

    private fun normalizeWeights(raw: Map<String, Float>): Map<String, Float> {
        val positives = raw.filterValues { it > 0f }
        if (positives.isEmpty()) return emptyMap()
        val maxVal = positives.values.maxOrNull()?.takeIf { it > 0f } ?: return emptyMap()
        return positives.entries
            .sortedByDescending { it.value }
            .take(20)
            .associate { it.key to (it.value / maxVal).coerceIn(0f, 1f) }
    }

    private companion object {
        const val DAY_MS = 86_400_000L
    }
}
