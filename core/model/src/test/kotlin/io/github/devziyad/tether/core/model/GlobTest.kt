// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GlobTest {
    private fun m(
        pattern: String,
        path: String,
    ) = Glob.compile(pattern).matches(path)

    @Test
    fun starDoesNotCrossDirectories() {
        assertTrue(m("*.srm", "game.srm"))
        assertFalse(m("*.srm", "sub/game.srm"))
        assertTrue(m("save/*", "save/slot1.bin"))
        assertFalse(m("save/*", "save/a/slot1.bin"))
    }

    @Test
    fun doubleStarCrossesDirectories() {
        assertTrue(m("**/*.sav", "a/b/c.sav"))
        assertTrue(m("save/**", "save/a/b.bin"))
    }

    @Test
    fun questionMarkIsSingleNonSeparator() {
        assertTrue(m("slot?.bin", "slot1.bin"))
        assertFalse(m("slot?.bin", "slot12.bin"))
        assertFalse(m("a?b", "a/b"))
    }

    @Test
    fun regexMetacharactersAreLiteral() {
        assertTrue(m("a+b(1).sav", "a+b(1).sav"))
        assertFalse(m("a.sav", "aXsav"))
        assertTrue(m("[x].sav", "[x].sav"))
    }

    @Test
    fun matchingIsCaseSensitiveAndWholePath() {
        assertFalse(m("*.srm", "game.SRM"))
        assertFalse(m("game", "game.srm"))
    }

    @Test
    fun matchesAny() {
        val globs = listOf("*.srm", "*.rtc").map(Glob::compile)
        assertTrue(Glob.matchesAny(globs, "a.rtc"))
        assertFalse(Glob.matchesAny(globs, "a.state"))
        assertFalse(Glob.matchesAny(emptyList(), "a.srm"))
        assertEquals("*.srm", globs.first().pattern)
    }

    /** With a backtracking regex engine this would take (path length)^8 steps and effectively never finish. */
    @Test
    fun hostileGlobsRunInLinearTime() {
        val glob = Glob.compile("**a**a**a**a**a**a**a**a**b")
        val path = "a".repeat(5_000)
        val started = System.nanoTime()
        assertFalse(glob.matches(path))
        assertTrue((System.nanoTime() - started) / 1_000_000 < 5_000, "glob matching must not backtrack")
    }
}
