# MUSIFY Music Provider Integrations & Architecture

MUSIFY decouples all music services behind domain interfaces in `:domain/provider/ProviderInterfaces.kt`:
- `SearchProvider`
- `MetadataProvider`
- `PlaybackStreamProvider`
- `ArtworkProvider`
- `LyricsProvider`
- `LocalMusicProvider`

## 1. Audius Discovery API (`AudiusMusicProvider`)
- **Base URL**: `https://api.audius.co/v1` (`app_name=MUSIFY`)
- **Authentication**: Public read & streaming endpoints work without mandatory keys. Optional `AUDIUS_API_KEY` can be configured in `local.properties` or Settings -> Provider credentials to scale rate limits via the `x-api-key` header.
- **Supported Features**:
  - Track, artist, album (`type=album`), and playlist search with `offset` pagination.
  - Popular tracks (`/tracks/trending`), new/underground releases (`/tracks/trending/underground`), trending playlists (`/playlists/trending`), related tracks (`/tracks/{id}/related`), and artist catalogs (`/users/{id}/tracks`).
  - Full-length audio streaming (`/tracks/{id}/stream`), skipping `is_stream_gated` and non-streamable items.
  - Multi-resolution artwork (`150x150`, `480x480`, `1000x1000`).
- **Limitations**:
  - Audius does not expose guaranteed bitrate/codec metadata on track listings; MUSIFY labels it honestly as `"Audius Stream"` (`isVerified = false`) and never falsely claims Lossless/HD.
  - Write actions (liking/saving on Audius) require OAuth; MUSIFY keeps user likes, playlists, and history locally in Room.

## 2. Jamendo API v3.0 (`JamendoMusicProvider` — Optional)
- **Base URL**: `https://api.jamendo.com/v3.0`
- **Authentication**: Requires a registered `client_id` from `https://developer.jamendo.com/`. Configured via `JAMENDO_CLIENT_ID` in `local.properties` (Android) / `Secrets.xcconfig` (iOS) or Settings -> Provider credentials. Never hardcoded.
- **Terms & Limitations**:
  - Independent Creative Commons catalog; commercial usage depends on individual track CC licenses or Jamendo Pro licensing.
  - When `client_id` is empty, `JamendoMusicProvider.capabilities().isConfigured` is `false` and the aggregator skips it cleanly.

## 3. LRCLIB (`LrclibProvider`)
- **Base URL**: `https://lrclib.net/api`
- **Authentication**: None required; identifies itself with `User-Agent: MUSIFY/1.0 (https://musify.app)` per LRCLIB guidelines.
- **Supported Features**:
  - Exact lookup (`/api/get`) using cleaned title, artist, album, and duration.
  - Verified search fallback (`/api/search`) enforcing artist/title match and duration proximity (`<= 8s`) so unrelated lyrics are never shown.
  - Synchronized LRC timestamps (`[MM:SS.xx]`), plain lyrics fallback, and instrumental detection.

## 4. Local Device Audio (`MediaStoreLocalMusicProvider`)
- **Android**: Uses `MediaStore.Audio.Media` with `READ_MEDIA_AUDIO` (API 33+) or `READ_EXTERNAL_STORAGE` (API 24-32), requested only in context from Library -> On Device.
- **Verified Audio Quality**: Displays codec and bitrate when reported by MediaStore (`isVerified = true`).
- **iOS Note**: `LocalMusicProvider` on iOS currently returns an empty list unless `MPMediaLibrary` authorization and asset export wiring are enabled on macOS.

## 5. Guest Limit & Entitlement Enforcement Boundaries
- **Guest Mode**: 20 free song plays tracked locally. Pausing, resuming, seeking, or replaying the currently active track does not consume a play.
- **Tamper Resistance**: On Android, the guest play counter is signed using an HMAC-SHA256 key stored in `AndroidKeyStore` (`KeystoreBackedAccountStore`). Editing the DataStore value invalidates the HMAC and locks guest plays.
- **Honest Security Boundary**: Without a trusted backend server and device attestation (Play Integrity / App Attest), uninstalling the app or clearing all OS app data wipes both DataStore and the app's Keystore key. For production monetization (`₹349/year` manual annual pass), subscription entitlements and receipts must be verified on a trusted server via Google Play Billing / StoreKit.
