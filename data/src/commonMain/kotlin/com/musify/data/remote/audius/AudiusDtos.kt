package com.musify.data.remote.audius

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class AudiusListResponse<T>(
    val data: List<T> = emptyList()
)

@Serializable
data class AudiusArtworkDto(
    @SerialName("150x150") val x150: String? = null,
    @SerialName("480x480") val x480: String? = null,
    @SerialName("1000x1000") val x1000: String? = null
)

@Serializable
data class AudiusUserDto(
    val id: String = "",
    val name: String = "",
    val handle: String? = null,
    val bio: String? = null,
    @SerialName("is_verified") val isVerified: Boolean = false,
    @SerialName("follower_count") val followerCount: Long? = null,
    @SerialName("track_count") val trackCount: Int? = null,
    @SerialName("profile_picture") val profilePicture: AudiusArtworkDto? = null
)

@Serializable
data class AudiusRemixOfDto(
    val tracks: List<AudiusRemixParentDto> = emptyList()
)

@Serializable
data class AudiusRemixParentDto(
    @SerialName("parent_track_id") val parentTrackId: String? = null
)

@Serializable
data class AudiusStreamDto(
    val url: String? = null,
    val mirrors: List<String> = emptyList()
)

@Serializable
data class AudiusTrackDto(
    val id: String = "",
    val title: String = "",
    val duration: Int = 0,
    val genre: String? = null,
    val mood: String? = null,
    @SerialName("release_date") val releaseDate: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    val tags: String? = null,
    @SerialName("play_count") val playCount: Long? = null,
    @SerialName("favorite_count") val favoriteCount: Long? = null,
    @SerialName("is_streamable") val isStreamable: Boolean = true,
    @SerialName("is_stream_gated") val isStreamGated: Boolean = false,
    @SerialName("is_downloadable") val isDownloadable: Boolean = false,
    @SerialName("is_download_gated") val isDownloadGated: Boolean = false,
    val artwork: AudiusArtworkDto? = null,
    val user: AudiusUserDto? = null,
    @SerialName("remix_of") val remixOf: AudiusRemixOfDto? = null,
    val stream: AudiusStreamDto? = null
)

@Serializable
data class AudiusPlaylistDto(
    val id: String = "",
    @SerialName("playlist_name") val playlistName: String = "",
    val description: String? = null,
    @SerialName("is_album") val isAlbum: Boolean = false,
    @SerialName("is_private") val isPrivate: Boolean = false,
    @SerialName("is_stream_gated") val isStreamGated: Boolean = false,
    @SerialName("release_date") val releaseDate: String? = null,
    @SerialName("track_count") val trackCount: Int = 0,
    val artwork: AudiusArtworkDto? = null,
    val user: AudiusUserDto? = null,
    val tracks: List<AudiusTrackDto> = emptyList()
)
