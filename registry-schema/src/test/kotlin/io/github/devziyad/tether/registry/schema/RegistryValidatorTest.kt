// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.registry.schema

import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// All fixtures under src/test/resources are synthetic; hashes and title IDs in them are fake.
class RegistryValidatorTest {
    private fun resource(path: String): Path =
        Path.of(requireNotNull(javaClass.getResource("/$path")) { "missing $path" }.toURI())

    private fun problemsFor(
        dir: String,
        name: String,
    ) = RegistryValidator.validateProfile(
        java.nio.file.Files
            .readString(resource("$dir/$name")),
        name,
    )

    @Test
    fun validFixturesPass() {
        assertEquals(emptyList(), problemsFor("valid", "example-game.json"))
        assertEquals(emptyList(), problemsFor("valid", "minimal.json"))
        assertEquals(emptyList(), RegistryValidator.validateDirectory(resource("valid")))
    }

    @Test
    fun everyInvalidFixtureIsRejected() {
        val dir = resource("invalid")
        val names =
            java.nio.file.Files
                .newDirectoryStream(dir, "*.json")
                .use { s -> s.map { it.fileName.toString() } }
        assertTrue(names.size >= 12, "expected the invalid fixtures to be present, found $names")
        for (name in names) {
            assertTrue(problemsFor("invalid", name).isNotEmpty(), "$name should be rejected")
        }
    }

    @Test
    fun problemsPointAtTheRightRule() {
        fun msg(name: String) = problemsFor("invalid", name).joinToString("\n")
        assertTrue("must equal the file name" in msg("gameid-filename-mismatch.json"))
        assertTrue("Not valid JSON" in msg("not-json.json"))
        assertTrue("surprise" in msg("unknown-property.json"))
        assertTrue("locations" in msg("missing-locations.json"))
        assertTrue("must start with 'steam-'" in msg("steam-cloud-console-format.json"))
    }

    @Test
    fun identityMayNotBelongToTwoProfilesEvenWithDifferentCase() {
        val problems = RegistryValidator.validateDirectory(resource("invalid/dup-identity"))
        assertEquals(1, problems.size)
        assertTrue("already used by a-first.json" in problems.single().message)
        assertEquals("b-second.json", problems.single().file)
    }

    @Test
    fun emptyDirectoryIsValid() {
        val dir =
            java.nio.file.Files
                .createTempDirectory("empty-games")
        try {
            assertEquals(emptyList(), RegistryValidator.validateDirectory(dir))
        } finally {
            java.nio.file.Files
                .delete(dir)
        }
    }
}
