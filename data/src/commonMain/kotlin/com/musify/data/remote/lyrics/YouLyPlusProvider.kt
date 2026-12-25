package com.musify.data.remote.lyrics

import com.musify.core.logging.MusifyLogger
import com.musify.core.result.AppError
import com.musify.core.text.SearchNormalizer
import com.musify.core.text.parseTrackTitle
import com.musify.data.remote.MusifyJson
import com.musify.data.remote.audius.classifyNetworkError
import com.musify.domain.model.LyricWordTiming
import com.musify.domain.model.LyricsState
import com.musify.domain.model.LyricsSyncType
import com.musify.domain.model.SyncedLyricLine
import com.musify.domain.model.Track
import com.musify.domain.provider.LyricsProvider
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.Serializable

@Serializable
data class YouLyPlusResponseDto(
    val type: String? = null,
    val metadata: YouLyPlusMetadataDto? = null,
    val lyrics: List<YouLyPlusLineDto> = emptyList(),
    val cached: String? = null,
    val processingTime: YouLyPlusProcessingDto? = null,
    val error: YouLyPlusErrorDto? = null
)

@Serializable
data class YouLyPlusProcessingDto(
    val winnerSource: String? = null,
    val syncPriority: Int? = null,
    val totalElapsedMs: Long? = null
)

@Serializable
data class YouLyPlusMetadataDto(
    val source: String? = null,
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val language: String? = null,
    val totalDuration: String? = null,
    val instrumental: Boolean = false
)

@Serializable
data class YouLyPlusLineDto(
    val time: Long = 0L,
    val duration: Long = 0L,
    val text: String = "",
    val syllabus: List<YouLyPlusSyllabusDto> = emptyList()
)

@Serializable
data class YouLyPlusSyllabusDto(
    val time: Long = 0L,
    val duration: Long = 0L,
    val text: String = ""
)

@Serializable
data class YouLyPlusErrorDto(
    val message: String? = null
)

/**
 * YouLyPlus (`ibratabian17/LyricsPlus` v2 REST API) provider returning millisecond-accurate
 * word/syllable-level (`type = "Word"`, `syllabus`) and line-level (`type = "Line"`) lyrics.
 *
 * Uses documented public mirrors with user-configurable primary override (`YOULYPLUS_BASE_URL`).
 */
