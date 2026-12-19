// SPDX-License-Identifier: GPL-3.0-or-later

plugins {
    base
    id("tether.quality")
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.hilt) apply false
    alias(libs.plugins.room) apply false
}

// Every Kotlin source/script file must start with the SPDX header of its module's license.
val checkSpdx by tasks.registering {
    group = "verification"
    description = "Fails if a .kt/.kts file lacks the SPDX license header."
    val root = layout.projectDirectory.asFile
    val sources =
        fileTree(root) {
            include("**/*.kt", "**/*.kts")
            exclude("**/build/**", "**/.gradle/**", "**/.kotlin/**", "**/.git/**")
        }
    inputs.files(sources)
    doLast {
        // /sdk and /sdk-sample are MPL-2.0 (SPEC section 9); everything else is GPL-3.0-or-later.
        val mplDirs = listOf("sdk", "sdk-sample").map { File(root, it).absolutePath }
        val missing =
            sources.files.filter { file ->
                val inSdk = mplDirs.any { file.absolutePath.startsWith(it + File.separator) }
                val expected = if (inSdk) "MPL-2.0" else "GPL-3.0-or-later"
                val first = file.useLines { it.firstOrNull().orEmpty() }
                first.trim() != "// SPDX-License-Identifier: $expected"
            }
        if (missing.isNotEmpty()) {
            throw GradleException(
                "Missing/incorrect SPDX header in:\n" + missing.joinToString("\n") { "  " + it.relativeTo(root) },
            )
        }
    }
}

tasks.named("check") {
    dependsOn(checkSpdx)
}
