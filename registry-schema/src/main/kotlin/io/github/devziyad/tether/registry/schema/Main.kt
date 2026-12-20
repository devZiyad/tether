// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.registry.schema

import java.nio.file.Files
import java.nio.file.Path
import kotlin.system.exitProcess

private const val USAGE =
    """usage:
  registry-schema validate <registry-root>
  registry-schema build-index <registry-root> <output.json> --version <version> [--generated-at <iso-time>]
  registry-schema check-index <registry-root> <index.json>
<registry-root> is a checkout of tether-registry (the directory containing games/ and runners/)."""

private const val EXIT_PROBLEMS = 1
private const val EXIT_USAGE = 2

/**
 * Registry tooling used by the registry's CI and by this repo's build.
 * Exit codes: 0 = ok, 1 = validation problems, 2 = usage error.
 * Under GitHub Actions (`GITHUB_ACTIONS=true`) problems are also printed as `::error` annotations.
 */
public fun main(args: Array<String>) {
    val command = args.firstOrNull()
    val root = args.getOrNull(1)?.let(Path::of)
    if (command == null ||
        root == null ||
        !Files.isDirectory(root)
    ) {
        usageError("Not a registry directory: ${args.getOrNull(1)}")
    }
    when (command) {
        "validate" -> validate(root)
        "build-index" -> buildIndex(root, args.drop(2))
        "check-index" -> checkIndex(root, args.getOrNull(2))
        else -> usageError("Unknown command: $command")
    }
}

private fun usageError(message: String): Nothing {
    System.err.println("$message\n$USAGE")
    exitProcess(EXIT_USAGE)
}

private fun report(
    root: Path,
    problems: List<Problem>,
) {
    val annotate = System.getenv("GITHUB_ACTIONS") == "true"
    problems.forEach { p ->
        System.err.println(p)
        if (annotate) {
            val file = p.file?.let { "file=$root/$it," }.orEmpty()
            println("::error ${file}title=Registry validation::${p.message.replace("\n", " ")}")
        }
    }
}

private fun count(dir: Path): Int =
    if (Files.isDirectory(dir)) Files.newDirectoryStream(dir, "*.json").use { it.count() } else 0

private fun validate(root: Path) {
    val problems = RegistryValidator.validateRegistry(root)
    report(root, problems)
    if (problems.isEmpty()) {
        println(
            "OK: ${count(
                root.resolve("games"),
            )} game and ${count(root.resolve("runners"))} runner profile(s) valid in $root",
        )
    } else {
        println("FAILED: ${problems.size} problem(s) in $root")
        exitProcess(EXIT_PROBLEMS)
    }
}

private fun buildIndex(
    root: Path,
    rest: List<String>,
) {
    val output = rest.firstOrNull()?.takeIf { !it.startsWith("--") } ?: usageError("Missing output file")
    val options = rest.drop(1).chunked(2).associate { it[0] to it.getOrNull(1) }
    val version = options["--version"] ?: usageError("Missing --version")
    val text =
        try {
            RegistryIndex.buildIndex(root, version, options["--generated-at"])
        } catch (e: IllegalStateException) {
            System.err.println(e.message)
            exitProcess(EXIT_PROBLEMS)
        }
    Files.writeString(Path.of(output), text)
    println("Wrote $output (version $version)")
}

private fun checkIndex(
    root: Path,
    index: String?,
) {
    val file =
        index?.let(Path::of)?.takeIf { Files.isRegularFile(it) } ?: usageError("Missing or unreadable index file")
    val problems = RegistryIndex.checkIndex(root, file)
    report(root, problems)
    if (problems.isEmpty()) {
        println("OK: $file matches the registry at $root")
    } else {
        println("FAILED: $file is out of date")
        exitProcess(EXIT_PROBLEMS)
    }
}
