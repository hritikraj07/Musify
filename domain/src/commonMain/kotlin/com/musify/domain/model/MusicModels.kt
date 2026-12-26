package com.musify.domain.model

import com.musify.core.result.AppError
import com.musify.core.text.TrackVersionTag
import kotlinx.serialization.Serializable

@Serializable
enum class ProviderSource(
    val displayName: String,
    val supportsFullStream: Boolean,
    val licenseNote: String
) {
    AUDIUS(
        displayName = "Audius",
        supportsFullStream = true,
        licenseNote = "Open creator music streaming via Audius protocol"
    ),
    JAMENDO(
        displayName = "Jamendo",
        supportsFullStream = true,
        licenseNote = "Creative Commons independent music catalog"
    ),
    ITUNES(
        displayName = "Catalog",
        supportsFullStream = false,
        licenseNote = "Promotional 30-second audio previews"
    ),
    ARCHIVE(
        displayName = "Open Archive",
        supportsFullStream = true,
        licenseNote = "Public domain & open audio archive"
    ),
    YOUTUBE_MUSIC(
        displayName = "Music Catalog",
        supportsFullStream = false,
        licenseNote = "Public music metadata, charts & discovery catalog (resolves playback via authorized sources)"
    ),
    FREETOUSE(
        displayName = "Free To Use",
        supportsFullStream = true,
        licenseNote = "Royalty-free full-length music catalog (api.freetouse.com/v3)"
    ),
    CCMIXTER(
        displayName = "ccMixter",
        supportsFullStream = true,
        licenseNote = "Creative Commons community music & remix catalog"
    ),
    CUSTOM_CATALOG(
        displayName = "Streaming",
        supportsFullStream = true,
        licenseNote = "Configured authorized audio streaming catalog"
    ),
    MUSICBRAINZ(
        displayName = "MusicBrainz",
        supportsFullStream = false,
        licenseNote = "Open-source music encyclopedia (CC0 core metadata, ISRC & Cover Art Archive)"
    ),
    LISTENBRAINZ(
        displayName = "ListenBrainz",
        supportsFullStream = false,
        licenseNote = "Open-source listening & fresh-release discovery database"
    ),
    DISCOGS(
        displayName = "Discogs",
        supportsFullStream = false,
        licenseNote = "Optional release metadata & artwork database (requires DISCOGS_TOKEN)"
    ),
    RADIO_BROWSER(
        displayName = "Radio Browser",
        supportsFullStream = true,
        licenseNote = "Open-source community directory of live internet radio streams"
    ),
    LOCAL(
        displayName = "On Device",
        supportsFullStream = true,
        licenseNote = "Audio files stored locally on your device"
    )
}

@Serializable
enum class TrackSourceType {
    STREAMING,
    LOCAL,
    DOWNLOADED
}

@Serializable
data class AudioQualityInfo(
    val codec: String,
    val bitrateKbps: Int? = null,
    val isVerified: Boolean = false,
    val label: String
)

@Serializable
data class ArtworkUrls(
    val small: String? = null,
    val medium: String? = null,
    val large: String? = null,
    val localUri: String? = null
) {
    fun bestForThumbnail(): String? = small ?: medium ?: large ?: localUri
    fun bestForFullScreen(): String? = large ?: medium ?: small ?: localUri
}

@Serializable
data class Track(
    val id: String,
    val providerId: String,
    val provider: ProviderSource,
    val title: String,
    val displayTitle: String,
    val versionTag: TrackVersionTag? = null,
    val artistId: String,
    val artistName: String,
    val albumId: String? = null,
    val albumName: String? = null,
    val durationMs: Long,
    val artwork: ArtworkUrls = ArtworkUrls(),
    val streamUrl: String? = null,
    val genre: String? = null,
    val mood: String? = null,
    val releaseDate: String? = null,
    val tags: List<String> = emptyList(),
    val playCount: Long? = null,
    val favoriteCount: Long? = null,
    val isStreamable: Boolean = true,
    val isDownloadable: Boolean = false,
    val quality: AudioQualityInfo? = null,
    val licenseUrl: String? = null,
    val sourceType: TrackSourceType = if (provider == ProviderSource.LOCAL) TrackSourceType.LOCAL else TrackSourceType.STREAMING,
    val externalStoreUrl: String? = null,
    val attributionNote: String? = null,
    val localFilePath: String? = null,
    val isPreviewOnly: Boolean = false,
    val fullDurationMs: Long? = null,
    val chartRank: Int? = null,
    val language: String? = null,
    val isrc: String? = null,
    val streamExpiresAtMs: Long? = null
)

const val YOUTUBE_EMBED_SCHEME = "yt://embed/"

/**
 * Provider-scoped stable identity key preventing collisions when two providers or
 * custom sources expose overlapping raw track IDs.
 */
fun Track.identityKey(): String = "${provider.name}:${providerId.ifBlank { id }}:$id"

fun Track.isYouTubeEmbedTrack(): Boolean =
    streamUrl?.startsWith(YOUTUBE_EMBED_SCHEME, ignoreCase = true) == true

fun Track.youtubeVideoIdOrNull(): String? {
    val url = streamUrl ?: return null
    return if (url.startsWith(YOUTUBE_EMBED_SCHEME, ignoreCase = true)) {
        url.removePrefix(YOUTUBE_EMBED_SCHEME).trim().takeIf { it.isNotEmpty() }
    } else {
        null
    }
}

