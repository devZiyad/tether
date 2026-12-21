// SPDX-License-Identifier: GPL-3.0-or-later

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
    id("tether.quality")
}

// The one place for the app's version is version.txt in the root; the release tag must be "v" plus its content
// (scripts/check-version-tag.sh, run by CI and the pre-push hook).
val appVersion =
    providers
        .fileContents(rootProject.layout.projectDirectory.file("version.txt"))
        .asText
        .get()
        .trim()

/** major * 10000 + minor * 100 + patch, so 0.4.2 is 402. Minor and patch stop at 99 to keep the codes in order. */
fun versionCodeOf(version: String): Int {
    val parts = Regex("""(0|[1-9]\d{0,3})\.(0|[1-9]\d?)\.(0|[1-9]\d?)""").matchEntire(version)
    requireNotNull(parts) { "version.txt must hold major.minor.patch, with minor and patch below 100: '$version'" }
    val (major, minor, patch) = parts.destructured
    return major.toInt() * 10_000 + minor.toInt() * 100 + patch.toInt()
}

android {
    // Lint's Kotlin analysis sometimes crashes (a FIR resolve error) while analysing a test source, which failed the
    // build at random (docs/PROGRESS.md). Lint still checks the app's own sources; tests are covered by the unit and
    // instrumented tests, ktlint and detekt.
    lint {
        ignoreTestSources = true
    }

    namespace = "io.github.devziyad.tether"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "io.github.devziyad.tether"
        minSdk = 29
        targetSdk = 36
        versionCode = versionCodeOf(appVersion)
        versionName = appVersion
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        // A separate app (its name is in src/debug/res), so a debug build never replaces an installed Tether or its data.
        debug {
            applicationIdSuffix = ".debug"
        }
        release {
            // R8 with keep rules for JavaSteam and protobuf, which are reached by reflection (proguard-rules.pro).
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        // A release build signed with the debug key, only so the minified build can be installed and run on an
        // emulator to check it. Never distributed: the real release is signed by the maintainer.
        create("releaseCheck") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
            isDebuggable = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }
}

// Hilt/Dagger 2.61 bundles kotlin-metadata-jvm 2.4.x, which cannot read Kotlin 2.5 metadata.
// Align it with our Kotlin version (the same artifact, from the Kotlin project).
configurations.configureEach {
    resolutionStrategy.eachDependency {
        if (requested.group == "org.jetbrains.kotlin" && requested.name == "kotlin-metadata-jvm") {
            useVersion(libs.versions.kotlin.get())
        }
    }
}

dependencies {
    implementation(project(":core:data"))
    implementation(project(":core:model"))
    implementation(project(":core:registry"))
    implementation(project(":core:storage"))
    implementation(project(":core:saf"))
    implementation(project(":core:sync"))
    implementation(project(":core:session"))
    implementation(project(":backend:webdav"))
    implementation(project(":backend:steam"))
    implementation(libs.okhttp)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.core)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.work.runtime)
    implementation(libs.kotlinx.coroutines.android)

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.hilt.navigation.compose)

    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.core.ktx)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    androidTestImplementation(libs.kotlin.test)
    androidTestImplementation(libs.kotlinx.coroutines.test)

    // SteamSpikeSmokeTest: JavaSteam must still dex and load on Android. Replaced by an adapter test in task 3.5.
    // (:backend:steam does not contain JavaSteam yet; the adapter adds it.)
    androidTestImplementation(libs.javasteam)
    androidTestImplementation(libs.protobuf.java)
}
