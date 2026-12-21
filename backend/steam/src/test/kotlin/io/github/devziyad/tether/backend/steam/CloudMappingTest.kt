// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.steam

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

// All names are synthetic examples: made-up roots, files and hashes.
class CloudMappingTest {
    private val mapping = CloudMapping("%GameInstall%", listOf("example_saves/*"))

    private fun file(
        path: String,
        root: String = "%GameInstall%",
        sha1: String = "aa",
    ) = CloudFile(root, path, sha1, 1, 1, -1)

    @Test
    fun `a file under the profile root that matches the patterns maps to its path`() {
        assertEquals("example_saves/slot1.sav", mapping.localPath(file("example_saves/slot1.sav")))
    }

    @Test
    fun `a file with another root is not part of the save set even if the path matches`() {
        assertNull(mapping.localPath(file("example_saves/slot1.sav", root = "%WinAppDataLocal%")))
    }

    @Test
    fun `a file outside the patterns is not part of the save set`() {
        assertNull(mapping.localPath(file("example_config/settings.ini")))
    }

    @Test
    fun `unsafe cloud names never map to a local path`() {
        for (bad in listOf(
            "../example_saves/x",
            "example_saves/../../x",
            "/example_saves/x",
            "example_saves//x",
            "example_saves/./x",
            "example_saves\\x",
            "",
        )) {
            assertNull(mapping.localPath(file(bad)), bad)
            assertFalse(mapping.covers(bad), bad)
        }
    }

    @Test
    fun `covers says which local paths Tether may touch in the cloud`() {
        assertTrue(mapping.covers("example_saves/slot1.sav"))
        assertFalse(mapping.covers("example_config/settings.ini"))
    }

    @Test
    fun `select keeps only the game's files, keyed by local path`() {
        val listing =
            CloudListing(
                5,
                listOf(
                    file("example_saves/slot1.sav", sha1 = "11"),
                    file("example_saves/slot2.sav", sha1 = "22"),
                    file("example_config/settings.ini"),
                    file("example_saves/other.sav", root = "%WinMyDocuments%"),
                ),
            )
        assertEquals(setOf("example_saves/slot1.sav", "example_saves/slot2.sav"), mapping.select(listing).keys)
    }

    @Test
    fun `the set hash does not depend on order and changes with a path or a hash`() {
        val a = SteamHashes.setHash(mapOf("p1" to "11", "p2" to "22"))
        assertEquals(a, SteamHashes.setHash(mapOf("p2" to "22", "p1" to "11")))
        assertFalse(a == SteamHashes.setHash(mapOf("p1" to "11", "p2" to "23")))
        assertFalse(a == SteamHashes.setHash(mapOf("p1" to "11", "p3" to "22")))
    }

    @Test
    fun `the set hash is a fixed value, so the stored Steam base stays valid across versions`() {
        // Pinned on purpose: changing the encoding would make every stored Steam base look like a change.
        val hash = SteamHashes.setHash(mapOf("example_saves/slot1.sav" to SteamHashes.sha1("abc".toByteArray())))
        assertEquals(64, hash.length)
        assertEquals(
            hash,
            SteamHashes.setHash(
                mapOf(
                    "example_saves/slot1.sav" to "a9993e364706816aba3e25717850c26c9cd0d89d",
                ),
            ),
        )
        // Computed outside this code: sha256("tether-steam-set-v1" + be32(23) + path + be32(40) + sha1 hex).
        assertEquals("90b3343ec93d63d32675a70b7fc072504d8e6a52c9f44683cf77b1d4d325f8f4", hash)
    }

    @Test
    fun `sha1 matches the known test vector`() {
        // SHA-1("abc"), the standard published test vector.
        assertEquals("a9993e364706816aba3e25717850c26c9cd0d89d", SteamHashes.sha1("abc".toByteArray()))
        assertEquals("a9993e364706816aba3e25717850c26c9cd0d89d", SteamHashes.sha1("abc".byteInputStream()))
    }
}
