// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.registry.schema

import java.nio.file.Files
import java.nio.file.Path
import kotlin.system.exitProcess

private const val USAGE = "usage: registry-schema validate <games-directory>"

/**
 * Validator CLI used by the registry's CI.
 * Exit codes: 0 = all profiles valid, 1 = validation problems, 2 = usage error.
 * Under GitHub Actions (`GITHUB_ACTIONS=true`) problems are also printed as `::error` annotations.
 */
public fun main(args: Array<String>) {
    if (args.size != 2 || args[0] != "validate") {
        System.err.println(USAGE)
        exitProcess(2)
    }
    val dir = Path.of(args[1])
    if (!Files.isDirectory(dir)) {
        System.err.println("Not a directory: $dir\n$USAGE")
        exitProcess(2)
    }
    val problems = RegistryValidator.validateDirectory(dir)
    val annotate = System.getenv("GITHUB_ACTIONS") == "true"
    problems.forEach { p ->
        System.err.println(p)
        if (annotate) {
            val file = p.file?.let { "file=$dir/$it," }.orEmpty()
            println("::error ${file}title=Registry validation::${p.message.replace("\n", " ")}")
        }
    }
    val count = Files.newDirectoryStream(dir, "*.json").use { it.count() }
    if (problems.isEmpty()) {
        println("OK: $count profile(s) valid in $dir")
    } else {
        println("FAILED: ${problems.size} problem(s) in $dir")
        exitProcess(1)
    }
}
