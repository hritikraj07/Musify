# Musify Architecture

Musify is a native **Kotlin Multiplatform (KMP) + Compose Multiplatform** music discovery and streaming application targeting Android (primary) and iOS (secondary), paired with an optional Ktor Email OTP backend (`:backend-auth`). It does **not** use Capacitor, Cordova, React, or WebViews.

## Module Dependency Graph

```mermaid
flowchart TD
    APP[":app (Android Shell & Koin DI)"] --> FH[":feature-home"]
    APP --> FS[":feature-search"]
    APP --> FL[":feature-library"]
    APP --> FP[":feature-player"]
    APP --> FY[":feature-lyrics"]
    APP --> FST[":feature-settings"]
    APP --> PA[":platform-android"]
    APP --> DS[":designsystem"]
    APP --> DATA[":data"]
    APP --> DOM[":domain"]
    APP --> CORE[":core"]
    FH & FS & FL & FP & FY & FST --> DS & DOM & CORE
    PA --> DATA & DOM & CORE
    PI[":platform-ios"] --> DS & DATA & DOM & CORE
    DATA --> DOM & CORE
    DOM --> CORE
    BA[":backend-auth (Ktor CIO OTP Server)"]
```

## Module Responsibilities

| Module | Role |
|---|---|
| `:app` | Android entry point (`MusifyApplication`, `MainActivity`), root navigation, mini-player & collapsing bottom pill, Koin wiring (`MusifyModule.kt`), `BuildConfig` injection from `local.properties`. |
| `:core` | Multiplatform utilities: `AppError`/`AppResult`, `SearchNormalizer` (Romanised/Devanagari/regional Indian normalization), `TrackNormalization`, `GraphemeUtils`, `CryptoHelpers`, `MusifyLogger`, `TimeUtils`. |
| `:domain` | Pure business models (`Track`, `PlaybackAvailability`, `DownloadModels`, `Playlist`, `AccountModels`, `RecommendationModels`), provider interfaces (`ProviderInterfaces.kt`), `TrackDeduplicator`, `SearchRanker`, `RecommendationEngine`, `LrcParser`. |
| `:data` | Ktor HTTP clients, provider adapters (`Audius`, `FreeToUse`, `Jamendo`, `InternetArchive`, `ccMixter`, `Itunes`, `YouTubeMusic`, `IndiaCharts`, `MusicBrainz`, `ListenBrainz`, `Discogs`, `RadioBrowser`, `AuthorizedCustomCatalogProvider`, lyrics providers), `MusicSourceManager` (health/circuit breaker), `AudioSourceResolverImpl`, `PlaybackControllerImpl`, repositories. |
| `:designsystem` | Shared Compose Multiplatform theme (`MusifyThemeTokens`), motion helpers, `MusifyComponents`, `MusifyDownloadButton`, `MusifyTrackOptionsSheet`, artwork dominant-color extraction (`Palette` on Android). |
| `:feature-home` | Home feed, signed-in Recently Played shelf, Trending Hindi, personalized discovery, skeleton loading. |
| `:feature-search` | Multi-provider search with Indian-language support, `Top Matches` / `Related Songs` partitioning, language/genre filters, pagination. |
| `:feature-library` | Liked songs, Downloads & Local Music hubs, pinned `Downloaded` & `Cached` playlists, user playlists, artists/albums. |
| `:feature-player` | Full-screen Now Playing UI with dynamic artwork-derived background, seek controls, queue management, infinite autoplay radio, swipe-to-lyrics gesture. |
| `:feature-lyrics` | Synchronized word/line/plain lyrics player (`YouLyPlus`/`LyricsPlus`, `LRCLIB`, `Musixmatch`, `lyrics.ovh`). |
| `:feature-settings` | Profile screen (guest & signed-in), Email OTP auth flow, theme & playback preferences, provider credentials. |
| `:platform-android` | `MusifyMediaService` (`MediaSessionService`, dual-deck crossfade, audio focus, notifications), `Media3PlaybackEngine`, `MusifyCacheProvider` (dual `SimpleCache`), `AndroidDownloadRepository`, `Room` (`MusifyDatabase` v4), `DataStore` (`AndroidLocalStores`), `KeystoreBackedAccountStore`, `MediaStoreLocalMusicProvider`, `AndroidConnectivityMonitor`. |
| `:platform-ios` | Compose Multiplatform iOS entry (`MainViewController`), `IosAudioBridge`, `IosPersistence` (requires macOS/Xcode to build). |
| `:backend-auth` | Standalone Ktor CIO server providing Email OTP registration/sign-in/account deletion (SMTP or Resend). |

