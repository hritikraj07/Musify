# Musify Architecture Index

The full verified architecture documentation lives in [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md).

Quick highlights:

- **Platform:** Native **Kotlin Multiplatform (KMP) + Compose Multiplatform** (`Android` primary, `iOS` secondary via `iosApp/`). No Capacitor, Cordova, or WebView wrapper.
- **Modules (14):** `:app`, `:core`, `:domain`, `:data`, `:designsystem`, `:feature-home`, `:feature-search`, `:feature-library`, `:feature-player`, `:feature-lyrics`, `:feature-settings`, `:platform-android`, `:platform-ios`, `:backend-auth`.
- **Playback:** AndroidX Media3 `ExoPlayer` (`1.11.2`) in `MusifyMediaService` (`MediaSessionService`), dual-deck crossfade, audio focus, lock-screen/notification controls, dual `SimpleCache`.
- **Downloads & Offline:** `AndroidDownloadRepository` + Room v4 (`downloaded_tracks`) + pinned `Downloaded` and `Cached` playlists + strict per-provider download permission enforcement.
- **Related Docs:**
  - [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) — module graph, pipelines, DB schema, security boundaries
  - [`docs/BUILDING.md`](docs/BUILDING.md) — setup, Gradle commands, tests, lint, APK generation
  - [`docs/PROVIDER_ECOSYSTEM.md`](docs/PROVIDER_ECOSYSTEM.md) — integrated music, lyrics, and metadata providers
  - [`ECHO_FEATURES_IMPLEMENTATION.md`](ECHO_FEATURES_IMPLEMENTATION.md) — Echo Music research and comparison
  - [`DEVELOPMENT_ENVIRONMENT.md`](DEVELOPMENT_ENVIRONMENT.md) — workstation tool audit (JDK, Gradle, REA, Ghidra)