@Serializable
data class Artist(
    val id: String,
    val providerId: String,
    val provider: ProviderSource,
    val name: String,
    val handle: String? = null,
    val artwork: ArtworkUrls = ArtworkUrls(),
    val isVerified: Boolean = false,
    val followerCount: Long? = null,
    val trackCount: Int? = null,
    val bio: String? = null
)

@Serializable
data class Album(
    val id: String,
    val providerId: String,
    val provider: ProviderSource,
    val title: String,
    val artistId: String,
    val artistName: String,
    val artwork: ArtworkUrls = ArtworkUrls(),
    val releaseDate: String? = null,
    val trackCount: Int = 0,
    val tracks: List<Track> = emptyList()
)

@Serializable
data class Playlist(
    val id: String,
    val providerId: String? = null,
    val provider: ProviderSource? = null,
    val name: String,
    val description: String? = null,
    val ownerName: String,
    val isUserCreated: Boolean = false,
    val isAlbum: Boolean = false,
    val isLocalOnly: Boolean = false,
    val customArtworkUri: String? = null,
    val artwork: ArtworkUrls = ArtworkUrls(),
    val trackArtworkUrls: List<String> = emptyList(),
    val trackCount: Int = 0,
    val tracks: List<Track> = emptyList(),
    val updatedAtMs: Long = 0L
)

const val DOWNLOADED_PLAYLIST_ID = "playlist_downloaded"
const val DOWNLOADED_PLAYLIST_TITLE = "Downloaded"
const val DOWNLOADED_PLAYLIST_DESCRIPTION = "Offline songs saved to your device"

const val CACHED_PLAYLIST_ID = "playlist_cached"
const val CACHED_PLAYLIST_TITLE = "Cached"
const val CACHED_PLAYLIST_DESCRIPTION = "Recently streamed tracks stored in playback cache"

enum class SearchCategory(val label: String, val audiusGenre: String?) {
    ALL("All", null),
    HINDI("Hindi", null),
    PUNJABI("Punjabi", null),
    TAMIL("Tamil", null),
    TELUGU("Telugu", null),
    ELECTRONIC("Electronic", "Electronic"),
    HIP_HOP("Hip-Hop", "Hip-Hop/Rap"),
    LOFI("Lo-Fi", "Lo-Fi"),
    POP("Pop", "Pop"),
    ROCK("Rock", "Rock"),
    ACOUSTIC("Acoustic", "Folk")
}

data class SearchResults(
    val query: String,
    val tracks: List<Track> = emptyList(),
    val topMatches: List<Track> = emptyList(),
    val relatedTracks: List<Track> = emptyList(),
    val seenDedupeKeys: Set<String> = emptySet(),
    val artists: List<Artist> = emptyList(),
    val albums: List<Album> = emptyList(),
    val playlists: List<Playlist> = emptyList(),
    val hasMoreTracks: Boolean = false,
    val nextOffset: Int = 0
)

@Serializable
enum class LyricsSyncType {
    WORD_SYNC,
    LINE_SYNC,
    PLAIN,
    INSTRUMENTAL
}

@Serializable
data class LyricWordTiming(
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val appendSpaceAfter: Boolean = true
)

@Serializable
data class SyncedLyricLine(
    val timestampMs: Long,
    val text: String,
    val words: List<LyricWordTiming> = emptyList(),
    val endTimestampMs: Long? = null
)

sealed interface LyricsState {
    data object Idle : LyricsState
    data object Loading : LyricsState
    data class Synced(
        val lines: List<SyncedLyricLine>,
        val source: String,
        val trackName: String,
        val artistName: String,
        val albumName: String? = null,
        val language: String? = null,
        val isFromCache: Boolean = false,
        val hasWordTimings: Boolean = lines.any { it.words.isNotEmpty() },
        val syncType: LyricsSyncType = if (hasWordTimings) LyricsSyncType.WORD_SYNC else LyricsSyncType.LINE_SYNC,
        val copyrightAttribution: String? = null,
        val internalProvider: String? = null
    ) : LyricsState

    data class Plain(
        val text: String,
        val source: String,
        val trackName: String,
        val artistName: String,
        val albumName: String? = null,
        val language: String? = null,
        val isFromCache: Boolean = false,
        val copyrightAttribution: String? = null,
        val internalProvider: String? = null
    ) : LyricsState

    data class Instrumental(
        val trackName: String,
        val artistName: String,
        val internalProvider: String? = null
    ) : LyricsState

    data class Unavailable(val reason: String) : LyricsState
    data class Error(val error: AppError) : LyricsState
}

data class HomeFeed(
    val recentlyPlayed: List<Track> = emptyList(),
    val continueListening: Track? = null,
    val topSongsForYou: List<Track> = emptyList(),
    val isPersonalizedForYou: Boolean = false,
    val trendingHindiTracks: List<Track> = emptyList(),
    val trendingHindiSourceLabel: String? = null,
    val trendingHindiIsOfficialChart: Boolean = false,
    val trendingHindiUpdatedAtMs: Long = 0L,
    val basedOnListeningTracks: List<Track> = emptyList(),
    val basedOnListeningLabel: String? = null,
    val similarArtistName: String? = null,
    val similarArtistTracks: List<Track> = emptyList(),
    val discoverNewMusic: List<Track> = emptyList(),
    val popularIndianMusic: List<Track> = emptyList(),
    val recommendedTracks: List<Track> = emptyList(),
    val popularTracks: List<Track> = emptyList(),
    val newReleases: List<Track> = emptyList(),
    val madeForYou: List<Track> = emptyList(),
    val featuredPlaylists: List<Playlist> = emptyList(),
    val recentAlbumsAndPlaylists: List<Playlist> = emptyList(),
    val localTracksCount: Int = 0
)
