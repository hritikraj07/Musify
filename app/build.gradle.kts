import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

val localProps = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) {
        file.inputStream().use { load(it) }
    }
}

fun readSecretOrProperty(key: String): String {
    val fromProps = localProps.getProperty(key)?.trim().orEmpty()
    if (fromProps.isNotEmpty()) return fromProps
    return System.getenv(key)?.trim().orEmpty()
}

android {
    namespace = "com.musify.app"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.musify.app"
        minSdk = 24
        targetSdk = 37
        versionCode = 1
        versionName = "1.0.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        val jamendoClientId = readSecretOrProperty("JAMENDO_CLIENT_ID")
        val audiusApiKey = readSecretOrProperty("AUDIUS_API_KEY")
        val musixmatchApiKey = readSecretOrProperty("MUSIXMATCH_API_KEY")
        val youlyPlusBaseUrl = readSecretOrProperty("YOULYPLUS_BASE_URL")
        val discogsToken = readSecretOrProperty("DISCOGS_TOKEN")
        val youtubeApiKey = readSecretOrProperty("YOUTUBE_API_KEY")
        val audioApiBaseUrl = readSecretOrProperty("AUDIO_API_BASE_URL")
        val audioApiKey = readSecretOrProperty("AUDIO_API_KEY")
        val authBackendBaseUrl = readSecretOrProperty("AUTH_BACKEND_BASE_URL")
        val spotifyClientId = readSecretOrProperty("SPOTIFY_CLIENT_ID")
        val syncBackendBaseUrl = readSecretOrProperty("SYNC_BACKEND_BASE_URL")
        buildConfigField("String", "JAMENDO_CLIENT_ID", "\"${jamendoClientId.replace("\"", "\\\"")}\"")
        buildConfigField("String", "AUDIUS_API_KEY", "\"${audiusApiKey.replace("\"", "\\\"")}\"")
        buildConfigField("String", "MUSIXMATCH_API_KEY", "\"${musixmatchApiKey.replace("\"", "\\\"")}\"")
        buildConfigField("String", "YOULYPLUS_BASE_URL", "\"${youlyPlusBaseUrl.replace("\"", "\\\"")}\"")
        buildConfigField("String", "DISCOGS_TOKEN", "\"${discogsToken.replace("\"", "\\\"")}\"")
        buildConfigField("String", "YOUTUBE_API_KEY", "\"${youtubeApiKey.replace("\"", "\\\"")}\"")
        buildConfigField("String", "AUDIO_API_BASE_URL", "\"${audioApiBaseUrl.replace("\"", "\\\"")}\"")
        buildConfigField("String", "AUDIO_API_KEY", "\"${audioApiKey.replace("\"", "\\\"")}\"")
        buildConfigField("String", "AUTH_BACKEND_BASE_URL", "\"${authBackendBaseUrl.replace("\"", "\\\"")}\"")
        buildConfigField("String", "SPOTIFY_CLIENT_ID", "\"${spotifyClientId.replace("\"", "\\\"")}\"")
        buildConfigField("String", "SYNC_BACKEND_BASE_URL", "\"${syncBackendBaseUrl.replace("\"", "\\\"")}\"")
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // Note: Signing config must be configured via keystore.properties or environment
            // variables for release distribution; never hardcode keystore passwords.
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation(project(":core"))
    implementation(project(":domain"))
    implementation(project(":data"))
    implementation(project(":designsystem"))
    implementation(project(":feature-home"))
    implementation(project(":feature-search"))
    implementation(project(":feature-library"))
    implementation(project(":feature-player"))
    implementation(project(":feature-lyrics"))
    implementation(project(":feature-settings"))
    implementation(project(":platform-android"))

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.koin.android)
    implementation(libs.koin.androidx.compose)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.ktor3)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}
