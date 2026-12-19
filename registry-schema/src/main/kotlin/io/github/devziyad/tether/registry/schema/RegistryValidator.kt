// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.registry.schema

import com.networknt.schema.InputFormat
import com.networknt.schema.SchemaRegistry
import com.networknt.schema.SpecificationVersion
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.nio.file.Files
import java.nio.file.Path

/** One validation problem. [file] is the file name (or null for directory-wide problems). */
public data class Problem(
    val file: String?,
    val message: String,
) {
    override fun toString(): String = if (file == null) message else "$file: $message"
}

/**
 * Validates registry game profiles: JSON Schema (`schemas/game-profile.schema.json`) plus the rules JSON Schema
 * cannot express: the `gameId` must equal the file name, and no identity (ROM SHA-1, Steam appId, Switch title
 * ID) may belong to two profiles, because the app could not tell which game a match refers to.
 */
public object RegistryValidator {
    private const val SCHEMA_RESOURCE = "/schemas/game-profile.schema.json"
    private val mapper = JsonMapper.builder().build()

    private val schema by lazy {
        val stream =
            RegistryValidator::class.java.getResourceAsStream(SCHEMA_RESOURCE)
                ?: error("Missing resource $SCHEMA_RESOURCE")
        stream.use { SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12).getSchema(it) }
    }

    /** Validates a single profile document. [fileName] (e.g. `foo.json`) enables the gameId/file-name check. */
    public fun validateProfile(
        json: String,
        fileName: String? = null,
    ): List<Problem> {
        val node =
            try {
                mapper.readTree(json)
            } catch (e: tools.jackson.core.JacksonException) {
                return listOf(Problem(fileName, "Not valid JSON: ${e.originalMessage}"))
            }
        val problems = schema.validate(json, InputFormat.JSON).map { Problem(fileName, it.toString()) }.toMutableList()
        val gameId = node.path("gameId").asString(null)
        if (fileName != null && gameId != null && gameId + ".json" != fileName) {
            problems += Problem(fileName, "gameId '$gameId' must equal the file name without .json")
        }
        return problems
    }

    /** Validates every `*.json` file directly inside [dir] and checks identities are unique across profiles. */
    public fun validateDirectory(dir: Path): List<Problem> {
        require(Files.isDirectory(dir)) { "Not a directory: $dir" }
        val files =
            Files.newDirectoryStream(dir, "*.json").use { it.toList() }.sortedBy { it.fileName.toString() }
        val problems = mutableListOf<Problem>()
        val owners = HashMap<String, String>() // identity key -> file name
        for (path in files) {
            val name = path.fileName.toString()
            val text = Files.readString(path)
            val fileProblems = validateProfile(text, name)
            problems += fileProblems
            if (fileProblems.isEmpty()) problems += claimIdentities(name, mapper.readTree(text), owners)
        }
        return problems
    }

    private fun claimIdentities(
        name: String,
        profile: JsonNode,
        owners: MutableMap<String, String>,
    ): List<Problem> =
        identityKeys(profile).mapNotNull { key ->
            val other = owners.putIfAbsent(key, name)
            if (other != null && other != name) Problem(name, "identity $key is already used by $other") else null
        }

    private fun identityKeys(profile: JsonNode): List<String> {
        val ids = profile.path("identities")
        val keys = mutableListOf<String>()
        ids.path("romSha1").forEach { keys += "romSha1:${it.asString("").lowercase()}" }
        ids.path("steamAppId").takeIf { it.isNumber }?.let { keys += "steamAppId:${it.asLong()}" }
        ids.path("switchTitleId").takeIf { it.isString }?.let { keys += "switchTitleId:${it.asString("").lowercase()}" }
        return keys
    }
}
