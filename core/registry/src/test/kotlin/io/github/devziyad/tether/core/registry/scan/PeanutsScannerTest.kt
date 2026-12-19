// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.registry.scan

import io.github.devziyad.tether.core.model.Identity
import io.github.devziyad.tether.core.model.IdentityType
import io.github.devziyad.tether.core.registry.scan.ScanFixtures.TITLE_KNOWN
import io.github.devziyad.tether.core.registry.scan.ScanFixtures.TITLE_UNKNOWN
import io.github.devziyad.tether.core.registry.scan.ScanFixtures.catalog
import io.github.devziyad.tether.core.registry.scan.ScanFixtures.files
import io.github.devziyad.tether.core.registry.scan.ScanFixtures.loc
import io.github.devziyad.tether.core.registry.scan.ScanFixtures.profile
import kotlin.test.Test
import kotlin.test.assertEquals

class PeanutsScannerTest {
    private val folder =
        files(
            "$TITLE_KNOWN/slot1.bin",
            "$TITLE_KNOWN/sub/slot2.bin",
            "$TITLE_UNKNOWN/a.bin",
            "notatitle/x",
            "0123456789abcdef0/x",
            "rootfile.bin",
        )

    private fun cat(locations: String) = catalog(profile("p", """"switchTitleId":"$TITLE_KNOWN"""", locations))

    @Test
    fun everyTitleIdSubfolderIsOneGameAndOthersAreIgnored() {
        val result = PeanutsScanner.scan(folder, cat(loc("com.example.peanutsapp", "fmt-p")))
        assertEquals(listOf(TITLE_KNOWN, TITLE_UNKNOWN), result.map { it.location.rootPath })
        assertEquals(listOf("**"), result.first().location.patterns)
    }

    @Test
    fun knownTitleIdMatchesProfileAndUsesItsOnlyLocation() {
        val g = PeanutsScanner.scan(folder, cat(loc("com.example.peanutsapp", "fmt-p"))).first()
        assertEquals(MatchKind.TITLE_ID, g.matchedBy)
        assertEquals("Profile p (synthetic)", g.name)
        assertEquals("com.example.peanutsapp", g.location.runner)
        assertEquals("fmt-p", g.location.format)
        assertEquals(listOf(Identity(IdentityType.SWITCH_TITLE_ID, TITLE_KNOWN)), g.identities)
    }

    @Test
    fun unknownTitleIdIsALocalGameWithoutInventedName() {
        val g = PeanutsScanner.scan(folder, cat(loc("x", "f"))).last()
        assertEquals(MatchKind.UNMATCHED, g.matchedBy)
        assertEquals("Switch title $TITLE_UNKNOWN", g.name)
        assertEquals(RUNNER_PEANUTS_NATIVE, g.location.runner)
        assertEquals(UNKNOWN_FORMAT, g.location.format)
    }

    @Test
    fun severalLocationsPreferThePeanutsRunnerAndNeverGuess() {
        val withPeanuts = cat(loc("com.example.a", "fa") + "," + loc("io.example.Peanuts.native", "fb"))
        assertEquals(
            "fb",
            PeanutsScanner
                .scan(folder, withPeanuts)
                .first()
                .location.format,
        )

        val ambiguous = cat(loc("com.example.a", "fa") + "," + loc("com.example.b", "fb"))
        val g = PeanutsScanner.scan(folder, ambiguous).first()
        assertEquals(MatchKind.TITLE_ID, g.matchedBy)
        assertEquals(UNKNOWN_FORMAT, g.location.format)
        assertEquals(RUNNER_PEANUTS_NATIVE, g.location.runner)
    }

    @Test
    fun titleIdCaseIsNormalisedForMatching() {
        val upper = files("${TITLE_KNOWN.uppercase()}/a.bin")
        val g = PeanutsScanner.scan(upper, cat(loc("r", "f"))).single()
        assertEquals(MatchKind.TITLE_ID, g.matchedBy)
        assertEquals(TITLE_KNOWN.uppercase(), g.location.rootPath) // the real folder name is kept for access
    }

    @Test
    fun emptyFolderYieldsNothing() {
        assertEquals(emptyList(), PeanutsScanner.scan(emptyList(), cat(loc("r", "f"))))
    }
}
