// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.registry

import io.github.devziyad.tether.core.model.Identity
import io.github.devziyad.tether.core.model.IdentityType
import io.github.devziyad.tether.core.registry.scan.CompiledRunner
import io.github.devziyad.tether.core.registry.scan.RunnerProfileException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** Result of parsing a registry document. [warnings] lists profiles that were skipped or ambiguous. */
public data class ParsedRegistry(
    val catalog: RegistryCatalog,
    val warnings: List<String>,
)

/** A registry game found by name that has a Steam Cloud mapping: what the link form fills in from it. */
public data class SteamMatch(
    val gameId: String,
    val name: String,
    val cloud: SteamCloud,
)

/** Thrown when a registry document cannot be used at all (malformed JSON, unsupported schema version). */
public class RegistryFormatException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/**
 * Read-only, indexed view of the registry. Identity lookups use normalised values (lower-case hex).
 * A profile whose identity collides with an earlier one is skipped (first wins) and reported as a warning.
 */
public class RegistryCatalog private constructor(
    public val version: String,
    public val games: List<GameProfile>,
    private val byId: Map<String, GameProfile>,
    private val byIdentity: Map<Identity, GameProfile>,
    /** Usable runner profiles, compiled once, in registry order. */
    public val runners: List<CompiledRunner> = emptyList(),
    /** Open requests for games the registry does not have yet, keyed by Steam app id (only GitHub links are kept). */
    public val requests: Map<Long, GameRequest> = emptyMap(),
) {
    private val runnerById: Map<String, CompiledRunner> = runners.associateBy { it.runnerId }

    /** The open request for this Steam app, or null. */
    public fun requestFor(steamAppId: Long): GameRequest? = requests[steamAppId]

    /**
     * Registry games with a Steam Cloud mapping whose name contains [query] (ignoring case), best matches first: a
     * name that starts with the query comes before one that only contains it. A blank query finds nothing.
     */
    public fun searchSteam(query: String): List<SteamMatch> {
        val needle = query.trim().lowercase()
        if (needle.isEmpty()) return emptyList()
        return games
            .mapNotNull { g -> g.steamCloud?.let { SteamMatch(g.gameId, g.name, it) } }
            .filter { needle in it.name.lowercase() }
            .sortedWith(compareBy({ !it.name.lowercase().startsWith(needle) }, { it.name.lowercase() }))
    }

    public fun runner(runnerId: String): CompiledRunner? = runnerById[runnerId]

    public fun byGameId(gameId: String): GameProfile? = byId[gameId]

    public fun byIdentity(identity: Identity): GameProfile? = byIdentity[identity]

    public fun byRomSha1(sha1: String): GameProfile? = byIdentity[Identity(IdentityType.ROM_SHA1, sha1.lowercase())]

    public fun bySwitchTitleId(titleId: String): GameProfile? =
        byIdentity[Identity(IdentityType.SWITCH_TITLE_ID, titleId.lowercase())]

    /** Every (profile, location) pair whose runner is [runner]. */
    public fun locationsForRunner(runner: String): List<Pair<GameProfile, ProfileLocation>> =
        games.flatMap { g -> g.locations.filter { it.runner == runner }.map { g to it } }

    public companion object {
        public const val SUPPORTED_SCHEMA_VERSION: Int = 1

        private val json =
            Json {
                ignoreUnknownKeys = true // newer registries may add fields; the schemaVersion gate protects us
                isLenient = false
            }

        public val EMPTY: RegistryCatalog = RegistryCatalog("empty", emptyList(), emptyMap(), emptyMap())

        /** Parses `registry.json` text. Throws [RegistryFormatException] if the document as a whole is unusable. */
        public fun parse(text: String): ParsedRegistry {
            val doc = decode(text)
            if (doc.schemaVersion != SUPPORTED_SCHEMA_VERSION) {
                throw RegistryFormatException(
                    "Unsupported registry schemaVersion ${doc.schemaVersion} " +
                        "(this app supports $SUPPORTED_SCHEMA_VERSION); update the app.",
                )
            }
            return build(doc)
        }

        private fun decode(text: String): RegistryDocument =
            try {
                json.decodeFromString<RegistryDocument>(text)
            } catch (e: SerializationException) {
                throw RegistryFormatException("Malformed registry document: ${e.message}", e)
            } catch (e: IllegalArgumentException) {
                throw RegistryFormatException("Malformed registry document: ${e.message}", e)
            }

        private fun build(doc: RegistryDocument): ParsedRegistry {
            val warnings = mutableListOf<String>()
            val games = mutableListOf<GameProfile>()
            val byId = HashMap<String, GameProfile>()
            val byIdentity = HashMap<Identity, GameProfile>()
            for (profile in doc.games) {
                val g = withoutUnsafeSteamLink(profile, warnings)
                val problem = problemWith(g, byId, byIdentity)
                if (problem != null) {
                    warnings += "Skipped '${g.gameId}': $problem"
                    continue
                }
                games += g
                byId[g.gameId] = g
                g.identityList().forEach { byIdentity[it] = g }
            }
            val runners = compileRunners(doc.runners, warnings)
            val requests = usableRequests(doc.requests, warnings)
            return ParsedRegistry(RegistryCatalog(doc.version, games, byId, byIdentity, runners, requests), warnings)
        }

        /** A Steam Cloud mapping must name a PC format (`steam-…`); one tied to a console or port format is ignored. */
        private fun withoutUnsafeSteamLink(
            g: GameProfile,
            warnings: MutableList<String>,
        ): GameProfile {
            val cloud = g.steamCloud
            if (cloud == null || cloud.format.startsWith(STEAM_FORMAT_PREFIX)) return g
            warnings += "Ignored the Steam Cloud mapping of '${g.gameId}': format '${cloud.format}' is not a PC format"
            return g.copy(steamCloud = null)
        }

        private const val STEAM_FORMAT_PREFIX = "steam-"

        /**
         * Requests whose link is a GitHub page. The link is opened in a browser when the user taps it, so anything
         * else (another scheme, another site) is dropped.
         */
        private fun usableRequests(
            list: List<GameRequest>,
            warnings: MutableList<String>,
        ): Map<Long, GameRequest> {
            val out = LinkedHashMap<Long, GameRequest>()
            for (r in list) {
                when {
                    !r.issue.startsWith(GITHUB_PREFIX) ->
                        warnings +=
                            "Skipped request for app ${r.steamAppId}: bad link"
                    r.steamAppId <= 0 -> warnings += "Skipped a request with no Steam app id"
                    else -> out.putIfAbsent(r.steamAppId, r)
                }
            }
            return out
        }

        private const val GITHUB_PREFIX = "https://github.com/"

        /** A runner profile that does not compile is skipped (with a warning); the others still work. */
        private fun compileRunners(
            profiles: List<RunnerProfile>,
            warnings: MutableList<String>,
        ): List<CompiledRunner> {
            val result = LinkedHashMap<String, CompiledRunner>()
            for (p in profiles) {
                try {
                    check(p.runnerId !in result) { "duplicate runnerId" }
                    result[p.runnerId] = CompiledRunner.compile(p)
                } catch (e: RunnerProfileException) {
                    warnings += "Skipped runner '${p.runnerId}': ${e.message}"
                } catch (e: IllegalStateException) {
                    warnings += "Skipped runner '${p.runnerId}': ${e.message}"
                }
            }
            return result.values.toList()
        }

        private fun problemWith(
            g: GameProfile,
            byId: Map<String, GameProfile>,
            byIdentity: Map<Identity, GameProfile>,
        ): String? = if (g.gameId in byId) "duplicate gameId" else identityProblem(g, byIdentity)

        private fun identityProblem(
            g: GameProfile,
            byIdentity: Map<Identity, GameProfile>,
        ): String? =
            runCatching { g.identityList() }.fold(
                onSuccess = { ids ->
                    ids
                        .firstOrNull { it in byIdentity }
                        ?.let { "identity ${it.value} already used by '${byIdentity[it]?.gameId}'" }
                },
                onFailure = { it.message },
            )
    }
}
