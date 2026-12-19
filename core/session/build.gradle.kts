// SPDX-License-Identifier: GPL-3.0-or-later

plugins {
    id("tether.android-library")
}

android {
    namespace = "io.github.devziyad.tether.core.session"
}

dependencies {
    implementation(project(":core:model"))
}
