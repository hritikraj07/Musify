package com.musify.platform.android.downloads

import android.content.Context
import android.os.Environment
import android.os.StatFs
import com.musify.core.logging.MusifyLogger
import com.musify.core.result.AppError
import com.musify.core.result.AppResult
import com.musify.core.security.Sha256
import com.musify.data.remote.MusifyJson
import com.musify.domain.model.AudioQualityPreference
import com.musify.domain.model.DownloadEligibility
import com.musify.domain.model.DownloadIntegrityReport
import com.musify.domain.model.DownloadRecord
import com.musify.domain.model.DownloadStatus
import com.musify.domain.model.PlaybackAvailability
import com.musify.domain.model.Track
import com.musify.domain.model.TrackSourceType
import com.musify.domain.provider.AudioSourceResolver
import com.musify.domain.repository.DownloadRepository
import com.musify.domain.repository.LibraryRepository
import com.musify.platform.android.db.DownloadDao
import com.musify.platform.android.db.DownloadedTrackEntity
import com.musify.platform.android.db.MusifyDatabase
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentLength
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap

/**
 * Manages legally permitted offline track downloads in app-private scoped storage (`filesDir/downloads`).
 *
 * Uses a dedicated streaming HTTP client (long timeouts, redirect-following, `Accept: *//*`),
 * resolves authorized downloadable full-length streams through [AudioSourceResolver] when needed,
 * supports pause/resume via HTTP Range requests, validates Content-Type & file integrity before
 * marking [DownloadStatus.DOWNLOADED], checks available storage space, and reconciles state on restart.
 */
