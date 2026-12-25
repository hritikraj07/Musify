# Changelog

All notable changes verified in the initial published repository baseline of **Musify**.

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
