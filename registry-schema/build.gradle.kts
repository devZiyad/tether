// SPDX-License-Identifier: GPL-3.0-or-later

plugins {
    id("tether.jvm-library")
    application
}

application {
    mainClass.set("io.github.devziyad.tether.registry.schema.MainKt")
}

dependencies {
    // The validator compiles runner profiles with the very code the app runs (RE2/J rules, templates).
    implementation(project(":core:registry"))
    implementation(libs.json.schema.validator)
    runtimeOnly(libs.slf4j.simple)
}

// Fails if the registry bundled in the app (app/src/main/assets/registry.json) differs from what `build-index`
// produces for a tether-registry checkout. CI checks out the registry at the commit pinned in registry-pin.txt:
//   ./gradlew :registry-schema:verifyBundledRegistry -PregistryDir=/path/to/tether-registry
tasks.register<JavaExec>("verifyBundledRegistry") {
    group = "verification"
    description = "Checks the app's bundled registry.json against build-index output for -PregistryDir."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("io.github.devziyad.tether.registry.schema.MainKt")
    val registryDir = providers.gradleProperty("registryDir")
    val bundled = rootProject.layout.projectDirectory.file("app/src/main/assets/registry.json")
    argumentProviders.add {
        listOf(
            "check-index",
            registryDir.orNull ?: throw GradleException("Pass -PregistryDir=<tether-registry checkout>"),
            bundled.asFile.absolutePath,
        )
    }
}
