# Contributing to Musify

Thanks for helping improve **Musify**!

## Project Conventions

- **Architecture:** Follow the existing KMP + Compose Multiplatform module boundaries documented in [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md). Keep business rules and pure models in `:core` and `:domain`, network/provider logic in `:data`, shared UI in `:designsystem` / `:feature-*`, and Android-only APIs in `:platform-android`.
- **Provider Compliance:** Do not add DRM bypasses, unauthorized stream extractors, cookie-scraping authentication, or hardcoded API keys. Always keep `PlaybackAvailability` separate from `isDownloadable` permission flags.
- **Licensing:** Check third-party licenses before importing code or dependencies. Do not copy GPL-3.0 code into Musify without an explicit licensing decision from the repository owner.
- **Secrets:** Never commit `local.properties`, keystores (`*.jks`, `*.keystore`), `keystore.properties`, `Secrets.xcconfig`, `.env`, or API tokens.
- **Code Style:** Follow official Kotlin formatting (`kotlin.code.style=official`) and add targeted JVM unit tests for new parsing, ranking, resolution, or provider mapping logic.

## Before Opening a Pull Request

1. Create a focused feature or bug-fix branch from `main`.
2. Make sure changes compile cleanly and run:
   ```powershell
   .\gradlew.bat :core:jvmTest :domain:jvmTest :data:jvmTest --console=plain
   .\gradlew.bat :app:assembleDebug --console=plain
   .\gradlew.bat :app:lintDebug --console=plain
   ```
3. Describe what changed, why, and how it was tested (including whether verification ran on an emulator or a physical device).
4. Keep documentation (`README.md`, `docs/PROVIDER_ECOSYSTEM.md`, `docs/ARCHITECTURE.md`) in sync when adding providers or altering module structure.
