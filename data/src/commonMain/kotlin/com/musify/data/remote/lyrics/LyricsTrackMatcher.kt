package com.musify.data.remote.lyrics

import com.musify.core.text.SearchNormalizer
import com.musify.core.text.TrackVersionTag
import com.musify.core.text.parseTrackTitle
import com.musify.domain.model.Track
import kotlin.math.abs

/**
 * Shared recording-verification matcher for lyrics providers (YouLyPlus, Musixmatch, LRCLIB).
 * Prevents matching wrong-language tracks, cover/remix collisions, or unrelated songs
 * that merely share common English or Romanized words.
 */
object LyricsTrackMatcher {

    data class VerificationOutcome(
        val accepted: Boolean,
        val confidenceScore: Int,
        val reason: String
    )

    fun evaluateCandidateMatch(
        targetTrack: Track,
        candidateTitle: String?,
        candidateArtist: String?,
        candidateDurationSec: Double? = null,
        candidateInstrumental: Boolean = false,
        hasWordSync: Boolean = false,
        hasLineSync: Boolean = false,
        hasPlainLyrics: Boolean = false
    ): VerificationOutcome {
        val rawTitle = candidateTitle?.trim().orEmpty()
        val rawArtist = candidateArtist?.trim().orEmpty()
        if (rawTitle.isBlank()) {
            return VerificationOutcome(false, 0, "Missing candidate title")
        }

        val targetStripped = SearchNormalizer.stripSoundtrackSuffixes(targetTrack.title)
        val targetParsed = parseTrackTitle(targetStripped, explicitRemixFlag = targetTrack.versionTag == TrackVersionTag.REMIX)
        val normTargetTitle = SearchNormalizer.normalizeForSearch(targetParsed.normalizedBaseTitle)
        val phoneticTargetTitle = SearchNormalizer.phoneticSkeleton(targetParsed.normalizedBaseTitle)
        val targetTokens = normTargetTitle.split(" ").filter { it.length >= 2 }.toSet()

        val candStripped = SearchNormalizer.stripSoundtrackSuffixes(rawTitle)
        val candParsed = parseTrackTitle(candStripped)
        val normCandTitle = SearchNormalizer.normalizeForSearch(candParsed.normalizedBaseTitle)
        val phoneticCandTitle = SearchNormalizer.phoneticSkeleton(candParsed.normalizedBaseTitle)

        // Reject instrumental / remix substitutions when target is an original vocal track
        val targetIsRemixOrInst = targetTrack.versionTag in setOf(
            TrackVersionTag.REMIX,
            TrackVersionTag.INSTRUMENTAL,
            TrackVersionTag.SLOWED,
            TrackVersionTag.SPED_UP
        )
        val candIsRemixOrInst = candParsed.versionTag in setOf(
            TrackVersionTag.REMIX,
            TrackVersionTag.INSTRUMENTAL,
            TrackVersionTag.SLOWED,
            TrackVersionTag.SPED_UP
        )
        if (!targetIsRemixOrInst && candIsRemixOrInst) {
            return VerificationOutcome(false, 0, "Rejected alternate remix/instrumental edition")
        }

        val exactOrPhoneticTitle = normCandTitle == normTargetTitle ||
            (phoneticTargetTitle.length >= 4 && phoneticCandTitle == phoneticTargetTitle)
        val tokenOverlapOk = targetTokens.isNotEmpty() &&
            targetTokens.all { tok -> normCandTitle.contains(tok) } &&
            (normCandTitle.split(" ").filter { it.length >= 2 }.size <= targetTokens.size + 3)

        if (!exactOrPhoneticTitle && !tokenOverlapOk) {
            return VerificationOutcome(false, 0, "Title mismatch ($normCandTitle != $normTargetTitle)")
        }

        val targetArtists = SearchNormalizer.extractArtistCandidates(targetTrack.artistName)
            .map { SearchNormalizer.normalizeForSearch(it) }
            .filter { it.length >= 2 }
        val normCandArtist = SearchNormalizer.normalizeForSearch(rawArtist)
        val artistMatches = targetArtists.isEmpty() || targetArtists.any { a ->
            normCandArtist == a ||
                normCandArtist.contains(a) ||
                a.contains(normCandArtist) ||
                artistWordOverlap(a, normCandArtist)
        }
        if (!artistMatches) {
            return VerificationOutcome(false, 0, "Artist mismatch ($normCandArtist !~ ${targetArtists.joinToString()})")
        }

        val fullDurMs = (targetTrack.fullDurationMs ?: targetTrack.durationMs).coerceAtLeast(targetTrack.durationMs)
        val targetDurSec = if (fullDurMs >= 40_000L) fullDurMs / 1000.0 else null
        var durationScore = 0
        if (targetDurSec != null && candidateDurationSec != null && candidateDurationSec > 10.0) {
            val diff = abs(candidateDurationSec - targetDurSec)
            if (diff > 55.0) {
                return VerificationOutcome(false, 0, "Duration mismatch (${candidateDurationSec}s vs ${targetDurSec}s)")
            }
            durationScore = when {
                diff <= 6.0 -> 25
                diff <= 20.0 -> 10
                else -> -15
            }
        }

        if (!candidateInstrumental && !hasWordSync && !hasLineSync && !hasPlainLyrics) {
            return VerificationOutcome(false, 0, "No lyric payload present")
        }

        var score = 0
        if (exactOrPhoneticTitle) score += 55 else score += 35
        if (normCandArtist.isNotBlank()) score += 30
        score += durationScore
        if (hasWordSync) score += 45
        else if (hasLineSync) score += 30
        else if (hasPlainLyrics) score += 15
        if (candidateInstrumental) score -= 20

        return VerificationOutcome(accepted = score >= 70, confidenceScore = score, reason = "Verified match")
    }

    private fun artistWordOverlap(a: String, b: String): Boolean {
        val tokensA = a.split(" ").filter { it.length >= 3 }.toSet()
        val tokensB = b.split(" ").filter { it.length >= 3 }.toSet()
        if (tokensA.isEmpty() || tokensB.isEmpty()) return false
        return tokensA.intersect(tokensB).isNotEmpty()
    }
}
