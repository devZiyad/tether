// SPDX-License-Identifier: GPL-3.0-or-later

// Steam Cloud as a single-state remote (ADR 0007). This module holds the engine, the ports it talks to, and the
// JavaSteam adapter that implements them. JavaSteam stays `implementation`: only the adapter files see it.

plugins {
    id("tether.jvm-library")
}

dependencies {
    api(project(":core:sync"))
    implementation(project(":core:model"))
    implementation(project(":core:storage"))
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.zxing.core)
    implementation(libs.javasteam)
    implementation(libs.protobuf.java) // JavaSteam's POM gives it runtime scope only
}
