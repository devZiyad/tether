// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.registry.schema

import io.github.devziyad.tether.core.registry.RegistryCatalog
import tools.jackson.databind.json.JsonMapper
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The registry bundled in the app (offline-first, ADR 0003/0004) must always be valid: every profile passes the
 * same schema and semantic checks as in the registry's CI, and the app can load all of it without warnings.
 * That it also equals `build-index` output for the pinned registry commit is checked by
 * `:registry-schema:verifyBundledRegistry` in CI (it needs a checkout of tether-registry).
 */
class BundledRegistryTest {
    private val bundled: Path = Path.of("..", "app", "src", "main", "assets", "registry.json")
    private val text by lazy { Files.readString(bundled) }

    private fun fileName(
        profile: tools.jackson.databind.JsonNode,
        idField: String,
    ) = profile.path(idField).asString() + ".json"

    @Test
    fun everyBundledProfileIsValid() {
        val doc = JsonMapper.builder().build().readTree(text)
        val runnerProblems =
            doc.path("runners").flatMap { RegistryValidator.validateRunner(it.toString(), fileName(it, "runnerId")) }
        val gameProblems =
            doc.path("games").flatMap { RegistryValidator.validateProfile(it.toString(), fileName(it, "gameId")) }
        assertEquals(emptyList(), runnerProblems + gameProblems)
    }

    @Test
    fun theAppLoadsItWithoutWarningsAndItContainsTheFirstTwoRunners() {
        val parsed = RegistryCatalog.parse(text)
        assertEquals(emptyList(), parsed.warnings)
        assertEquals(
            setOf("peanuts-native", "retroarch"),
            parsed.catalog.runners
                .map { it.runnerId }
                .toSet(),
        )
        assertNotNull(parsed.catalog.byGameId("mario-kart-8-deluxe"))
        assertTrue(parsed.catalog.games.size >= 2)
    }

    @Test
    fun theBundledFileRecordsWhichRegistryCommitItWasBuiltFrom() {
        val pin = Files.readString(Path.of("..", "registry-pin.txt")).trim()
        assertTrue(Regex("[0-9a-f]{40}").matches(pin), "registry-pin.txt must hold a full commit hash")
        assertTrue(RegistryCatalog.parse(text).catalog.version == "bundled-" + pin.take(12))
    }
}
