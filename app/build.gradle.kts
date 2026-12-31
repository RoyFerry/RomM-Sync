import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

// The key releases are signed with, made and kept outside the repository: see "Releasing" in BUILDING.md.
val signingFile = rootProject.file(providers.gradleProperty("rommsync.signing").orNull ?: "keystore.properties")
val signing = Properties().apply { if (signingFile.isFile) signingFile.inputStream().use { load(it) } }

android {
    namespace = "app.rommsync"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.rommsync"
        minSdk = 30
        targetSdk = 35
        versionCode = 14
        versionName = "0.9.0"
        // Where the app asks for its newest release. Another address is for testing against a stand-in for GitHub.
        resValue("string", "updates_from", providers.gradleProperty("rommsync.updates").orNull ?: "https://api.github.com/repos/AnotherDollar/RomM-Sync/releases/latest")
    }

    signingConfigs {
        if (signing.isNotEmpty()) create("release") {
            storeFile = signingFile.resolveSibling(signing.getProperty("storeFile"))
            storePassword = signing.getProperty("storePassword")
            keyAlias = signing.getProperty("keyAlias")
            keyPassword = signing.getProperty("keyPassword") ?: signing.getProperty("storePassword")
            // So the key can be replaced later without everyone having to install the app afresh.
            enableV3Signing = true
        }
    }

    buildTypes {
        release {
            // Unshrunk only to record src/main/baseline-prof.txt, which has to name things as the source does: see "Releasing" in BUILDING.md.
            val recording = providers.gradleProperty("rommsync.record").isPresent
            isMinifyEnabled = !recording
            isShrinkResources = !recording
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Never the debug key: whoever has that could sign an update that takes over the app's files and sign-in.
            signingConfig = signingConfigs.findByName("release")
        }
        // A release in all but its key and name, to try out what shrinking does to it. Not for giving out.
        create("trial") {
            initWith(getByName("release"))
            applicationIdSuffix = ".trial"
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
    }
    lint {
        // Only taste: whether to call Android's own functions or the shorter ones of its Kotlin library.
        disable += "UseKtx"
        // Runs, but doesn't see the values that are set.
        disable += "ProduceStateDoesNotAssignValue"
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

/** Never made unsigned by mistake. For a trial of the shrunk app without the key, use the "trial" build type. */
val checkRelease by tasks.registering {
    val signed = signing.isNotEmpty()
    doLast { if (!signed) throw GradleException("There's no release key: see \"Releasing\" in BUILDING.md") }
}
// Before the slow part.
tasks.matching { it.name == "preReleaseBuild" }.configureEach { dependsOn(checkRelease) }

dependencies {
    implementation(project(":romm"))

    // Material 3 Expressive: 1.5.0-alpha18 is the last release that builds with compileSdk 35 and AGP 8.x.
    implementation("androidx.compose.material3:material3:1.5.0-alpha18")
    implementation("androidx.compose.ui:ui:1.11.0-beta02")
    implementation("androidx.compose.foundation:foundation:1.11.0-beta02")
    implementation("androidx.compose.material:material-icons-extended:1.7.6")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("com.google.zxing:core:3.5.3")
    // Tar, which is how root hands over a game's private files.
    implementation("org.apache.commons:commons-compress:1.27.1")
    // What it brings along by itself has CVE-2025-48924.
    constraints { implementation("org.apache.commons:commons-lang3:3.18.0") }

    testImplementation("junit:junit:4.13.2")
}
