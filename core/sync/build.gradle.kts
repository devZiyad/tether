// SPDX-License-Identifier: GPL-3.0-or-later

plugins {
    id("tether.jvm-library")
    `java-test-fixtures`
    alias(libs.plugins.kotlin.serialization)
}

dependencies {
    api(project(":core:model"))
    implementation(project(":core:storage"))
    implementation(libs.kotlinx.coroutines.core)

    // The shared Backend contract tests live in testFixtures so every backend (in-memory, WebDAV, folder) runs them.
    testFixturesApi(libs.kotlin.test)
    testFixturesApi(libs.junit.jupiter)
    testFixturesApi(libs.kotlinx.coroutines.core)
    testFixturesApi(project(":core:model"))
    testFixturesApi(project(":core:storage"))
    testImplementation(libs.kotlinx.coroutines.test)
}
