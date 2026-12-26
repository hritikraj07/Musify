# MUSIFY

**Your music. Your space.**

Musify is a native **Kotlin Multiplatform & Compose Multiplatform** music streaming and personal library app built primarily for Android (with shared KMP modules and an Xcode iOS wrapper). It focuses on clean Indian & global music discovery, honest audio-source classification, native Media3 ExoPlayer playback, synchronized lyrics, and permission-respecting offline downloads.

> **Repository:** [github.com/hritikraj07/Musify](https://github.com/hritikraj07/Musify)

---

## Key Features (Implemented)

- **Native Media3 ExoPlayer Playback:** Single shared playback engine running inside `MusifyMediaService` (`MediaSessionService`) with dual-deck crossfade, conservative silence skipping, audio focus handling, lock-screen/notification controls, and dual `SimpleCache` (512 MB LRU playback cache + persistent offline cache).
- **Honest Source Classification:** Strictly separates `PlaybackAvailability` (`FULL_TRACK`, `PREVIEW_ONLY`, `METADATA_ONLY`, `UNAVAILABLE`) from download permission (`isDownloadable`). Commercial tracks without a licensed full-length source transparently play 30-second iTunes previews and disable downloads rather than faking duration.
- **Smart Indian & Global Search:** Concurrent multi-provider search with Romanised/Devanagari/regional Indian script normalization, recording deduplication (`TrackDeduplicator`), weighted ranking (`SearchRanker`), and `Top Matches` / `Related Songs` partitioning.
- **Permitted Offline Downloads & Local Music:** Downloads explicitly permitted full-length tracks (e.g., Free To Use non-premium, Jamendo `audiodownload_allowed`, Audius `is_downloadable && !is_download_gated`, Internet Archive), verifies audio magic bytes, persists files in Room (`downloaded_tracks`), auto-populates the pinned **Downloaded** and **Cached** playlists, and plays offline via `file://` URIs. Device audio is browsable via Android `MediaStore`.
- **Synchronized Lyrics Player:** Word/line/plain synced lyrics powered by `YouLyPlus`/`LyricsPlus`, `LRCLIB`, optional `Musixmatch`, and `lyrics.ovh` with local Room caching and swipe-up access from Now Playing.
- **Dynamic Player & Polished Navigation:** Artwork-derived dynamic gradient background on Now Playing and Lyrics, floating mini-player, collapsing bottom pill navigation, dark/light themes, skeleton loading, and smart tab shortcuts.
- **Library, Queue & Recommendations:** Liked songs, user playlists, custom artwork, listening history, continuous autoplay radio, and Room-backed listening telemetry.
- **Optional Auth & Guest Mode:** Keystore HMAC-protected guest play counter on Android plus an optional standalone Ktor Email OTP backend (`:backend-auth`).

## Screenshots

No screenshots have been committed to this repository yet. Genuine emulator/device screenshots can be added under `docs/screenshots/` in a future update.

## Technology Stack (Verified)

| Layer | Technology |
|---|---|
| Language | Kotlin `2.5.0` (Kotlin Multiplatform) |
| UI | Jetpack Compose / Compose Multiplatform `1.10.0`, Material 3, AndroidX Palette |
| Playback | AndroidX Media3 `1.11.2` (`media3-exoplayer`, `media3-session`, `media3-common`) |
| Networking & Serialization | Ktor `3.6.3` (`OkHttp` on Android, `Darwin` on iOS), `kotlinx-serialization-json` `1.13.0` |
| Image Loading | Coil `3.3.0` (`coil-compose`, `coil-network-ktor3`) |
| Persistence | Room `2.8.5` (schema v4, explicit migrations), DataStore Preferences `1.3.0` |
| DI & Concurrency | Koin `4.2.2`, `kotlinx-coroutines` `1.11.0` |
| Backend (optional) | Ktor Server CIO (`:backend-auth`) with SMTP / Resend email sender |
| Build | Gradle `9.6.0`, AGP `9.5.3`, KSP `2.3.16`, `minSdk 24`, `targetSdk 37`, `compileSdk 37` |

> **Note:** Musify does **not** use Capacitor, Cordova, JavaScript/React UI, or WebView playback.

## Architecture Overview

See [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) for the full module diagram, playback/download pipelines, Room schema, and security boundaries.

```text
Musify/
├── app/               # Android entry point, navigation shell, Koin DI
├── core/              # Multiplatform utils, logging, crypto, Indian text normalization
├── domain/            # Pure models, provider contracts, deduplicator, search ranker, LRC parser
├── data/              # Ktor provider adapters, source resolver, playback controller, repositories
├── designsystem/      # Shared Compose theme, components, download button, artwork palette
├── feature-home/      # Home feed, Recently Played, Trending Hindi, personalized discovery
├── feature-search/    # Multi-provider search, filters, Top Matches & Related Songs
├── feature-library/   # Liked songs, Downloads, Local Music, Downloaded & Cached playlists
├── feature-player/    # Full-screen Now Playing, queue, radio, gestures
├── feature-lyrics/    # Synchronized lyrics player
├── feature-settings/  # Profile, Email OTP auth, theme & playback settings, provider keys
├── platform-android/  # Media3 service, dual SimpleCache, Room DB, DownloadRepo, MediaStore, Keystore
├── platform-ios/      # Compose Multiplatform iOS bridge (requires macOS + Xcode)
├── backend-auth/      # Optional Ktor CIO Email OTP server
├── iosApp/            # Xcode project wrapper
└── docs/              # Architecture, build, signing, and provider documentation
```

## Setup & Build

### Prerequisites
- Android Studio (verified on `AI-262.10968.63`)
- JDK 21+
- Android SDK API 37

### Steps
1. Clone the repository and open the root folder in Android Studio:
   ```powershell
   git clone https://github.com/hritikraj07/Musify.git
   ```
2. Let Android Studio generate `local.properties` (with `sdk.dir`) and sync Gradle.
3. *(Optional)* Add provider credentials from [`local.properties.example`](local.properties.example) to `local.properties` (never commit secrets).
4. Run tests, build the debug APK, or run Lint:
   ```powershell
   .\gradlew.bat :core:jvmTest :domain:jvmTest :data:jvmTest --console=plain
   .\gradlew.bat :app:assembleDebug --console=plain
   .\gradlew.bat :app:lintDebug --console=plain
   ```
   Debug APK output: `app/build/outputs/apk/debug/app-debug.apk` (application ID: `com.musify.app.debug`).

Full build, signing, backend, and iOS notes are in [`docs/BUILDING.md`](docs/BUILDING.md) and [`docs/BUILD_AND_SIGNING.md`](docs/BUILD_AND_SIGNING.md).

## API & Provider Configuration

All API keys are optional and read from gitignored `local.properties` or environment variables at build time:

| Key | Purpose | Required? |
|---|---|---|
| `JAMENDO_CLIENT_ID` | Enables Jamendo v3.0 Creative Commons catalog | Optional |
| `AUDIUS_API_KEY` | Raises Audius API rate limits | Optional |
| `DISCOGS_TOKEN` | Enriches release metadata & artwork (60 req/min) | Optional |
| `MUSIXMATCH_API_KEY` | Enables licensed Musixmatch lyrics | Optional |
| `YOULYPLUS_BASE_URL` | Overrides default LyricsPlus base URL | Optional |
| `YOUTUBE_API_KEY` | YouTube Data API v3 key (metadata/charts) | Optional |
| `AUDIO_API_BASE_URL` | Connects your own authorized full-track audio backend | Optional |
| `AUTH_BACKEND_BASE_URL` | Connects the optional `:backend-auth` OTP server | Optional |
| `SPOTIFY_CLIENT_ID` | Enables official Spotify OAuth 2.0 PKCE playlist importing (no client secret) | Optional |
| `SYNC_BACKEND_BASE_URL` | Default server URL for real-time Listen Together (`/ws/listen-together`) | Optional |

Full provider capabilities and licensing details live in [`docs/PROVIDER_ECOSYSTEM.md`](docs/PROVIDER_ECOSYSTEM.md).

## Current Limitations & Known Status

- **External configuration:** Official Spotify playlist import requires `SPOTIFY_CLIENT_ID` with redirect URI `musify://spotify-callback` registered in the Spotify Developer Dashboard. Listen Together requires deploying `:backend-auth` (or providing a reachable `SYNC_BACKEND_BASE_URL` / `AUTH_BACKEND_BASE_URL`). Both screens honestly report missing configuration rather than simulating fake results.
- **Commercial copyrighted catalogs:** Without a licensed full-track backend (`AUDIO_API_BASE_URL`), commercial Bollywood/major-label tracks not available on open catalogs (`Free To Use`, `Audius`, `Jamendo`, `Internet Archive`) legitimately play 30-second iTunes previews and cannot be downloaded offline.
- **ccMixter:** As of 2026-12-26, `ccmixter.org/api/query` returned HTTP 200 with an empty `0`-byte `text/html` body during live probes; the adapter remains intact for when the service recovers.
- **Physical-device testing:** Verification runs on the Android 17 emulator (`Medium_Phone_API_37.0`). Physical handset testing (e.g., OEM battery policies, lock-screen media controls on OnePlus/OxygenOS, Bluetooth headset buttons, two-device Listen Together) is still pending.
- **iOS build:** Source modules exist (`:platform-ios`, `iosApp/`), but Xcode compilation and signing require macOS.

## License & Third-Party Notices

Musify is distributed under the **GNU General Public License v3.0 ([`LICENSE`](LICENSE))** because it adapts theme tokens and Home/Search UI patterns from **Echo Music** (`EchoMusicApp/Echo-Music`, `v1.4.13`, GPL-3.0). See [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md) and [`docs/ECHO_PARITY_MATRIX.md`](docs/ECHO_PARITY_MATRIX.md) for full attribution, exact reference commit hashes, and components explicitly excluded (`YTPlayerUtils`, cipher/signature extraction, and `sp_dc` cookie scraping).

## Supporting Documentation

- [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) — Architecture, pipelines, database schema
- [`docs/BUILDING.md`](docs/BUILDING.md) — Setup, tests, lint, APK generation
- [`docs/BUILD_AND_SIGNING.md`](docs/BUILD_AND_SIGNING.md) — Release signing & iOS archive guide
- [`docs/PROVIDER_ECOSYSTEM.md`](docs/PROVIDER_ECOSYSTEM.md) — Provider matrix & preview honesty rules
- [`ECHO_FEATURES_IMPLEMENTATION.md`](ECHO_FEATURES_IMPLEMENTATION.md) — Echo Music research & recommendations
- [`DEVELOPMENT_ENVIRONMENT.md`](DEVELOPMENT_ENVIRONMENT.md) — Workstation tooling audit
- [`CONTRIBUTING.md`](CONTRIBUTING.md) — Contribution guidelines
- [`CHANGELOG.md`](CHANGELOG.md) — Release baseline notes

## License

No license file has been added to this repository yet. Until a license is explicitly chosen and committed, all rights remain reserved by the author.

## Author

**Hritik Raj** — [@hritikraj07](https://github.com/hritikraj07)
