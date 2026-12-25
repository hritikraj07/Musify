package com.musify.data.remote.lyrics

import com.musify.core.result.AppError
import com.musify.core.text.SearchNormalizer
import com.musify.core.text.parseTrackTitle
import com.musify.data.remote.audius.classifyNetworkError
import com.musify.domain.lyrics.LrcParser
import com.musify.domain.model.LyricsState
import com.musify.domain.model.Track
import com.musify.domain.provider.LyricsProvider
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.Serializable
import kotlin.math.abs

@Serializable
data class LrclibRecordDto(
    val id: Long = 0,
    val trackName: String? = null,
    val artistName: String? = null,
    val albumName: String? = null,
    val duration: Double? = null,
    val instrumental: Boolean = false,
    val hasWordSync: Boolean = false,
    val plainLyrics: String? = null,
    val syncedLyrics: String? = null,
    val lyricsfile: String? = null
)

class LrclibProvider(
    private val httpClient: HttpClient,
    private val fallbackPlainProvider: LyricsProvider? = null,
    private val baseUrl: String = "https://lrclib.net/api"
) : LyricsProvider {

    override suspend fun fetchLyrics(track: Track): LyricsState {
        val stripped = SearchNormalizer.stripSoundtrackSuffixes(track.title)
        val parsed = parseTrackTitle(stripped)
        val titleCandidates = buildTitleCandidates(track.title, stripped, parsed.normalizedBaseTitle)
        val artistCandidates = SearchNormalizer.extractArtistCandidates(track.artistName)
        val fullDurMs = track.fullDurationMs ?: track.durationMs
        val durationSec = if (fullDurMs > 0L) (fullDurMs / 1000L).toInt() else null

        if (titleCandidates.isEmpty() || artistCandidates.isEmpty()) {
            return LyricsState.Unavailable("Insufficient track metadata to match lyrics.")
        }

        var hadNetworkFailure = false

        // 1. Exact /api/get with title + artist (+ album/duration on primary pass)
        for (title in titleCandidates.take(2)) {
            for (artist in artistCandidates.take(3)) {
                when (val outcome = tryExactGet(title, artist, track.albumName, durationSec)) {
                    is GetOutcome.Found -> return outcome.record.toLyricsState()
                    is GetOutcome.NetworkError -> hadNetworkFailure = true
                    is GetOutcome.NotFound -> Unit
                }
                // Retry without album/duration lock if soundtrack naming differed
                if (!track.albumName.isNullOrBlank()) {
                    when (val outcome = tryExactGet(title, artist, null, null)) {
                        is GetOutcome.Found -> return outcome.record.toLyricsState()
                        is GetOutcome.NetworkError -> hadNetworkFailure = true
                        is GetOutcome.NotFound -> Unit
                    }
                }
            }
        }

        // 2. Structured /api/search with cleaned title + primary/secondary artist candidates
        val baseTitle = titleCandidates.lastOrNull() ?: stripped
        for (artist in artistCandidates.take(3)) {
            try {
                val candidates: List<LrclibRecordDto> = httpClient.get("$baseUrl/search") {
                    parameter("track_name", baseTitle)
                    parameter("artist_name", artist)
                }.body()
                val best = selectVerifiedMatch(
                    candidates = candidates,
                    targetTitle = baseTitle,
                    artistCandidates = artistCandidates,
                    targetDurationSec = durationSec
                )
                if (best != null) return best.toLyricsState()
            } catch (e: Throwable) {
                val classified = classifyNetworkError("Lyrics service", e)
                if (classified is AppError.NetworkUnavailable) hadNetworkFailure = true
            }
        }

        // 3. Combined keyword search (?q=title artist) with strict title + artist verification
        val primaryArtist = artistCandidates.firstOrNull().orEmpty()
        try {
            val candidates: List<LrclibRecordDto> = httpClient.get("$baseUrl/search") {
                parameter("q", "$baseTitle $primaryArtist".trim())
            }.body()
            val best = selectVerifiedMatch(
                candidates = candidates,
                targetTitle = baseTitle,
                artistCandidates = artistCandidates,
                targetDurationSec = durationSec
            )
            if (best != null) return best.toLyricsState()
        } catch (e: Throwable) {
            val classified = classifyNetworkError("Lyrics service", e)
            if (classified is AppError.NetworkUnavailable) {
                return LyricsState.Error(classified)
            }
        }

        // 4. Legitimate secondary plain-lyrics fallback (e.g., Lyrics.ovh)
        if (fallbackPlainProvider != null) {
            val secondary = fallbackPlainProvider.fetchLyrics(track)
            if (secondary is LyricsState.Plain || secondary is LyricsState.Synced) {
                return secondary
            }
        }

        return if (hadNetworkFailure) {
            LyricsState.Error(AppError.NetworkUnavailable("Unable to reach lyrics service. Check your connection."))
        } else {
            LyricsState.Unavailable("Lyrics aren't available for this track yet.")
        }
    }

    private fun buildTitleCandidates(rawTitle: String, stripped: String, baseTitle: String): List<String> {
        val list = linkedSetOf<String>()
        val cleanStripped = stripped.replace("?", "").replace(Regex("\\s+"), " ").trim()
        val cleanRaw = rawTitle.trim()
        val cleanBase = parseTrackTitle(stripped).cleanDisplayTitle
        if (cleanStripped.isNotBlank()) list.add(cleanStripped)
        if (cleanBase.isNotBlank()) list.add(cleanBase)
        if (SearchNormalizer.containsDevanagari(cleanStripped)) {
            val transliterated = SearchNormalizer.transliterateDevanagariToLatin(cleanStripped)
            if (transliterated.isNotBlank()) list.add(transliterated)
        }
        if (baseTitle.isNotBlank()) list.add(baseTitle)
        if (cleanRaw.isNotBlank() && cleanRaw != cleanStripped) list.add(cleanRaw)
        return list.toList()
    }

    private sealed interface GetOutcome {
        data class Found(val record: LrclibRecordDto) : GetOutcome
        data object NotFound : GetOutcome
        data object NetworkError : GetOutcome
    }

    private suspend fun tryExactGet(
        title: String,
        artist: String,
        album: String?,
        durationSec: Int?
    ): GetOutcome {
        return try {
            val response = httpClient.get("$baseUrl/get") {
                parameter("track_name", title)
                parameter("artist_name", artist)
                if (!album.isNullOrBlank()) parameter("album_name", album)
                if (durationSec != null && durationSec > 0) parameter("duration", durationSec)
            }
            if (response.status == HttpStatusCode.OK) {
                val dto = response.body<LrclibRecordDto>()
                if (dto.instrumental || !dto.syncedLyrics.isNullOrBlank() || !dto.plainLyrics.isNullOrBlank()) {
                    GetOutcome.Found(dto)
                } else {
                    GetOutcome.NotFound
                }
            } else {
                GetOutcome.NotFound
            }
        } catch (e: Throwable) {
            if (classifyNetworkError("Lyrics service", e) is AppError.NetworkUnavailable) {
                GetOutcome.NetworkError
            } else {
                GetOutcome.NotFound
            }
        }
    }

    internal fun selectVerifiedMatch(
        candidates: List<LrclibRecordDto>,
        targetTitle: String,
        artistCandidates: List<String>,
        targetDurationSec: Int?
    ): LrclibRecordDto? {
        val normTargetTitle = SearchNormalizer.normalizeForSearch(targetTitle)
        val phoneticTargetTitle = SearchNormalizer.phoneticSkeleton(targetTitle)
        val targetTitleTokens = normTargetTitle.split(" ").filter { it.length >= 2 }.toSet()
        val normArtists = artistCandidates.map { SearchNormalizer.normalizeForSearch(it) }.filter { it.isNotBlank() }

        return candidates
            .mapNotNull { cand ->
                val candRawTitle = cand.trackName.orEmpty()
                val candStripped = SearchNormalizer.stripSoundtrackSuffixes(candRawTitle)
                val candParsed = parseTrackTitle(candStripped)
                val normCandTitle = SearchNormalizer.normalizeForSearch(candParsed.normalizedBaseTitle)
                val phoneticCandTitle = SearchNormalizer.phoneticSkeleton(candParsed.normalizedBaseTitle)

                val exactOrPhoneticTitle = normCandTitle == normTargetTitle ||
                    (phoneticTargetTitle.length >= 4 && phoneticCandTitle == phoneticTargetTitle)
                val tokenOverlapOk = targetTitleTokens.isNotEmpty() &&
                    targetTitleTokens.all { tok -> normCandTitle.contains(tok) }

                if (!exactOrPhoneticTitle && !tokenOverlapOk) return@mapNotNull null

                val normCandArtist = SearchNormalizer.normalizeForSearch(cand.artistName.orEmpty())
                val artistOverlap = normArtists.any { a ->
                    normCandArtist == a || normCandArtist.contains(a) || a.contains(normCandArtist)
                }
                if (!artistOverlap) return@mapNotNull null

                val hasLyricsText = !cand.syncedLyrics.isNullOrBlank() ||
                    !cand.lyricsfile.isNullOrBlank() ||
                    !cand.plainLyrics.isNullOrBlank()
                if (!hasLyricsText && !cand.instrumental) return@mapNotNull null

                // Prefer genuine word-synced lyrics, then line-synced, then plain text
                var score = 0
                if (exactOrPhoneticTitle) score += 50
                if (cand.hasWordSync && !cand.lyricsfile.isNullOrBlank()) score += 45
                if (!cand.syncedLyrics.isNullOrBlank()) score += 30
                else if (!cand.lyricsfile.isNullOrBlank()) score += 25
                else if (!cand.plainLyrics.isNullOrBlank()) score += 15
                if (cand.instrumental) score -= 25

                if (targetDurationSec != null && cand.duration != null) {
                    val diff = abs(cand.duration - targetDurationSec)
                    if (diff <= 5.0) score += 20
                    else if (diff > 25.0) score -= 20
                }
                cand to score
            }
            .maxByOrNull { it.second }
            ?.first
    }

    private fun LrclibRecordDto.toLyricsState(): LyricsState {
        val name = trackName ?: "Track"
        val artist = artistName ?: "Artist"
        if (instrumental) {
            return LyricsState.Instrumental(trackName = name, artistName = artist)
        }

        val yamlLines = lyricsfile?.let { LrcParser.parseLyricsFileYaml(it) }.orEmpty()
        val hasGenuineYamlWords = (hasWordSync || yamlLines.any { it.words.isNotEmpty() }) &&
            yamlLines.any { it.words.isNotEmpty() }

        val lrcLines = if (!hasGenuineYamlWords) {
            syncedLyrics?.let { LrcParser.parse(it) }.orEmpty()
        } else {
            emptyList()
        }

        val chosenSynced = when {
            hasGenuineYamlWords -> yamlLines
            lrcLines.isNotEmpty() -> lrcLines
            yamlLines.isNotEmpty() -> yamlLines
            else -> emptyList()
        }

        if (chosenSynced.isNotEmpty()) {
            val wordTimed = chosenSynced.any { it.words.isNotEmpty() }
            return LyricsState.Synced(
                lines = chosenSynced,
                source = if (wordTimed) "Word-synced lyrics" else "Synced lyrics",
                trackName = name,
                artistName = artist,
                albumName = albumName,
                hasWordTimings = wordTimed,
                internalProvider = "lrclib"
            )
        }

        val plain = plainLyrics?.trim()
        if (!plain.isNullOrEmpty()) {
            return LyricsState.Plain(
                text = plain,
                source = "Plain lyrics",
                trackName = name,
                artistName = artist,
                albumName = albumName,
                internalProvider = "lrclib"
            )
        }
        return LyricsState.Unavailable("Lyrics aren't available for this track yet.")
    }
}
