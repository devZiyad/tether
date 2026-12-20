// SPDX-License-Identifier: GPL-3.0-or-later

// SPIKE (task 3.0, offline: no Steam connection). Temporary: resolves JavaSteam, lists the licenses in its transitive
// POMs and inspects its jar, before anything is pinned in the version catalog. Replaced by the real module setup in
// task 3.3. Run with --no-configuration-cache.

import org.gradle.maven.MavenModule
import org.gradle.maven.MavenPomArtifact
import java.util.zip.ZipFile

plugins {
    id("tether.jvm-library")
}

dependencies {
    api(libs.javasteam) // spike only: the real module keeps it `implementation` behind SteamClientPort
    api(libs.protobuf.java) // JavaSteam's POM gives it runtime scope only
}

tasks.register("spikeLicenses") {
    notCompatibleWithConfigurationCache("spike")
    doLast {
        val ids =
            configurations
                .getByName("runtimeClasspath")
                .incoming
                .resolutionResult
                .allComponents
                .map { it.id }
                .filterIsInstance<org.gradle.api.artifacts.component.ModuleComponentIdentifier>()
        val poms =
            dependencies
                .createArtifactResolutionQuery()
                .forComponents(ids)
                .withArtifacts(MavenModule::class.java, MavenPomArtifact::class.java)
                .execute()
        poms.resolvedComponents.sortedBy { it.id.displayName }.forEach { component ->
            val pom =
                component
                    .getArtifacts(MavenPomArtifact::class.java)
                    .filterIsInstance<org.gradle.api.artifacts.result.ResolvedArtifactResult>()
                    .firstOrNull()
                    ?.file
            val licenses =
                pom
                    ?.readText()
                    ?.let { text ->
                        Regex("<license>.*?<name>(.*?)</name>", RegexOption.DOT_MATCHES_ALL)
                            .findAll(text)
                            .map { it.groupValues[1].trim() }
                            .toList()
                    }.orEmpty()
            println("${component.id.displayName} :: ${licenses.ifEmpty { listOf("(no license in this pom)") }}")
            if (licenses.isEmpty() && pom != null) {
                pom
                    .readLines()
                    .filter {
                        Regex(
                            "licen|<parent>|<groupId>|<artifactId>|<version>|<url>",
                            RegexOption.IGNORE_CASE,
                        ).containsMatchIn(it)
                    }.take(14)
                    .forEach { println("      $it") }
            }
        }
    }
}

tasks.register("spikeParentLicenses") {
    notCompatibleWithConfigurationCache("spike")
    doLast {
        val parents = listOf("com.google.protobuf:protobuf-parent:4.31.1@pom", "org.slf4j:slf4j-parent:2.0.17@pom")
        parents.forEach { coordinate ->
            val file = configurations.detachedConfiguration(dependencies.create(coordinate)).singleFile
            val text = file.readText()
            val licenses =
                Regex("<license>(.*?)</license>", RegexOption.DOT_MATCHES_ALL)
                    .findAll(text)
                    .map { it.groupValues[1].replace(Regex("\\s+"), " ").trim() }
                    .toList()
            println("$coordinate :: ${licenses.ifEmpty { listOf("(none)") }}")
        }
        val slf4j =
            configurations
                .detachedConfiguration(
                    dependencies.create("org.slf4j:slf4j-api:2.0.17"),
                ).files
                .first {
                    it.name.startsWith("slf4j-api")
                }
        ZipFile(slf4j).use { zip ->
            zip.entries().asSequence().filter { it.name.contains("LICENSE", ignoreCase = true) }.forEach { entry ->
                println("slf4j-api jar has ${entry.name}:")
                zip
                    .getInputStream(entry)
                    .reader()
                    .readLines()
                    .take(6)
                    .forEach { println("    $it") }
            }
        }
    }
}

// Prints source files of the JavaSteam sources jar whose path contains every -PspikeSrc fragment (comma separated).
tasks.register("spikeSource") {
    notCompatibleWithConfigurationCache("spike")
    doLast {
        val sources =
            configurations
                .detachedConfiguration(dependencies.create("in.dragonbra:javasteam:1.8.0:sources"))
                .files
                .first { it.name.startsWith("javasteam") && it.name.endsWith("-sources.jar") }
        val grep = project.findProperty("spikeGrep") as String?
        val limit = (project.findProperty("spikeGrepLimit") as String? ?: "60").toInt()
        if (grep != null) {
            val regex = Regex(grep)
            var shown = 0
            ZipFile(sources).use { zip ->
                for (e in zip.entries().asSequence().filter { !it.isDirectory && !it.name.contains("protobufs") }) {
                    zip.getInputStream(e).reader().readLines().forEachIndexed { i, line ->
                        if (shown < limit && regex.containsMatchIn(line)) {
                            println("${e.name.substringAfterLast('/')}:${i + 1}: ${line.trim()}")
                            shown++
                        }
                    }
                }
            }
            return@doLast
        }
        val fragments = (project.findProperty("spikeSrc") as String).split(",")
        val max = (project.findProperty("spikeMaxLines") as String? ?: "400").toInt()
        ZipFile(sources).use { zip ->
            val hits =
                zip
                    .entries()
                    .asSequence()
                    .filter { e ->
                        !e.isDirectory && fragments.all { e.name.contains(it) }
                    }.toList()
            println("matches: ${hits.map { it.name }}")
            hits.take(3).forEach { e ->
                println("===== ${e.name}")
                zip
                    .getInputStream(e)
                    .reader()
                    .readLines()
                    .take(max)
                    .forEach { println(it) }
            }
        }
    }
}

tasks.register("spikeInspect") {
    notCompatibleWithConfigurationCache("spike")
    doLast {
        val jar =
            configurations
                .getByName("runtimeClasspath")
                .resolvedConfiguration
                .resolvedArtifacts
                .first { it.moduleVersion.id.name == "javasteam" }
                .file
        ZipFile(jar).use { zip ->
            val names =
                zip
                    .entries()
                    .asSequence()
                    .map { it.name }
                    .toList()
            println("entries: ${names.size}")
            val first = names.first { it.endsWith(".class") }
            val header = zip.getInputStream(zip.getEntry(first)).use { it.readNBytes(8) }
            println(
                "class major version of $first: ${((header[6].toInt() and 0xff) shl 8) or (header[7].toInt() and 0xff)}",
            )
            println(
                "multi-release: ${zip.getInputStream(
                    zip.getEntry("META-INF/MANIFEST.MF"),
                ).reader().readText().contains("Multi-Release")}",
            )
            val patterns = (project.findProperty("spikePatterns") as String).split(",")
            patterns.forEach { p ->
                val hits =
                    names.filter {
                        it.endsWith(".class") &&
                            it.contains(p, ignoreCase = true) &&
                            !it.contains('$')
                    }
                println("--- $p (${hits.size})")
                hits.sorted().take(40).forEach { println("  $it") }
            }
        }
    }
}
