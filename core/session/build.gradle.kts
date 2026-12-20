// SPDX-License-Identifier: GPL-3.0-or-later

plugins {
    id("tether.jvm-library")
}

// Pure Kotlin: the UsageStats source, the foreground service and the permission flow live in :app.
dependencies {
    implementation(libs.kotlinx.coroutines.core)
    testImplementation(libs.kotlinx.coroutines.test)
}
