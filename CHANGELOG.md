# Changelog

All notable changes verified in the initial published repository baseline of **Musify**.

## [Unreleased] - 2026-12-26

### Added
- **Echo Music Theme, Home & Search Migration (GPL-3.0):** Extracted actual design tokens from `EchoMusicApp/Echo-Music` `v1.4.13` (`#ED5564` seed, `#121212` dark / `#FAFAFA` light canvas, `#1E1E1E` / `#282828` surfaces, `24dp`–`28dp` radii, flat `0dp` elevation, M3 `surfaceContainer*`), added Echo-style Home filter chip bar with circular **Surprise me** shuffle button and 2-column quick-access shortcut grid, added Echo-style `24sp` bold **Search** header + `56dp` stadium-pill bar + full-width **Charts** banner, and synced `WrappedCardSharer` palette.
- **GPL-3.0 Compliance & Parity Docs:** Added verbatim GNU GPL-3.0 [`LICENSE`](LICENSE), [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md), and [`docs/ECHO_PARITY_MATRIX.md`](docs/ECHO_PARITY_MATRIX.md). Explicitly excluded `YTPlayerUtils`/cipher extraction and `sp_dc` cookie scraping.
- **Playback duration & source resilience:** Pure-JVM `PlaybackDurationPolicy` separating display duration from premature end-of-track cutoff recovery (without retry-looping genuine previews), `refusedUrls` (10 min TTL) & `rateLimitedProviders` (2 min cooldown) in `AudioSourceResolverImpl` with `res-<seq>` correlation IDs, enforced in both `resolveProviderUrl` and `findVerifiedFullLengthMatch`.
- **Download Manager overhaul:** Filter chips (`All`, `Active`, `Paused`, `Completed`, `Failed`), **Verify files** integrity audit (audio magic-byte check + orphan `.part` cleanup + broken-entry removal), **Retry failed**, byte-exact completion check, `markUrlRefused` on HTTP `401/403/404/410`/truncation, `markProviderRateLimited` on `429/503`, and fixed completed-row options icon (`MoreVert`).
- **Official Spotify Playlist Import (OAuth 2.0 PKCE):** `SpotifyPkceGenerator` (RFC 7636 S256 via existing `:core` `Sha256`/`PlatformSecureRandom`), `SpotifyPkceClient` (zero client secret, paginated playlist/track fetch, auto-refresh), `SpotifyPlaylistImporter` (strict multi-field matching rejecting title-only artist mismatches, karaoke penalty, duplicate detection, manual candidate selection, ordered playlist creation), AES-256-GCM `AndroidSpotifyTokenStore`, `SpotifyImportViewModel` + `SpotifyImportScreen`, and `musify://spotify-callback` deep link.
- **Listen Together (Ktor WebSocket backend + client + UI):** Server-authoritative `ListenTogetherHub` mounted on `/ws/listen-together` and `GET /sync/rooms/{code}` inside `:backend-auth` (private room approval, host authorization, `allowParticipantControl`, stale sequence rejection, `BUFFER_WAIT`/`BUFFER_READY` barrier, rate limiting, token reconnect, host auto-transfer), `KtorListenTogetherClient`, `ListenTogetherViewModel` + `ListenTogetherScreen`, and `musify://listen-together` deep link.
- **Listening Statistics & Wrapped:** Pure-JVM `ListeningAnalyticsEngine` (Hinnant integer date math, `eventId` + 60s window deduplication, timezone-aware ranges, streaks, rankings, honest 3-play personality threshold), Room `listening_events` retention raised from 90d to 400d (zero schema break), `StatsAndWrappedScreen` (Statistics dashboard + 5-slide Wrapped `HorizontalPager` + delete listening history), and `WrappedCardSharer` (1080×1920 Canvas PNG shared via `FileProvider`).

