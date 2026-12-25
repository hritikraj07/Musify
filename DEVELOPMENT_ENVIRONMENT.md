# Development Environment

Verified workstation audit for **Musify** as of **2026-12-26** (Windows).

## Tooling Summary

| Tool | Detected Version / Path | Status |
|---|---|---|
| **Operating System** | Windows | Verified |
| **Android Studio** | `AI-262.10968.63.2623.17261753` | Installed |
| **Android SDK** | `C:\Users\hriti\AppData\Local\Android\Sdk` (`compileSdk 37`, `targetSdk 37`, `minSdk 24`) | Configured |
| **Gradle Wrapper** | `9.6.0` (`gradle/wrapper/gradle-wrapper.properties`) | Configured |
| **Android Gradle Plugin** | `9.5.3` (`gradle/libs.versions.toml`) | Configured |
| **Kotlin** | `2.5.0` (KMP + Compose Multiplatform `1.10.0`) | Configured |
| **JDK (PATH `java`)** | OpenJDK `21.0.13.1` LTS (`C:\Program Files\Microsoft\jdk-21.0.13.102-hotspot\`) | Installed |
| **JDK (`JAVA_HOME`)** | OpenJDK `25.0.5.1+2` (`C:\Users\hriti\AppData\Local\Programs\Java\jdk-25.0.5.1+2`) | Installed (satisfies Ghidra 12.2 `java.min=25`) |
| **Git** | `2.55.0.windows.5` | Installed |
| **Node.js / npm** | Node `v24.21.0` / npm `11.19.0` | Installed (see REA version note below) |
| **Python** | `3.11.9` | Installed |
| **GitHub CLI (`gh`)** | Not installed | Manual repo metadata update needed |
| **Capacitor** | Not used | Musify is native KMP/Compose Multiplatform (no `package.json`, no WebView) |

## Reverse Engineering & Research Tools

### REA (`rea-agents`)
- **Installed version:** `rea-agents@7.2.0` (global npm package at `C:\Users\hriti\AppData\Roaming\npm\rea.ps1`).
- **MCP integration:** Registered in the IDE MCP toolset under server `rea`.
- **Known CLI mismatch:** Running `rea --version` reported:
  > `REA requires Node.js 22.x (>=22.23.4), 24.x (>=24.22.1), 26.12.1+; this process runs Node.js 24.21.0.`
- **Action needed (optional):** If using the standalone `rea` CLI outside the IDE, upgrade Node.js to `>=24.22.1` (or `>=22.23.4` LTS). System Node was not modified automatically.

### Ghidra
- **Installed version:** `Ghidra 12.2 PUBLIC` (`2026-Oct-16`, revision `8ca9077040cc43cd790babcfccf19475622a3e9a`).
- **Location:** `C:\Users\hriti\AppData\Local\Programs\Ghidra\ghidra_12.2_PUBLIC\`
- **Java requirement:** `application.java.min=25` (satisfied by `JAVA_HOME=jdk-25.0.5.1+2`).
- **Verification:** `support\analyzeHeadless.bat -help` executed cleanly and printed full headless analyzer usage.
- **Usage boundary:** Reserved for legitimate, authorized analysis only.

## Cloned Reference Repositories (Outside Musify)

Reference repositories are kept strictly outside the Musify repository (never committed or copied into production source):

| Repository | URL | Commit / Version | License | Local Research Path | Purpose |
|---|---|---|---|---|---|
| **Echo Music** | `https://github.com/EchoMusicApp/Echo-Music` | `aacfe545e390a8354dfebd49951a813f8c6bb9ae` (`v1.4.13`, `versionCode 174`) | **GPL-3.0** | Session scratch (`scratch/Echo-Music`) | Architectural study only; zero GPL-3.0 code copied into Musify |

## Musify Local Configuration (`local.properties`)

`local.properties` is gitignored and holds machine-local SDK path and optional provider keys. Detected keys (values redacted):

- `sdk.dir`
- `JAMENDO_CLIENT_ID`
- `DISCOGS_TOKEN`
- `YOUTUBE_API_KEY`

See [`local.properties.example`](local.properties.example) for all supported optional keys (`AUDIUS_API_KEY`, `MUSIXMATCH_API_KEY`, `YOULYPLUS_BASE_URL`, `AUDIO_API_BASE_URL`, `AUTH_BACKEND_BASE_URL`).

## Android Verification Target

- **Emulator:** `Medium_Phone_API_37.0(AVD) - 17` (`emulator-5554`)
- **Debug Application ID:** `com.musify.app.debug`
- **Debug APK Output:** `app/build/outputs/apk/debug/app-debug.apk`
