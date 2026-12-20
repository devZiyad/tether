// SPDX-License-Identifier: GPL-3.0-or-later

// Steam Cloud as a single-state remote (ADR 0007). This module holds the engine and the port it talks to; the
// JavaSteam adapter that implements the port is added in task 3.5 (JavaSteam stays `implementation` there).

plugins {
    id("tether.jvm-library")
}

dependencies {
    api(project(":core:sync"))
    implementation(project(":core:model"))
    implementation(project(":core:storage"))
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.zxing.core)
}
