// SPDX-License-Identifier: GPL-3.0-or-later

plugins {
    id("tether.jvm-library")
    application
}

application {
    mainClass.set("io.github.devziyad.tether.registry.schema.MainKt")
}

dependencies {
    implementation(libs.json.schema.validator)
    runtimeOnly(libs.slf4j.simple)
}
