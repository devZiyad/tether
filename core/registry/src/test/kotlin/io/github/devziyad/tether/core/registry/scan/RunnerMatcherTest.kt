// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.registry.scan

import io.github.devziyad.tether.core.model.Identity
import io.github.devziyad.tether.core.model.IdentityType
import io.github.devziyad.tether.core.registry.LockEffect
import io.github.devziyad.tether.core.registry.scan.ScanFixtures.PEANUTS_RUNNER
import io.github.devziyad.tether.core.registry.scan.ScanFixtures.RETROARCH_RUNNER
import io.github.devziyad.tether.core.registry.scan.ScanFixtures.SHA_ALPHA
import io.github.devziyad.tether.core.registry.scan.ScanFixtures.SHA_GAMMA
import io.github.devziyad.tether.core.registry.scan.ScanFixtures.TITLE_KNOWN
import io.github.devziyad.tether.core.registry.scan.ScanFixtures.TITLE_UNKNOWN
import io.github.devziyad.tether.core.registry.scan.ScanFixtures.catalogWith
import io.github.devziyad.tether.core.registry.scan.ScanFixtures.files
import io.github.devziyad.tether.core.registry.scan.ScanFixtures.loc
import io.github.devziyad.tether.core.registry.scan.ScanFixtures.profile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

// All data is synthetic: fake hashes, fake title IDs, example names.
class RunnerMatcherTest {
    private val catalog =
        catalogWith(
            listOf(PEANUTS_RUNNER, RETROARCH_RUNNER),
            profile(
                "alpha",
                """"romSha1":["$SHA_ALPHA"]""",
                loc("retroarch", "fmt-alpha", core = "core_x") + "," + loc("com.example.alpha", "fmt-port"),
            ),
            profile(
                "sw",
                """"switchTitleId":"$TITLE_KNOWN"""",
                loc("peanuts-native", "fmt-sw", files = "\"data.bin\""),
            ),
        )
    private val peanuts = catalog.runner("peanuts-native")!!
    private val retroarch = catalog.runner("retroarch")!!

    private fun peanuts(vararg paths: String) = RunnerMatcher.scan(peanuts, files(*paths), RomIndex.EMPTY, catalog)

    // ---- a runner with a folder per title, work copies, a lock file and a device-save area ----

    @Test
    fun everyTitleFolderIsOneGameAndOtherEntriesAreIgnored() {
        val result = peanuts("$TITLE_KNOWN/data.bin", "$TITLE_UNKNOWN/a.bin", "readme.txt", "notatitle/x.bin")
        assertEquals(listOf(TITLE_KNOWN, TITLE_UNKNOWN), result.map { it.stableKey.removePrefix("peanuts-native:") })
    }

    @Test
    fun knownTitleMatchesTheGameProfileAndTakesItsFormat() {
        val game = peanuts("$TITLE_KNOWN/data.bin").single()
        assertEquals(MatchKind.TITLE_ID, game.matchedBy)
        assertEquals("sw", game.profile?.gameId)
        assertEquals("Profile sw (synthetic)", game.name)
        assertEquals("fmt-sw", game.location.format)
        assertEquals(listOf(Identity(IdentityType.SWITCH_TITLE_ID, TITLE_KNOWN)), game.identities)
    }

    @Test
    fun unknownTitleIsLocalWithTheRunnersFormatAndNoInventedName() {
        val game = peanuts("$TITLE_UNKNOWN/a.bin").single()
        assertEquals(MatchKind.UNMATCHED, game.matchedBy)
        assertNull(game.profile)
        assertEquals("Switch title $TITLE_UNKNOWN", game.name)
        assertEquals("peanuts-native", game.location.format) // the runner profile's default tag
    }

    @Test
    fun workCopiesAreNeverPartOfTheSaveSet() {
        val game =
            peanuts("$TITLE_KNOWN/data.bin", "$TITLE_KNOWN.work/data.bin", "${TITLE_KNOWN}_device.work/x.bin").single()
        assertEquals(listOf("$TITLE_KNOWN/**"), game.location.patterns)
    }

    @Test
    fun deviceAreaIsIncludedOnlyWhenItHasFiles() {
        val empty = peanuts("$TITLE_KNOWN/data.bin")
        assertEquals(listOf("$TITLE_KNOWN/**"), empty.single().location.patterns)

        val filled = peanuts("$TITLE_KNOWN/data.bin", "${TITLE_KNOWN}_device/dev.bin")
        assertEquals(listOf("$TITLE_KNOWN/**", "${TITLE_KNOWN}_device/**"), filled.single().location.patterns)
    }

    @Test
    fun lockFileIsReportedAsASignalAndNeverCreatesAGameOnItsOwn() {
        val locked = peanuts("$TITLE_KNOWN/data.bin", "$TITLE_KNOWN.lock").single()
        val lock = assertNotNull(locked.lock)
        assertEquals("$TITLE_KNOWN.lock", lock.path)
        assertEquals(LockEffect.WARN, lock.effect)
        assertTrue(!lock.blocks)

        assertTrue(peanuts("$TITLE_KNOWN.lock").isEmpty())
        assertNull(peanuts("$TITLE_KNOWN/data.bin").single().lock)
    }

