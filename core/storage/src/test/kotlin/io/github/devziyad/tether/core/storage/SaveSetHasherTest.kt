// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.storage

import io.github.devziyad.tether.core.model.Glob
import kotlin.io.path.createTempDirectory
import kotlin.io.path.deleteRecursively
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class SaveSetHasherTest {
    @Test
    fun treeHashEqualsManualSetHash() {
        val tree = InMemorySaveTree(mapOf("b.bin" to byteArrayOf(1, 2), "a/c.bin" to byteArrayOf(3)))
        val hashed = SaveSetHasher.hash(tree)
        val expected =
            CanonicalHash.setHash(
                mapOf(
                    "b.bin" to CanonicalHash.sha256(byteArrayOf(1, 2)),
                    "a/c.bin" to CanonicalHash.sha256(byteArrayOf(3)),
                ),
            )
        assertEquals(expected, hashed.setHash)
        assertEquals(listOf("a/c.bin", "b.bin"), hashed.files.map { it.path })
        assertEquals(3, hashed.totalBytes)
    }

    @Test
    fun mtimeDoesNotAffectHash() {
        val t1 = InMemorySaveTree(mapOf("a" to byteArrayOf(1)))
        val t2 = InMemorySaveTree(mapOf("a" to byteArrayOf(1)))
        t2.openWrite("a").use { it.write(byteArrayOf(1)) } // bumps the fake clock
        assertEquals(SaveSetHasher.hash(t1).setHash, SaveSetHasher.hash(t2).setHash)
    }

    @Test
    fun contentChangeChangesHash() {
        val t = InMemorySaveTree(mapOf("a" to byteArrayOf(1)))
        val before = SaveSetHasher.hash(t).setHash
        t.openWrite("a").use { it.write(byteArrayOf(2)) }
        assertNotEquals(before, SaveSetHasher.hash(t).setHash)
    }

    @Test
    fun directoryAndInMemoryTreesAgree() {
        val dir = createTempDirectory("tether-test")
        try {
            val content = mapOf("x.bin" to ByteArray(1000) { it.toByte() }, "d/e/y.bin" to ByteArray(0))
            val fs = DirectorySaveTree(dir)
            content.forEach { (p, b) -> fs.openWrite(p).use { it.write(b) } }
            assertEquals(SaveSetHasher.hash(InMemorySaveTree(content)).setHash, SaveSetHasher.hash(fs).setHash)
        } finally {
            @OptIn(kotlin.io.path.ExperimentalPathApi::class)
            dir.deleteRecursively()
        }
    }

    @Test
    fun filteredTreeOnlyExposesMatchingFiles() {
        val base = InMemorySaveTree(mapOf("g.srm" to byteArrayOf(1), "g.state" to byteArrayOf(2)))
        val view = FilteredSaveTree(base, listOf("*.srm"))
        assertEquals(listOf("g.srm"), view.list().map { it.path })
        assertTrue(Glob.compile("*.srm").matches("g.srm"))
        kotlin.test.assertFailsWith<IllegalArgumentException> { view.delete("g.state") }
        assertEquals(setOf("g.srm", "g.state"), base.snapshot().keys)
    }
}
