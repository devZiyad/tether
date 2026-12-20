// SPDX-License-Identifier: GPL-3.0-or-later

plugins {
    id("tether.jvm-library")
    alias(libs.plugins.kotlin.serialization)
}

dependencies {
    api(project(":core:model"))
    implementation(libs.okhttp)
    implementation(libs.re2j)

    testImplementation(libs.okhttp.mockwebserver)
}
