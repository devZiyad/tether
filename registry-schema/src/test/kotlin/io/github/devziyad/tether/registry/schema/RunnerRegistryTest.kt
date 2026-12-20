// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.registry.schema

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// Synthetic runner and game profiles: invented ids, fake title IDs.
class RunnerRegistryTest {
    private fun runner(
        id: String = "example-runner",
        rules: String = """{"match":"^(?<id>[0-9a-f]{16})/","as":"save","include":"{id}/**"}""",
        unitKey: String = "{id}",
        extra: String = "",
    ) = """{"runnerId":"$id","name":"Example","unit":{"key":"$unitKey","name":"Title {id}",
        "identity":[{"type":"switchTitleId","value":"{id}"}]},"rules":[$rules]$extra}"""

    private fun game(runnerId: String) =
        """{"gameId":"g","name":"G (synthetic)","identities":{"switchTitleId":"0123456789abcdef"},
        "locations":[{"runner":"$runnerId","format":"fmt","files":["*"]}]}"""

    private fun registry(
        runners: Map<String, String> = emptyMap(),
        games: Map<String, String> = emptyMap(),
    ): Path {
        val root = Files.createTempDirectory("registry-test")
        runners.forEach { (n, t) ->
            root
                .resolve("runners")
                .createDirectories()
                .resolve("$n.json")
                .writeText(t)
        }
        games.forEach { (n, t) ->
            root
                .resolve("games")
                .createDirectories()
                .resolve("$n.json")
                .writeText(t)
        }
        return root
    }

    private fun messages(problems: List<Problem>) = problems.joinToString("\n") { it.toString() }

    @Test
    fun aValidRunnerPasses() {
        assertEquals(emptyList(), RegistryValidator.validateRunner(runner(), "example-runner.json"))
    }

    @Test
    fun structuralProblemsAreReported() {
        fun bad(json: String) = messages(RegistryValidator.validateRunner(json, "example-runner.json"))
        assertTrue(
            "must equal the file name" in
                messages(RegistryValidator.validateRunner(runner(id = "other"), "example-runner.json")),
        )
        assertTrue("rules" in bad("""{"runnerId":"example-runner","name":"x","unit":{"key":"a","name":"b"}}"""))
        assertTrue("surprise" in bad(runner(extra = ""","surprise":1""")))
        assertTrue("Not valid JSON" in bad("{"))
        assertTrue(bad(runner(id = "Bad_Id")).isNotEmpty())
        assertTrue(bad(runner(rules = """{"match":"x","as":"nope"}""")).isNotEmpty())
        assertTrue(bad(runner(rules = """{"match":"^(?<id>a)","as":"save","include":"../x"}""")).isNotEmpty())
    }

    @Test
    fun packagesAreOptionalAndMustLookLikeAndroidPackageNames() {
        fun problems(packages: String) =
            RegistryValidator.validateRunner(runner(extra = ""","packages":$packages"""), "example-runner.json")
        assertEquals(emptyList(), problems("""["com.example.runner","com.example.runner.beta"]"""))
        assertTrue(problems("[]").isNotEmpty(), "an empty list says nothing; leave the field out")
        assertTrue(problems("""["nodots"]""").isNotEmpty())
        assertTrue(problems("""["com.example.runner","com.example.runner"]""").isNotEmpty(), "duplicates")
        assertTrue(problems("""["com.1bad.name"]""").isNotEmpty(), "segment starting with a digit")
        assertTrue(problems("""["com.example/../x"]""").isNotEmpty())
        assertTrue(problems("""[42]""").isNotEmpty())
    }

    @Test
    fun twoRunnersMayNotClaimTheSamePackage() {
        val a = runner(id = "runner-a", extra = ""","packages":["com.example.shared"]""")
        val b = runner(id = "runner-b", extra = ""","packages":["com.example.shared"]""")
        val problems = RegistryValidator.validateRegistry(registry(mapOf("runner-a" to a, "runner-b" to b)))
        assertEquals("runners/runner-b.json", problems.single().file)
        assertTrue("com.example.shared" in problems.single().message && "runner-a" in problems.single().message)
        val distinct = runner(id = "runner-b", extra = ""","packages":["com.example.other"]""")
        assertEquals(
            emptyList(),
            RegistryValidator.validateRegistry(
                registry(
                    mapOf(
                        "runner-a" to a,
                        "runner-b" to distinct,
                    ),
                ),
            ),
        )
    }

    @Test
    fun patternsRe2CannotRunAreRejectedWithAClearReason() {
        fun bad(match: String) =
            messages(
                RegistryValidator.validateRunner(
                    runner(rules = """{"match":"${match.replace("\\", "\\\\")}","as":"save"}"""),
                    "example-runner.json",
                ),
            )
        assertTrue("not supported" in bad("^(?=a)(?<id>b)"), "lookahead")
        assertTrue("not supported" in bad("^(?<id>a)\\1"), "backreference")
    }

    @Test
    fun unitTemplatesMustUseGroupsTheRulesDefine() {
        val problems = RegistryValidator.validateRunner(runner(unitKey = "{id}{missing}"), "example-runner.json")
        assertTrue("does not define" in messages(problems))
    }

    @Test
    fun registryWithRunnersAndGamesIsValid() {
        val root = registry(mapOf("example-runner" to runner()), mapOf("g" to game("example-runner")))
        assertEquals(emptyList(), RegistryValidator.validateRegistry(root))
    }

    @Test
    fun aGameMayNameAnAndroidPackageWithoutARunnerProfile() {
        val root = registry(games = mapOf("g" to game("com.example.port")))
        assertEquals(emptyList(), RegistryValidator.validateRegistry(root))
    }

    @Test
    fun aGameNamingAnUnknownRunnerSlugIsRejected() {
        val root = registry(mapOf("example-runner" to runner()), mapOf("g" to game("no-such-runner")))
        val problems = RegistryValidator.validateRegistry(root)
        assertEquals("games/g.json", problems.single().file)
        assertTrue("no-such-runner" in problems.single().message)
    }

    @Test
    fun problemsAreReportedWithTheirDirectory() {
        val root = registry(mapOf("example-runner" to runner(id = "other")))
        assertEquals("runners/example-runner.json", RegistryValidator.validateRegistry(root).first().file)
    }

    @Test
    fun buildIndexIsDeterministicAndRoundTripsThroughCheckIndex() {
        val root =
            registry(
                mapOf("example-runner" to runner()),
                mapOf("g" to game("example-runner")),
            )
        val first = RegistryIndex.buildIndex(root, "v-test")
        assertEquals(first, RegistryIndex.buildIndex(root, "v-test"))
        assertTrue(first.startsWith("{\n"), "pretty printed with unix newlines")
        assertTrue(first.endsWith("}\n"))

        val index = Files.createTempFile("index", ".json")
        index.writeText(first)
        assertEquals(emptyList(), RegistryIndex.checkIndex(root, index))

        // The registry moves on: the bundled copy is now stale.
        root.resolve("games/g.json").writeText(game("example-runner").replace("G (synthetic)", "Renamed"))
        assertTrue("differs" in messages(RegistryIndex.checkIndex(root, index)))
    }

    @Test
    fun buildIndexRefusesAnInvalidRegistry() {
        val root = registry(mapOf("example-runner" to runner(id = "other")))
        val error = runCatching { RegistryIndex.buildIndex(root, "v") }.exceptionOrNull()
        assertTrue(error is IllegalStateException && "not valid" in error.message.orEmpty())
    }
}
