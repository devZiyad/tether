// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.registry.scan

import io.github.devziyad.tether.core.model.Identity
import io.github.devziyad.tether.core.model.IdentityType
import io.github.devziyad.tether.core.registry.scan.ScanFixtures.SHA_ALPHA
import io.github.devziyad.tether.core.registry.scan.ScanFixtures.SHA_GAMMA
import io.github.devziyad.tether.core.registry.scan.ScanFixtures.catalog
import io.github.devziyad.tether.core.registry.scan.ScanFixtures.files
import io.github.devziyad.tether.core.registry.scan.ScanFixtures.loc
import io.github.devziyad.tether.core.registry.scan.ScanFixtures.profile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RetroArchScannerTest {
    private val catalog =
        catalog(
            profile(
                "alpha",
                """"romSha1":["$SHA_ALPHA"]""",
                loc("retroarch", "fmt-alpha", core = "core_x", files = "\"*.srm\"") + "," +
                    loc("com.example.alpha", "fmt-port"),
            ),
        )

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
    fun matchesByRomHashAndIgnoresStatesHiddenAndDeepFiles() {
        val result = RetroArchScanner.scan(saves, roms("Alpha.xyz", "Unused.rom", "Core/Gamma.abc"), catalog)
        assertEquals(
            listOf("Alpha", "Beta (Test)", "Gamma"),
            result.map {
                it.stableKey.substringAfterLast('/').removePrefix("retroarch:")
            },
        )

        val alpha = result.first { it.stableKey == "retroarch:Alpha" }
        assertEquals(MatchKind.ROM_HASH, alpha.matchedBy)
        assertEquals("Profile alpha (synthetic)", alpha.name)
        assertEquals("alpha", alpha.profile?.gameId)
        assertEquals(listOf("Alpha.rtc", "Alpha.srm"), alpha.location.patterns) // exactly the non-state files
        assertEquals("", alpha.location.rootPath)
        assertEquals("fmt-alpha", alpha.location.format)
        assertEquals("core_x", alpha.location.core)
        assertEquals(listOf(Identity(IdentityType.ROM_SHA1, SHA_ALPHA)), alpha.identities)
    }

    @Test
    fun unmatchedGamesKeepTheirNameAndAnyHashedIdentity() {
        val result = RetroArchScanner.scan(saves, roms("Alpha.xyz", "Core/Gamma.abc"), catalog)

        val beta = result.first { it.stableKey == "retroarch:Beta (Test)" }
        assertEquals(MatchKind.UNMATCHED, beta.matchedBy)
        assertEquals("Beta (Test)", beta.name)
        assertNull(beta.profile)
        assertEquals(UNKNOWN_FORMAT, beta.location.format)
        assertEquals(emptyList(), beta.identities)

        // The save lives in the per-core subfolder "Core"; the ROM is matched by basename only.
        val gamma = result.first { it.stableKey == "retroarch:Core/Gamma" }
        assertEquals("Core", gamma.location.rootPath)
        assertEquals(listOf("Gamma.srm"), gamma.location.patterns)
    }

    @Test
    fun romsAreHashedLazilyOnlyWhenASaveHasTheSameBasename() {
        RetroArchScanner.scan(saves, roms("Alpha.xyz", "Unused.rom", "Core/Gamma.abc"), catalog)
        assertEquals(setOf("Alpha.xyz", "Core/Gamma.abc"), hashed.toSet())
        assertTrue("Unused.rom" !in hashed)
    }

    @Test
    fun hashedButUnregisteredRomStillRecordsItsSha1ForFutureProfiles() {
        val result = RetroArchScanner.scan(saves, roms("Core/Gamma.abc"), catalog)
        val gamma = result.first { it.stableKey == "retroarch:Core/Gamma" }
        assertEquals(MatchKind.UNMATCHED, gamma.matchedBy)
        assertEquals(listOf(Identity(IdentityType.ROM_SHA1, SHA_GAMMA)), gamma.identities)
    }

    @Test
    fun withoutRomsEverythingIsUnmatched() {
        val result = RetroArchScanner.scan(saves, RomIndex.EMPTY, catalog)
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
        val result = RetroArchScanner.scan(files("Zed.srm"), zipRoms, catalog)
        assertEquals(false, called)
        assertEquals(MatchKind.UNMATCHED, result.single().matchedBy)
        assertTrue("archive" in result.single().notes.single())
    }

    @Test
    fun wildcardCharactersInFileNamesBecomeSingleCharGlobs() {
        assertEquals("a?b.srm", RetroArchScanner.exactPattern("a*b.srm"))
        val g =
            io.github.devziyad.tether.core.model.Glob
                .compile(RetroArchScanner.exactPattern("a*b.srm"))
        assertTrue(g.matches("a*b.srm"))
    }

    @Test
    fun sha1MatchesPublicTestVector() {
        assertEquals("a9993e364706816aba3e25717850c26c9cd0d89d", RomHash.sha1("abc".byteInputStream()))
    }
}
