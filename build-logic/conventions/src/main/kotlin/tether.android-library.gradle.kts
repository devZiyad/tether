// SPDX-License-Identifier: GPL-3.0-or-later

import com.android.build.api.dsl.LibraryExtension

plugins {
    id("com.android.library")
    id("tether.quality")
}

extensions.configure<LibraryExtension> {
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }
    defaultConfig {
        minSdk = 29
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // Lint's Kotlin analysis sometimes crashes on a test source (docs/PROGRESS.md); app code is still linted.
    lint {
        ignoreTestSources = true
    }
}
