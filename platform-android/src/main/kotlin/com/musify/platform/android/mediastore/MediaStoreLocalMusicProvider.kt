package com.musify.platform.android.mediastore

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import com.musify.core.result.AppError
import com.musify.core.result.AppResult
import com.musify.core.text.normalizeBasicText
import com.musify.core.text.parseTrackTitle
import com.musify.domain.model.ArtworkUrls
import com.musify.domain.model.AudioQualityInfo
import com.musify.domain.model.ProviderSource
import com.musify.domain.model.Track
import com.musify.domain.model.TrackSourceType
import com.musify.domain.provider.LocalMusicProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MediaStoreLocalMusicProvider(
    private val context: Context
) : LocalMusicProvider {

    override suspend fun hasPermission(): Boolean {
        val permission = requiredAudioPermission()
        return ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    }

    override suspend fun scanLocalTracks(): AppResult<List<Track>> = withContext(Dispatchers.IO) {
        if (!hasPermission()) {
            return@withContext AppResult.Error(
                AppError.PermissionDenied(
                    permission = requiredAudioPermission(),
                    message = "Audio storage permission is needed to browse local files on your device."
                )
            )
        }

        val tracks = mutableListOf<Track>()
        val seenSignatures = HashSet<String>()
        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        } else {
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        }

        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.MIME_TYPE,
            MediaStore.Audio.Media.BITRATE
        )

        val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND ${MediaStore.Audio.Media.DURATION} > 5000 AND ${MediaStore.Audio.Media.SIZE} > 0"
        val sortOrder = "${MediaStore.Audio.Media.TITLE} ASC"

        try {
            context.contentResolver.query(
                collection,
                projection,
                selection,
                null,
                sortOrder
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                val albumCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
                val albumIdCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
                val durCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                val sizeCol = cursor.getColumnIndex(MediaStore.Audio.Media.SIZE)
                val mimeCol = cursor.getColumnIndex(MediaStore.Audio.Media.MIME_TYPE)
                val bitrateCol = cursor.getColumnIndex(MediaStore.Audio.Media.BITRATE)

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val fileSize = if (sizeCol >= 0) cursor.getLong(sizeCol) else 1L
                    if (fileSize <= 0L) continue

                    val contentUri = ContentUris.withAppendedId(
                        MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                        id
                    )

                    // Verify file is actually readable (handles deleted/stale MediaStore rows safely)
                    val readable = runCatching {
                        context.contentResolver.openAssetFileDescriptor(contentUri, "r")?.use { true } ?: false
                    }.getOrDefault(false)
                    if (!readable) continue

                    val mime = if (mimeCol >= 0) cursor.getString(mimeCol) else null
                    if (mime != null && !mime.startsWith("audio/", ignoreCase = true) && !mime.equals("application/ogg", ignoreCase = true)) {
                        continue
                    }

                    val title = cursor.getString(titleCol).orEmpty().ifBlank { "Untitled Track" }
                    val artist = cursor.getString(artistCol).orEmpty()
                        .takeUnless { it.equals("<unknown>", ignoreCase = true) || it.isBlank() }
                        ?: "Unknown Artist"
                    val album = cursor.getString(albumCol)
                    val albumId = cursor.getLong(albumIdCol)
                    val durationMs = cursor.getLong(durCol).coerceAtLeast(0L)
                    val rawBitrate = if (bitrateCol >= 0) cursor.getInt(bitrateCol) else 0
                    val bitrateKbps = if (rawBitrate > 0) rawBitrate / 1000 else null

                    // Deduplicate identical local files (same title + artist + duration second + size)
                    val dedupSig = "${normalizeBasicText(title)}|${normalizeBasicText(artist)}|${durationMs / 1000}|$fileSize"
                    if (!seenSignatures.add(dedupSig)) continue

                    val albumArtUri = Uri.parse("content://media/external/audio/albumart/$albumId").toString()
                    val parsed = parseTrackTitle(title)
                    val codecLabel = mime?.substringAfter("/")?.uppercase() ?: "Local Audio"

                    tracks.add(
                        Track(
                            id = "local:$id",
                            providerId = id.toString(),
                            provider = ProviderSource.LOCAL,
                            title = title,
                            displayTitle = parsed.cleanDisplayTitle,
                            versionTag = parsed.versionTag,
                            artistId = "local_artist:${artist.lowercase()}",
                            artistName = artist,
                            albumId = "local_album:$albumId",
                            albumName = album,
                            durationMs = durationMs,
                            artwork = ArtworkUrls(
                                small = albumArtUri,
                                medium = albumArtUri,
                                large = albumArtUri,
                                localUri = albumArtUri
                            ),
                            streamUrl = contentUri.toString(),
                            isStreamable = true,
                            isDownloadable = false,
                            sourceType = TrackSourceType.LOCAL,
                            localFilePath = contentUri.toString(),
                            quality = AudioQualityInfo(
                                codec = codecLabel,
                                bitrateKbps = bitrateKbps,
                                isVerified = bitrateKbps != null,
                                label = if (bitrateKbps != null) "$codecLabel · ${bitrateKbps} kbps" else codecLabel
                            )
                        )
                    )
                }
            }
            AppResult.Success(tracks)
        } catch (e: SecurityException) {
            AppResult.Error(
                AppError.PermissionDenied(
                    permission = requiredAudioPermission(),
                    message = e.message ?: "Audio permission denied."
                )
            )
        } catch (e: Throwable) {
            AppResult.Error(AppError.Unknown("Failed to read local audio library.", e.message))
        }
    }

    companion object {
        fun requiredAudioPermission(): String =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                Manifest.permission.READ_MEDIA_AUDIO
            } else {
                Manifest.permission.READ_EXTERNAL_STORAGE
            }
    }
}
