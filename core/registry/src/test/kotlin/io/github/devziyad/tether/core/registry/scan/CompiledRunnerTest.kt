// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.registry.scan

import io.github.devziyad.tether.core.registry.RegistryCatalog
import io.github.devziyad.tether.core.registry.scan.ScanFixtures.catalogWith
import io.github.devziyad.tether.core.registry.scan.ScanFixtures.files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

// Synthetic runner profiles that are deliberately broken or hostile.
class CompiledRunnerTest {
    private fun runner(
        match: String = "^(?<id>[a-z]+)/",
        kind: String = "save",
        extra: String = "",
        unitKey: String = "{id}",
        identity: String = "",
        needs: String = "",
    ) = """{"runnerId":"r","name":"R"$needs,"unit":{"key":"$unitKey","name":"{id}","identity":[$identity]},
        "rules":[{"match":"${match.replace("\\", "\\\\")}","as":"$kind"$extra}]}"""

    private fun problem(json: String): String {
        val parsed = RegistryCatalog.parse("""{"schemaVersion":1,"version":"t","runners":[$json],"games":[]}""")
        assertTrue(parsed.catalog.runners.isEmpty(), "profile should have been rejected")
        return parsed.warnings.single()
    }

    @Test
    fun aValidRunnerCompiles() {
        assertEquals(1, catalogWith(listOf(runner())).runners.size)
    }

    @Test
    fun patternsRe2CannotCompileAreRejected() {
        assertTrue("not supported" in problem(runner(match = "^(?=x)(?<id>a)")), "lookahead")
        assertTrue("not supported" in problem(runner(match = "^(?<id>a)\\1")), "backreference")
        assertTrue("not supported" in problem(runner(match = "(?<id>a")), "unbalanced")
    }

    @Test
    fun overlongPatternsAreRejected() {
        assertTrue(
            "longer than" in problem(runner(match = "^(?<id>" + "a".repeat(CompiledRunner.MAX_PATTERN_LENGTH) + ")")),
        )
    }

    @Test
    fun templatesMayOnlyUseGroupsTheRuleDefines() {
        assertTrue("does not define" in problem(runner(unitKey = "{id}{nope}")))
        assertTrue("unknown groups" in problem(runner(extra = ""","include":"{nope}/**"""")))
    }

    @Test
    fun ruleOptionsAreCheckedAgainstTheirKind() {
        assertTrue("only for save" in problem(runner(kind = "lock", extra = ""","include":"{id}/**"""")))
        assertTrue("only for lock" in problem(runner(extra = ""","effect":"warn"""")))
    }

    @Test
    fun includeMustStayInsideTheFolder() {
        assertTrue("inside the folder" in problem(runner(extra = ""","include":"../{id}/**"""")))
        assertTrue("inside the folder" in problem(runner(extra = ""","include":"/{id}/**"""")))
    }

    @Test
    fun identityRulesAreChecked() {
        assertTrue("unknown identity type" in problem(runner(identity = """{"type":"steamAppId","value":"{id}"}""")))
        assertTrue("exactly one" in problem(runner(identity = """{"type":"switchTitleId"}""")))
        assertTrue("require needs" in problem(runner(identity = """{"type":"romSha1","romWithBasename":"{id}"}""")))
    }

    @Test
    fun aRunnerWithoutSaveRulesIsRejected() {
        assertTrue("save rule" in problem(runner(kind = "ignore")))
    }

    @Test
    fun duplicateRunnerIdsKeepTheFirst() {
        val parsed =
            RegistryCatalog.parse(
                """{"schemaVersion":1,"version":"t","runners":[${runner()},${runner()}],"games":[]}""",
            )
        assertEquals(1, parsed.catalog.runners.size)
        assertTrue("duplicate" in parsed.warnings.single())
    }

    /** Classic exponential-backtracking pattern. With java.util.regex this input would not finish in years. */
    @Test
    fun catastrophicPatternsRunInLinearTime() {
        val evil = catalogWith(listOf(runner(match = "^(?<id>(a+)+)\$")))
        val hostilePath = "a".repeat(100_000) + "!"
        val elapsed =
            measureTime {
                val result = RunnerMatcher.scan(evil.runners.single(), files(hostilePath), RomIndex.EMPTY, evil)
                assertTrue(result.isEmpty())
            }
        assertTrue(elapsed < 5.seconds, "took $elapsed")
    }

    @Test
    fun templatesOnlySubstituteAndLowercase() {
        val t = Template.parse("x-{a|lower}-{b}-{missing}-{")
        assertEquals(setOf("a", "b", "missing"), t.variables)
        assertEquals("x-hi-There--{", t.render(mapOf("a" to "HI", "b" to "There")))
        assertEquals("a?b", Template.globEscape("a*b"))
    }
}
