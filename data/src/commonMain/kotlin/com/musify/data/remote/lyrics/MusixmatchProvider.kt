package com.musify.data.remote.lyrics

import com.musify.core.logging.MusifyLogger
import com.musify.core.result.AppError
import com.musify.core.text.SearchNormalizer
import com.musify.core.text.parseTrackTitle
import com.musify.data.remote.MusifyJson
import com.musify.data.remote.audius.classifyNetworkError
import com.musify.domain.lyrics.LrcParser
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
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.math.roundToLong

@Serializable
data class MusixmatchEnvelopeDto(
    val message: MusixmatchMessageDto = MusixmatchMessageDto()
)

@Serializable
data class MusixmatchMessageDto(
    val header: MusixmatchHeaderDto = MusixmatchHeaderDto(),
    val body: MusixmatchBodyDto? = null
)

@Serializable
data class MusixmatchHeaderDto(
    @SerialName("status_code") val statusCode: Int = 0
)

@Serializable
data class MusixmatchBodyDto(
    @SerialName("track_list") val trackList: List<MusixmatchTrackWrapperDto>? = null,
    val richsync: MusixmatchRichSyncDto? = null,
    val subtitle: MusixmatchSubtitleDto? = null,
    val lyrics: MusixmatchLyricsDto? = null
)

@Serializable
data class MusixmatchTrackWrapperDto(
    val track: MusixmatchTrackDto = MusixmatchTrackDto()
)

@Serializable
data class MusixmatchTrackDto(
    @SerialName("track_id") val trackId: Long = 0L,
    @SerialName("track_name") val trackName: String = "",
    @SerialName("artist_name") val artistName: String = "",
    @SerialName("album_name") val albumName: String? = null,
    @SerialName("track_length") val trackLengthSec: Int = 0,
    val instrumental: Int = 0,
    @SerialName("has_richsync") val hasRichsync: Int = 0,
    @SerialName("has_subtitles") val hasSubtitles: Int = 0,
    @SerialName("has_lyrics") val hasLyrics: Int = 0
)

@Serializable
data class MusixmatchRichSyncDto(
    @SerialName("richsync_body") val richsyncBody: String? = null,
    @SerialName("lyrics_copyright") val copyright: String? = null,
    @SerialName("richsync_language") val language: String? = null
)

@Serializable
data class MusixmatchRichSyncLineDto(
    val ts: Double = 0.0,
    val te: Double = 0.0,
    val l: String = "",
    val c: List<MusixmatchRichSyncTokenDto> = emptyList()
)

@Serializable
data class MusixmatchRichSyncTokenDto(
    val c: String = "",
    val o: Double = 0.0
)

@Serializable
data class MusixmatchSubtitleDto(
    @SerialName("subtitle_body") val subtitleBody: String? = null,
    @SerialName("subtitle_language") val language: String? = null,
    @SerialName("lyrics_copyright") val copyright: String? = null
)

@Serializable
data class MusixmatchLyricsDto(
    @SerialName("lyrics_body") val lyricsBody: String? = null,
    @SerialName("lyrics_language") val language: String? = null,
    @SerialName("lyrics_copyright") val copyright: String? = null,
    val instrumental: Int = 0
)

/**
 * Official Musixmatch REST API v1.1 integration (`https://api.musixmatch.com/ws/1.1/`).
 *
 * Authentication & plan behavior:
 * - Requires a developer API key passed as `?apikey=...` via `MUSIXMATCH_API_KEY` or Settings.
 * - Never hardcoded and never scrapes protected web endpoints.
 * - Queries verified tracks via `track.search`, then selects:
 *   1. `track.richsync.get` (word-level RichSync when supported by plan/track),
 *   2. `matcher.subtitle.get` (LRC line-level sync),
 *   3. `matcher.lyrics.get` (plain lyrics + required copyright attribution).
 */
