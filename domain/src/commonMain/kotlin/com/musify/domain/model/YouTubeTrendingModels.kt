package com.musify.domain.model

/**
 * Curated live YouTube Data API v3 home rows containing individual playable songs only
 * (playlists, full albums, jukeboxes, 1-hour mashups, Shorts, and clips <60s / >12m excluded).
 */
data class YouTubeTrendingHomeFeed(
    val trendingIndiaTop25: List<Track> = emptyList(),
    val bollywoodNewReleases: List<Track> = emptyList(),
    val trendingPunjabiHits: List<Track> = emptyList(),
    val romanticHindiHits: List<Track> = emptyList(),
    val fetchedAtMs: Long = 0L
) {
    val isEmpty: Boolean
        get() = trendingIndiaTop25.isEmpty() &&
            bollywoodNewReleases.isEmpty() &&
            trendingPunjabiHits.isEmpty() &&
            romanticHindiHits.isEmpty()
}
