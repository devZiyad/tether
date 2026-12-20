// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.registry.schema

import tools.jackson.databind.SerializationFeature
import tools.jackson.databind.json.JsonMapper
import java.nio.file.Files
import java.nio.file.Path

/** The distributable `registry.json`: every runner and game profile of a registry checkout in one file. */
public object RegistryIndex {
    private val prettyMapper = JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT).build()

    /**
     * Builds the distributable `registry.json` for the checkout at [root] (the file the app downloads and bundles).
     * Output is deterministic: profiles are sorted by file name and `generatedAt` is only set if given.
     * Throws [IllegalStateException] listing the problems if the registry is not valid.
     */
    public fun buildIndex(
        root: Path,
        version: String,
        generatedAt: String? = null,
    ): String {
        val problems = RegistryValidator.validateRegistry(root)
        check(problems.isEmpty()) { "Registry is not valid:\n" + problems.joinToString("\n") }
        val mapper = RegistryValidator.mapper
        val index = mapper.createObjectNode()
        index.put("schemaVersion", 1)
        index.put("version", version)
        generatedAt?.let { index.put("generatedAt", it) }
        for (kind in listOf("runners", "games")) {
            val array = index.putArray(kind)
            RegistryValidator.jsonFiles(root.resolve(kind)).forEach { array.add(mapper.readTree(Files.readString(it))) }
        }
        return prettyMapper.writeValueAsString(index).replace("\r\n", "\n") + "\n"
    }

    /**
     * Checks that [indexFile] is exactly what [buildIndex] produces for [root] (using the file's own `version` and
     * `generatedAt`, which are metadata). Used to keep the registry bundled in the app from drifting.
     */
    public fun checkIndex(
        root: Path,
        indexFile: Path,
    ): List<Problem> {
        val existing = Files.readString(indexFile)
        val meta = RegistryValidator.mapper.readTree(existing)
        val expected =
            try {
                buildIndex(root, meta.path("version").asString(""), meta.path("generatedAt").asString(null))
            } catch (e: IllegalStateException) {
                return listOf(Problem(null, e.message.orEmpty()))
            }
        return if (expected == existing) {
            emptyList()
        } else {
            listOf(
                Problem(
                    indexFile.fileName.toString(),
                    "differs from the registry at $root. Regenerate it with: ./gradlew :registry-schema:run " +
                        "--args=\"build-index <registry> <file> --version <version>\"",
                ),
            )
        }
    }
}
