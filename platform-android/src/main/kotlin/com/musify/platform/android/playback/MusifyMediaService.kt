package com.musify.platform.android.playback

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes as PlatformAudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DecoderCounters
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.SilenceSkippingAudioProcessor
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.IOException
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

@OptIn(UnstableApi::class)
class MusifyMediaService : MediaSessionService() {

    companion object {
        private const val TAG = "MusifyMediaService"
        private const val NOTIFICATION_CHANNEL_ID = "musify_playback"
        const val ACTION_SET_CROSSFADE = "com.musify.action.SET_CROSSFADE"
        const val ACTION_SET_USER_VOLUME = "com.musify.action.SET_USER_VOLUME"
        const val ACTION_CANCEL_CROSSFADE = "com.musify.action.CANCEL_CROSSFADE"
        const val ACTION_SET_SKIP_SILENCE = "com.musify.action.SET_SKIP_SILENCE"
        const val ARG_SECONDS = "seconds"
        const val ARG_VOLUME = "volume"
        const val ARG_ENABLED = "enabled"

        fun sanitizeUriForLog(rawUri: String?): String {
            if (rawUri.isNullOrBlank()) return "<empty>"
            val idx = rawUri.indexOf('?')
            return if (idx >= 0) "${rawUri.substring(0, idx)}?<redacted>" else rawUri
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var audioManager: AudioManager
    private lateinit var musicAttributes: AudioAttributes
    private var focusRequest: AudioFocusRequest? = null
    private var hasAudioFocus: Boolean = false
    private var resumeOnFocusGain: Boolean = false

    private lateinit var primaryPlayer: ExoPlayer
    private lateinit var secondaryPlayer: ExoPlayer
    private var mediaSession: MediaSession? = null

    private var crossfadeSeconds: Int = 0
    private var skipSilenceEnabled: Boolean = true
    private var userVolume: Float = 1.0f
    private var duckMultiplier: Float = 1.0f

    private var monitorJob: Job? = null
    private var fadeJob: Job? = null
    private var preparedForNextIndex: Int = C.INDEX_UNSET
    private var preparedForSourceIndex: Int = C.INDEX_UNSET
    private var isCrossfading: Boolean = false
    private var noisyReceiverRegistered: Boolean = false

    private fun effectiveVolume(): Float = (userVolume * duckMultiplier).coerceIn(0f, 1f)

    private val audioFocusChangeListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                Log.i(TAG, "AudioFocus GAIN -> restoring volume=${effectiveVolume()}, resume=$resumeOnFocusGain")
                hasAudioFocus = true
                duckMultiplier = 1.0f
                if (::primaryPlayer.isInitialized && !isCrossfading) {
                    primaryPlayer.volume = effectiveVolume()
                }
                if (resumeOnFocusGain && ::primaryPlayer.isInitialized) {
                    resumeOnFocusGain = false
                    primaryPlayer.play()
                }
            }
            AudioManager.AUDIOFOCUS_LOSS -> {
                Log.w(TAG, "AudioFocus LOSS -> pausing playback and canceling crossfade")
                hasAudioFocus = false
                resumeOnFocusGain = false
                cancelActiveCrossfade(resetSecondary = true)
                if (::primaryPlayer.isInitialized) {
                    primaryPlayer.pause()
                }
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                Log.i(TAG, "AudioFocus LOSS_TRANSIENT -> pausing temporarily")
                val wasPlaying = ::primaryPlayer.isInitialized && primaryPlayer.isPlaying
                resumeOnFocusGain = wasPlaying
                cancelActiveCrossfade(resetSecondary = true)
                if (::primaryPlayer.isInitialized && wasPlaying) {
                    primaryPlayer.pause()
                }
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                Log.i(TAG, "AudioFocus LOSS_TRANSIENT_CAN_DUCK -> ducking output volume")
                duckMultiplier = 0.25f
                if (::primaryPlayer.isInitialized && !isCrossfading) {
                    primaryPlayer.volume = effectiveVolume()
                }
            }
        }
    }

    private val becomingNoisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                Log.i(TAG, "Audio becoming noisy (headset/BT disconnected) -> pausing playback")
                resumeOnFocusGain = false
                cancelActiveCrossfade(resetSecondary = true)
                if (::primaryPlayer.isInitialized && primaryPlayer.isPlaying) {
                    primaryPlayer.pause()
                }
            }
        }
    }

    private val audioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
            logActiveOutputDevices("Audio output device added", addedDevices)
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            logActiveOutputDevices("Audio output device removed", removedDevices)
        }
    }

    override fun onCreate() {
        super.onCreate()
        audioManager = getSystemService(AUDIO_SERVICE) as AudioManager

        musicAttributes = AudioAttributes.Builder()
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .setUsage(C.USAGE_MEDIA)
            .build()

        // Service owns a single AudioFocusRequest across both dual-crossfade players so switching
        // primary <-> secondary never drops OS audio focus or mutes the incoming stream.
        primaryPlayer = buildPlayer("Primary")
        secondaryPlayer = buildPlayer("Secondary")
        secondaryPlayer.volume = 0f
        primaryPlayer.volume = effectiveVolume()
        attachPrimaryListener(primaryPlayer)

        registerAudioRouteObservers()
        logActiveOutputDevices("Initial output routes", audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS))

        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)?.apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val sessionActivity = launchIntent?.let {
            PendingIntent.getActivity(
                this,
                0,
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        val callback = object : MediaSession.Callback {
            override fun onConnect(
                session: MediaSession,
                controller: MediaSession.ControllerInfo
            ): MediaSession.ConnectionResult {
                val isInternalCaller = controller.packageName == packageName
                val builder = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
                if (isInternalCaller) {
                    builder
                        .add(SessionCommand(ACTION_SET_CROSSFADE, Bundle.EMPTY))
                        .add(SessionCommand(ACTION_SET_USER_VOLUME, Bundle.EMPTY))
                        .add(SessionCommand(ACTION_CANCEL_CROSSFADE, Bundle.EMPTY))
                        .add(SessionCommand(ACTION_SET_SKIP_SILENCE, Bundle.EMPTY))
                }
                return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                    .setAvailableSessionCommands(builder.build())
                    .build()
            }

            override fun onCustomCommand(
                session: MediaSession,
                controller: MediaSession.ControllerInfo,
                customCommand: SessionCommand,
                args: Bundle
            ): ListenableFuture<SessionResult> {
                // Only our own app process may mutate internal playback parameters
                if (controller.packageName != packageName) {
                    Log.w(TAG, "Blocked unauthorized custom command ${customCommand.customAction} from ${controller.packageName}")
                    return Futures.immediateFuture(SessionResult(SessionError.ERROR_PERMISSION_DENIED))
                }
                when (customCommand.customAction) {
                    ACTION_SET_CROSSFADE -> {
                        val secs = args.getInt(ARG_SECONDS, 0).coerceIn(0, 12)
                        crossfadeSeconds = secs
                        Log.i(TAG, "Crossfade configured to ${secs}s")
                        if (secs == 0 || primaryPlayer.repeatMode == Player.REPEAT_MODE_ONE) {
                            cancelActiveCrossfade(resetSecondary = true)
                        } else {
                            ensureMonitorRunning()
                        }
                    }
                    ACTION_SET_SKIP_SILENCE -> {
                        val enabled = args.getBoolean(ARG_ENABLED, true)
                        skipSilenceEnabled = enabled
                        primaryPlayer.skipSilenceEnabled = enabled
                        secondaryPlayer.skipSilenceEnabled = enabled
                        Log.i(TAG, "Conservative silence skipping set to $enabled")
                    }
                    ACTION_SET_USER_VOLUME -> {
                        userVolume = args.getFloat(ARG_VOLUME, 1.0f).coerceIn(0f, 1f)
                        Log.i(TAG, "User volume set to $userVolume (effective=${effectiveVolume()})")
                        if (!isCrossfading) {
                            primaryPlayer.volume = effectiveVolume()
                        }
                    }
                    ACTION_CANCEL_CROSSFADE -> {
                        cancelActiveCrossfade(resetSecondary = true)
                    }
                }
                return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
        }

        ensurePlaybackNotificationChannel()
        setMediaNotificationProvider(
            DefaultMediaNotificationProvider.Builder(this)
                .setChannelId(NOTIFICATION_CHANNEL_ID)
                .build()
        )

        val sessionBuilder = MediaSession.Builder(this, primaryPlayer)
            .setCallback(callback)
            .setBitmapLoader(MusifyBitmapLoader(this))
        if (sessionActivity != null) {
            sessionBuilder.setSessionActivity(sessionActivity)
        }

        mediaSession = sessionBuilder.build()
        Log.i(TAG, "MusifyMediaService created (streamMusicVol=${audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)}/${audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)})")
    }

    private fun ensurePlaybackNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (nm.getNotificationChannel(NOTIFICATION_CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    NOTIFICATION_CHANNEL_ID,
                    "Music Playback",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Active audio playback controls and artwork"
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                    setShowBadge(false)
                }
                nm.createNotificationChannel(channel)
            }
        }
    }

    private fun buildPlayer(role: String): ExoPlayer {
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ 15_000,
                /* maxBufferMs = */ 50_000,
                /* bufferForPlaybackMs = */ 600,
                /* bufferForPlaybackAfterRebufferMs = */ 1_500
            )
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        val httpDataSourceFactory = DefaultHttpDataSource.Factory()
            .setUserAgent("MusifyAndroid/1.0")
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(25_000)
            .setAllowCrossProtocolRedirects(true)
            .setKeepPostFor302Redirects(true)
            .setDefaultRequestProperties(mapOf("Accept" to "*/*"))

        val dataSourceFactory = MusifyCacheProvider.buildCachingDataSourceFactory(
            context = this,
            httpDataSourceFactory = httpDataSourceFactory
        )
        val extractorsFactory = DefaultExtractorsFactory()
            .setConstantBitrateSeekingEnabled(true)

        // Conservative dead-silence processor: trims only >1.2s of near-digital silence (<-39 dBFS)
        // while keeping a 350ms breath cushion so quiet intros, soft vocals, and acoustic endings stay intact.
        val renderersFactory = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): AudioSink {
                val silenceProcessor = SilenceSkippingAudioProcessor(
                    /* minimumSilenceDurationUs = */ 1_200_000L,
                    /* silenceRetentionRatio = */ 0.25f,
                    /* maxSilenceToKeepDurationUs = */ 350_000L,
                    /* minVolumeToKeepPercentageWhenMuting = */ 10,
                    /* silenceThresholdLevel = */ 384.toShort()
                )
                return DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioOutputPlaybackParameters(enableAudioTrackPlaybackParams)
                    .setAudioProcessorChain(
                        DefaultAudioSink.DefaultAudioProcessorChain(
                            emptyArray(),
                            silenceProcessor,
                            SonicAudioProcessor()
                        )
                    )
                    .build()
            }
        }

        val player = ExoPlayer.Builder(this, renderersFactory)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory, extractorsFactory))
            .setLoadControl(loadControl)
            .setAudioAttributes(musicAttributes, /* handleAudioFocus = */ false)
            .setHandleAudioBecomingNoisy(false)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setMaxSeekToPreviousPositionMs(3_000L)
            .build()

        player.skipSilenceEnabled = skipSilenceEnabled
        player.addAnalyticsListener(createDiagnosticsListener(role))
        Log.i(TAG, "Initialized ExoPlayer[$role] audioSessionId=${player.audioSessionId} skipSilence=$skipSilenceEnabled")
        return player
    }

    private fun createDiagnosticsListener(role: String): AnalyticsListener = object : AnalyticsListener {
        override fun onAudioSessionIdChanged(eventTime: AnalyticsListener.EventTime, audioSessionId: Int) {
            Log.i(TAG, "[$role] AudioSession created/changed: id=$audioSessionId")
        }

        override fun onAudioEnabled(eventTime: AnalyticsListener.EventTime, decoderCounters: DecoderCounters) {
            Log.i(TAG, "[$role] Audio renderer enabled")
        }

        override fun onAudioDecoderInitialized(
            eventTime: AnalyticsListener.EventTime,
            decoderName: String,
            initializedTimestampMs: Long,
            initializationDurationMs: Long
        ) {
            Log.i(TAG, "[$role] Audio decoder initialized: $decoderName (${initializationDurationMs}ms)")
        }

        override fun onAudioInputFormatChanged(
            eventTime: AnalyticsListener.EventTime,
            format: Format,
            decoderReuseEvaluation: androidx.media3.exoplayer.DecoderReuseEvaluation?
        ) {
            Log.i(
                TAG,
                "[$role] Audio format: mime=${format.sampleMimeType} sr=${format.sampleRate}Hz ch=${format.channelCount} bitrate=${format.bitrate}"
            )
        }

        override fun onAudioTrackInitialized(
            eventTime: AnalyticsListener.EventTime,
            audioTrackConfig: AudioSink.AudioTrackConfig
        ) {
            Log.i(
                TAG,
                "[$role] AudioTrack ready: sr=${audioTrackConfig.sampleRate} encoding=${audioTrackConfig.encoding} chCfg=${audioTrackConfig.channelConfig} offload=${audioTrackConfig.offload}"
            )
        }

        override fun onTracksChanged(eventTime: AnalyticsListener.EventTime, tracks: Tracks) {
            val audioSelected = tracks.isTypeSelected(C.TRACK_TYPE_AUDIO)
            Log.i(TAG, "[$role] Tracks changed: audioTrackSelected=$audioSelected groups=${tracks.groups.size}")
        }

        override fun onAudioUnderrun(
            eventTime: AnalyticsListener.EventTime,
            bufferSize: Int,
            bufferSizeMs: Long,
            elapsedSinceLastFeedMs: Long
        ) {
            Log.w(TAG, "[$role] AudioTrack underrun: buf=${bufferSize}B (${bufferSizeMs}ms) gap=${elapsedSinceLastFeedMs}ms")
        }

        override fun onAudioSinkError(eventTime: AnalyticsListener.EventTime, audioSinkError: Exception) {
            Log.e(TAG, "[$role] AudioSink error: ${audioSinkError.message}", audioSinkError)
        }

        override fun onLoadError(
            eventTime: AnalyticsListener.EventTime,
            loadEventInfo: LoadEventInfo,
            mediaLoadData: MediaLoadData,
            error: IOException,
            wasCanceled: Boolean
        ) {
            if (!wasCanceled) {
                Log.w(TAG, "[$role] Stream load error (${sanitizeUriForLog(loadEventInfo.uri.toString())}): ${error.message}")
            }
        }
    }

    private fun ensureAudioFocus(): Boolean {
        if (hasAudioFocus) return true
        val result = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val attrs = PlatformAudioAttributes.Builder()
                .setUsage(PlatformAudioAttributes.USAGE_MEDIA)
                .setContentType(PlatformAudioAttributes.CONTENT_TYPE_MUSIC)
                .build()
            val req = focusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(attrs)
                .setAcceptsDelayedFocusGain(false)
                .setWillPauseWhenDucked(false)
                .setOnAudioFocusChangeListener(audioFocusChangeListener)
                .build()
                .also { focusRequest = it }
            audioManager.requestAudioFocus(req)
        } else {
            @Suppress("DEPRECATION")
            audioManager.requestAudioFocus(
                audioFocusChangeListener,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN
            )
        }
        hasAudioFocus = (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        Log.i(TAG, "Requested AUDIOFOCUS_GAIN -> granted=$hasAudioFocus (result=$result)")
        return hasAudioFocus
    }

    private fun abandonAudioFocus() {
        hasAudioFocus = false
        resumeOnFocusGain = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        } else {
            @Suppress("DEPRECATION")
            audioManager.abandonAudioFocus(audioFocusChangeListener)
        }
    }

    private val primaryListener = object : Player.Listener {
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (playWhenReady && !ensureAudioFocus()) {
                Log.w(TAG, "Audio focus denied -> pausing primary player")
                primaryPlayer.pause()
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            val stateName = when (playbackState) {
                Player.STATE_IDLE -> "IDLE"
                Player.STATE_BUFFERING -> "BUFFERING"
                Player.STATE_READY -> "READY"
                Player.STATE_ENDED -> "ENDED"
                else -> playbackState.toString()
            }
            Log.i(TAG, "Primary state=$stateName isPlaying=${primaryPlayer.isPlaying} vol=${primaryPlayer.volume} pos=${primaryPlayer.currentPosition}/${primaryPlayer.duration}")
            if (playbackState == Player.STATE_BUFFERING && isCrossfading) {
                // Keep playback safe; avoid fading out if network buffered mid-track
                Log.w(TAG, "Primary buffering during active crossfade -> preserving outgoing stream")
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) {
                ensureAudioFocus()
                if (!isCrossfading) {
                    primaryPlayer.volume = effectiveVolume()
                }
                if (crossfadeSeconds > 0) {
                    ensureMonitorRunning()
                }
            } else if (isCrossfading) {
                cancelActiveCrossfade(resetSecondary = true)
            }
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int
        ) {
            if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                cancelActiveCrossfade(resetSecondary = true)
            }
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            Log.i(TAG, "Primary repeatMode changed -> $repeatMode")
            if (repeatMode == Player.REPEAT_MODE_ONE) {
                // Repeat-One must replay the exact same track cleanly via ExoPlayer without crossfade swap
                cancelActiveCrossfade(resetSecondary = true)
            } else if (::secondaryPlayer.isInitialized && preparedForNextIndex != C.INDEX_UNSET) {
                // Reset stale pre-prepared next-track index when repeat mode changes
                cancelActiveCrossfade(resetSecondary = true)
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val uri = mediaItem?.localConfiguration?.uri?.toString()
            Log.i(TAG, "MediaItem transition reason=$reason title='${mediaItem?.mediaMetadata?.title}' uri=${sanitizeUriForLog(uri)}")
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK ||
                reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED ||
                reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT
            ) {
                cancelActiveCrossfade(resetSecondary = true)
            }
            if (!isCrossfading) {
                primaryPlayer.volume = effectiveVolume()
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            Log.e(TAG, "Primary player error code=${error.errorCodeName}: ${error.message}", error)
            if (isCrossfading) {
                cancelActiveCrossfade(resetSecondary = true)
            }
        }
    }

    private fun attachPrimaryListener(player: ExoPlayer) {
        player.removeListener(primaryListener)
        player.addListener(primaryListener)
    }

    private fun ensureMonitorRunning() {
        if (monitorJob?.isActive == true) return
        monitorJob = serviceScope.launch {
            while (isActive) {
                delay(50L)
                evaluateCrossfadeWindow()
            }
        }
    }

    private fun evaluateCrossfadeWindow() {
        val cfSecs = crossfadeSeconds
        if (cfSecs <= 0 || isCrossfading) return
        if (!primaryPlayer.isPlaying || primaryPlayer.playbackState != Player.STATE_READY) return
        // Never hijack Repeat-One with dual-player crossfade; ExoPlayer natively loops cleanly from 0:00
        if (primaryPlayer.repeatMode == Player.REPEAT_MODE_ONE) return

        val duration = primaryPlayer.duration
        if (duration == C.TIME_UNSET || duration <= 0L) return

        val currentIdx = primaryPlayer.currentMediaItemIndex
        val nextIdx = resolveNextTrackIndex(primaryPlayer)
        if (nextIdx == C.INDEX_UNSET) return

        val requestedMs = cfSecs.coerceIn(0, 12) * 1000L
        if (duration < requestedMs * 2L) return
        val effectiveFadeMs = requestedMs

        val remainingMs = (duration - primaryPlayer.currentPosition).coerceAtLeast(0L)

        // Pre-prepare standby deck 4s ahead of the crossfade window so overlap starts at 0ms lag
        val prepareLeadMs = effectiveFadeMs + 4_000L
        if (remainingMs <= prepareLeadMs &&
            (preparedForNextIndex != nextIdx || preparedForSourceIndex != currentIdx)
        ) {
            prePrepareSecondary(sourceIndex = currentIdx, nextIndex = nextIdx)
        }

        if (remainingMs in 150L..effectiveFadeMs &&
            preparedForNextIndex == nextIdx &&
            preparedForSourceIndex == currentIdx &&
            secondaryPlayer.playbackState != Player.STATE_IDLE &&
            secondaryPlayer.playerError == null
        ) {
            startCrossfadeTransition(
                nextIndex = nextIdx,
                fadeDurationMs = remainingMs.coerceAtMost(effectiveFadeMs).coerceAtLeast(600L)
            )
        }
    }

    private fun resolveNextTrackIndex(player: ExoPlayer): Int {
        if (player.mediaItemCount == 0 || player.repeatMode == Player.REPEAT_MODE_ONE) return C.INDEX_UNSET
        return player.nextMediaItemIndex
    }

    private fun prePrepareSecondary(sourceIndex: Int, nextIndex: Int) {
        val items = snapshotMediaItems(primaryPlayer)
        if (nextIndex !in items.indices) return
        preparedForSourceIndex = sourceIndex
        preparedForNextIndex = nextIndex
        secondaryPlayer.setMediaItems(items, nextIndex, 0L)
        secondaryPlayer.shuffleModeEnabled = primaryPlayer.shuffleModeEnabled
        secondaryPlayer.repeatMode = primaryPlayer.repeatMode
        secondaryPlayer.volume = 0f
        secondaryPlayer.playWhenReady = false
        secondaryPlayer.prepare()
        Log.i(TAG, "Crossfade pre-prepared secondary player at queueIdx=$nextIndex ('${items[nextIndex].mediaMetadata.title}')")
    }

    private fun snapshotMediaItems(player: ExoPlayer): List<MediaItem> {
        val count = player.mediaItemCount
        if (count <= 0) return emptyList()
        return List(count) { idx -> player.getMediaItemAt(idx) }
    }

    private fun startCrossfadeTransition(nextIndex: Int, fadeDurationMs: Long) {
        if (isCrossfading) return
        if (!ensureAudioFocus()) return
        isCrossfading = true
        fadeJob?.cancel()
        val outgoingDeck = primaryPlayer
        val incomingDeck = secondaryPlayer
        var handedOff = false
        Log.i(TAG, "Starting dual-deck crossfade (${fadeDurationMs}ms) to queueIdx=$nextIndex")
        fadeJob = serviceScope.launch {
            incomingDeck.volume = 0f
            incomingDeck.play()

            var warmupWaitedMs = 0L
            while (incomingDeck.playbackState == Player.STATE_BUFFERING &&
                warmupWaitedMs < 1_500L &&
                isActive &&
                isCrossfading
            ) {
                delay(40L)
                warmupWaitedMs += 40L
            }

            if (!isActive || !isCrossfading) return@launch
            if (incomingDeck.playerError != null || incomingDeck.playbackState != Player.STATE_READY) {
                Log.w(TAG, "Crossfade aborted because standby deck is not ready (state=${incomingDeck.playbackState})")
                cancelActiveCrossfade(resetSecondary = true)
                return@launch
            }

            val stepMs = 40L
            val actualFadeMs = (fadeDurationMs - warmupWaitedMs).coerceAtLeast(600L)
            val steps = (actualFadeMs / stepMs).toInt().coerceAtLeast(12)

            for (step in 1..steps) {
                if (!isActive || !isCrossfading) {
                    cancelActiveCrossfade(resetSecondary = true)
                    return@launch
                }
                val activeRunning = if (handedOff) incomingDeck.isPlaying else outgoingDeck.isPlaying
                if (!activeRunning && step < steps) {
                    cancelActiveCrossfade(resetSecondary = true)
                    return@launch
                }
                val progress = (step.toFloat() / steps.toFloat()).coerceIn(0f, 1f)
                // Equal-power curve preserves constant perceived acoustic energy during overlap
                val outgoingGain = cos(progress * (PI / 2.0)).toFloat()
                val incomingGain = sin(progress * (PI / 2.0)).toFloat()
                val base = effectiveVolume()
                outgoingDeck.volume = (base * outgoingGain).coerceIn(0f, 1f)
                incomingDeck.volume = (base * incomingGain).coerceIn(0f, 1f)

                // Promote incoming deck to MediaSession at midpoint so metadata/artwork update during overlap
                // while the outgoing deck finishes fading cleanly to silence.
                if (!handedOff && progress >= 0.5f) {
                    handedOff = true
                    promoteSessionToIncoming(outgoing = outgoingDeck, incoming = incomingDeck)
                }
                delay(stepMs)
            }

            if (!isActive || !isCrossfading) return@launch
            if (!handedOff) {
                promoteSessionToIncoming(outgoing = outgoingDeck, incoming = incomingDeck)
            }
            finishCrossfadeOutgoing(outgoing = outgoingDeck, incoming = incomingDeck)
        }
    }

    private fun promoteSessionToIncoming(outgoing: ExoPlayer, incoming: ExoPlayer) {
        if (outgoing.repeatMode == Player.REPEAT_MODE_ONE) {
            cancelActiveCrossfade(resetSecondary = true)
            return
        }
        val preservedRepeat = outgoing.repeatMode
        val preservedShuffle = outgoing.shuffleModeEnabled

        outgoing.removeListener(primaryListener)
        incoming.repeatMode = preservedRepeat
        incoming.shuffleModeEnabled = preservedShuffle
        incoming.skipSilenceEnabled = skipSilenceEnabled
        attachPrimaryListener(incoming)

        primaryPlayer = incoming
        secondaryPlayer = outgoing
        mediaSession?.player = primaryPlayer
        Log.i(TAG, "Crossfade handoff -> active deck idx=${primaryPlayer.currentMediaItemIndex} (outgoing tail fading)")
    }

    private fun finishCrossfadeOutgoing(outgoing: ExoPlayer, incoming: ExoPlayer) {
        outgoing.volume = 0f
        outgoing.pause()
        outgoing.stop()
        outgoing.clearMediaItems()
        incoming.volume = effectiveVolume()

        isCrossfading = false
        preparedForNextIndex = C.INDEX_UNSET
        preparedForSourceIndex = C.INDEX_UNSET
        Log.i(TAG, "Crossfade complete (idx=${primaryPlayer.currentMediaItemIndex}, vol=${primaryPlayer.volume})")
    }

    private fun cancelActiveCrossfade(resetSecondary: Boolean = true) {
        fadeJob?.cancel()
        fadeJob = null
        isCrossfading = false
        preparedForNextIndex = C.INDEX_UNSET
        preparedForSourceIndex = C.INDEX_UNSET
        if (::primaryPlayer.isInitialized) {
            primaryPlayer.volume = effectiveVolume()
        }
        if (resetSecondary && ::secondaryPlayer.isInitialized) {
            secondaryPlayer.volume = 0f
            secondaryPlayer.pause()
            secondaryPlayer.stop()
            secondaryPlayer.clearMediaItems()
        }
    }

    private fun registerAudioRouteObservers() {
        if (!noisyReceiverRegistered) {
            runCatching {
                ContextCompat.registerReceiver(
                    this,
                    becomingNoisyReceiver,
                    IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                    ContextCompat.RECEIVER_EXPORTED
                )
                noisyReceiverRegistered = true
            }.onFailure { err ->
                Log.w(TAG, "Failed to register becoming-noisy receiver: ${err.message}")
            }
        }
        runCatching { audioManager.registerAudioDeviceCallback(audioDeviceCallback, null) }
    }

    private fun logActiveOutputDevices(prefix: String, devices: Array<out AudioDeviceInfo>) {
        val sinks = devices.filter { it.isSink }.joinToString(", ") { dev ->
            when (dev.type) {
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Speaker"
                AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "WiredHeadset"
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "BluetoothA2DP"
                AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER -> "BLEAudio"
                AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE -> "USBAudio"
                else -> "Type(${dev.type})"
            }
        }
        if (sinks.isNotBlank()) {
            Log.i(TAG, "$prefix: [$sinks]")
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
        mediaSession

    override fun onUpdateNotification(session: MediaSession, startInForegroundRequired: Boolean) {
        val shouldForeground = startInForegroundRequired ||
            (session.player.playWhenReady && session.player.mediaItemCount > 0)
        runCatching {
            super.onUpdateNotification(session, shouldForeground)
        }.onFailure { err ->
            Log.w(TAG, "onUpdateNotification warning (foreground=$shouldForeground): ${err.message}")
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val currentPlayer = mediaSession?.player
        if (currentPlayer == null || !currentPlayer.playWhenReady || currentPlayer.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        Log.i(TAG, "MusifyMediaService destroying -> releasing dual players & audio focus")
        cancelActiveCrossfade(resetSecondary = true)
        monitorJob?.cancel()
        serviceScope.cancel()
        if (noisyReceiverRegistered) {
            runCatching { unregisterReceiver(becomingNoisyReceiver) }
            noisyReceiverRegistered = false
        }
        runCatching { audioManager.unregisterAudioDeviceCallback(audioDeviceCallback) }
        abandonAudioFocus()
        mediaSession?.release()
        mediaSession = null
        if (::primaryPlayer.isInitialized) primaryPlayer.release()
        if (::secondaryPlayer.isInitialized) secondaryPlayer.release()
        super.onDestroy()
    }
}
