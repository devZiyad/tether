// SPDX-License-Identifier: GPL-3.0-or-later

plugins {
    id("org.jetbrains.kotlin.jvm")
    id("tether.quality")
}

kotlin {
    jvmToolchain(17)
    explicitApi()
}

dependencies {
    val libs = versionCatalogs.named("libs")
    testImplementation(libs.findLibrary("kotlin-test").get())
    testImplementation(libs.findLibrary("junit-jupiter").get())
    testRuntimeOnly(libs.findLibrary("junit-platform-launcher").get())
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
}
