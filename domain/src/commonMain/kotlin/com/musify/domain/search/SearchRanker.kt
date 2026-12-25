package com.musify.domain.search

import com.musify.core.text.SearchNormalizer
import com.musify.core.text.TrackVersionTag
import com.musify.core.text.parseTrackTitle
import com.musify.domain.model.ProviderSource
import com.musify.domain.model.Track
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.min

/**
 * Ranks deduplicated search results using explicit weighted relevance:
 * - 40% Title similarity (exact, phonetic Hindi/transliterated, prefix, bounded Levenshtein typo tolerance)
 * - 25% Artist similarity
 * - 15% Album / movie / OST similarity
 * - 10% Recording / version accuracy
 * - 10% Provider relevance signals (full-track availability, chart rank, popularity)
 *
 * Also partitions results cleanly into `Top Matches` (up to 5 strongest exact/relevant matches)
 * and `Related Songs` (genuinely related non-duplicate discoveries).
 */
class SearchRanker {

    data class PartitionedSearchResults(
        val topMatches: List<Track>,
        val relatedSongs: List<Track>
    )

    fun rankTracks(query: String, tracks: List<Track>): List<Track> {
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty() || tracks.size <= 1) return tracks
        return scoreAndSort(cleanQuery, tracks).map { it.first }
    }

    fun partitionTopMatchesAndRelated(
        query: String,
        tracks: List<Track>,
        providerRelatedCandidates: List<Track> = emptyList(),
        maxTopMatches: Int = 5
    ): PartitionedSearchResults {
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty()) {
            return PartitionedSearchResults(
                topMatches = tracks.take(maxTopMatches),
                relatedSongs = tracks.drop(maxTopMatches)
            )
        }

        val scored = scoreAndSort(cleanQuery, tracks)
        val topThreshold = 0.56
        val topPairs = scored.filter { it.second >= topThreshold }.take(maxTopMatches)
        val finalTop = if (topPairs.isNotEmpty()) {
            topPairs.map { it.first }
        } else {
            // If only weak fuzzy hits exist, show at most 2 closest matches rather than inventing 5
            scored.filter { it.second >= 0.34 }.take(2).map { it.first }
        }

        val topIds = finalTop.map { it.id }.toSet()
        val topCanonical = finalTop.map { canonicalLooseKey(it) }.toSet()

        val remainder = scored
            .map { it.first }
            .filter { it.id !in topIds && canonicalLooseKey(it) !in topCanonical }

        // Prefer genuine provider-supplied related tracks (e.g. YouTube Music RDAMVM radio)
        // followed by remaining distinct ranked candidates matching artist/album/language
        val relatedCombined = (providerRelatedCandidates + remainder)
            .filter { it.id !in topIds && canonicalLooseKey(it) !in topCanonical }
            .distinctBy { canonicalLooseKey(it) }

        return PartitionedSearchResults(
            topMatches = finalTop,
            relatedSongs = relatedCombined
        )
    }

    private fun scoreAndSort(cleanQuery: String, tracks: List<Track>): List<Pair<Track, Double>> {
        val normQuery = SearchNormalizer.normalizeForSearch(cleanQuery)
        val phoneticQuery = SearchNormalizer.phoneticSkeleton(cleanQuery)
        val queryTokens = normQuery.split(" ").filter { it.isNotBlank() }
        val userRequestedVersion = parseTrackTitle(cleanQuery).versionTag
        val userAskedCover = cleanQuery.contains("cover", ignoreCase = true)
        val scriptLanguageHint = SearchNormalizer.detectScriptLanguageHint(cleanQuery)

        return tracks
            .map { track ->
                track to scoreTrackNormalized(
                    track = track,
                    normQuery = normQuery,
                    phoneticQuery = phoneticQuery,
                    queryTokens = queryTokens,
                    userRequestedVersion = userRequestedVersion,
                    userAskedCover = userAskedCover,
                    scriptLanguageHint = scriptLanguageHint
                )
            }
            .sortedByDescending { it.second }
    }

    /**
     * Returns normalized relevance score in `[0.0, 1.0+]`.
     */
    internal fun scoreTrackNormalized(
        track: Track,
        normQuery: String,
        phoneticQuery: String,
        queryTokens: List<String>,
        userRequestedVersion: TrackVersionTag?,
        userAskedCover: Boolean,
        scriptLanguageHint: String? = null
    ): Double {
        val strippedTitle = SearchNormalizer.stripSoundtrackSuffixes(track.displayTitle)
        val parsed = parseTrackTitle(strippedTitle)
        val normTitle = SearchNormalizer.normalizeForSearch(strippedTitle)
        val normBaseTitle = SearchNormalizer.normalizeForSearch(parsed.normalizedBaseTitle)
        val phoneticTitle = SearchNormalizer.phoneticSkeleton(parsed.normalizedBaseTitle)
        val normArtist = SearchNormalizer.normalizeForSearch(track.artistName)
        val normAlbum = SearchNormalizer.normalizeForSearch(track.albumName.orEmpty())
        val combinedMeta = "$normTitle $normArtist $normAlbum"

        // 40% — Title similarity
        val titleSim = when {
            normTitle == normQuery || normBaseTitle == normQuery -> 1.0
            phoneticQuery.length >= 4 && phoneticTitle == phoneticQuery -> 0.90
            normTitle.startsWith(normQuery) || normBaseTitle.startsWith(normQuery) -> 0.78
            queryTokens.size >= 2 && queryTokens.all { tok ->
                if (tok.length <= 4) SearchNormalizer.containsWholeToken(normTitle, tok) else normTitle.contains(tok)
            } -> 0.76
            normQuery.length >= 5 && SearchNormalizer.containsWholeToken(normTitle, normQuery) -> 0.70
            normQuery.length >= 5 && normTitle.contains(normQuery) -> 0.56
            phoneticQuery.length >= 4 && SearchNormalizer.containsWholeToken(phoneticTitle, phoneticQuery) -> 0.56
            isBoundedTypoMatch(normQuery, normBaseTitle) -> 0.72
            queryTokens.isNotEmpty() -> {
                val matched = queryTokens.count { tok ->
                    if (tok.length <= 4) SearchNormalizer.containsWholeToken(normTitle, tok)
                    else normTitle.contains(tok)
                }
                (matched.toDouble() / queryTokens.size.toDouble()) * 0.45
            }
            else -> 0.0
        }

        // 25% — Artist similarity
        val artistSim = when {
            normArtist == normQuery -> 1.0
            normArtist.startsWith(normQuery) && normQuery.length >= 3 -> 0.85
            queryTokens.isNotEmpty() && queryTokens.all { tok ->
                if (tok.length <= 4) SearchNormalizer.containsWholeToken(normArtist, tok) else normArtist.contains(tok)
            } -> 0.90
            queryTokens.any { tok ->
                tok.length >= 3 && (if (tok.length <= 4) SearchNormalizer.containsWholeToken(normArtist, tok) else normArtist.contains(tok))
            } -> {
                val matched = queryTokens.count { tok ->
                    tok.length >= 3 && (if (tok.length <= 4) SearchNormalizer.containsWholeToken(normArtist, tok) else normArtist.contains(tok))
                }
                0.50 + 0.35 * (matched.toDouble() / queryTokens.size.toDouble())
            }
            isBoundedTypoMatch(normQuery, normArtist) -> 0.65
            else -> 0.0
        }

        // 15% — Album / movie / OST similarity
        val isOst = track.albumName.orEmpty().contains("Original Motion Picture", ignoreCase = true) ||
            track.albumName.orEmpty().contains("Soundtrack", ignoreCase = true) ||
            track.title.contains("(From ", ignoreCase = true)
        val userAskedSingle = normQuery.contains("single") || normQuery.contains(" ep")
        val isSelfTitledSingle = !userAskedSingle && (
            normAlbum == "$normTitle single" ||
                normAlbum == "$normBaseTitle single" ||
                normAlbum == "$normTitle ep" ||
                normAlbum == "$normBaseTitle ep" ||
                (normAlbum == normTitle && !isOst)
            )
        val albumSim = when {
            isOst && (normTitle == normQuery || normBaseTitle == normQuery || queryTokens.all { combinedMeta.contains(it) }) -> 0.82
            isSelfTitledSingle -> 0.16
            normAlbum.isNotBlank() && normAlbum == normQuery -> 1.0
            queryTokens.size >= 2 && queryTokens.all { tok -> combinedMeta.contains(tok) } -> 0.88
            normAlbum.isNotBlank() && queryTokens.any { it.length >= 3 && normAlbum.contains(it) } -> 0.58
            isOst -> 0.50
            else -> 0.0
        }

        // 10% — Recording / version accuracy
        val isCover = track.title.contains("cover", ignoreCase = true) ||
            track.artistName.contains("cover", ignoreCase = true)
        val versionSim = when {
            userRequestedVersion != null && track.versionTag == userRequestedVersion -> 1.0
            userRequestedVersion != null && track.versionTag != userRequestedVersion -> 0.15
            isCover && !userAskedCover -> 0.0
            track.versionTag == null -> 0.92 // Original studio recording preferred over unrequested alternate
            track.versionTag == TrackVersionTag.REMASTERED -> 0.82
            else -> 0.45
        }

        // 10% — Provider relevance signals (full-length canonical catalogs beat 30s preview singles)
        var providerSim = 0.0
        val canonicalDuration = track.fullDurationMs ?: track.durationMs
        if (!track.isPreviewOnly && track.provider.supportsFullStream) providerSim += 0.48
        else if (track.provider == ProviderSource.YOUTUBE_MUSIC) providerSim += 0.42
        else if (track.isPreviewOnly) providerSim += 0.12
        else providerSim += 0.22

        if (canonicalDuration >= 90_000L && !isSelfTitledSingle && !track.isPreviewOnly) {
            providerSim += 0.10
        }

        val plays = track.playCount ?: 0L
        if (plays > 0L) {
            providerSim += (ln(plays.toDouble() + 1.0) / 18.0).coerceAtMost(0.35)
        }
        val rank = track.chartRank
        if (rank != null && rank in 1..100) {
            providerSim += (1.0 - (rank - 1) / 100.0) * 0.25
        }
        providerSim = providerSim.coerceIn(0.0, 1.0)

        var total = (titleSim * 0.40) +
            (artistSim * 0.25) +
            (albumSim * 0.15) +
            (versionSim * 0.10) +
            (providerSim * 0.10)

        // Ensure exact title match (e.g. "Soniyo") ranks decisively above weak partial artist/album hits
        if (normTitle == normQuery || normBaseTitle == normQuery) {
            total += 0.30
        } else if (queryTokens.size >= 2 && queryTokens.all { tok -> combinedMeta.contains(tok) }) {
            total += 0.20
        }

        // Prefer matching Indian-language script results over unrelated languages (e.g., Devanagari/Punjabi/Tamil/Telugu/Bengali)
        val rawTrackLang = track.language
        if (scriptLanguageHint != null && !rawTrackLang.isNullOrBlank()) {
            val trackLang = rawTrackLang.lowercase()
            val hintLower = scriptLanguageHint.lowercase()
            val devanagariFamily = hintLower == "hindi" && trackLang in setOf("hindi", "bhojpuri", "haryanvi", "marathi", "urdu")
            if (trackLang == hintLower || devanagariFamily) {
                total += 0.08
            } else if (trackLang == "english" && titleSim < 0.90) {
                total -= 0.12
            }
        }
        if (isCover && !userAskedCover) {
            total -= 0.18
        }
        return total
    }

    private fun isBoundedTypoMatch(query: String, candidate: String): Boolean {
        if (query.length < 5 || candidate.length < 4) return false
        if (abs(query.length - candidate.length) > 2) return false
        val maxDist = if (query.length >= 8) 2 else 1
        return levenshteinDistance(query, candidate, maxDist) <= maxDist
    }

    private fun levenshteinDistance(a: String, b: String, cap: Int): Int {
        if (a == b) return 0
        if (abs(a.length - b.length) > cap) return cap + 1
        val prev = IntArray(b.length + 1) { it }
        val curr = IntArray(b.length + 1)
        for (i in 1..a.length) {
            curr[0] = i
            var rowMin = curr[0]
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = min(min(curr[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost)
                if (curr[j] < rowMin) rowMin = curr[j]
            }
            if (rowMin > cap) return cap + 1
            for (j in 0..b.length) prev[j] = curr[j]
        }
        return prev[b.length]
    }

    private fun canonicalLooseKey(track: Track): String {
        val parsed = parseTrackTitle(SearchNormalizer.stripSoundtrackSuffixes(track.title))
        val t = SearchNormalizer.normalizeForSearch(parsed.normalizedBaseTitle)
        val a = SearchNormalizer.normalizeForSearch(
            SearchNormalizer.extractArtistCandidates(track.artistName).firstOrNull() ?: track.artistName
        )
        val v = parsed.versionTag?.name ?: "STD"
        return "$t|$a|$v"
    }
}
