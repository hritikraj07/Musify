# Third-Party Notices & GPL-3.0 Attribution

Musify incorporates design tokens and adapted UI architecture patterns from **Echo Music**, licensed under the **GNU General Public License v3.0 (GPL-3.0)**. Per GPL-3.0 Sections 4–5, the complete GNU GPL-3.0 license text is included in [`LICENSE`](LICENSE), and corresponding source code for this derivative work is published in this repository.

## Echo Music (GPL-3.0)

- **Official Repository:** https://github.com/EchoMusicApp/Echo-Music *(note: the legacy path `github.com/iad1tya/Echo-Music` resolves to `Repository not found`; the official maintained repository uses namespace `echo.music.iad1tya`)*
- **Authors:** Aditya Yadav (`iad1tya`) and Echo Music contributors (see upstream Git history; upstream headers also credit Metrolist Project `(C) 2026` and vivimusic Project `(C) 2026` under GPL-3.0).
- **Version Referenced:** Tag `v1.4.13` (`versionCode = 174`, commit `37c43ce265b60f9e515287e6926ff00a7412c9a6`), HEAD audited at commit `aacfe545e390a8354dfebd49951a813f8c6bb9ae`.
- **License:** GNU General Public License v3.0 (`LICENSE`).

### Files Adapted / Design Patterns Incorporated into Musify
| Echo Source File | Musify Target File | Modification Summary |
|---|---|---|
| `DESIGN.md`, `ui/theme/Theme.kt` (`DefaultThemeColor = 0xFFED5564`, `#121212`/`#FAFAFA`, `24dp`–`28dp` radii, flat elevation) | `designsystem/src/commonMain/kotlin/com/musify/designsystem/theme/MusifyTheme.kt`, `app/src/main/kotlin/com/musify/app/WrappedCardSharer.kt` | Adapted into Compose Multiplatform `MusifyColorTokens`, `MusifyRadii`, and Material 3 `ColorScheme` (`surfaceContainer*` hierarchy). Added AA-contrast light accent `#C63A48`. |
| `ui/screens/HomeScreen.kt` (chip bar + leading circular Surprise Me button, 2-column `HomeShortcutTile` grid, flat carousel hierarchy) | `feature-home/src/commonMain/kotlin/com/musify/feature/home/HomeScreen.kt` | Adapted layout patterns into Musify's KMP `HomeScreen` preserving Musify branding, `HomeViewModel`, and pull-to-refresh. |
| `ui/screens/search/SearchScreen.kt` (`Search` 24sp bold header, 56dp stadium-pill bar, full-width `ChartsEntryCard`, 2-column discover grid) | `feature-search/src/commonMain/kotlin/com/musify/feature/search/SearchScreen.kt` | Adapted layout patterns into Musify's KMP `SearchScreen` preserving Musify's language picker, debounced search, `SearchRanker`, and `Top Matches` / `Related Songs`. |

### Echo Modules Explicitly **NOT** Copied or Ported
To respect copyright, platform Terms of Service, and provider access controls, the following Echo modules were **audited read-only and intentionally excluded**:
- `utils/YTPlayerUtils.kt`, `utils/cipher/*`, `utils/potoken/*`, `NewPipeExtractor` (`BravePipe`) — YouTube signature/cipher deobfuscation and unauthorized raw audio stream extraction.
- `spotify/SpotifyAuth.kt` — `sp_dc` WebView cookie extraction and rotating TOTP secret scraping (replaced by Musify's official OAuth 2.0 PKCE implementation with `SPOTIFY_CLIENT_ID`).
- `listentogether/ListenTogetherServers.kt` hardcoded third-party community server URLs (replaced by Musify's self-hostable `:backend-auth` WebSocket hub).
- Echo Music logos, icons, and bundled font files (`google_sans_flex`, `outfit`, `plus_jakarta_sans`, `sans_flex`) — Musify retains its own branding and system font family.

## Other Open-Source Dependencies (Summary)
- **Kotlin / Compose Multiplatform** — Apache-2.0
- **AndroidX Media3 (`1.11.2`), Room (`2.8.5`), DataStore (`1.3.0`), Palette** — Apache-2.0
- **Ktor (`3.6.3`), Koin (`4.2.2`), kotlinx-coroutines (`1.11.0`), kotlinx-serialization (`1.13.0`), Coil (`3.3.0`)** — Apache-2.0
- **Eclipse Angus Mail (`2.0.5`)** — EPL-2.0 / GPL-2.0 with Classpath Exception
