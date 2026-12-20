// SPDX-License-Identifier: GPL-3.0-or-later

plugins {
    id("tether.jvm-library")
    alias(libs.plugins.kotlin.serialization)
}

dependencies {
    api(libs.kotlinx.serialization.json)
    implementation(libs.re2j)
}
