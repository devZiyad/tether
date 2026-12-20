// SPDX-License-Identifier: GPL-3.0-or-later

plugins {
    id("tether.android-library")
}

android {
    namespace = "io.github.devziyad.tether.core.saf"
}

dependencies {
    api(project(":core:storage"))

    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.core.ktx)
    androidTestImplementation(libs.kotlin.test)
}
