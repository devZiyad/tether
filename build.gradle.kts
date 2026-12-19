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

// Modules that run on Android (min SDK 29) must not use Java APIs newer than Android 10 offers. The JVM compiler
// cannot see this, so a few known offenders are rejected by pattern. Real coverage: instrumented tests on API 29.
val checkAndroidApis by tasks.registering {
    group = "verification"
    description = "Fails on JDK APIs known to be missing on Android 10 (API 29) in modules that ship in the app."
    val root = layout.projectDirectory.asFile
    val sources =
        fileTree(root) {
            include(
                "core/model/src/main/**/*.kt",
                "core/storage/src/main/**/*.kt",
                "core/registry/src/main/**/*.kt",
                "core/sync/src/main/**/*.kt",
                "backend/*/src/main/**/*.kt",
            )
        }
    inputs.files(sources)
    doLast {
        val forbidden =
            Regex(
                """Files\.(readString|writeString)|\.readAllBytes\(\)|\b(List|Set|Map)\.(of|copyOf)\(|\.transferTo\(|\.readNBytes\(""",
            )
        val hits =
            sources.files.flatMap { f ->
                f.readLines().mapIndexedNotNull { i, line ->
                    val code = line.trim()
                    val isComment = code.startsWith("//") || code.startsWith("*") || code.startsWith("/*")
                    if (!isComment && forbidden.containsMatchIn(code)) "${f.relativeTo(root)}:${i + 1}: $code" else null
                }
            }
        if (hits.isNotEmpty()) {
            throw GradleException("APIs missing on Android 10 (API 29):\n" + hits.joinToString("\n"))
        }
    }
}

tasks.named("check") {
    dependsOn(checkAndroidApis)
}
