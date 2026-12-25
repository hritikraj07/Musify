package com.musify.domain.model

import kotlinx.serialization.Serializable

@Serializable
enum class RepeatMode {
    OFF,
    ONE,
    ALL
}

@Serializable
enum class PlaybackStatus {
    IDLE,
    BUFFERING,
    PLAYING,
    PAUSED,
    ENDED,
    ERROR
}

@Serializable
enum class QueueItemOrigin {
    MANUAL,
    RADIO_AUTOPLAY
}

@Serializable
data class QueueItem(
    val queueItemId: String,
    val track: Track,
    val origin: QueueItemOrigin = QueueItemOrigin.MANUAL
)

@Serializable
data class PlaybackState(
    val currentTrack: Track? = null,
    val queue: List<QueueItem> = emptyList(),
    val currentIndex: Int = -1,
    val status: PlaybackStatus = PlaybackStatus.IDLE,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val shuffleEnabled: Boolean = false,
    val repeatMode: RepeatMode = RepeatMode.OFF,
    val autoplayRadioEnabled: Boolean = true,
    val isRadioFetching: Boolean = false,
    val sourcePlaylistId: String? = null,
    val sourcePlaylistName: String? = null,
    val playlistRadioEnabled: Boolean = false,
    val volume: Float = 1f,
    val errorMessage: String? = null,
    val activeSessionTrackId: String? = null
) {
    val isPlaying: Boolean get() = status == PlaybackStatus.PLAYING
    val isBuffering: Boolean get() = status == PlaybackStatus.BUFFERING
    val hasActiveTrack: Boolean get() = currentTrack != null

    val currentItem: QueueItem?
        get() = queue.getOrNull(currentIndex)

    val isRadioPlaybackActive: Boolean
        get() = currentItem?.origin == QueueItemOrigin.RADIO_AUTOPLAY ||
            upcomingItems.any { it.origin == QueueItemOrigin.RADIO_AUTOPLAY }

    val upcomingItems: List<QueueItem>
        get() = if (currentIndex >= 0 && currentIndex + 1 < queue.size) {
            queue.subList(currentIndex + 1, queue.size)
        } else {
            emptyList()
        }

    val manualUpcomingItems: List<QueueItem>
        get() = upcomingItems.filter { it.origin == QueueItemOrigin.MANUAL }

    val radioUpcomingItems: List<QueueItem>
        get() = upcomingItems.filter { it.origin == QueueItemOrigin.RADIO_AUTOPLAY }
}

@Serializable
data class SavedPlaybackSession(
    val queueTracks: List<Track> = emptyList(),
    val currentIndex: Int = -1,
    val positionMs: Long = 0L,
    val shuffleEnabled: Boolean = false,
    val repeatMode: RepeatMode = RepeatMode.OFF,
    val savedAtMs: Long = 0L,
    val sourcePlaylistId: String? = null,
    val sourcePlaylistName: String? = null,
    val playlistRadioEnabled: Boolean = false
)

@Serializable
enum class PlaylistSortOption(val label: String) {
    CUSTOM("Custom order"),
    TITLE_ASC("Title (A–Z)"),
    TITLE_DESC("Title (Z–A)"),
    ARTIST("Artist"),
    ALBUM("Album"),
    RECENTLY_ADDED("Recently added"),
    DURATION("Duration")
}

@Serializable
data class PlaylistPlaybackState(
    val playlistId: String,
    val lastTrackId: String? = null,
    val lastPositionMs: Long = 0L,
    val sortOption: PlaylistSortOption = PlaylistSortOption.CUSTOM,
    val updatedAtMs: Long = 0L
)