### Verified
- `98/98` automated tests passing (`:core:jvmTest` 8, `:domain:jvmTest` 15, `:data:jvmTest` 62, `:feature-lyrics:jvmTest` 1, `:backend-auth:test` 12 including real localhost Ktor CIO WebSocket 2-client test).
- `:app:assembleDebug` (`app-debug.apk`, `30,752,248` bytes) and `:app:lintDebug` (`0` errors, `25` warnings).
- REA MCP `inspect_artifact` static APK inventory (`sha256: 9d1aa61296d33bced84f95cc4d97cb440ec0562670ca784e6e5cf7b28b231136`, `523` nodes, `607` occurrences, `0` integrity contradictions).

## [1.0.0-dev] - 2026-12-26 (Initial Tracked Baseline)

### Added
- Native **Kotlin Multiplatform + Compose Multiplatform** 14-module architecture (`:app`, `:core`, `:domain`, `:data`, `:designsystem`, `:feature-home`, `:feature-search`, `:feature-library`, `:feature-player`, `:feature-lyrics`, `:feature-settings`, `:platform-android`, `:platform-ios`, `:backend-auth`).
- Native **Media3 ExoPlayer** (`1.11.2`) playback engine with `MusifyMediaService` (`MediaSessionService`), dual-deck crossfade, silence skipping, audio focus, and notification/lock-screen controls.
- Dual Media3 `SimpleCache` setup (`512 MB` LRU playback cache + persistent offline download cache) backing pinned **Cached** and **Downloaded** playlists in `Room` (`MusifyDatabase` v4).
- Multi-provider catalog ecosystem: `Free To Use`, `Audius`, `Jamendo` (optional key), `Internet Archive`, `ccMixter`, `MediaStore` local device audio, `MusicBrainz` + Cover Art Archive, `ListenBrainz`, `Discogs` (optional token), `Radio Browser`, `IndiaCharts`, `YouTube Music` metadata discovery, and `iTunes` honest 30s preview fallback.
- Indian-language-aware search normalization, `TrackDeduplicator`, `SearchRanker` (`Top Matches` / `Related Songs`), and infinite radio autoplay.
- Synchronized lyrics player powered by `YouLyPlus`/`LyricsPlus`, `LRCLIB`, optional `Musixmatch`, and `lyrics.ovh` with Room caching.
- Optional `:backend-auth` Ktor Email OTP server and `AndroidKeyStore` HMAC-protected guest mode.
- Full technical documentation (`README.md`, `docs/ARCHITECTURE.md`, `docs/BUILDING.md`, `ECHO_FEATURES_IMPLEMENTATION.md`, `DEVELOPMENT_ENVIRONMENT.md`, `CONTRIBUTING.md`).

### Fixed
- **Strict download permissions:** Enforced `audiodownload_allowed` (+ `include=licenses`) in `JamendoMusicProvider`, `is_downloadable && !is_download_gated` in `AudiusMusicProvider`, and preserved `track.isDownloadable` in `AudioSourceResolverImpl` instead of forcing `true`.
- **Free To Use deserialization bug:** Updated `FreeToUseTrackDto.tags` to `List<JsonElement>` so nested tag tuples like `[[1, "piano"]]` no longer drop full-length royalty-free MP3 tracks from Search and Home.
- **Audio download MIME validation:** Added magic-byte sniffing (`ID3`, MP3 sync, `fLaC`, `OggS`, `RIFF`, `ftyp`) in `AndroidDownloadRepository` so real audio payloads served with mislabeled `text/html` headers aren't falsely rejected.
- **Preview honesty:** Decoupled `PlaybackAvailability` from `isDownloadable`, removed `YouTubePlayerView`/`yt://embed/` playback, fixed `YOUTUBE_MUSIC` circuit-breaker isolation, and differentiated preview-only vs. provider-disallowed download messages.

### Verified
- `77/77` JVM unit tests passing (`:core:jvmTest` 8, `:domain:jvmTest` 11, `:data:jvmTest` 58).
- `:app:lintDebug` passed with `0` errors (`12` advisory notices).
- End-to-end emulator verification (`Medium_Phone_API_37.0`, Android 17): live Free To Use MP3 download (`6,116,089` bytes), `Downloaded` playlist display, Airplane Mode offline playback (`320 kbps`, `152,823 ms`), live Audius full-length stream (`160,414 ms`), and honest `30s` iTunes preview classification.