## Playback & Source Resolution Pipeline

```mermaid
flowchart LR
    T["Track Selection"] --> PC["PlaybackControllerImpl"]
    PC --> ASR["AudioSourceResolverImpl"]
    ASR -->|"Local / Downloaded"| FILE["content:// or file://"]
    ASR -->|"Authorized Full Track"| HTTPS["Direct HTTPS Audio (FreeToUse, Audius, Jamendo, Archive, Custom)"]
    ASR -->|"Metadata / Commercial Only"| PREV["Honest 30s iTunes Preview (isDownloadable = false)"]
    FILE & HTTPS & PREV --> M3["Media3PlaybackEngine -> MusifyMediaService"]
    M3 --> CACHE["MusifyCacheProvider (512 MB LRU + Offline SimpleCache)"]
    M3 --> DECK["Dual-Deck ExoPlayer (Crossfade + Audio Focus + MediaSession)"]
```

- **Decoupled classification:** `PlaybackAvailability` (`FULL_TRACK`, `PREVIEW_ONLY`, `METADATA_ONLY`, `UNAVAILABLE`, etc.) is tracked separately from download permission (`isDownloadable`).
- **No unauthorized extraction:** YouTube Music InnerTube provides metadata/charts/related discovery only (`supportsFullStream = false`); `YouTubePlayerView` and `yt://embed/` playback are removed.
- **Honest preview labeling:** iTunes promotional previews report `~30s` duration, show `"30-second preview"`, and disable offline downloads.

## Download & Offline Architecture

- `AndroidDownloadRepository` validates every download strictly: requires `availability == FULL_TRACK`, `!isPreview`, direct `http(s)` URL, and explicit `candidate.isDownloadable == true`.
- Binary magic-byte sniffing (`ID3`, MP3 frame sync, `fLaC`, `OggS`, `RIFF`, `ftyp`) avoids rejecting valid audio payloads served with mislabeled `Content-Type: text/html` headers (seen on Jamendo `/download/`).
- Completed files persist under app-scoped external storage (`.../files/Music/MusifyDownloads/`), tracked in Room (`downloaded_tracks`), displayed in `Library → Downloads`, and auto-added to the pinned **Downloaded** playlist for offline `file://` replay.
- Streamed tracks are cached separately in a `512 MB` LRU `SimpleCache` (`musify_playback_cache`) and surfaced in the pinned **Cached** playlist.

## Persistence & Database (`MusifyDatabase` v4)

Room database (`musify_local.db`, exported schema enabled, explicit migrations `1→2→3→4`):
- Library & history: `liked_tracks`, `play_history`, `playlists`, `playlist_tracks`, `followed_artists`, `saved_albums`, `search_history`, `playlist_playback_state`.
- Caching & downloads: `catalog_cache`, `lyrics_cache`, `downloaded_tracks`.
- Telemetry & recommendations: `listening_events` (indexed by `timestampMs` & `canonicalKey`, 400-day retention powering `ListeningAnalyticsEngine` & Wrapped UI), `recommendation_history`, `chart_snapshots`, `taste_profile_cache`.
- Preferences & guest state: `DataStore` + `AndroidKeyStore` HMAC-signed guest play counter (`KeystoreBackedAccountStore`) + isolated AES-256-GCM Spotify token store (`AndroidSpotifyTokenStore`).

## Security & Secret Handling

- Provider keys (`JAMENDO_CLIENT_ID`, `DISCOGS_TOKEN`, `AUDIUS_API_KEY`, `MUSIXMATCH_API_KEY`, `YOUTUBE_API_KEY`, `YOULYPLUS_BASE_URL`, `AUDIO_API_BASE_URL`, `AUTH_BACKEND_BASE_URL`, `SPOTIFY_CLIENT_ID`, `SYNC_BACKEND_BASE_URL`) are injected at build time from gitignored `local.properties` or environment variables into `BuildConfig`.
- Zero API keys, keystores, or client secrets are committed to source control.
- Official Spotify playlist import uses OAuth 2.0 PKCE (`musify://spotify-callback`) with zero client secret in the APK and never downloads Spotify audio.
- Real-time Listen Together rooms run on `/ws/listen-together` (+ `GET /sync/rooms/{code}`) inside `:backend-auth` with server-authoritative state, private approval, host RBAC, sequence checks, `BUFFER_WAIT`/`BUFFER_READY`, and rate limiting.
