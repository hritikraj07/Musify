# Musify Open-Source API & Provider Ecosystem

This document records every music API, open-source project, and data provider audited for **Musify**, their capabilities, authentication requirements, licensing terms, rate limits, and exact integration status.

> **MusiSurf Audit Note:** No local `MusiSurf` repository or directory was found on this workstation (`PLAYGROUND`, `Documents`, `Desktop`, `OneDrive`). Musify builds directly on its existing native Android/KMP architecture while expanding it with maintained, legitimate open-source APIs.

---

## Architecture Overview

All providers are decoupled from UI and playback via shared interfaces in [ProviderInterfaces.kt](file:///C:/Users/hriti/OneDrive/Documents/PLAYGROUND/Android-Studio/Musify/domain/src/commonMain/kotlin/com/musify/domain/provider/ProviderInterfaces.kt) and registered in [MusicSourceManager.kt](file:///C:/Users/hriti/OneDrive/Documents/PLAYGROUND/Android-Studio/Musify/data/src/commonMain/kotlin/com/musify/data/source/MusicSourceManager.kt) (Koin DI in [MusifyModule.kt](file:///C:/Users/hriti/OneDrive/Documents/PLAYGROUND/Android-Studio/Musify/app/src/main/kotlin/com/musify/app/di/MusifyModule.kt)):

- `SearchProvider` / `MetadataProvider` — catalog discovery, search, related tracks, popular/new releases
- `PlaybackStreamProvider` — direct authorized stream URLs
- `MusicMetadataEnricher` — canonical ISRC, MBID, release dates, aliases, album metadata
- `ArtworkProvider` — approved high-resolution album covers
- `RecommendationProvider` — fresh releases, similar artists, artist top recordings
- `RadioStationProvider` — live internet radio directory (strictly non-downloadable)
- `LyricsProvider` — synchronized word/line/plain lyrics
- `LocalMusicProvider` — user-owned device audio (`MediaStore`)

All audio playback flows through Musify's single shared **Media3 ExoPlayer** engine and centralized `AudioSourceResolverImpl` pipeline.

---

## Integrated Providers Matrix

| Provider | Category | Full-Length Audio? | Downloadable? | Auth Required? | Rate Limit / Key Notes | GitHub / Docs & License |
|---|---|---|---|---|---|---|
| **Local Device (`MediaStore`)** | Local Audio | **Yes** | N/A (local) | Runtime audio permission | Device storage | Android SDK (`Apache-2.0`) |
| **Audius** (`api.audius.co/v1`) | Search, Trending, Related, Full Audio | **Yes** (indie/creator catalog) | Track flag (`is_downloadable`) | Optional (`AUDIUS_API_KEY`) | Free tier keyless; higher limits with key | [AudiusProject](https://github.com/AudiusProject) (`Apache-2.0` / open protocol) |
| **Free To Use** (`api.freetouse.com/v3`) | Search, Popular, New, Related, Full Audio | **Yes** (1,687+ MP3 tracks) | **Yes** (Free To Use License) | **No** | Open public API; skips `is_premium` items | [Free To Use OpenAPI](https://api.freetouse.com/v3/openapi.json) (Free To Use License) |
| **ccMixter** (`ccmixter.org/api/query`) | Search, New, Full Audio | **Yes** (CC MP3 tracks) | **Yes** (CC terms) | **No** | Queries with `dataview=links_dl&format=json` | [ccMixter](https://ccmixter.org) (Creative Commons) |
| **Jamendo** (`api.jamendo.com/v3.0`) | Search, Popular, New, Full Audio | **Yes** (CC catalog) | Track flag (`audiodownload_allowed`) | **Yes** (`JAMENDO_CLIENT_ID`) | Gracefully disabled until configured | [Jamendo API](https://developer.jamendo.com/v3.0) (CC / Developer Terms) |
| **Internet Archive** (`archive.org`) | Search, Public Domain Full Audio | **Yes** (open collections) | **Yes** (MP3 files) | **No** | Public archive etiquette; skips `<20s` files | [internetarchive](https://github.com/internetarchive) (Public domain / CC per item) |
| **Authorized Custom Backend** (`AUDIO_API_BASE_URL`) | Search, Full Audio, Signed URL Refresh | **Yes** (when backend supplies licensed audio) | **Strict flag** (`isDownloadable == true` & non-preview; default `false`) | Optional (`AUDIO_API_KEY` Bearer) | Disabled gracefully when blank; never logs secrets | Self-hosted / licensed backend contract below |
| **Radio Browser** (`de1.api.radio-browser.info/json`) | Live Internet Radio (IN & global) | **Live stream** (`durationMs = 0`) | **No** | **No** | Requires `User-Agent`; HTTPS-only filtered | [radio-browser](https://www.radio-browser.info) (`GPL-3.0` / public database) |
| **MusicBrainz + Cover Art Archive** | Metadata Enricher, ISRC, Artwork | No (metadata/art) | No | **No** | **Strict 1 req/sec** (`Mutex` paced) + meaningful `User-Agent` | [metabrainz](https://github.com/metabrainz) (Core data `CC0`) |
| **ListenBrainz** (`api.listenbrainz.org/1`) | Fresh Releases, Similar Artists, Top Recordings | No (discovery) | No | **No** (public reads) | Meaningful `User-Agent`; token only for submissions | [metabrainz/listenbrainz-server](https://github.com/metabrainz/listenbrainz-server) (`GPL-2.0` / public data) |
| **Discogs** (`api.discogs.com`) | Optional Release Metadata & Artwork | No (metadata/art) | No | **Yes** (`DISCOGS_TOKEN`) | 60 req/min authenticated; tracks `X-Discogs-Ratelimit-Remaining` | [Discogs API](https://www.discogs.com/developers) (Developer Terms / CC0 dumps) |
| **Apple iTunes Search (`IN`)** | Catalog Search, **30s Preview Fallback** | **No — 30s preview only** | **No** | **No** | Strictly labeled `"30-second preview"` | Apple Search API Terms |
| **Apple Marketing Tools India Charts** | Ranked India Top Songs Chart | **No — preview/metadata** | **No** | **No** | Resolved lazily via `AudioSourceResolverImpl` | Apple RSS Feed |
| **YouTube Music (InnerTube)** | Metadata, Indian/Global Search, Related | **No (metadata only)** | **No** | **No** | Never treated as an authorized audio stream | Public InnerTube JSON metadata |
| **LRCLIB** (`lrclib.net`) | Line-Synced & Plain Lyrics | N/A | N/A | **No** | Community open-source database | [lrclib/lrclib](https://github.com/lrclib/lrclib) |
| **YouLyPlus / LyricsPlus** | Word/Syllable-Synced & Line-Synced Lyrics (unofficial aggregator; see license notice below) | N/A | N/A | Optional (`YOULYPLUS_BASE_URL`) | Live mirror `lyricsplus.binimum.org` (`HTTP 200`); `20 req/10s` sliding limit; supports `isrc` + sub-second `duration` (`apple,lyricsplus,spotify,qq,deezer`). Offline mirrors (`prjktla.my.id` `530`, `vercel` `402`, `workers.dev` `404`) removed. | [ibratabian17/LyricsPlus](https://github.com/ibratabian17/LyricsPlus) (`Apache-2.0`) |
| **Musixmatch** | Licensed Lyrics (optional) | N/A | N/A | **Yes** (`MUSIXMATCH_API_KEY`) | Gracefully disabled without key | Musixmatch Developer Terms |
| **lyrics.ovh** | Plain Lyrics Fallback | N/A | N/A | **No** | Best-effort fallback behind LRCLIB | Public REST API |

---

## Evaluated & Rejected / Deferred Integrations

- **Unauthorized YouTube/Spotify/JioSaavn stream extractors & DRM bypass tools:** Rejected. Musify never bypasses DRM, subscriptions, signed stream gates, or provider access controls.
- **Abandoned / unmaintained lyrics scrapers:** Rejected in favor of LRCLIB, YouLyPlus/LyricsPlus, and optional licensed Musixmatch.
- **Paid-only commercial catalogs without developer credentials:** Not bundled as fake/mock providers. To stream mainstream copyrighted Bollywood/Punjabi/Tamil/Telugu/Bengali/English tracks in full, integrate an officially licensed SDK/API (e.g., Spotify, Apple MusicKit, or your own licensed backend).

---

## Configuration (`local.properties` / Environment Variables)

All optional secrets are read from `local.properties` or environment variables at build time (never hardcoded in Kotlin source or committed to Git). See [local.properties.example](file:///C:/Users/hriti/OneDrive/Documents/PLAYGROUND/Android-Studio/Musify/local.properties.example):

```properties
JAMENDO_CLIENT_ID=      # Enables Jamendo v3.0 Creative Commons full-length catalog
AUDIUS_API_KEY=         # Optional higher rate limits on Audius
MUSIXMATCH_API_KEY=     # Enables licensed Musixmatch lyrics
YOULYPLUS_BASE_URL=     # Optional self-hosted/custom LyricsPlus base URL
DISCOGS_TOKEN=          # Enables Discogs release metadata & artwork (60 req/min)
AUDIO_API_BASE_URL=     # Optional authorized custom streaming backend base URL
AUDIO_API_KEY=          # Optional Bearer token for AUDIO_API_BASE_URL (avoid static secrets in public APKs)
AUTH_BACKEND_BASE_URL=  # Optional :backend-auth OTP server base URL
```

Missing optional keys disable only that individual provider without blocking app startup, search, or playback.

---

## Authorized Custom Backend Contract (`AuthorizedCustomCatalogProvider`)

Open catalogs (`Free To Use`, `Audius`, `Jamendo`, `Internet Archive`) do not legally carry most commercial Bollywood, Punjabi, or major-label international recordings. To play full-length licensed recordings or your own legally owned personal library, configure `AUDIO_API_BASE_URL` (and optional `AUDIO_API_KEY`) in gitignored `local.properties`:

1. **Search endpoint:** `GET {AUDIO_API_BASE_URL}/search?q={query}&limit={n}&offset={offset}`
   - Optional header when `AUDIO_API_KEY` is non-blank: `Authorization: Bearer <token>`
   - Response JSON (`results`, `items`, or `data`):
     - `id`, `title` (or `name`), `artist`, `album`, `durationMs` (or `durationSec`), `artworkUrl`, `streamUrl` (direct `http://` or `https://`), `codec`, `bitrateKbps`, `language`, `isrc`
     - `isDownloadable` (`Boolean?` — **defaults to `false` when omitted**; explicit `false` blocks downloads; preview tracks are never downloadable)
     - `isPreviewOnly` (`Boolean` — default `false`; known preview hosts/patterns are coerced to `true`)
     - `expiresAtMs` (`Long?` — epoch ms; triggers automatic refresh 30s before expiry)
     - Optional pagination fields: `total`, `hasMore`
2. **Stream refresh endpoint:** `GET {AUDIO_API_BASE_URL}/resolve?id={providerTrackId}`
   - Returns `{ "id", "streamUrl", "expiresAtMs", "isDownloadable", "isPreviewOnly", "durationMs" }`
   - Returned `id` must match the requested `providerTrackId` when present; mismatched IDs, expired timestamps, non-HTTP URLs, and preview URLs are rejected safely without retry loops (30s per-track cooldown on 401/403/404/invalid payloads).
3. **HTTP status handling:** `401`/`403` → `Unauthorized`, `404` → `NotFound`, `429` → `RateLimited` (respects `Retry-After` and triggers provider cooldown), `5xx` → `ProviderUnavailable`.
4. **Offline download support:** Streams must support HTTP `Accept-Ranges: bytes` (206 Partial Content) for pause/resume in `AndroidDownloadRepository`.
5. **Security note:** Any `AUDIO_API_KEY` embedded via `BuildConfig` into a distributed APK can be extracted by reverse engineering. Use short-lived user-scoped tokens or server-side authentication for production distribution.
6. **Testing with your own library:** Point `AUDIO_API_BASE_URL` at a local server serving legally owned MP3/M4A files (e.g., `http://10.0.2.2:<port>` on the Android emulator) with `isDownloadable: true` only for files you own and authorize for offline caching.

---

## Preview Honesty & Source Resolution Rules

1. **Priority:** Local device (`MediaStore`) / Offline download → Unexpired cached `FULL_TRACK` (30-min TTL) → Direct full-track URL → ISRC enrichment via MusicBrainz/Discogs → Strict cross-provider full-track search (`Audius`, `Free To Use`, `ccMixter`, `Jamendo`, `Internet Archive`) → Strict `"30-second preview"` fallback (only for metadata-only/preview tracks, never on reconnect/error recovery of a full-track source) → `EXPIRED_OR_INVALID` or `UNAVAILABLE`.
2. **Never fake full playback:** Preview clips always display `"30-second preview"`, show accurate `0:30` playable duration, and disable offline download controls.
3. **Runtime guard:** `Media3PlaybackEngine` detects any stream whose measured ExoPlayer duration is `<= 38s` despite claiming `>= 60s` metadata and reclassifies it as a non-downloadable preview.
