package com.musify.data.remote.lyrics

import com.musify.core.text.SearchNormalizer
import com.musify.core.text.parseTrackTitle
import com.musify.data.remote.audius.classifyNetworkError
import com.musify.domain.model.LyricsState
import com.musify.domain.model.Track
import com.musify.domain.provider.LyricsProvider
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.http.HttpStatusCode
import io.ktor.http.encodeURLPathPart
import kotlinx.serialization.Serializable

@Serializable
data class LyricsOvHResponse(
    val lyrics: String? = null,
    val error: String? = null
)

/**
 * Secondary legitimate plain-lyrics provider (api.lyrics.ovh) used when LRCLIB
 * has no matching entry.
 */
class LyricsOvHProvider(
    private val httpClient: HttpClient,
    private val baseUrl: String = "https://api.lyrics.ovh/v1"
) : LyricsProvider {

    override suspend fun fetchLyrics(track: Track): LyricsState {
        val strippedTitle = SearchNormalizer.stripSoundtrackSuffixes(track.title)
        val cleanTitle = parseTrackTitle(strippedTitle).cleanDisplayTitle
            .replace("?", "")
            .trim()
        val artists = SearchNormalizer.extractArtistCandidates(track.artistName)
        if (cleanTitle.isBlank() || artists.isEmpty()) {
            return LyricsState.Unavailable("Insufficient metadata for lyrics lookup.")
        }

        for (artist in artists.take(2)) {
            try {
                val url = "$baseUrl/${artist.encodeURLPathPart()}/${cleanTitle.encodeURLPathPart()}"
                val response = httpClient.get(url)
                if (response.status == HttpStatusCode.OK) {
                    val dto = response.body<LyricsOvHResponse>()
                    val text = dto.lyrics?.trim()
                    if (!text.isNullOrBlank()) {
                        return LyricsState.Plain(
                            text = text,
                            source = "Plain lyrics",
                            trackName = cleanTitle,
                            artistName = artist
                        )
                    }
                }
            } catch (e: Throwable) {
                val err = classifyNetworkError("Lyrics service", e)
                if (err is com.musify.core.result.AppError.NetworkUnavailable) {
                    return LyricsState.Error(err)
                }
            }
        }

        return LyricsState.Unavailable("Lyrics are not available for \"${track.displayTitle}\".")
    }
}
