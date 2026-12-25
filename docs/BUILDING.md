# Building & Running Musify

For release keystore setup and iOS Xcode signing details, also see [`docs/BUILD_AND_SIGNING.md`](BUILD_AND_SIGNING.md).

## Prerequisites

- **Android Studio** (verified on `AI-262.10968.63`)
- **JDK 21+** (`JAVA_HOME` configured; verified with OpenJDK `21.0.13.1` and `25.0.5.1+2`)
- **Android SDK** (`compileSdk 37`, `targetSdk 37`, `minSdk 24`)
- **macOS + Xcode** only if compiling `:platform-ios` / `iosApp/`

## 1. Local Configuration (Optional Provider Keys)

Android Studio writes `sdk.dir` automatically into `local.properties` (gitignored). To enable optional providers, copy keys from [`../local.properties.example`](../local.properties.example) into `local.properties`:

```properties
JAMENDO_CLIENT_ID=
AUDIUS_API_KEY=
MUSIXMATCH_API_KEY=
YOULYPLUS_BASE_URL=
DISCOGS_TOKEN=
YOUTUBE_API_KEY=
AUDIO_API_BASE_URL=
AUTH_BACKEND_BASE_URL=
```

Missing optional keys disable only their respective provider; the app still builds, launches, searches, and plays music from keyless open catalogs (`Free To Use`, `Audius`, `Internet Archive`, `LRCLIB`, `YouLyPlus`, local `MediaStore`).

## 2. Open & Run in Android Studio

1. Open the repository root folder in Android Studio.
2. Allow Gradle Sync to finish (uses Gradle `9.6.0` wrapper and AGP `9.5.3`).
3. Select the **`app`** run configuration and an Android emulator/device (API 24+).
4. Click **Run**.

## 3. Command-Line Build, Tests & Lint (Windows PowerShell)

```powershell
# Run shared JVM unit tests (:core, :domain, :data)
.\gradlew.bat :core:jvmTest :domain:jvmTest :data:jvmTest --console=plain

# Build debug APK
.\gradlew.bat :app:assembleDebug --console=plain

# Install debug APK onto connected emulator or device
.\gradlew.bat :app:installDebug --console=plain

# Run Android Lint
.\gradlew.bat :app:lintDebug --console=plain
```

**Debug APK output:** `app/build/outputs/apk/debug/app-debug.apk`  
**Debug Application ID:** `com.musify.app.debug`

## 4. Optional Auth Backend (`:backend-auth`)

Configure SMTP or Resend environment variables listed in [`../local.properties.example`](../local.properties.example), then run:

```powershell
.\gradlew.bat :backend-auth:run
```

Point `AUTH_BACKEND_BASE_URL` in `local.properties` to `http://10.0.2.2:8080` for the Android emulator or your HTTPS deployment URL for production devices.

## 5. Latest Verified Build Status (2026-12-26)

- `:core:jvmTest`: `8` passed, `0` failed, `0` skipped
- `:domain:jvmTest`: `11` passed, `0` failed, `0` skipped
- `:data:jvmTest`: `58` passed, `0` failed, `0` skipped
- **Total JVM tests:** `77` passed, `0` failed, `0` skipped
- `:app:lintDebug`: `BUILD SUCCESSFUL` (`0` errors; `12` advisory notices)
- `:app:installDebug`: Installed and verified on `Medium_Phone_API_37.0(AVD) - 17` (`emulator-5554`)
- `app/build/outputs/apk/debug/app-debug.apk`: `30,575,742` bytes