class MusixmatchProvider(
    private val httpClient: HttpClient,
    private val apiKeyProvider: () -> String,
    private val baseUrl: String = "https://api.musixmatch.com/ws/1.1"
) : LyricsProvider {

    fun isConfigured(): Boolean = apiKeyProvider().trim().isNotEmpty()

    override suspend fun fetchLyrics(track: Track): LyricsState {
        val apiKey = apiKeyProvider().trim()
        if (apiKey.isEmpty()) {
            return LyricsState.Unavailable("Musixmatch API key not configured.")
        }

        val strippedTitle = SearchNormalizer.stripSoundtrackSuffixes(track.title)
        val cleanTitle = parseTrackTitle(strippedTitle).cleanDisplayTitle.replace("?", "").trim()
        val artists = SearchNormalizer.extractArtistCandidates(track.artistName)
        if (cleanTitle.isBlank() || artists.isEmpty()) {
            return LyricsState.Unavailable("Lyrics aren't available for this track yet.")
        }

        val fullDurMs = (track.fullDurationMs ?: track.durationMs).coerceAtLeast(track.durationMs)
        val durationSec = if (fullDurMs >= 40_000L) (fullDurMs / 1000L).toInt() else null

        var hadNetworkFailure = false
        var matchedTrack: MusixmatchTrackDto? = null

        for (artistCandidate in artists.take(2)) {
            when (val searchOutcome = searchBestTrack(cleanTitle, artistCandidate, track, apiKey)) {
                is ApiOutcome.Success -> {
                    if (searchOutcome.value != null) {
                        matchedTrack = searchOutcome.value
                        break
                    }
                }
                is ApiOutcome.RateLimited -> {
                    return LyricsState.Error(AppError.RateLimited("Lyrics service"))
                }
                is ApiOutcome.Unauthorized -> {
                    return LyricsState.Error(AppError.Unauthorized("Musixmatch API key or endpoint tier is unauthorized."))
                }
                is ApiOutcome.NetworkError -> hadNetworkFailure = true
            }
        }

        if (matchedTrack != null && matchedTrack.instrumental == 1) {
            return LyricsState.Instrumental(
                trackName = matchedTrack.trackName,
                artistName = matchedTrack.artistName,
                internalProvider = INTERNAL_ID
            )
        }

        val resolvedTitle = matchedTrack?.trackName ?: cleanTitle
        val resolvedArtist = matchedTrack?.artistName ?: artists.first()
        val resolvedAlbum = matchedTrack?.albumName ?: track.albumName

        // 1. Word-level RichSync when supported by track & API plan
        if (matchedTrack != null && matchedTrack.hasRichsync == 1) {
            val rich = fetchRichSync(matchedTrack, apiKey)
            if (rich != null) return rich
        }

        // 2. Line-synchronized subtitles (`matcher.subtitle.get`)
        if (matchedTrack == null || matchedTrack.hasSubtitles == 1) {
            val subtitle = fetchSubtitle(resolvedTitle, resolvedArtist, resolvedAlbum, durationSec, track, apiKey)
            if (subtitle != null) return subtitle
        }

        // 3. Plain lyrics (`matcher.lyrics.get`)
        val plain = fetchPlainLyrics(resolvedTitle, resolvedArtist, apiKey)
        if (plain != null) return plain

        return if (hadNetworkFailure) {
            LyricsState.Error(AppError.NetworkUnavailable("Unable to reach lyrics service. Check your connection."))
        } else {
            LyricsState.Unavailable("Lyrics aren't available for this track yet.")
        }
    }

    private sealed interface ApiOutcome<out T> {
        data class Success<T>(val value: T) : ApiOutcome<T>
        data object RateLimited : ApiOutcome<Nothing>
        data object Unauthorized : ApiOutcome<Nothing>
        data object NetworkError : ApiOutcome<Nothing>
    }

    private suspend fun searchBestTrack(
        title: String,
        artist: String,
        targetTrack: Track,
        apiKey: String
    ): ApiOutcome<MusixmatchTrackDto?> {
        return try {
            val resp = httpClient.get("$baseUrl/track.search") {
                parameter("q_track", title)
                parameter("q_artist", artist)
                parameter("page_size", 5)
                parameter("s_track_rating", "desc")
                parameter("apikey", apiKey)
            }
            if (resp.status == HttpStatusCode.TooManyRequests) return ApiOutcome.RateLimited
            if (resp.status == HttpStatusCode.Unauthorized) return ApiOutcome.Unauthorized
            if (resp.status != HttpStatusCode.OK) return ApiOutcome.Success(null)

            val env = MusifyJson.decodeFromString<MusixmatchEnvelopeDto>(resp.bodyAsText())
            when (env.message.header.statusCode) {
                401, 403 -> return ApiOutcome.Unauthorized
                402, 429 -> return ApiOutcome.RateLimited
                in 400..599 -> return ApiOutcome.Success(null)
            }

            val best = env.message.body?.trackList.orEmpty()
                .map { it.track }
                .mapNotNull { dto ->
                    val check = LyricsTrackMatcher.evaluateCandidateMatch(
                        targetTrack = targetTrack,
                        candidateTitle = dto.trackName,
                        candidateArtist = dto.artistName,
                        candidateDurationSec = dto.trackLengthSec.takeIf { it > 0 }?.toDouble(),
                        candidateInstrumental = dto.instrumental == 1,
                        hasWordSync = dto.hasRichsync == 1,
                        hasLineSync = dto.hasSubtitles == 1,
                        hasPlainLyrics = dto.hasLyrics == 1
                    )
                    if (check.accepted) dto to check.confidenceScore else null
                }
                .maxByOrNull { it.second }
                ?.first

            ApiOutcome.Success(best)
        } catch (e: Throwable) {
            if (classifyNetworkError("Musixmatch", e) is AppError.NetworkUnavailable) {
                ApiOutcome.NetworkError
            } else {
                ApiOutcome.Success(null)
            }
        }
    }

    private suspend fun fetchRichSync(matched: MusixmatchTrackDto, apiKey: String): LyricsState? {
        return try {
            val resp = httpClient.get("$baseUrl/track.richsync.get") {
                parameter("track_id", matched.trackId)
                parameter("apikey", apiKey)
            }
            if (resp.status != HttpStatusCode.OK) return null
            val env = MusifyJson.decodeFromString<MusixmatchEnvelopeDto>(resp.bodyAsText())
            if (env.message.header.statusCode != 200) return null

            val rich = env.message.body?.richsync ?: return null
            val bodyJson = rich.richsyncBody?.takeIf { it.isNotBlank() } ?: return null
            val lines = parseRichSyncBody(bodyJson)
            if (lines.isEmpty()) return null

            val hasWords = lines.any { it.words.isNotEmpty() }
            LyricsState.Synced(
                lines = lines,
                source = if (hasWords) "Word-synced lyrics" else "Synced lyrics",
                trackName = matched.trackName,
                artistName = matched.artistName,
                albumName = matched.albumName,
                language = rich.language,
                hasWordTimings = hasWords,
                syncType = if (hasWords) LyricsSyncType.WORD_SYNC else LyricsSyncType.LINE_SYNC,
                copyrightAttribution = rich.copyright?.trim()?.takeIf { it.isNotBlank() },
                internalProvider = INTERNAL_ID
            )
        } catch (e: Throwable) {
            MusifyLogger.w("MusifyLyricsService", "Musixmatch richsync unavailable: ${e.message}")
            null
        }
    }

    private suspend fun fetchSubtitle(
        title: String,
        artist: String,
        album: String?,
        durationSec: Int?,
        targetTrack: Track,
        apiKey: String
    ): LyricsState? {
        return try {
            val resp = httpClient.get("$baseUrl/matcher.subtitle.get") {
                parameter("q_track", title)
                parameter("q_artist", artist)
                if (durationSec != null && durationSec > 0) {
                    parameter("f_subtitle_length", durationSec)
                    parameter("f_subtitle_length_max_deviation", 10)
                }
                parameter("subtitle_format", "lrc")
                parameter("apikey", apiKey)
            }
            if (resp.status != HttpStatusCode.OK) return null
            val env = MusifyJson.decodeFromString<MusixmatchEnvelopeDto>(resp.bodyAsText())
            if (env.message.header.statusCode != 200) return null

            val sub = env.message.body?.subtitle ?: return null
            val rawLrc = sub.subtitleBody?.takeIf { it.isNotBlank() } ?: return null
            val lines = LrcParser.parse(rawLrc)
            if (lines.isEmpty()) return null

            val hasWords = lines.any { it.words.isNotEmpty() }
            LyricsState.Synced(
                lines = lines,
                source = if (hasWords) "Word-synced lyrics" else "Synced lyrics",
                trackName = title,
                artistName = artist,
                albumName = album ?: targetTrack.albumName,
                language = sub.language,
                hasWordTimings = hasWords,
                syncType = if (hasWords) LyricsSyncType.WORD_SYNC else LyricsSyncType.LINE_SYNC,
                copyrightAttribution = sub.copyright?.trim()?.takeIf { it.isNotBlank() },
                internalProvider = INTERNAL_ID
            )
        } catch (_: Throwable) {
            null
        }
    }

    private suspend fun fetchPlainLyrics(
        title: String,
        artist: String,
        apiKey: String
    ): LyricsState? {
        return try {
            val resp = httpClient.get("$baseUrl/matcher.lyrics.get") {
                parameter("q_track", title)
                parameter("q_artist", artist)
                parameter("apikey", apiKey)
            }
            if (resp.status != HttpStatusCode.OK) return null
            val env = MusifyJson.decodeFromString<MusixmatchEnvelopeDto>(resp.bodyAsText())
            if (env.message.header.statusCode != 200) return null

            val lyrics = env.message.body?.lyrics ?: return null
            if (lyrics.instrumental == 1) {
                return LyricsState.Instrumental(trackName = title, artistName = artist, internalProvider = INTERNAL_ID)
            }
            val cleanedText = cleanMusixmatchPlainBody(lyrics.lyricsBody) ?: return null
            LyricsState.Plain(
                text = cleanedText,
                source = "Plain lyrics",
                trackName = title,
                artistName = artist,
                language = lyrics.language,
                copyrightAttribution = lyrics.copyright?.trim()?.takeIf { it.isNotBlank() },
                internalProvider = INTERNAL_ID
            )
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Parses Musixmatch `richsync_body` JSON string (`[{ ts, te, l, c: [{ c, o }] }]`).
     * Each `c` entry specifies token string `c` and time offset `o` in seconds relative to line `ts`.
     */
    internal fun parseRichSyncBody(richsyncBodyJson: String): List<SyncedLyricLine> {
        val rawLines = runCatching {
            MusifyJson.decodeFromString<List<MusixmatchRichSyncLineDto>>(richsyncBodyJson)
        }.getOrElse { return emptyList() }

        return rawLines.mapNotNull { line ->
            val text = line.l.trim()
            if (text.isBlank()) return@mapNotNull null
            val lineStartMs = (line.ts * 1000.0).roundToLong().coerceAtLeast(0L)
            val lineEndMs = (line.te * 1000.0).roundToLong().coerceAtLeast(lineStartMs + 400L)

            val tokens = line.c.filter { it.c.isNotEmpty() && it.o >= 0.0 }
            val words = tokens.mapIndexedNotNull { idx, tok ->
                val cleanWord = tok.c.trim()
                if (cleanWord.isEmpty()) return@mapIndexedNotNull null
                val startMs = ((line.ts + tok.o) * 1000.0).roundToLong().coerceAtLeast(lineStartMs)
                val nextStartMs = tokens.getOrNull(idx + 1)?.let {
                    ((line.ts + it.o) * 1000.0).roundToLong()
                }
                val endMs = (nextStartMs ?: lineEndMs).coerceAtLeast(startMs + 60L)
                val spaceAfter = idx < tokens.lastIndex &&
                    (tok.c.lastOrNull()?.isWhitespace() == true || tokens.getOrNull(idx + 1)?.c?.firstOrNull()?.isWhitespace() == true)
                LyricWordTiming(
                    startMs = startMs,
                    endMs = endMs,
                    text = cleanWord,
                    appendSpaceAfter = spaceAfter
                )
            }

            SyncedLyricLine(
                timestampMs = lineStartMs,
                text = text,
                words = words,
                endTimestampMs = lineEndMs
            )
        }.sortedBy { it.timestampMs }
    }

    private fun cleanMusixmatchPlainBody(rawBody: String?): String? {
        if (rawBody.isNullOrBlank()) return null
        val cleaned = rawBody
            .replace(Regex("\\*+\\s*This Lyrics is NOT for Commercial use.*", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\(\\d+\\)\\s*$"), "")
            .trim()
        return cleaned.takeIf { it.isNotEmpty() }
    }

    companion object {
        const val INTERNAL_ID = "musixmatch"
    }
}
