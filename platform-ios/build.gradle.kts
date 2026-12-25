plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.kotlin.compose)
}

kotlin {
    listOf(
        iosArm64(),
        iosSimulatorArm64()
    ).forEach { iosTarget ->
        iosTarget.binaries.framework {
            baseName = "MusifyShared"
            isStatic = true
        }
    }

    sourceSets {
        commonMain.dependencies {
            api(project(":core"))
            api(project(":domain"))
            api(project(":data"))
            api(project(":designsystem"))
            api(project(":feature-home"))
            api(project(":feature-search"))
            api(project(":feature-library"))
            api(project(":feature-player"))
            api(project(":feature-lyrics"))
            api(project(":feature-settings"))
            implementation(libs.koin.core)
        }
    }
}
