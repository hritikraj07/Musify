# MUSIFY Build & Signing Guide

## 1. Provider Credentials (Optional)
Copy `local.properties.example` entries into `local.properties` (never commit secrets):
```properties
JAMENDO_CLIENT_ID=your_jamendo_client_id
AUDIUS_API_KEY=your_audius_api_key
```
For iOS, copy `iosApp/Configuration/Secrets.xcconfig.example` to `iosApp/Configuration/Secrets.xcconfig`.

## 2. Android Debug APK
```powershell
.\gradlew.bat :app:assembleDebug
```
Output APK:
`app/build/outputs/apk/debug/app-debug.apk`

## 3. Android Signed Release APK & App Bundle (AAB)
1. Generate a release keystore (if you don't have one):
   ```powershell
   keytool -genkey -v -keystore musify-release.jks -keyalg RSA -keysize 2048 -validity 10000 -alias musify
   ```
2. Add a signing config in `app/build.gradle.kts` reading `RELEASE_STORE_FILE`, `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS`, and `RELEASE_KEY_PASSWORD` from a gitignored `keystore.properties` or CI environment variables (never commit keystore passwords).
3. Build release APK (R8 enabled):
   ```powershell
   .\gradlew.bat :app:assembleRelease
   ```
   Output: `app/build/outputs/apk/release/app-release-unsigned.apk` (or `app-release.apk` once signing config is attached).
4. Build Android App Bundle (AAB) for Google Play:
   ```powershell
   .\gradlew.bat :app:bundleRelease
   ```
   Output: `app/build/outputs/bundle/release/app-release.aab`.

## 4. iOS Build & Xcode Archive (Requires macOS + Xcode)
> iOS compilation, signing, and `.ipa` archiving cannot run on Windows and must be executed on macOS.
1. Open `iosApp/Musify.xcodeproj` in Xcode on macOS.
2. Select the `Musify` target -> **Signing & Capabilities**:
   - Set your Apple Developer Team.
   - Verify Bundle Identifier is `com.musify.app`.
   - Ensure **Background Modes -> Audio, AirPlay, and Picture in Picture** is enabled (`UIBackgroundModes: audio` in `Info.plist`).
3. Xcode's `Compile Kotlin Multiplatform Framework` build phase invokes:
   ```sh
   ./gradlew :platform-ios:embedAndSignAppleFrameworkForXcode
   ```
4. Build/run on iOS Simulator or device (`Cmd+R`), or choose **Product -> Archive** to export/distribute a signed `.ipa`.