class AndroidDownloadRepository(
    private val context: Context,
    private val downloadHttpClient: HttpClient,
    private val downloadDao: DownloadDao,
    private val sourceResolverProvider: (() -> AudioSourceResolver?)? = null,
    private val libraryRepositoryProvider: (() -> LibraryRepository?)? = null
) : DownloadRepository {

    constructor(
        context: Context,
        httpClient: HttpClient,
        db: MusifyDatabase,
        sourceResolverProvider: (() -> AudioSourceResolver?)? = null,
        libraryRepositoryProvider: (() -> LibraryRepository?)? = null
    ) : this(context, httpClient, db.downloadDao(), sourceResolverProvider, libraryRepositoryProvider)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val pauseRequestedIds = ConcurrentHashMap.newKeySet<String>()
    private val downloadsDir: File by lazy {
        val externalMusic = runCatching {
            context.getExternalFilesDir(Environment.DIRECTORY_MUSIC)
        }.getOrNull()
        val chosen = if (externalMusic != null) {
            File(externalMusic, "MusifyDownloads")
        } else {
            File(context.filesDir, "downloads")
        }
        chosen.apply { mkdirs() }
    }

    init {
        scope.launch {
            reconcileExistingDownloads()
        }
    }

    override fun observeDownloads(): Flow<List<DownloadRecord>> =
        downloadDao.observeAll().map { entities ->
            entities.mapNotNull { entity ->
                val track = runCatching { MusifyJson.decodeFromString<Track>(entity.trackJson) }.getOrNull()
                    ?: return@mapNotNull null
                val status = runCatching { DownloadStatus.valueOf(entity.status) }
                    .getOrElse { DownloadStatus.FAILED }
                val file = entity.localFilePath?.takeIf { it.isNotBlank() }?.let { File(it) }
                val fileValid = file != null && file.exists() && file.length() >= MIN_AUDIO_BYTES
                val effectiveStatus = if (status == DownloadStatus.DOWNLOADED && !fileValid) {
                    DownloadStatus.FAILED
                } else {
                    status
                }
                val resolvedTrack = if (effectiveStatus == DownloadStatus.DOWNLOADED && file != null) {
                    val offlineUri = "file://${file.absolutePath}"
                    track.copy(
                        sourceType = TrackSourceType.DOWNLOADED,
                        localFilePath = file.absolutePath,
                        streamUrl = offlineUri
                    )
                } else {
                    track
                }
                val mime = resolvedTrack.quality?.codec?.let { codecToMime(it) }
                DownloadRecord(
                    track = resolvedTrack,
                    status = effectiveStatus,
                    progressPercent = if (effectiveStatus == DownloadStatus.DOWNLOADED) 100 else entity.progressPercent,
                    localFilePath = if (fileValid) file.absolutePath else entity.localFilePath,
                    bytesDownloaded = if (effectiveStatus == DownloadStatus.DOWNLOADED && file != null) file.length() else entity.bytesDownloaded,
                    totalBytes = if (effectiveStatus == DownloadStatus.DOWNLOADED && file != null) file.length() else entity.totalBytes,
                    mimeType = mime,
                    errorMessage = if (status == DownloadStatus.DOWNLOADED && !fileValid) {
                        "Offline file missing — tap to download again."
                    } else {
                        entity.errorMessage
                    },
                    updatedAtMs = entity.updatedAtMs
                )
            }
        }

    override suspend fun getDownloadedTrack(trackId: String): DownloadRecord? {
        val entity = downloadDao.getById(trackId) ?: return null
        if (entity.status != DownloadStatus.DOWNLOADED.name) return null
        val path = entity.localFilePath ?: return null
        val file = File(path)
        if (!file.exists() || file.length() < MIN_AUDIO_BYTES) {
            downloadDao.upsert(
                entity.copy(
                    status = DownloadStatus.FAILED.name,
                    progressPercent = 0,
                    errorMessage = "Offline file missing — tap to download again.",
                    updatedAtMs = System.currentTimeMillis()
                )
            )
            return null
        }
        val track = runCatching { MusifyJson.decodeFromString<Track>(entity.trackJson) }.getOrNull() ?: return null
        return DownloadRecord(
            track = track.copy(
                sourceType = TrackSourceType.DOWNLOADED,
                localFilePath = file.absolutePath,
                streamUrl = file.absolutePath
            ),
            status = DownloadStatus.DOWNLOADED,
            progressPercent = 100,
            localFilePath = file.absolutePath,
            bytesDownloaded = file.length(),
            totalBytes = file.length(),
            mimeType = track.quality?.codec?.let { codecToMime(it) },
            updatedAtMs = entity.updatedAtMs
        )
    }

    override fun getStatusForTrack(track: Track, currentDownloads: List<DownloadRecord>): DownloadStatus {
        if (track.sourceType == TrackSourceType.LOCAL) return DownloadStatus.DOWNLOADED
        val existing = currentDownloads.firstOrNull { it.track.id == track.id }
        if (existing != null && existing.status != DownloadStatus.CANCELLED) {
            return existing.status
        }
        if (!track.isDownloadable || track.isPreviewOnly) {
            return DownloadStatus.UNAVAILABLE
        }
        return DownloadStatus.NOT_DOWNLOADED
    }

    override suspend fun downloadTrack(track: Track): AppResult<Unit> {
        if (track.sourceType == TrackSourceType.LOCAL) {
            return AppResult.Success(Unit)
        }
        if (activeJobs[track.id]?.isActive == true) {
            return AppResult.Success(Unit)
        }
        val existing = downloadDao.getById(track.id)
        if (existing?.status == DownloadStatus.DOWNLOADED.name &&
            !existing.localFilePath.isNullOrBlank()
        ) {
            val file = File(existing.localFilePath)
            if (file.exists() && file.length() >= MIN_AUDIO_BYTES) {
                return AppResult.Success(Unit)
            }
        }
        pauseRequestedIds.remove(track.id)

        val now = System.currentTimeMillis()
        downloadDao.upsert(
            DownloadedTrackEntity(
                trackId = track.id,
                status = DownloadStatus.RESOLVING.name,
                progressPercent = 0,
                localFilePath = null,
                bytesDownloaded = 0L,
                totalBytes = 0L,
                errorMessage = null,
                trackJson = MusifyJson.encodeToString(track),
                updatedAtMs = now
            )
        )

        val job = scope.launch {
            executeDownload(track, allowResume = false)
        }
        activeJobs[track.id] = job
        job.invokeOnCompletion { activeJobs.remove(track.id) }
        return AppResult.Success(Unit)
    }

    override suspend fun pauseDownload(trackId: String) {
        pauseRequestedIds.add(trackId)
        val running = activeJobs.remove(trackId)
        running?.cancel()
        val entity = downloadDao.getById(trackId) ?: return
        if (entity.status == DownloadStatus.DOWNLOADING.name ||
            entity.status == DownloadStatus.WAITING.name ||
            entity.status == DownloadStatus.RESOLVING.name
        ) {
            val partSize = findExistingPartFile(trackId)?.length() ?: entity.bytesDownloaded
            val pct = if (entity.totalBytes > 0L) ((partSize * 100L) / entity.totalBytes).toInt().coerceIn(0, 99) else entity.progressPercent
            downloadDao.upsert(
                entity.copy(
                    status = DownloadStatus.PAUSED.name,
                    progressPercent = pct,
                    bytesDownloaded = partSize,
                    errorMessage = null,
                    updatedAtMs = System.currentTimeMillis()
                )
            )
        }
    }

    override suspend fun resumeDownload(trackId: String): AppResult<Unit> {
        if (activeJobs[trackId]?.isActive == true) return AppResult.Success(Unit)
        val entity = downloadDao.getById(trackId)
            ?: return AppResult.Error(AppError.NotFound("Download not found."))
        val track = runCatching { MusifyJson.decodeFromString<Track>(entity.trackJson) }.getOrNull()
            ?: return AppResult.Error(AppError.Unknown("Download details unavailable."))
        pauseRequestedIds.remove(trackId)

        val partSize = findExistingPartFile(trackId)?.length() ?: entity.bytesDownloaded
        val pct = if (entity.totalBytes > 0L) ((partSize * 100L) / entity.totalBytes).toInt().coerceIn(0, 99) else entity.progressPercent
        downloadDao.upsert(
            entity.copy(
                status = DownloadStatus.WAITING.name,
                progressPercent = pct,
                bytesDownloaded = partSize,
                errorMessage = null,
                updatedAtMs = System.currentTimeMillis()
            )
        )

        val job = scope.launch {
            executeDownload(track, allowResume = true)
        }
        activeJobs[trackId] = job
        job.invokeOnCompletion { activeJobs.remove(trackId) }
        return AppResult.Success(Unit)
    }

    override suspend fun cancelDownload(trackId: String) {
        pauseRequestedIds.remove(trackId)
        activeJobs.remove(trackId)?.cancel()
        deletePartialFiles(trackId)
        downloadDao.delete(trackId)
    }

    override suspend fun retryDownload(trackId: String): AppResult<Unit> {
        val entity = downloadDao.getById(trackId)
            ?: return AppResult.Error(AppError.NotFound("Download not found."))
        val track = runCatching { MusifyJson.decodeFromString<Track>(entity.trackJson) }.getOrNull()
            ?: return AppResult.Error(AppError.Unknown("Download details unavailable."))
        return if (findExistingPartFile(trackId)?.let { it.length() > 0L } == true) {
            resumeDownload(trackId)
        } else {
            downloadTrack(track)
        }
    }

    override suspend fun retryAllFailed(): Int {
        val failed = downloadDao.getAllSnapshot().filter {
            it.status == DownloadStatus.FAILED.name || it.status == DownloadStatus.PAUSED.name
        }
        var queued = 0
        for (entity in failed) {
            if (retryDownload(entity.trackId) is AppResult.Success) {
                queued++
            }
        }
        return queued
    }

    override suspend fun verifyAllDownloads(): DownloadIntegrityReport {
        val all = downloadDao.getAllSnapshot()
        var healthy = 0
        var flagged = 0
        for (entity in all) {
            if (entity.status != DownloadStatus.DOWNLOADED.name) continue
            val file = entity.localFilePath?.takeIf { it.isNotBlank() }?.let { File(it) }
            val headerOk = file != null && file.exists() && file.length() >= MIN_AUDIO_BYTES && fileHasValidAudioHeader(file)
            if (headerOk) {
                healthy++
            } else {
                flagged++
                runCatching { file?.delete() }
                downloadDao.upsert(
                    entity.copy(
                        status = DownloadStatus.FAILED.name,
                        progressPercent = 0,
                        localFilePath = null,
                        bytesDownloaded = 0L,
                        errorMessage = "Offline file missing or corrupted — tap to re-download.",
                        updatedAtMs = System.currentTimeMillis()
                    )
                )
                runCatching { libraryRepositoryProvider?.invoke()?.removeTrackFromDownloadedPlaylist(entity.trackId) }
            }
        }
        val activeIds = all.filter {
            it.status == DownloadStatus.PAUSED.name ||
                it.status == DownloadStatus.DOWNLOADING.name ||
                it.status == DownloadStatus.WAITING.name
        }.map { Sha256.hashHex(it.trackId).take(24) }.toSet()
        var orphansRemoved = 0
        downloadsDir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".part") }
            ?.forEach { part ->
                val prefix = part.name.substringBefore('.')
                if (prefix !in activeIds && runCatching { part.delete() }.getOrDefault(false)) {
                    orphansRemoved++
                }
            }
        return DownloadIntegrityReport(
            checkedCount = healthy + flagged,
            healthyCount = healthy,
            repairedOrFlaggedCount = flagged,
            orphanTempFilesRemoved = orphansRemoved
        )
    }

    override suspend fun deleteDownload(trackId: String) {
        pauseRequestedIds.remove(trackId)
        activeJobs.remove(trackId)?.cancel()
        val entity = downloadDao.getById(trackId)
        entity?.localFilePath?.let { path ->
            runCatching { File(path).delete() }
        }
        deleteAllFilesForTrack(trackId)
        downloadDao.delete(trackId)
        libraryRepositoryProvider?.invoke()?.removeTrackFromDownloadedPlaylist(trackId)
    }

    override suspend fun getTotalDownloadedBytes(): Long {
        if (!downloadsDir.exists()) return 0L
        return downloadsDir.listFiles()
            ?.filter { it.isFile && !it.name.endsWith(".part") }
            ?.sumOf { it.length() } ?: 0L
    }

    private suspend fun executeDownload(originalTrack: Track, allowResume: Boolean) {
        val trackId = originalTrack.id
        var trackToSave = originalTrack
        var resolvedUrl = originalTrack.streamUrl

        try {
            val eligibility = DownloadEligibility.evaluate(originalTrack, System.currentTimeMillis())
            val needsResolution = eligibility != DownloadEligibility.Decision.Eligible

            if (needsResolution) {
                val resolver = sourceResolverProvider?.invoke()
                if (resolver != null) {
                    val res = resolver.resolveForPlayback(originalTrack, AudioQualityPreference.HIGH_WHEN_AVAILABLE)
                    val candidate = res.resolvedTrack
                    val isDirectHttp = !res.playbackUrl.isNullOrBlank() &&
                        (res.playbackUrl!!.startsWith("https://", ignoreCase = true) ||
                            res.playbackUrl!!.startsWith("http://", ignoreCase = true))
                    if (res.availability == PlaybackAvailability.FULL_TRACK &&
                        !res.isPreview &&
                        isDirectHttp &&
                        candidate.isDownloadable
                    ) {
                        resolvedUrl = res.playbackUrl
                        trackToSave = candidate.copy(
                            id = originalTrack.id,
                            displayTitle = originalTrack.displayTitle.ifBlank { candidate.displayTitle },
                            albumName = originalTrack.albumName ?: candidate.albumName,
                            artwork = if (originalTrack.artwork.bestForFullScreen() != null) originalTrack.artwork else candidate.artwork,
                            streamUrl = res.playbackUrl,
                            streamExpiresAtMs = res.expiresAtMs ?: candidate.streamExpiresAtMs,
                            isDownloadable = true,
                            isPreviewOnly = false
                        )
                    } else if (res.isPreview || originalTrack.isPreviewOnly) {
                        markUnavailable(
                            trackId = trackId,
                            track = originalTrack,
                            message = "Preview only — 30s promotional previews cannot be downloaded offline."
                        )
                        return
                    } else if (!candidate.isDownloadable || !originalTrack.isDownloadable) {
                        markUnavailable(
                            trackId = trackId,
                            track = originalTrack,
                            message = "This provider does not permit downloading this track."
                        )
                        return
                    } else {
                        markFailed(
                            trackId = trackId,
                            track = originalTrack,
                            message = "Couldn't reach a permitted downloadable audio file. Check your connection and retry."
                        )
                        return
                    }
                } else if (!originalTrack.isDownloadable || originalTrack.isPreviewOnly || resolvedUrl.isNullOrBlank()) {
                    markUnavailable(
                        trackId = trackId,
                        track = originalTrack,
                        message = "Offline download isn't available for this track."
                    )
                    return
                }
            }

            val finalUrl = resolvedUrl
            if (finalUrl.isNullOrBlank() || finalUrl.startsWith("content://")) {
                markUnavailable(trackId, trackToSave, "This audio file cannot be downloaded.")
                return
            }

            val availableBytes = availableStorageBytes()
            if (availableBytes in 1L until MIN_FREE_STORAGE_BYTES) {
                markFailed(trackId, trackToSave, "Not enough storage space to save this song.")
                return
            }

            val trackJson = MusifyJson.encodeToString(trackToSave)
            val hashBase = Sha256.hashHex(trackId).take(24)
            var existingPart = findExistingPartFile(trackId)
            val resumeOffset = if (allowResume && existingPart != null && existingPart.length() > 0L) {
                existingPart.length()
            } else {
                deletePartialFiles(trackId)
                0L
            }
            if (existingPart == null) {
                existingPart = File(downloadsDir, "$hashBase.bin.part")
            }

            MusifyLogger.i(
                "MusifyDownload",
                "Starting download id=$trackId resumeFrom=${resumeOffset}B url=${MusifyLogger.sanitize(finalUrl).take(100)}"
            )

            downloadHttpClient.prepareGet(finalUrl) {
                header(HttpHeaders.UserAgent, "MusifyAndroid/1.0")
                header(HttpHeaders.Accept, "*/*")
                if (resumeOffset > 0L) {
                    header(HttpHeaders.Range, "bytes=$resumeOffset-")
                }
            }.execute { response ->
                val status = response.status
                if (status == HttpStatusCode.RequestedRangeNotSatisfiable && resumeOffset > 0L) {
                    existingPart.delete()
                    executeDownload(trackToSave, allowResume = false)
                    return@execute
                }
                if (!status.isSuccess()) {
                    val resolver = sourceResolverProvider?.invoke()
                    if (status.value == 401 || status.value == 403 || status.value == 404 || status.value == 410) {
                        resolver?.markUrlRefused(trackId, finalUrl)
                    } else if (status.value == 429 || status.value == 503) {
                        resolver?.markProviderRateLimited(trackToSave.provider)
                    }
                    val friendly = when (status.value) {
                        401, 403 -> "This provider denied offline download access."
                        404, 410 -> "Audio file is no longer available from the provider."
                        429, 503 -> "Provider is busy — wait a moment and retry."
                        else -> "Server couldn't deliver this audio file (HTTP ${status.value})."
                    }
                    markFailed(trackId, trackToSave, friendly)
                    return@execute
                }

                val mime = response.contentType()?.withoutParameters()?.toString()?.lowercase().orEmpty()
                val suspiciousMime = mime.startsWith("text/") || mime.contains("json") || mime.contains("xml") || mime.contains("html")

                val isPartial = status == HttpStatusCode.PartialContent && resumeOffset > 0L
                val responseLen = response.contentLength() ?: 0L
                val totalBytes = if (isPartial && responseLen > 0L) resumeOffset + responseLen else responseLen

                if (totalBytes > 0L && availableBytes > 0L && (totalBytes - resumeOffset + 5 * 1024 * 1024L) > availableBytes) {
                    markFailed(trackId, trackToSave, "Not enough storage space to finish this download.")
                    return@execute
                }

                val ext = resolveExtension(mime, finalUrl)
                val partFile = File(downloadsDir, "$hashBase.$ext.part")
                if (existingPart.absolutePath != partFile.absolutePath && existingPart.exists()) {
                    if (isPartial) {
                        existingPart.renameTo(partFile)
                    } else {
                        existingPart.delete()
                    }
                }
                val targetFile = File(downloadsDir, "$hashBase.$ext")

                var downloaded = if (isPartial && partFile.exists()) partFile.length() else 0L
                var lastPct = if (totalBytes > 0L) ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 99) else -1
                var lastUpdateMs = 0L

                downloadDao.upsert(
                    DownloadedTrackEntity(
                        trackId = trackId,
                        status = DownloadStatus.DOWNLOADING.name,
                        progressPercent = if (totalBytes > 0L) lastPct.coerceAtLeast(0) else 0,
                        localFilePath = null,
                        bytesDownloaded = downloaded,
                        totalBytes = totalBytes,
                        errorMessage = null,
                        trackJson = trackJson,
                        updatedAtMs = System.currentTimeMillis()
                    )
                )

                val channel = response.bodyAsChannel()
                val buffer = ByteArray(16 * 1024)
                var headerChecked = downloaded > 0L

                FileOutputStream(partFile, isPartial).use { fos ->
                    while (!channel.isClosedForRead) {
                        val read = channel.readAvailable(buffer, 0, buffer.size)
                        if (read <= 0) break
                        if (!headerChecked) {
                            headerChecked = true
                            if (looksLikeHtmlOrErrorPayload(buffer, read) || (suspiciousMime && !looksLikeAudioHeader(buffer, read))) {
                                throw InvalidAudioPayloadException()
                            }
                        }
                        fos.write(buffer, 0, read)
                        downloaded += read
                        val nowMs = System.currentTimeMillis()
                        val pct = if (totalBytes > 0L) ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 99) else 0
                        if ((totalBytes > 0L && pct - lastPct >= 2) || (nowMs - lastUpdateMs >= 450L)) {
                            lastPct = pct
                            lastUpdateMs = nowMs
                            downloadDao.upsert(
                                DownloadedTrackEntity(
                                    trackId = trackId,
                                    status = DownloadStatus.DOWNLOADING.name,
                                    progressPercent = pct,
                                    localFilePath = null,
                                    bytesDownloaded = downloaded,
                                    totalBytes = totalBytes,
                                    errorMessage = null,
                                    trackJson = trackJson,
                                    updatedAtMs = nowMs
                                )
                            )
                        }
                    }
                    fos.fd.sync()
                }

                val actualLen = partFile.length()
                if (actualLen < MIN_AUDIO_BYTES) {
                    partFile.delete()
                    markFailed(trackId, trackToSave, "Downloaded file was incomplete. Tap to retry.")
                    return@execute
                }
                if (totalBytes > 0L && actualLen < totalBytes) {
                    sourceResolverProvider?.invoke()?.markUrlRefused(trackId, finalUrl)
                    throw IOException("Incomplete download stream ($actualLen / $totalBytes bytes)")
                }

                if (targetFile.exists()) targetFile.delete()
                if (!partFile.renameTo(targetFile)) {
                    partFile.copyTo(targetFile, overwrite = true)
                    partFile.delete()
                }
                deletePartialFiles(trackId)

                val offlineUri = "file://${targetFile.absolutePath}"
                val verifiedTrack = trackToSave.copy(
                    sourceType = TrackSourceType.DOWNLOADED,
                    localFilePath = targetFile.absolutePath,
                    streamUrl = offlineUri,
                    isDownloadable = true,
                    isPreviewOnly = false,
                    quality = trackToSave.quality?.copy(
                        codec = ext.uppercase(),
                        isVerified = true,
                        label = "Offline · ${ext.uppercase()}"
                    )
                )
                downloadDao.upsert(
                    DownloadedTrackEntity(
                        trackId = trackId,
                        status = DownloadStatus.DOWNLOADED.name,
                        progressPercent = 100,
                        localFilePath = targetFile.absolutePath,
                        bytesDownloaded = targetFile.length(),
                        totalBytes = targetFile.length(),
                        errorMessage = null,
                        trackJson = MusifyJson.encodeToString(verifiedTrack),
                        updatedAtMs = System.currentTimeMillis()
                    )
                )
                runCatching {
                    libraryRepositoryProvider?.invoke()?.prependTrackToDownloadedPlaylist(verifiedTrack)
                }
                MusifyLogger.i(
                    "MusifyDownload",
                    "Download completed id=$trackId file=${targetFile.name} bytes=${targetFile.length()} mime=${mime.ifBlank { ext }}"
                )
            }
        } catch (ce: CancellationException) {
            if (pauseRequestedIds.remove(trackId)) {
                val partLen = findExistingPartFile(trackId)?.length() ?: 0L
                val existing = downloadDao.getById(trackId)
                val total = existing?.totalBytes ?: 0L
                val pct = if (total > 0L) ((partLen * 100L) / total).toInt().coerceIn(0, 99) else (existing?.progressPercent ?: 0)
                downloadDao.upsert(
                    DownloadedTrackEntity(
                        trackId = trackId,
                        status = DownloadStatus.PAUSED.name,
                        progressPercent = pct,
                        localFilePath = null,
                        bytesDownloaded = partLen,
                        totalBytes = total,
                        errorMessage = null,
                        trackJson = existing?.trackJson ?: MusifyJson.encodeToString(trackToSave),
                        updatedAtMs = System.currentTimeMillis()
                    )
                )
            }
            throw ce
        } catch (_: InvalidAudioPayloadException) {
            deletePartialFiles(trackId)
            markFailed(trackId, trackToSave, "Provider returned an invalid audio file.")
        } catch (e: UnknownHostException) {
            MusifyLogger.w("MusifyDownload", "Offline during download id=$trackId: ${e.message}")
            markPausedOrFailedOnNetwork(trackId, trackToSave, "No internet connection — reconnect and retry.")
        } catch (e: IOException) {
            MusifyLogger.w("MusifyDownload", "IO error during download id=$trackId: ${e.message}")
            val friendly = if (e.message?.contains("ENOSPC", ignoreCase = true) == true) {
                "Not enough storage space to save this song."
            } else {
                "Connection interrupted — tap to resume."
            }
            markPausedOrFailedOnNetwork(trackId, trackToSave, friendly)
        } catch (e: Throwable) {
            MusifyLogger.w("MusifyDownload", "Download failed id=$trackId: ${e.message}")
            markPausedOrFailedOnNetwork(trackId, trackToSave, "Couldn't complete download — tap to retry.")
        }
    }

    private suspend fun reconcileExistingDownloads() {
        runCatching {
            val all = downloadDao.getAllSnapshot()
            for (entity in all) {
                when (entity.status) {
                    DownloadStatus.DOWNLOADING.name,
                    DownloadStatus.WAITING.name,
                    DownloadStatus.RESOLVING.name -> {
                        val partLen = findExistingPartFile(entity.trackId)?.length() ?: 0L
                        val newStatus = if (partLen > 0L) DownloadStatus.PAUSED.name else DownloadStatus.FAILED.name
                        val msg = if (partLen > 0L) "Paused after restart — tap to resume." else "Interrupted — tap to retry."
                        downloadDao.upsert(
                            entity.copy(
                                status = newStatus,
                                bytesDownloaded = partLen,
                                errorMessage = msg,
                                updatedAtMs = System.currentTimeMillis()
                            )
                        )
                    }
                    DownloadStatus.DOWNLOADED.name -> {
                        val f = entity.localFilePath?.let { File(it) }
                        if (f == null || !f.exists() || f.length() < MIN_AUDIO_BYTES) {
                            downloadDao.upsert(
                                entity.copy(
                                    status = DownloadStatus.FAILED.name,
                                    progressPercent = 0,
                                    errorMessage = "Offline file missing — tap to download again.",
                                    updatedAtMs = System.currentTimeMillis()
                                )
                            )
                        }
                    }
                }
            }
        }
    }

    private suspend fun markUnavailable(trackId: String, track: Track, message: String) {
        downloadDao.upsert(
            DownloadedTrackEntity(
                trackId = trackId,
                status = DownloadStatus.UNAVAILABLE.name,
                progressPercent = 0,
                localFilePath = null,
                bytesDownloaded = 0L,
                totalBytes = 0L,
                errorMessage = message,
                trackJson = MusifyJson.encodeToString(track),
                updatedAtMs = System.currentTimeMillis()
            )
        )
    }

    private suspend fun markFailed(trackId: String, track: Track, message: String) {
        downloadDao.upsert(
            DownloadedTrackEntity(
                trackId = trackId,
                status = DownloadStatus.FAILED.name,
                progressPercent = 0,
                localFilePath = null,
                bytesDownloaded = 0L,
                totalBytes = 0L,
                errorMessage = message,
                trackJson = MusifyJson.encodeToString(track),
                updatedAtMs = System.currentTimeMillis()
            )
        )
    }

    private suspend fun markPausedOrFailedOnNetwork(trackId: String, track: Track, message: String) {
        val partLen = findExistingPartFile(trackId)?.length() ?: 0L
        val existing = downloadDao.getById(trackId)
        val total = existing?.totalBytes ?: 0L
        val status = if (partLen > 0L) DownloadStatus.PAUSED.name else DownloadStatus.FAILED.name
        val pct = if (total > 0L && partLen > 0L) ((partLen * 100L) / total).toInt().coerceIn(0, 99) else 0
        downloadDao.upsert(
            DownloadedTrackEntity(
                trackId = trackId,
                status = status,
                progressPercent = pct,
                localFilePath = null,
                bytesDownloaded = partLen,
                totalBytes = total,
                errorMessage = message,
                trackJson = MusifyJson.encodeToString(track),
                updatedAtMs = System.currentTimeMillis()
            )
        )
    }

    private fun availableStorageBytes(): Long = runCatching {
        StatFs(downloadsDir.absolutePath).availableBytes
    }.getOrDefault(-1L)

    private fun findExistingPartFile(trackId: String): File? {
        val prefix = Sha256.hashHex(trackId).take(24)
        return downloadsDir.listFiles()?.firstOrNull {
            it.isFile && it.name.startsWith("$prefix.") && it.name.endsWith(".part")
        }
    }

    private fun deletePartialFiles(trackId: String) {
        val prefix = Sha256.hashHex(trackId).take(24)
        downloadsDir.listFiles()?.filter {
            it.isFile && it.name.startsWith("$prefix.") && it.name.endsWith(".part")
        }?.forEach { runCatching { it.delete() } }
    }

    private fun deleteAllFilesForTrack(trackId: String) {
        val prefix = Sha256.hashHex(trackId).take(24)
        downloadsDir.listFiles()?.filter {
            it.isFile && it.name.startsWith("$prefix.")
        }?.forEach { runCatching { it.delete() } }
    }

    private fun resolveExtension(mime: String, url: String): String = when {
        mime.contains("flac") -> "flac"
        mime.contains("ogg") -> "ogg"
        mime.contains("opus") -> "opus"
        mime.contains("wav") -> "wav"
        mime.contains("mp4") || mime.contains("m4a") || mime.contains("aac") -> "m4a"
        mime.contains("mpeg") || mime.contains("mp3") -> "mp3"
        url.substringBefore('?').endsWith(".flac", ignoreCase = true) -> "flac"
        url.substringBefore('?').endsWith(".m4a", ignoreCase = true) -> "m4a"
        url.substringBefore('?').endsWith(".ogg", ignoreCase = true) -> "ogg"
        url.substringBefore('?').endsWith(".wav", ignoreCase = true) -> "wav"
        else -> "mp3"
    }

    private fun codecToMime(codec: String): String? = when (codec.uppercase()) {
        "MP3" -> "audio/mpeg"
        "M4A", "AAC" -> "audio/mp4"
        "FLAC" -> "audio/flac"
        "OGG" -> "audio/ogg"
        "OPUS" -> "audio/opus"
        "WAV" -> "audio/wav"
        else -> null
    }

    private fun fileHasValidAudioHeader(file: File): Boolean = runCatching {
        val buf = ByteArray(16)
        val read = file.inputStream().use { it.read(buf) }
        read >= 4 && !looksLikeHtmlOrErrorPayload(buf, read) && looksLikeAudioHeader(buf, read)
    }.getOrDefault(false)

    private fun looksLikeAudioHeader(buffer: ByteArray, length: Int): Boolean {
        if (length < 4) return false
        val b0 = buffer[0].toInt() and 0xFF
        val b1 = buffer[1].toInt() and 0xFF
        val b2 = buffer[2].toInt() and 0xFF
        val b3 = buffer[3].toInt() and 0xFF
        // ID3 (MP3), MP3 frame sync, fLaC, OggS, RIFF (WAV), or MP4/M4A ftyp box
        val isId3 = b0 == 'I'.code && b1 == 'D'.code && b2 == '3'.code
        val isMp3Sync = b0 == 0xFF && (b1 and 0xE0) == 0xE0
        val isFlac = b0 == 'f'.code && b1 == 'L'.code && b2 == 'a'.code && b3 == 'C'.code
        val isOgg = b0 == 'O'.code && b1 == 'g'.code && b2 == 'g'.code && b3 == 'S'.code
        val isRiff = b0 == 'R'.code && b1 == 'I'.code && b2 == 'F'.code && b3 == 'F'.code
        val isFtyp = length >= 8 && buffer[4].toInt() == 'f'.code && buffer[5].toInt() == 't'.code && buffer[6].toInt() == 'y'.code && buffer[7].toInt() == 'p'.code
        return isId3 || isMp3Sync || isFlac || isOgg || isRiff || isFtyp
    }

    private fun looksLikeHtmlOrErrorPayload(buffer: ByteArray, length: Int): Boolean {
        val head = buffer.decodeToString(0, length.coerceAtMost(64)).trimStart().lowercase()
        return head.startsWith("<!doctype") ||
            head.startsWith("<html") ||
            head.startsWith("<?xml") ||
            (head.startsWith("{\"error") || head.startsWith("{\"message"))
    }

    private class InvalidAudioPayloadException : Exception()

    private companion object {
        const val MIN_AUDIO_BYTES = 1_024L
        const val MIN_FREE_STORAGE_BYTES = 20L * 1024L * 1024L
    }
}