    @Test
    fun titleIdCaseIsNormalisedForMatchingAndKeys() {
        val game = peanuts("${TITLE_KNOWN.uppercase()}/data.bin").single()
        assertEquals("sw", game.profile?.gameId)
        assertEquals("peanuts-native:$TITLE_KNOWN", game.stableKey)
        assertEquals(listOf("${TITLE_KNOWN.uppercase()}/**"), game.location.patterns) // paths keep their real case
    }

    @Test
    fun emptyFolderYieldsNothing() {
        assertTrue(peanuts().isEmpty())
    }

    // ---- a runner whose saves are named after the ROM, next to save states ----

    private val hashed = mutableListOf<String>()
    private val shas = mapOf("Alpha.xyz" to SHA_ALPHA, "Core/Gamma.abc" to SHA_GAMMA, "Unused.rom" to "1".repeat(40))

    private fun roms(vararg paths: String) =
        RomIndex(paths.map { RomFile(it, 1, 1) }) { r ->
            hashed += r.path
            shas[r.path]
        }

    private val saves =
        files(
            "Alpha.srm",
            "Alpha.rtc",
            "Alpha.state",
            "Alpha.state1",
            "Alpha.state.auto",
            "Alpha.state1.png",
            "Beta (Test).srm",
            ".nomedia",
            "Core/Gamma.srm",
            "Deep/er/Delta.srm",
        )

    @Test
    fun romHashMatchesAndStatesHiddenAndDeepFilesAreIgnored() {
        val result = RunnerMatcher.scan(retroarch, saves, roms("Alpha.xyz", "Unused.rom", "Core/Gamma.abc"), catalog)
        assertEquals(
            listOf("Alpha", "Beta (Test)", "Core/Gamma"),
            result.map { it.stableKey.removePrefix("retroarch:") },
        )

        val alpha = result.first { it.stableKey == "retroarch:Alpha" }
        assertEquals(MatchKind.ROM_HASH, alpha.matchedBy)
        assertEquals("alpha", alpha.profile?.gameId)
        assertEquals(listOf("Alpha.rtc", "Alpha.srm"), alpha.location.patterns.sorted()) // exactly the non-state files
        assertEquals("fmt-alpha", alpha.location.format)
        assertEquals("core_x", alpha.location.core)
        assertEquals(listOf(Identity(IdentityType.ROM_SHA1, SHA_ALPHA)), alpha.identities)
    }

    @Test
    fun unmatchedGamesKeepTheirNameAndAnyHashedIdentity() {
        val result = RunnerMatcher.scan(retroarch, saves, roms("Alpha.xyz", "Core/Gamma.abc"), catalog)
        val beta = result.first { it.stableKey == "retroarch:Beta (Test)" }
        assertEquals(MatchKind.UNMATCHED, beta.matchedBy)
        assertEquals("Beta (Test)", beta.name)
        assertEquals(UNKNOWN_FORMAT, beta.location.format) // retroarch's profile declares no default format

        val gamma = result.first { it.stableKey == "retroarch:Core/Gamma" }
        assertEquals(listOf("Core/Gamma.srm"), gamma.location.patterns)
        assertEquals(listOf(Identity(IdentityType.ROM_SHA1, SHA_GAMMA)), gamma.identities)
    }

    @Test
    fun romsAreHashedLazilyOnlyWhenASaveHasTheSameBasename() {
        RunnerMatcher.scan(retroarch, saves, roms("Alpha.xyz", "Unused.rom", "Core/Gamma.abc"), catalog)
        assertEquals(setOf("Alpha.xyz", "Core/Gamma.abc"), hashed.toSet())
    }

    @Test
    fun withoutRomsEverythingIsUnmatched() {
        val result = RunnerMatcher.scan(retroarch, saves, RomIndex.EMPTY, catalog)
        assertEquals(3, result.size)
        assertTrue(result.all { it.matchedBy == MatchKind.UNMATCHED })
    }

    @Test
    fun archiveRomsAreNotHashedAndAreExplainedInANote() {
        var called = false
        val zipRoms =
            RomIndex(listOf(RomFile("Zed.zip", 1, 1))) {
                called = true
                null
            }
        val result = RunnerMatcher.scan(retroarch, files("Zed.srm"), zipRoms, catalog)
        assertEquals(false, called)
        assertTrue("archive" in result.single().notes.single())
    }

    @Test
    fun wildcardCharactersInFileNamesBecomeSingleCharGlobs() {
        val game = RunnerMatcher.scan(retroarch, files("a*b.srm"), RomIndex.EMPTY, catalog).single()
        assertEquals(listOf("a?b.srm"), game.location.patterns)
    }
}
