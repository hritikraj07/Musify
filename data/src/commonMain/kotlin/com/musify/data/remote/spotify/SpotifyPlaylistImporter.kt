package com.musify.data.remote.spotify

import com.musify.core.result.AppResult
import com.musify.core.text.SearchNormalizer
import com.musify.domain.model.SearchCategory
import com.musify.domain.model.SpotifyImportProgress
import com.musify.domain.model.SpotifyImportSummary
import com.musify.domain.model.SpotifyMatchConfidence
import com.musify.domain.model.SpotifyPlaylistSummary
import com.musify.domain.model.SpotifyTrackItem
import com.musify.domain.model.SpotifyTrackMatch
import com.musify.domain.model.Track
import com.musify.domain.provider.SearchProvider
import com.musify.domain.repository.LibraryRepository
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.math.abs

/**
 * Matches imported Spotify playlist metadata strictly against Musify's authorized playable
 * providers (never title-only) and creates an ordered local Musify playlist while transparently
 * reporting matched, uncertain, unmatched, duplicate, and failed items.
 */
class SpotifyPlaylistImporter(
    private val searchProviders: List<SearchProvider>,
    private val libraryRepository: LibraryRepository
) {
    suspend fun matchPlaylistTracks(
        playlistName: String,
        sourceTracks: List<SpotifyTrackItem>,
        onProgress: (SpotifyImportProgress) -> Unit = {}
    ): List<SpotifyTrackMatch> {
        val seenKeys = mutableSetOf<String>()
        val results = mutableListOf<SpotifyTrackMatch>()
        var matchedCount = 0
        var uncertainCount = 0
        var unmatchedCount = 0
        var duplicateCount = 0

        sourceTracks.forEachIndexed { idx, source ->
            currentCoroutineContext().ensureActive()
            val dedupeKey = "${SearchNormalizer.normalizeForSearch(source.title)}|${SearchNormalizer.normalizeForSearch(source.artists.firstOrNull().orEmpty())}"
            val match = if (!seenKeys.add(dedupeKey)) {
                duplicateCount++
                SpotifyTrackMatch(
                    sourceTrack = source,
                    confidence = SpotifyMatchConfidence.DUPLICATE,
                    errorMessage = "Duplicate entry in playlist"
                )
            } else {
                val evaluated = matchSingleTrack(source)
                when (evaluated.confidence) {
                    SpotifyMatchConfidence.HIGH -> matchedCount++
                    SpotifyMatchConfidence.UNCERTAIN -> uncertainCount++
                    SpotifyMatchConfidence.UNMATCHED -> unmatchedCount++
                    SpotifyMatchConfidence.DUPLICATE -> duplicateCount++
                }
                evaluated
            }
            results += match
            onProgress(
                SpotifyImportProgress(
                    playlistName = playlistName,
                    processed = idx + 1,
                    total = sourceTracks.size,
                    matchedCount = matchedCount,
                    uncertainCount = uncertainCount,
                    unmatchedCount = unmatchedCount,
                    duplicateCount = duplicateCount,
                    isRunning = idx + 1 < sourceTracks.size
                )
            )
        }
        return results
    }

    suspend fun matchSingleTrack(source: SpotifyTrackItem): SpotifyTrackMatch = coroutineScope {
        val query = buildString {
            append(source.title)
            source.artists.firstOrNull()?.takeIf { it.isNotBlank() }?.let { append(" ").append(it) }
        }.trim()
        val configured = searchProviders.filter { it.capabilities().isConfigured && it.capabilities().supportsTrackSearch }
        if (configured.isEmpty()) {
            return@coroutineScope SpotifyTrackMatch(
                sourceTrack = source,
                confidence = SpotifyMatchConfidence.UNMATCHED,
                errorMessage = "No playable providers configured."
            )
        }

        val candidates = try {
            configured.map { provider ->
                async {
                    val res = provider.searchTracks(query, SearchCategory.ALL, 0, 8)
                    (res as? AppResult.Success)?.data.orEmpty()
                }
            }.awaitAll().flatten().distinctBy { it.id }
        } catch (e: Throwable) {
            return@coroutineScope SpotifyTrackMatch(
                sourceTrack = source,
                confidence = SpotifyMatchConfidence.UNMATCHED,
                errorMessage = "Search failed: ${e.message ?: "network error"}"
            )
        }

        val scored = candidates
            .map { cand -> cand to scoreCandidate(source, cand) }
            .filter { it.second > 0.0 }
            .sortedByDescending { it.second }

        val best = scored.firstOrNull()
        val topCandidates = scored.take(4).map { it.first }
        when {
            best != null && best.second >= HIGH_CONFIDENCE_THRESHOLD -> SpotifyTrackMatch(
                sourceTrack = source,
                confidence = SpotifyMatchConfidence.HIGH,
                selectedTrack = best.first,
                candidates = topCandidates,
                score = best.second
            )
            best != null && best.second >= UNCERTAIN_THRESHOLD -> SpotifyTrackMatch(
                sourceTrack = source,
                confidence = SpotifyMatchConfidence.UNCERTAIN,
                selectedTrack = null, // Require explicit user confirmation for uncertain matches
                candidates = topCandidates,
                score = best.second,
                errorMessage = "Uncertain match — confirm before importing."
            )
            else -> SpotifyTrackMatch(
                sourceTrack = source,
                confidence = SpotifyMatchConfidence.UNMATCHED,
                selectedTrack = null,
                candidates = topCandidates,
                score = best?.second ?: 0.0,
                errorMessage = "No matching track found on Musify's authorized providers."
            )
        }
    }

    suspend fun commitImportedPlaylist(
        summary: SpotifyPlaylistSummary,
        matches: List<SpotifyTrackMatch>
    ): SpotifyImportSummary {
        val toAdd = matches
            .sortedBy { it.sourceTrack.orderIndex }
            .mapNotNull { it.selectedTrack }
            .distinctBy { it.id }

        val desc = buildString {
            summary.description?.takeIf { it.isNotBlank() }?.let { append(it).append("\n\n") }
            append("Imported from Spotify (${toAdd.size}/${matches.size} matched)")
        }
        val created = libraryRepository.createPlaylist(name = summary.name, description = desc)
        val playlistId = (created as? AppResult.Success)?.data?.id
        var failedCount = 0
        if (playlistId != null) {
            for (track in toAdd) {
                if (libraryRepository.addTrackToPlaylist(playlistId, track) is AppResult.Error) {
                    failedCount++
                }
            }
        } else {
            failedCount = toAdd.size
        }

        return SpotifyImportSummary(
            createdPlaylistId = playlistId,
            playlistName = summary.name,
            totalSourceTracks = matches.size,
            importedCount = (toAdd.size - failedCount).coerceAtLeast(0),
            uncertainCount = matches.count { it.confidence == SpotifyMatchConfidence.UNCERTAIN && it.selectedTrack == null },
            unmatchedCount = matches.count { it.confidence == SpotifyMatchConfidence.UNMATCHED && it.selectedTrack == null },
            duplicateCount = matches.count { it.confidence == SpotifyMatchConfidence.DUPLICATE },
            failedCount = failedCount,
            matches = matches
        )
    }

    internal fun scoreCandidate(source: SpotifyTrackItem, candidate: Track): Double {
        // 1. Exact ISRC match is authoritative
        val srcIsrc = source.isrc?.trim()?.uppercase()?.replace("-", "")?.takeIf { it.length >= 10 }
        val candIsrc = candidate.isrc?.trim()?.uppercase()?.replace("-", "")?.takeIf { it.length >= 10 }
        if (srcIsrc != null && candIsrc != null && srcIsrc == candIsrc) {
            return if (!candidate.isPreviewOnly) 1.0 else 0.90
        }

        val srcTitle = SearchNormalizer.normalizeForSearch(SearchNormalizer.stripSoundtrackSuffixes(source.title))
        val candTitle = SearchNormalizer.normalizeForSearch(SearchNormalizer.stripSoundtrackSuffixes(candidate.displayTitle))
        if (srcTitle.isBlank() || candTitle.isBlank()) return 0.0

        val titleScore = tokenSimilarity(srcTitle, candTitle)
        // Strict rule: never match solely by title when artist disagrees!
        val srcArtists = source.artists.map { SearchNormalizer.normalizeForSearch(it) }.filter { it.isNotBlank() }
        val candArtist = SearchNormalizer.normalizeForSearch(candidate.artistName)
        val artistScore = if (srcArtists.isEmpty()) {
            0.0
        } else {
            srcArtists.maxOf { sa ->
                when {
                    candArtist == sa -> 1.0
                    candArtist.contains(sa) || sa.contains(candArtist) -> 0.85
                    else -> tokenSimilarity(sa, candArtist)
                }
            }
        }
        if (artistScore < 0.25) return 0.0

        val srcAlbum = source.albumName
        val candAlbum = candidate.albumName
        val albumScore = if (!srcAlbum.isNullOrBlank() && !candAlbum.isNullOrBlank()) {
            tokenSimilarity(
                SearchNormalizer.normalizeForSearch(srcAlbum),
                SearchNormalizer.normalizeForSearch(candAlbum)
            )
        } else 0.5

        val candDur = candidate.fullDurationMs ?: candidate.durationMs
        val durationScore = if (source.durationMs > 0L && candDur > 0L && !candidate.isPreviewOnly) {
            val diffSec = abs(source.durationMs - candDur) / 1000L
            when {
                diffSec <= 3 -> 1.0
                diffSec <= 8 -> 0.8
                diffSec <= 20 -> 0.45
                diffSec > 45 -> 0.0
                else -> 0.2
            }
        } else if (candidate.isPreviewOnly) {
            0.35
        } else {
            0.5
        }

        // Penalize unintended karaoke/cover/instrumental substitutes
        val lowerSrc = source.title.lowercase()
        val lowerCand = candidate.title.lowercase()
        var penalty = 0.0
        for (kw in listOf("karaoke", "cover", "tribute", "instrumental", "parody")) {
            if (!lowerSrc.contains(kw) && lowerCand.contains(kw)) penalty += 0.35
        }

        val fullBonus = if (!candidate.isPreviewOnly && candidate.provider.supportsFullStream) 0.06 else 0.0
        val total = (titleScore * 0.42) + (artistScore * 0.33) + (albumScore * 0.10) + (durationScore * 0.15) + fullBonus - penalty
        return total.coerceIn(0.0, 1.0)
    }

    private fun tokenSimilarity(a: String, b: String): Double {
        if (a == b) return 1.0
        val ta = a.split(' ').filter { it.isNotBlank() }.toSet()
        val tb = b.split(' ').filter { it.isNotBlank() }.toSet()
        if (ta.isEmpty() || tb.isEmpty()) return 0.0
        val intersection = ta.intersect(tb).size.toDouble()
        return (2.0 * intersection) / (ta.size + tb.size).toDouble()
    }

    companion object {
        const val HIGH_CONFIDENCE_THRESHOLD = 0.72
        const val UNCERTAIN_THRESHOLD = 0.48
    }
}