class YouLyPlusProvider(
    private val httpClient: HttpClient,
    private val baseUrlProvider: () -> String = { DEFAULT_PRIMARY_MIRROR },
    private val fallbackMirrors: List<String> = DEFAULT_FALLBACK_MIRRORS
) : LyricsProvider {

    override suspend fun fetchLyrics(track: Track): LyricsState {
        val strippedTitle = SearchNormalizer.stripSoundtrackSuffixes(track.title)
        val cleanTitle = parseTrackTitle(strippedTitle).cleanDisplayTitle
            .replace("?", "")
            .trim()
        val artists = SearchNormalizer.extractArtistCandidates(track.artistName)
        if (cleanTitle.isBlank() || artists.isEmpty()) {
            return LyricsState.Unavailable("Lyrics aren't available for this track yet.")
        }

        val fullDurMs = (track.fullDurationMs ?: track.durationMs).coerceAtLeast(track.durationMs)
        val durationSecExact = if (fullDurMs > 0L) fullDurMs / 1000.0 else null
        val cleanIsrc = track.isrc?.trim()?.uppercase()?.replace("-", "")?.takeIf { it.length >= 10 }

        val mirrors = buildMirrorOrder()
        val titleQueries = buildList {
            add(cleanTitle)
            if (SearchNormalizer.containsIndicScript(cleanTitle)) {
                val transliterated = SearchNormalizer.transliterateIndicToLatin(cleanTitle)
                if (transliterated.isNotBlank() && transliterated != cleanTitle) add(transliterated)
            }
        }

        var hadNetworkFailure = false
        for (mirror in mirrors) {
            var mirrorBusy = false
            for (titleCandidate in titleQueries) {
                if (mirrorBusy) break
                for (artistCandidate in artists.take(2)) {
                    try {
                        val response = httpClient.get("$mirror/v2/lyrics/get") {
                            parameter("title", titleCandidate)
                            parameter("artist", artistCandidate)
                            if (!track.albumName.isNullOrBlank()) {
                                parameter("album", track.albumName)
                            }
                            if (durationSecExact != null && durationSecExact > 0.0) {
                                // LyricsPlus Go backend accepts millisecond decimals (e.g. 232.123)
                                parameter("duration", durationSecExact)
                            }
                            if (cleanIsrc != null) {
                                parameter("isrc", cleanIsrc)
                            }
                            parameter("source", "apple,lyricsplus,spotify,qq,deezer")
                        }

                        if (response.status == HttpStatusCode.TooManyRequests ||
                            response.status == HttpStatusCode.ServiceUnavailable
                        ) {
                            // Respect sliding-window rate limit / server busy — skip remaining queries on this mirror
                            MusifyLogger.w("MusifyLyricsService", "LyricsPlus mirror busy (${response.status.value}) on $mirror")
                            mirrorBusy = true
                            break
                        }
                        if (response.status != HttpStatusCode.OK) {
                            continue
                        }
                        val bodyText = response.bodyAsText()
                        if (!bodyText.trimStart().startsWith("{")) continue

                        val dto = MusifyJson.decodeFromString<YouLyPlusResponseDto>(bodyText)
                        val parsed = dto.toVerifiedLyricsState(track)
                        if (parsed != null) {
                            MusifyLogger.i(
                                "MusifyLyricsService",
                                "YouLyPlus matched track=${track.id} sync=${parsed.syncLabel()} lines=${parsed.lineCount()}" +
                                    (dto.processingTime?.winnerSource?.let { " winner=$it" } ?: "")
                            )
                            return parsed
                        }
                    } catch (e: Throwable) {
                        val classified = classifyNetworkError("YouLyPlus", e)
                        if (classified is AppError.NetworkUnavailable) {
                            hadNetworkFailure = true
                        }
                    }
                }
            }
        }

        return if (hadNetworkFailure) {
            LyricsState.Error(AppError.NetworkUnavailable("Unable to reach lyrics service. Check your connection."))
        } else {
            LyricsState.Unavailable("Lyrics aren't available for this track yet.")
        }
    }

    private fun buildMirrorOrder(): List<String> {
        val primary = baseUrlProvider().trim().trimEnd('/').takeIf { it.isNotBlank() }
            ?: DEFAULT_PRIMARY_MIRROR
        return (listOf(primary) + fallbackMirrors)
            .map { it.trim().trimEnd('/') }
            .filter { it.isNotBlank() }
            .distinct()
    }

    internal fun YouLyPlusResponseDto.toVerifiedLyricsState(targetTrack: Track): LyricsState? {
        val meta = metadata
        if (meta?.instrumental == true) {
            val match = LyricsTrackMatcher.evaluateCandidateMatch(
                targetTrack = targetTrack,
                candidateTitle = meta.title ?: targetTrack.displayTitle,
                candidateArtist = meta.artist ?: targetTrack.artistName,
                candidateDurationSec = parseDurationToSeconds(meta.totalDuration),
                candidateInstrumental = true
            )
            return if (match.accepted) {
                LyricsState.Instrumental(
                    trackName = meta.title ?: targetTrack.displayTitle,
                    artistName = meta.artist ?: targetTrack.artistName,
                    internalProvider = INTERNAL_ID
                )
            } else null
        }

        if (lyrics.isEmpty()) return null

        val isWordType = type.equals("Word", ignoreCase = true)
        val nonEmptyLines = lyrics.filter { it.text.isNotBlank() && it.time >= 0L }
        if (nonEmptyLines.isEmpty()) return null

        val mappedLines = nonEmptyLines.mapIndexed { idx, line ->
            val nextStart = nonEmptyLines.getOrNull(idx + 1)?.time
            val lineEnd = when {
                line.duration > 0L -> line.time + line.duration
                nextStart != null && nextStart > line.time -> nextStart
                else -> line.time + 3_500L
            }

            val wordTimings = if (isWordType && line.syllabus.isNotEmpty()) {
                val validSyl = line.syllabus.filter { it.text.trim().isNotEmpty() && it.time >= 0L }
                validSyl.mapIndexed { sIdx, syl ->
                    val nextSylStart = validSyl.getOrNull(sIdx + 1)?.time
                    val rawEnd = when {
                        syl.duration > 0L -> syl.time + syl.duration
                        nextSylStart != null && nextSylStart > syl.time -> nextSylStart
                        else -> lineEnd.coerceAtMost(syl.time + 1_200L)
                    }
                    val hasTrailingSpace = sIdx < validSyl.lastIndex &&
                        (syl.text.lastOrNull()?.isWhitespace() == true)
                    LyricWordTiming(
                        startMs = syl.time,
                        endMs = rawEnd.coerceAtLeast(syl.time + 60L),
                        text = syl.text.trim(),
                        appendSpaceAfter = hasTrailingSpace
                    )
                }
            } else {
                emptyList()
            }

            SyncedLyricLine(
                timestampMs = line.time,
                text = line.text.trim(),
                words = wordTimings,
                endTimestampMs = lineEnd
            )
        }.sortedBy { it.timestampMs }

        val hasWordTimings = mappedLines.any { it.words.isNotEmpty() }
        val candTitle = meta?.title ?: targetTrack.displayTitle
        val candArtist = meta?.artist ?: targetTrack.artistName
        val candDurationSec = parseDurationToSeconds(meta?.totalDuration)
            ?: mappedLines.lastOrNull()?.endTimestampMs?.div(1000.0)

        val verification = LyricsTrackMatcher.evaluateCandidateMatch(
            targetTrack = targetTrack,
            candidateTitle = candTitle,
            candidateArtist = candArtist,
            candidateDurationSec = candDurationSec,
            hasWordSync = hasWordTimings,
            hasLineSync = true
        )
        if (!verification.accepted) {
            MusifyLogger.w("MusifyLyricsService", "Rejected YouLyPlus candidate: ${verification.reason}")
            return null
        }

        return LyricsState.Synced(
            lines = mappedLines,
            source = if (hasWordTimings) "Word-synced lyrics" else "Synced lyrics",
            trackName = candTitle,
            artistName = candArtist,
            albumName = meta?.album ?: targetTrack.albumName,
            language = meta?.language,
            hasWordTimings = hasWordTimings,
            syncType = if (hasWordTimings) LyricsSyncType.WORD_SYNC else LyricsSyncType.LINE_SYNC,
            internalProvider = INTERNAL_ID
        )
    }

    private fun parseDurationToSeconds(raw: String?): Double? {
        if (raw.isNullOrBlank()) return null
        val parts = raw.trim().split(":")
        return when (parts.size) {
            2 -> {
                val m = parts[0].toDoubleOrNull() ?: return null
                val s = parts[1].toDoubleOrNull() ?: return null
                (m * 60.0) + s
            }
            3 -> {
                val h = parts[0].toDoubleOrNull() ?: return null
                val m = parts[1].toDoubleOrNull() ?: return null
                val s = parts[2].toDoubleOrNull() ?: return null
                (h * 3600.0) + (m * 60.0) + s
            }
            else -> raw.toDoubleOrNull()
        }
    }

    private fun LyricsState.syncLabel(): String = when (this) {
        is LyricsState.Synced -> syncType.name
        is LyricsState.Instrumental -> "INSTRUMENTAL"
        else -> "PLAIN"
    }

    private fun LyricsState.lineCount(): Int = (this as? LyricsState.Synced)?.lines?.size ?: 0

    companion object {
        const val INTERNAL_ID = "youlyplus"
        const val DEFAULT_PRIMARY_MIRROR = "https://lyricsplus.binimum.org"
        // Verified live 2026-12-25: binimum.org = HTTP 200 (24.5M+ cached tracks).
        // Previous public mirrors prjktla.my.id (530), vercel (402), and workers.dev (404) are offline;
        // configure YOULYPLUS_BASE_URL to point at a self-hosted ibratabian17/LyricsPlus instance.
        val DEFAULT_FALLBACK_MIRRORS = listOf(
            "https://lyricsplus.binimum.org"
        )
    }
}
