import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("multiplatform")
    kotlin("plugin.compose")
    id("org.jetbrains.compose")
    id("com.android.application")
}

compose.resources {
    packageOfResClass = "pl.tuneprint.resources"
}

kotlin {
    @OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)
    wasmJs {
        browser {
            commonWebpackConfig { outputFileName = "tuneprint-podium.js" }
        }
        binaries.executable()
    }
    androidTarget {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }

    sourceSets {
        commonMain.dependencies {
            implementation(compose.material3)
            implementation(compose.components.resources)
        }
        wasmJsMain.dependencies {
            // Compile the viewport against the same UI runtime brought in by Compose resources.
            implementation(compose.ui)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
        androidMain.dependencies {
            implementation(project(":shared"))
            implementation("com.squareup.okhttp3:okhttp:4.12.0")
            implementation("com.squareup.okhttp3:okhttp-dnsoverhttps:4.12.0")
            implementation("androidx.activity:activity-compose:1.11.0")
        }
    }
}

android {
    namespace = "pl.tuneprint"
    compileSdk = 36

    defaultConfig {
        val spotifyClientId = rootProject.extra["tuneprintSpotifyClientId"] as String
        resValue("string", "spotify_client_id", spotifyClientId)
        applicationId = "pl.tuneprint"
        minSdk = 24
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

tasks.matching { it.name == "preReleaseBuild" }.configureEach { dependsOn(":checkPlayerConfiguration") }
