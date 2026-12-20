// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.registry.schema

import com.networknt.schema.InputFormat
import com.networknt.schema.Schema
import com.networknt.schema.SchemaRegistry
import com.networknt.schema.SpecificationVersion
import io.github.devziyad.tether.core.registry.RunnerProfile
import io.github.devziyad.tether.core.registry.scan.CompiledRunner
import io.github.devziyad.tether.core.registry.scan.RunnerProfileException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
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
 * Validates a registry: game profiles (`games/<gameId>.json`) and runner profiles (`runners/<runnerId>.json`).
 *
 * JSON Schema covers the structure. The rest is checked here, with the same code the app runs:
 * - a `gameId` / `runnerId` must equal its file name;
 * - no identity (ROM SHA-1, Steam appId, Switch title ID) may belong to two game profiles;
 * - a runner profile must compile: every `match` is an RE2 regex (so no backreferences or lookaround, no
 *   catastrophic backtracking), every template only uses groups its rules define, and so on;
 * - a game location whose `runner` has no dot (Android package names always have one) must name an existing
 *   runner profile.
 */
@Suppress("TooManyFunctions") // one small function per rule of the registry; splitting would scatter the rules
public object RegistryValidator {
    internal val mapper = JsonMapper.builder().build()
    private val decoder = Json { ignoreUnknownKeys = true }

    private val gameSchema by lazy { loadSchema("/schemas/game-profile.schema.json") }
    private val runnerSchema by lazy { loadSchema("/schemas/runner-profile.schema.json") }

    private fun loadSchema(resource: String): Schema {
        val stream = RegistryValidator::class.java.getResourceAsStream(resource) ?: error("Missing resource $resource")
        return stream.use { SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12).getSchema(it) }
    }

    /** Validates a single game profile. [fileName] (e.g. `foo.json`) enables the gameId/file-name check. */
    public fun validateProfile(
        json: String,
        fileName: String? = null,
    ): List<Problem> = validateDocument(json, fileName, gameSchema, "gameId") { steamCloudProblems(json, fileName) }

    /** The format tags of a Steam Cloud mapping start with this: it names a PC save, never a console or port save. */
    internal const val STEAM_FORMAT_PREFIX: String = "steam-"

    /**
     * `steamCloud.format` ties the Steam save to the profile's locations that have the same format. It must be a
     * PC format (`steam-…`), so a location in a console or port format (`peanuts-native`, a Switch format, …) can
     * never be matched with a Steam Cloud save, however the profile is edited.
     */
    private fun steamCloudProblems(
        json: String,
        fileName: String?,
    ): List<Problem> {
        val format =
            mapper
                .readTree(json)
                .path("steamCloud")
                .path("format")
                .asString(null) ?: return emptyList()
        return if (format.startsWith(STEAM_FORMAT_PREFIX)) {
            emptyList()
        } else {
            listOf(
                Problem(
                    fileName,
                    "steamCloud.format '$format' must start with '$STEAM_FORMAT_PREFIX': Steam Cloud holds PC saves " +
                        "and must not be linked to a console or port format",
                ),
            )
        }
    }

    /** Validates a single runner profile, including compiling its rules. */
    public fun validateRunner(
        json: String,
        fileName: String? = null,
    ): List<Problem> = validateDocument(json, fileName, runnerSchema, "runnerId") { compileProblems(json, fileName) }

    private fun compileProblems(
        json: String,
        fileName: String?,
    ): List<Problem> =
        try {
            CompiledRunner.compile(decoder.decodeFromString(RunnerProfile.serializer(), json))
            emptyList()
        } catch (e: RunnerProfileException) {
            listOf(Problem(fileName, e.message.orEmpty()))
        } catch (e: SerializationException) {
            listOf(Problem(fileName, "Cannot read runner profile: ${e.message}"))
        }

    private fun validateDocument(
        json: String,
        fileName: String?,
        schema: Schema,
        idField: String,
        extra: () -> List<Problem>,
    ): List<Problem> {
        val node =
            try {
                mapper.readTree(json)
            } catch (e: tools.jackson.core.JacksonException) {
                return listOf(Problem(fileName, "Not valid JSON: ${e.originalMessage}"))
            }
        val problems = schema.validate(json, InputFormat.JSON).map { Problem(fileName, it.toString()) }.toMutableList()
        val id = node.path(idField).asString(null)
        if (fileName != null && id != null && "$id.json" != fileName) {
            problems += Problem(fileName, "$idField '$id' must equal the file name without .json")
        }
        // Semantic checks only make sense on a structurally valid document.
        if (problems.isEmpty()) problems += extra()
        return problems
    }

    /** Validates every `*.json` file directly inside [dir] (game profiles); identities must be unique. */
    public fun validateDirectory(dir: Path): List<Problem> {
        val problems = mutableListOf<Problem>()
        val owners = HashMap<String, String>() // identity key -> file name
        for (path in jsonFiles(dir)) {
            val name = path.fileName.toString()
            val text = Files.readString(path)
            val fileProblems = validateProfile(text, name)
            problems += fileProblems
            if (fileProblems.isEmpty()) problems += claimIdentities(name, mapper.readTree(text), owners)
        }
        return problems
    }

    /** Validates every `*.json` file directly inside [dir] as a runner profile. */
    public fun validateRunnerDirectory(dir: Path): List<Problem> =
        jsonFiles(dir).flatMap { validateRunner(Files.readString(it), it.fileName.toString()) }

    /** Validates a registry checkout: `<root>/games` and `<root>/runners` (each may be absent) and their links. */
    public fun validateRegistry(root: Path): List<Problem> {
        require(Files.isDirectory(root)) { "Not a directory: $root" }
        val games = root.resolve("games")
        val runners = root.resolve("runners")
        val problems = mutableListOf<Problem>()
        problems += validateRunnerDirectory(runners).map { it.under("runners") }
        problems += validateDirectory(games).map { it.under("games") }
        if (problems.isEmpty()) problems += unknownRunners(games, runners) + duplicatePackages(runners)
        return problems
    }

    private fun Problem.under(dir: String) = copy(file = file?.let { "$dir/$it" } ?: dir)

    /** One Android package may belong to one runner only; otherwise a detected session could not be attributed. */
    private fun duplicatePackages(runners: Path): List<Problem> {
        val owners = HashMap<String, String>()
        return jsonFiles(runners).flatMap { path ->
            val name = "runners/${path.fileName}"
            val packages = mapper.readTree(Files.readString(path)).path("packages").mapNotNull { it.asString(null) }
            packages.mapNotNull { pkg ->
                val other = owners.putIfAbsent(pkg, name)
                if (other != null && other != name) Problem(name, "package $pkg is already claimed by $other") else null
            }
        }
    }

    private fun unknownRunners(
        games: Path,
        runners: Path,
    ): List<Problem> {
        val known = jsonFiles(runners).map { it.fileName.toString().removeSuffix(".json") }.toSet()
        return jsonFiles(games).flatMap { path ->
            mapper
                .readTree(Files.readString(path))
                .path("locations")
                .mapNotNull { it.path("runner").asString(null) }
                .filter { '.' !in it && it !in known }
                .map {
                    Problem(
                        "games/${path.fileName}",
                        "location runner '$it' has no runner profile (runners/$it.json). " +
                            "Runners without a profile must be Android package names (they contain a dot).",
                    )
                }
        }
    }

    internal fun jsonFiles(dir: Path): List<Path> =
        if (Files.isDirectory(dir)) {
            Files.newDirectoryStream(dir, "*.json").use { it.toList() }.sortedBy { it.fileName.toString() }
        } else {
            emptyList()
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
