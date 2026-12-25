package com.musify.domain.dedup

import com.musify.core.text.TrackVersionTag
import com.musify.core.text.normalizeAlbumName
import com.musify.core.text.normalizeArtistName
import com.musify.core.text.parseTrackTitle
import com.musify.domain.model.Track
import kotlin.math.abs

/**
 * Deduplicates tracks across multiple music providers without collapsing distinct songs
 * or legitimate alternate versions (acoustic, live, remix, instrumental, remastered).
 */
class TrackDeduplicator {

    data class IdentityKey(
        val normalizedBaseTitle: String,
        val normalizedArtist: String,
        val versionTags: Set<TrackVersionTag>
    )

    /**
     * Computes a stable cross-provider recording identity key suitable for
     * search pagination deduplication, cross-section Home exclusion, and listening telemetry.
     */
    fun canonicalKey(track: Track): String {
        val cleanIsrc = track.isrc?.trim()?.uppercase()?.takeIf { it.length >= 10 }
        if (cleanIsrc != null) return "isrc:$cleanIsrc"

        val parsed = parseTrackTitle(
            com.musify.core.text.SearchNormalizer.stripSoundtrackSuffixes(track.title),
            explicitRemixFlag = track.versionTag == TrackVersionTag.REMIX
        )
        val normTitle = com.musify.core.text.SearchNormalizer.normalizeForSearch(parsed.normalizedBaseTitle)
        val primaryArtist = com.musify.core.text.SearchNormalizer.extractArtistCandidates(track.artistName)
            .firstOrNull()
            ?: track.artistName
        val normArtist = normalizeArtistName(primaryArtist)
        val tags = parsed.allVersionTags.ifEmpty {
            track.versionTag?.let { setOf(it) } ?: emptySet()
        }.map { it.name }.sorted().joinToString(",")
        val versionPart = tags.ifEmpty { "STD" }
        return "$normTitle|$normArtist|$versionPart"
    }

    fun deduplicate(tracks: List<Track>): List<Track> {
        if (tracks.size <= 1) return tracks

        val result = mutableListOf<Track>()
        val seenProviderIds = HashSet<String>(tracks.size)
        val seenIsrcs = HashMap<String, Int>()
        val buckets = HashMap<IdentityKey, MutableList<Int>>()

        for (track in tracks) {
            val compositeProviderKey = "${track.provider.name}:${track.providerId}"
            if (!seenProviderIds.add(compositeProviderKey)) {
                continue
            }

            val cleanIsrc = track.isrc?.trim()?.uppercase()?.takeIf { it.length >= 10 }
            if (cleanIsrc != null && cleanIsrc in seenIsrcs) {
                val idx = seenIsrcs[cleanIsrc]!!
                val existing = result[idx]
                result[idx] = if (scoreTrackQuality(track) > scoreTrackQuality(existing)) {
                    mergeComplementaryMetadata(preferred = track, fallback = existing)
                } else {
                    mergeComplementaryMetadata(preferred = existing, fallback = track)
                }
                continue
            }

            val parsed = parseTrackTitle(
                com.musify.core.text.SearchNormalizer.stripSoundtrackSuffixes(track.title),
                explicitRemixFlag = track.versionTag == TrackVersionTag.REMIX
            )
            val normArtist = normalizeArtistName(track.artistName)
            val normAlbum = normalizeAlbumName(track.albumName)
            val tags = parsed.allVersionTags.ifEmpty {
                track.versionTag?.let { setOf(it) } ?: emptySet()
            }

            val key = IdentityKey(
                normalizedBaseTitle = com.musify.core.text.SearchNormalizer.normalizeForSearch(parsed.normalizedBaseTitle),
                normalizedArtist = normArtist,
                versionTags = tags
            )

            val candidateIndices = buckets[key]
            if (candidateIndices == null) {
                val idx = result.size
                result.add(track)
                buckets[key] = mutableListOf(idx)
                if (cleanIsrc != null) seenIsrcs[cleanIsrc] = idx
                continue
            }

            var matchedIndex: Int? = null
            for (idx in candidateIndices) {
                val existing = result[idx]
                if (isSameTrack(existing, track, normAlbum)) {
                    matchedIndex = idx
                    break
                }
            }

            if (matchedIndex == null) {
                val idx = result.size
                result.add(track)
                candidateIndices.add(idx)
            } else {
                val existing = result[matchedIndex]
                if (scoreTrackQuality(track) > scoreTrackQuality(existing)) {
                    result[matchedIndex] = mergeComplementaryMetadata(preferred = track, fallback = existing)
                } else {
                    result[matchedIndex] = mergeComplementaryMetadata(preferred = existing, fallback = track)
                }
            }
        }
        return result
    }

