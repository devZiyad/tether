// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.storage

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class CanonicalHashTest {
    private val a = CanonicalHash.sha256("a".toByteArray())
    private val b = CanonicalHash.sha256("b".toByteArray())

    @Test
    fun sha256MatchesPublicTestVectors() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            CanonicalHash.sha256("abc".toByteArray()),
        )
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            CanonicalHash.sha256(ByteArray(0)),
        )
        assertEquals(
            CanonicalHash.sha256("abc".toByteArray()),
            CanonicalHash.sha256("abc".byteInputStream()),
        )
    }

    @Test
    fun emptySetHashesToSha256OfNothing() {
        assertEquals(CanonicalHash.sha256(ByteArray(0)), CanonicalHash.setHash(emptyMap()))
    }

    @Test
    fun insertionOrderDoesNotMatter() {
        val one = CanonicalHash.setHash(linkedMapOf("x" to a, "y" to b, "dir/z" to a))
        val two = CanonicalHash.setHash(linkedMapOf("dir/z" to a, "y" to b, "x" to a))
        assertEquals(one, two)
    }

    @Test
    fun pathsAndContentBothMatter() {
        val base = CanonicalHash.setHash(mapOf("x" to a))
        assertNotEquals(base, CanonicalHash.setHash(mapOf("y" to a)))
        assertNotEquals(base, CanonicalHash.setHash(mapOf("x" to b)))
        assertNotEquals(base, CanonicalHash.setHash(mapOf("x" to a, "y" to a)))
    }

    @Test
    fun encodingIsUnambiguous() {
        // Without length prefixes these two sets could collide.
        assertNotEquals(
            CanonicalHash.setHash(mapOf("ab" to a, "c" to b)),
            CanonicalHash.setHash(mapOf("a" to a, "bc" to b)),
        )
    }

    @Test
    fun unicodeAndSupplementaryPathsAreStable() {
        val h1 = CanonicalHash.setHash(mapOf("ü/ñ.sav" to a, "\uD83D\uDE00.sav" to b, "z.sav" to a))
        val h2 = CanonicalHash.setHash(mapOf("z.sav" to a, "\uD83D\uDE00.sav" to b, "ü/ñ.sav" to a))
        assertEquals(h1, h2)
    }

    /** Pins the encoding: if this fails, the canonical hash changed and every stored base hash would break. */
    @Test
    fun goldenValue() {
        val h =
            CanonicalHash.setHash(
                mapOf(
                    "slot1.bin" to CanonicalHash.sha256("one".toByteArray()),
                    "sub/slot2.bin" to CanonicalHash.sha256("two".toByteArray()),
                ),
            )
        assertEquals("7a921d0a55e9b6cfc6f75cc0adf9b58b7c259be118ea911a503b50d20cf215d6", h)
    }
}
