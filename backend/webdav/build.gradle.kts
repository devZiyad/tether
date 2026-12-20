// SPDX-License-Identifier: GPL-3.0-or-later

import java.util.Properties

plugins {
    id("tether.jvm-library")
}

dependencies {
    api(project(":core:sync"))
    implementation(project(":core:model"))
    implementation(project(":core:storage"))
    implementation(libs.okhttp)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(testFixtures(project(":core:sync")))
}

// Runs the conditional-write compatibility probe against the WebDAV test server configured in the gitignored
// local.properties (webdav.test.url / .user / .password). Prints check names and statuses only.
tasks.register<JavaExec>("webdavCompat") {
    group = "verification"
    description =
        "Checks that the WebDAV server in local.properties honours conditional writes (If-Match / If-None-Match)."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("io.github.devziyad.tether.backend.webdav.CompatMainKt")
    val localProperties =
        rootProject.layout.projectDirectory
            .file("local.properties")
            .asFile
    doFirst {
        if (!localProperties.exists()) throw GradleException("local.properties not found (see docs/adr/0005)")
        val props = Properties().apply { localProperties.inputStream().use { load(it) } }

        fun need(key: String) = props.getProperty(key) ?: throw GradleException("local.properties is missing $key")
        environment("TETHER_WEBDAV_URL", need("webdav.test.url"))
        environment("TETHER_WEBDAV_USER", need("webdav.test.user"))
        environment("TETHER_WEBDAV_PASSWORD", need("webdav.test.password"))
    }
}