    private fun isSameTrack(existing: Track, candidate: Track, candidateNormAlbum: String): Boolean {
        // Never collapse songs with conflicting explicit languages (e.g. Hindi vs Punjabi / Tamil vs Hindi)
        val langA = existing.language?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val langB = candidate.language?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        if (langA != null && langB != null && langA != langB) {
            return false
        }

        // Use canonical full track durations so a 30s preview cleanly deduplicates against
        // a matching full-length recording and lets the full-length stream win.
        val durA = existing.fullDurationMs ?: existing.durationMs
        val durB = candidate.fullDurationMs ?: candidate.durationMs
        if (durA > 0L && durB > 0L && abs(durA - durB) > 4_500L) {
            return false
        }

        // Album check: if both have distinct non-empty album names, don't merge separate releases
        // unless duration matches tightly (<= 2s) and title/artist/version already matched.
        val existingAlbum = normalizeAlbumName(existing.albumName)
        if (existingAlbum.isNotBlank() && candidateNormAlbum.isNotBlank() && existingAlbum != candidateNormAlbum) {
            if (durA <= 0L || durB <= 0L || abs(durA - durB) > 2_000L) {
                return false
            }
        }
        return true
    }

    private fun scoreTrackQuality(track: Track): Int {
        var score = 0
        if (track.isStreamable && !track.streamUrl.isNullOrBlank()) score += 50
        if (!track.isPreviewOnly) score += 200
        if (track.provider.supportsFullStream) score += 40
        if (track.artwork.large != null) score += 10
        if (track.artwork.medium != null) score += 5
        if (!track.albumName.isNullOrBlank()) score += 4
        if (!track.genre.isNullOrBlank()) score += 3
        if (track.quality?.isVerified == true) score += 8
        score += (track.quality?.bitrateKbps ?: 0) / 64
        return score
    }

    private fun mergeComplementaryMetadata(preferred: Track, fallback: Track): Track {
        val mergedFullDuration = preferred.fullDurationMs ?: fallback.fullDurationMs
        val mergedDuration = if (!preferred.isPreviewOnly) {
            preferred.durationMs.takeIf { it > 0L } ?: mergedFullDuration ?: 0L
        } else {
            preferred.durationMs
        }
        return preferred.copy(
            albumName = preferred.albumName ?: fallback.albumName,
            genre = preferred.genre ?: fallback.genre,
            mood = preferred.mood ?: fallback.mood,
            releaseDate = preferred.releaseDate ?: fallback.releaseDate,
            isrc = preferred.isrc ?: fallback.isrc,
            language = preferred.language ?: fallback.language,
            fullDurationMs = mergedFullDuration,
            durationMs = mergedDuration,
            externalStoreUrl = preferred.externalStoreUrl ?: fallback.externalStoreUrl,
            chartRank = preferred.chartRank ?: fallback.chartRank,
            playCount = preferred.playCount ?: fallback.playCount,
            favoriteCount = preferred.favoriteCount ?: fallback.favoriteCount,
            // Never leak a preview attribution note onto a full-track winner
            attributionNote = if (preferred.isPreviewOnly) preferred.attributionNote ?: fallback.attributionNote else null,
            artwork = preferred.artwork.copy(
                small = preferred.artwork.small ?: fallback.artwork.small,
                medium = preferred.artwork.medium ?: fallback.artwork.medium,
                large = preferred.artwork.large ?: fallback.artwork.large,
                localUri = preferred.artwork.localUri ?: fallback.artwork.localUri
            ),
            tags = (preferred.tags + fallback.tags).distinct()
        )
    }
}
