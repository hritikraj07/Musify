# Echo Music Technical Research & Feature Comparison

> **Research Only — GPL-3.0 Compliance:** This document summarizes an independent technical study of **Echo Music** ([EchoMusicApp/Echo-Music](https://github.com/EchoMusicApp/Echo-Music), commit `aacfe545e390a8354dfebd49951a813f8c6bb9ae`, `v1.4.13` / `versionCode 174`, `minSdk 26`, `targetSdk 36`, `compileSdk 37`, **GPL-3.0**). No GPL-3.0 source code, branding, proprietary assets, cookie/TOTP workarounds, or unauthorized stream extractors have been copied into Musify.

---

## 1. Architecture Overview (Echo Music vs. Musify)

Echo Music is a single-platform native Android app built with Kotlin `2.5.0`, AGP `9.0.0`, Jetpack Compose `1.10.2`, Material 3, Hilt `2.61`, Room `2.8.5` (schema v52), DataStore `1.2.1`, Media3 `1.7.1`, OkHttp/Ktor, and 22 Gradle modules (`:app`, `:playback`, `:core`, `:domain`, `:innertube`, `:metadata`, `:lyrics`, `:canvas`, `:usbaudio`, `:dsp-core`, `:audio-dsp`, etc.).

```mermaid
flowchart TD
    UI["Compose UI & ViewModels"] --> PC["PlayerConnection"]
    PC --> MS["MusicService (MediaSessionService)"]
    MS --> EXO["ExoPlayer + MixAudioSink + DSP Chain"]
    EXO --> RDS["ResolvingDataSource.Factory"]
    RDS --> DC["downloadCache (SimpleCache, NoOpEvictor, Read-Only)"]
    DC --> PCACHE["playerCache (SimpleCache, DynamicLruCacheEvictor)"]
    PCACHE --> CDS["ChunkedDataSource (512KB–1MB Ranges)"]
    CDS --> NET["OkHttpDataSource (DNS IPv4/IPv6 + Proxy)"]
    RDS --> EXT["ExtensionManager / ExtraAudioSources (optional)"]
    RDS --> YT["YTPlayerUtils -> InnerTubeXResolver / Fallback Clients"]
    DM["DownloadUtil + ExoDownloadService"] --> DMGR["Media3 DownloadManager (3 parallel)"]
    DMGR --> DC
    DMGR --> DB["MusicDatabase (Room v52: song.db)"]
    MS --> DB
```

---

## 2. Deep-Dive Into All 15 Investigated Systems

### 2.1 Audio Source Discovery & Resolution
- **Key files:**
  - `app/src/main/kotlin/com/music/echo/utils/InnerTubeXResolver.kt` (`InnerTubeXResolver`)
  - `app/src/main/kotlin/com/music/echo/utils/YTPlayerUtils.kt` (`YTPlayerUtils`)
  - `app/src/main/kotlin/com/music/echo/utils/PlayerClient.kt` (`PlayerClient`)
  - `app/src/main/kotlin/com/music/echo/extensions/ExtensionManager.kt` (`ExtensionManager`)
  - `app/src/main/kotlin/com/music/echo/playback/MusicService.kt` (`createDataSourceFactory`, lines 5704–6050)
- **Execution flow:**
  1. `ResolvingDataSource.Factory` intercepts every Media3 `open(dataSpec)` keyed by `mediaId`.
  2. Local media IDs (`isLocalMediaId()`) validate `contentResolver.openFileDescriptor(uri, "r")` and pass straight through.
  3. Fully downloaded songs return the unmodified `dataSpec` so `downloadCache` serves bytes offline.
  4. Optional addon/extension sources (`ExtensionManager`, `MonochromeSourceEnabledKey`, `JioSaavnSourceEnabledKey`) are consulted only when enabled, not in data-saver mode, network throughput allows lossless, host isn't in 429/503 pacing cooldown, and the song isn't already downloaded.
  5. Otherwise `YTPlayerUtils.playerResponseForPlayback(...)` calls `InnerTubeXResolver.extract(...)` first, then falls back through `STREAM_FALLBACK_CLIENTS`, then emergency `NewPipe` / Piped endpoints.
- **Compliance note:** Musify **does not** integrate `InnerTubeXResolver`, `NewPipeExtractor`, `CipherDeobfuscator`, `PoTokenGenerator`, or unofficial `JioSaavn`/`Monochrome` proxies.

### 2.2 How Search Results Become Playable Recordings
- Search uses `:innertube` (`YouTube.search`) returning catalog `SongItem` metadata keyed by video ID.
- For Spotify-imported items, `SpotifyPlaybackResolver` (`app/src/main/kotlin/com/music/echo/spotify/SpotifyPlaybackResolver.kt`) runs up to 6 concurrent lookups (`Semaphore(6)`), maintains a 1,000-entry LRU `LinkedHashMap`, tries anonymous `FILTER_SONG` searches (`setLogin = false`) first so personal history doesn't skew matches, and scores candidates using `SpotifyMapper` (precomputed normalized strings + bigrams + duration delta + penalties for karaoke/instrumental/cover/live).
- Tracks are matched at play time inside `ResolvingDataSource` rather than storing expiring audio URLs inside search results.

### 2.3 Full-Length Audio Source Selection
- **Root-cause documentation in `YTPlayerUtils.kt` (lines 145–176):** Echo documents that `IOS`, `IPADOS`, and older `ANDROID_VR` URLs enforce a `~1 MiB` byte-prefix cap on `googlevideo` (`bytes=524288-1048575` returns HTTP `403`), causing playback to die at **30–90 seconds** as ExoPlayer reads ahead.
- `STREAM_FALLBACK_CLIENTS` therefore orders whole-file-capable clients ahead of prefix-capped tail fallbacks (`VISIONOS` → `ANDROID_VR_1_65_10` → `TVHTML5` → `ANDROID_VR_1_43_32` → `IPADOS` → `IOS` → authenticated `WEB_CREATOR`).
- `findFormat(...)` filters `adaptiveFormats` to `isAudio && isOriginal` and picks the highest bitrate (with a `+10,240` preference bias for `audio/webm` / Opus).
- **Important lesson for Musify:** Echo's own source confirms **30–90s cutoffs are real HTTP byte/file limitations from upstream servers**, not ExoPlayer timers. Musify enforces honest `PlaybackAvailability` (`FULL_TRACK` vs `PREVIEW_ONLY` vs `METADATA_ONLY`) across legitimate APIs.

### 2.4 Playback URL Resolution, Expiry & Refresh
- **Key class:** `ResolvedStream` (`app/src/main/kotlin/com/music/echo/playback/ResolvedStream.kt`).
- Stores `url`, `expiresAtMs` (`nowMs + expiresInSeconds * 1000L`), `headers`, and `isFromExtension`.
- `PlayerClient.forStreamUrl(url)` inspects `c=` and `cver=` query parameters so media fetches echo the exact `User-Agent`/`Origin`/`Referer` headers expected by the origin server.
- `songUrlCache` caches `ResolvedStream` keyed by `"${mediaId}_${audioQuality.name}"`.
- On HTTP `403`, `InnerTubeXResolver.onRefused(url)` blacklists that client profile for that `videoId` for 10 minutes (`EXCLUDE_MS`), clears `songUrlCache`, and retries from `player.currentPosition`.
- **On 429/503 (rate limiting):** `handleRateLimitedError(...)` explicitly runs *before* retry-budget consumption and cache eviction, preserving cached bytes and retrying with exponential backoff (`3s, 6s, 12s, 24s`).

### 2.5 Media3 ExoPlayer Initialization & Management
- **File:** `app/src/main/kotlin/com/music/echo/playback/MusicService.kt` (`createExoPlayer`, lines 2638–2720; `createRenderersFactory`, lines 6201–6250).
- `DefaultLoadControl`: `minBufferMs = 360_000`, `maxBufferMs = 360_000`, `bufferForPlaybackMs = 150`, `bufferForPlaybackAfterRebufferMs = 500`, `prioritizeTimeOverSizeThresholds = true`.
- `DefaultAudioTrackBufferSizeProvider`: deeper `750 ms – 1,200 ms` PCM buffer to survive GC pauses during background audio analysis.
- Custom `DefaultAudioProcessorChain`: `CustomEqualizerAudioProcessor` → `AutomixDuckAudioProcessor` → `SilenceDetectorAudioProcessor` → `StereoWidenerAudioProcessor` → `SpatialReverbAudioProcessor` → `SilenceSkippingAudioProcessor` → `SonicAudioProcessor`, wrapped by `MixAudioSink`.
- `setHandleAudioBecomingNoisy(true)`, `setWakeMode(C.WAKE_MODE_NETWORK)`, `setOffloadEnabled(if (crossfade) false else offload)`.
- Custom `ChunkedDataSource` splits progressive reads with `clen` into `512 KB – 1 MB` bounded HTTP `Range` requests to avoid server-side throttling on open-ended GETs, and throws `StreamTruncatedException` after 3 empty ranges instead of falsely returning `END_OF_INPUT`.

### 2.6 Duration & Stream Metadata
- **File:** `playback/src/main/kotlin/echo/music/iad1tya/playback/PlaybackCutoffGuard.kt`.
- Separates two distinct duration concepts:
  - `computeEffectiveDuration(canonicalSec, playerMs)`: `maxOf(canonicalMs, playerMs)` — used for premature-cutoff detection.
  - `computeDisplayDuration(canonicalSec, playerMs)`: trusts `playerDurationMs` once decoded and uses catalog duration only as a pre-decode placeholder (prevents flickering or carrying stale duration from a previous track).
- Stores loudness (`loudnessDb`, `perceptualLoudnessDb`), `itag`, `mimeType`, `codecs`, `bitrate`, `sampleRate`, and `contentLength` in Room `FormatEntity` (`format` table). Correctly converts absolute `perceptualLoudnessDb` relative to `-14.0 LKFS` before applying gain.

### 2.7 Background Playback
- `MusicService` extends Media3 `MediaLibraryService` (supporting Android Auto via `MediaLibrarySessionCallback` and `SessionArtworkPlayer`).
- Registers `MediaSessionService.Listener.onForegroundServiceStartNotAllowedException()` so Android 12+ background-start restrictions are logged instead of crashing unhandled.
- Uses `AudioFocusRequest` with `setAcceptsDelayedFocusGain(true)` and debounces focus-gain resume (`300 ms`).
- Supports `ScreenOffVolumeKeyController` and `SleepTimer` as a `Player.Listener`.

### 2.8 Download Queueing & Execution
- **Files:** `app/src/main/kotlin/com/music/echo/playback/DownloadUtil.kt`, `app/src/main/kotlin/com/music/echo/playback/ExoDownloadService.kt`.
- Uses Media3 `DownloadManager` backed by `StandaloneDatabaseProvider` + `downloadCache` (`SimpleCache(filesDir/download, NoOpCacheEvictor())`) + `Executors.newFixedThreadPool(3)` (`maxParallelDownloads = 3`).
- `ExoDownloadService` extends Media3 `DownloadService`, uses `PlatformScheduler(this, JOB_ID)` for deferred restarts when constraints return, and adds a Cancel All notification action (`REMOVE_ALL_PENDING_DOWNLOADS`).
- Layers `playerCache` as a read-only upstream source inside `DownloadUtil`'s `ResolvingDataSource.Factory` so already-streamed bytes aren't re-fetched during download.
- Observes `DownloadOnWifiOnlyKey` from DataStore and dynamically updates `downloadManager.requirements` (`NETWORK_UNMETERED` vs `NETWORK`) without losing in-progress bytes.

### 2.9 Download Progress & State Persistence
- Media3's `DownloadIndex` (SQLite via `StandaloneDatabaseProvider`) is the authoritative source of queued/downloading/paused/failed/completed states.
- `DownloadUtil.downloads: MutableStateFlow<Map<String, Download>>` hydrates from `downloadManager.downloadIndex.getDownloads()` on startup and updates on every `onDownloadChanged` / `onDownloadRemoved`.
- Room `SongEntity` mirrors `isDownloaded: Boolean` and `dateDownload: LocalDateTime?` inside `database.withTransaction { ... }` for reactive library queries.
- `DownloadRequest.data` encodes `echomusic:auto-download:<title>` so manual and automatic downloads are cleanly separated.

### 2.10 Interrupted Downloads & Resume
- Because `DownloadManager` writes byte ranges to `SimpleCache` (`downloadCache`), network loss or toggling Wi-Fi-only suspends the download and resumes at the next missing span when requirements are met.
- **Crucial bug fix in `DownloadUtil.kt` (lines 256–284):** `DownloadManager` retries failed downloads multiple times; previously every retry reused the same refused URL from `songUrlCache`. Wrapping the upstream `DataSource` with `evictOnRefusal` clears `songUrlCache` on `InvalidResponseCodeException` or `StreamTruncatedException` so the next retry resolves a fresh URL.

### 2.11 Completed File Verification & Storage
- `ChunkedDataSource` throws `StreamTruncatedException` when bytes remain owed after 3 empty ranges so truncated streams can never be marked `STATE_COMPLETED`.
- On `STATE_COMPLETED`, `DownloadUtil` updates Room (`isDownloaded = true`, `dateDownload = timestamp`), persists `FormatEntity` metadata, optionally fetches/caches synced lyrics (`LyricsEntity`), and enqueues album art into Coil's disk cache.
- Separate user-initiated SAF export exists in `LocalFileDownloader.kt` (`DocumentFile.fromTreeUri`).

### 2.12 Database Tracking of Downloaded Songs
- **Files:** `core/src/main/kotlin/echo/music/iad1tya/db/MusicDatabase.kt` (Room v52, WAL mode, `busy_timeout = 60000`, `cache_size = -16000`, `synchronous = NORMAL`), `SongEntity.kt`, `FormatEntity.kt`, `DatabaseDao.kt`.
- Note: `AppModule.kt` runs a startup cleanup query deleting stale ALAC/`1411200` format rows for non-local tracks.

### 2.13 Offline Playback Resolution
- Inside `MusicService.createDataSourceFactory()`:
  - Checks `isFullyDownloaded` via `downloadCache.isCached(mediaId, 0, cachedLength)` OR `(dbSong.isDownloaded && downloadCache.getCachedSpans(mediaId).isNotEmpty())` OR `(offline && spans.isNotEmpty())`.
  - Uses `downloadCache` (read-only) layered above `playerCache` (`DynamicLruCacheEvictor`, which protects the first `4 MB` head spans of tracks up to `96 MB` so containers remain decodable/analyzable!).
  - **Self-healing fallback (`MusicService.onPlayerError`, lines 5094–5112):** If a downloaded track fails to decode/read while online and isn't in `brokenDownloads`, Echo adds it to `brokenDownloads`, invalidates URLs, and seamlessly streams it instead of looping on the corrupt file.

### 2.14 Automatic Downloads & Retry Mechanisms
- **File:** `MusicService.kt` (`enqueueAutomaticDownload`, `observeFailedLikedAutoDownloads`, lines 3876–4045).
- Protected by `autoDownloadMutex` and a `pendingAutoDownloads` reservation set that is released only after `DownloadManager` emits a *new* `Download` instance (preventing race-condition double-queueing or exceeding `AutoDownloadLimitKey`).
- Never overwrites manual downloads with automatic metadata.
- Failed *automatic* downloads of liked songs are retried via `observeFailedLikedAutoDownloads()` up to `3` times with exponential backoff (`30s << attempts`), re-checking `song.liked`, `AutoDownloadOnLikeKey`, and download existence after every delay.

### 2.15 Provider & Subsystem Organization
- Clean separation by module (`:innertube`, `:lyrics` + `:lrclib`/`:youlyplus`/`:kugou`/`:betterlyrics`/`:simpmusic`/`:paxsenixlyrics`, `:metadata`, `:canvas`, `:playback`, `:core`, `:domain`).
- **Listen Together:** Typed JSON-over-WebSocket protocol (`Protocol.kt`, `ListenTogetherServers.kt`, `ListenTogetherClient.kt`) with room codes, host approval, `BUFFER_WAIT`/`BUFFER_READY`/`BUFFER_COMPLETE` barrier synchronization, host transfer, suggestions, and remote server list fallback.
- **Spotify Import:** `SpotifyAuth.kt` uses an unofficial `sp_dc` web-player cookie + TOTP secret fetched from a GitHub Gist. **Musify must NOT copy this** — Musify should use official Spotify Authorization Code with PKCE (`CLIENT_ID` only, zero secret in APK).
- **Wrapped / Stats:** Pure JVM `WrappedAnalytics.kt` engine over Room `event` rows (zero Android framework dependencies, deterministically unit-testable), computing Listening Age, circadian hours/streaks, peak month, top-artist share, skip ratio, and genre keyword bucketing.

---

## 3. Echo Music vs. Musify Feature Comparison Matrix

| Feature | Echo Music (`v1.4.13`) | Musify (Current Codebase) | Status / Notes |
|---|---|---|---|
| **Architecture** | Single-platform Android (Hilt, Room v52, 22 modules) | KMP + Compose Multiplatform (Koin, Room v4, 14 modules, Android + iOS + `:backend-auth`) | Preserved |
| **Full-Length Playback** | YouTube InnerTubeX / NewPipe + optional addons | Authorized full-length APIs (`FreeToUse`, `Audius`, `Jamendo`, `Archive`, `MediaStore`, optional `AuthorizedCustomCatalogProvider`) | Implemented & verified |
| **30s / Prefix Handling** | Multi-client fallback + `PlaybackCutoffGuard` | Honest `PlaybackAvailability` (`FULL_TRACK` vs `PREVIEW_ONLY` vs `METADATA_ONLY`), runtime duration guard | Implemented & verified |
| **Background Playback** | `MediaLibraryService` + Android Auto + volume-key skip | `MusifyMediaService` (`MediaSessionService`), dual-deck crossfade, lock-screen/notification controls, audio focus | Implemented |
| **Caching** | Dual `SimpleCache` + `DynamicLruCacheEvictor` (head protection) | Dual `SimpleCache` (`512 MB` LRU playback cache + `NoOpCacheEvictor` offline cache) | Implemented |
| **Downloads & Offline** | Media3 `DownloadManager` (3 parallel, Wi-Fi-only, auto-retry, `evictOnRefusal`) | `AndroidDownloadRepository` + Room + pinned `Downloaded` & `Cached` playlists + strict provider-permission gate + audio magic-byte sniffing | Implemented & verified on emulator |
| **Lyrics** | Multi-provider (`lrclib`, `youlyplus`, `kugou`, `betterlyrics`, etc.) | `YouLyPlus`/`LyricsPlus`, `LRCLIB`, `Musixmatch` (optional), `lyrics.ovh` + Room cache | Implemented |
| **Search & Dedup** | InnerTube search + `SpotifyMapper` bigrams | Multi-provider search, Indian-language normalization, `TrackDeduplicator`, `SearchRanker` (`Top Matches` / `Related Songs`) | Implemented & verified |
| **Auth / Guest Mode** | YouTube cookies / optional Spotify `sp_dc` | Optional `:backend-auth` Email OTP server + `AndroidKeyStore` HMAC-protected guest counter | Implemented |
| **Listen Together** | WebSocket client + external HF/Metrolist sync server | Not implemented yet | Planned (requires deployed WebSocket backend) |
| **Spotify Playlist Import** | Unofficial `sp_dc` cookie + TOTP | Not implemented yet | Planned (must use official Spotify PKCE OAuth) |
| **Listening Stats & Wrapped** | Pure-JVM `WrappedAnalytics` + Room `event` table + share cards | Room `listening_events` telemetry collected (`RoomListeningTelemetryRepository`); no Wrapped UI yet | Planned (data layer ready) |
| **DSP / Audio Lab / USB Audio** | Custom EQ, Reverb, 8D Spatial, MixAudioSink, ONNX beat tracker | Crossfade + silence skipping + volume | Out of scope for current release |

---

## 4. WHAT MUSIFY CAN LEARN FROM ECHO MUSIC

Concrete, independent, license-safe architectural improvements recommended for Musify (no GPL-3.0 code copying and no unauthorized stream extraction):

1. **Ranged-Chunk Safety & Explicit Truncation Error (`ChunkedDataSource` pattern):**
   - For progressive downloads and long streams from servers supporting `Accept-Ranges: bytes`, detect repeated empty reads when `bytesRemaining > 0` and throw an explicit `StreamTruncatedException` instead of accepting `END_OF_INPUT`. This prevents partial files from ever being marked `DOWNLOADED`.
2. **Download Retry URL-Eviction Wrapper:**
   - Ensure every retry inside `AndroidDownloadRepository` invalidates any cached resolved URL on HTTP `403`/`404`/truncation errors so retries re-resolve fresh authorized URLs (e.g., refreshed Audius/Jamendo endpoints) instead of hammering a dead URL.
3. **Separate Rate-Limit (`429`/`503`) Backoff from Retry Budget:**
   - Treat HTTP `429`/`503` as transient pacing errors with exponential backoff and *without* clearing cached audio or exhausting per-track failure counts.
4. **Head-Protected LRU Eviction (`DynamicLruCacheEvictor` concept):**
   - Standard LRU evicts the opening bytes of a track first (since byte `0` is read once and never touched again). Adding a small head-protection budget keeps cached tracks instantly seekable and decodable from byte `0` while respecting the total cache ceiling.
5. **Corrupt-Download Self-Healing Fallback:**
   - Track a session-scoped `brokenDownloads` set: if an offline file fails to decode/read while online, transparently fall back to streaming it once instead of failing in a loop, and surface a re-download prompt.
6. **Two-Function Duration Contract (`PlaybackCutoffGuard` concept):**
   - Keep `computeDisplayDuration` (prefers decoded ExoPlayer duration once ready, preventing stale/flickering totals) strictly separate from `computeEffectiveDuration` (guards premature `STATE_ENDED` transitions against truncated transfers).
7. **Structured, Redacted Diagnostic Logging (`Fix403` pattern):**
   - Tag every playback/download resolution attempt with a short correlation ID (e.g., `dl-14`, `play-42`), log key/value metadata (`provider`, `availability`, `httpStatus`, `bytes`, `ms`), and SHA-1-prefix-redact all tokens/keys so debug logs are immediately diagnosable and safe to share.
8. **Auto-Download Mutex + Acknowledgement Barrier (future opt-in feature):**
   - If Musify adds opt-in auto-download for liked/frequent *download-permitted* tracks, use a mutex + reservation set + exponential backoff (`30s << attempt`) + strict separation between manual and automatic entries.
9. **Pure-JVM Analytics Engine for Wrapped:**
   - Build Musify's upcoming Listening Statistics & Wrapped UI on top of the existing `listening_events` Room table inside a pure Kotlin common/JVM class in `:domain` (zero Android imports), making date-boundary, streak, replay, and genre logic fast and deterministic to unit-test.
10. **Official Spotify PKCE + First-Party Listen Together Protocol:**
    - When implementing Spotify Import, use **official OAuth 2.0 Authorization Code with PKCE** (never `sp_dc` cookies or hardcoded client secrets) and reuse Musify's existing `SearchRanker` + `TrackDeduplicator` to match metadata to authorized Musify providers.
    - When implementing Listen Together, add a WebSocket room endpoint inside Musify's existing Ktor server (`:backend-auth` or sibling `:backend-sync` module) using a typed JSON protocol with server timestamps, clock-offset estimation, and a `BUFFER_WAIT`/`BUFFER_READY` barrier before starting tracks across devices.
