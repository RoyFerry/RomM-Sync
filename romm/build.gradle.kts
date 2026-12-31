plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.serialization")
}

// RomM without the screens: the API client, the comparison with the device's platform folders, downloads
// and uploads, Save and State Sync, the queue they run in (jobs), and what tells games' files apart (roms).
android {
    namespace = "app.rommsync.romm"
    compileSdk = 35

    defaultConfig {
        minSdk = 30
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    api("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    // Reading what's in .zip and .7z files.
    implementation("org.apache.commons:commons-compress:1.27.1")
    // What it brings along by itself has CVE-2025-48924.
    constraints { implementation("org.apache.commons:commons-lang3:3.18.0") }
    implementation("org.tukaani:xz:1.10")

    val ktor = "3.0.3"
    testImplementation("junit:junit:4.13.2")
    testImplementation("io.ktor:ktor-server-core:$ktor")
    testImplementation("io.ktor:ktor-server-cio:$ktor")
}
