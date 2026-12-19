// SPDX-License-Identifier: GPL-3.0-or-later

plugins {
    id("tether.jvm-library")
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:sync"))
}
