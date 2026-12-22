// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.storage

import io.github.devziyad.tether.core.model.SnapshotReason
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createTempDirectory
import kotlin.io.path.deleteRecursively
import kotlin.io.path.listDirectoryEntries
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(kotlin.io.path.ExperimentalPathApi::class)
class SnapshotStoreTest {
    private lateinit var dir: Path
    private var now = 1_000L
    private var counter = 0
    private lateinit var store: SnapshotStore

    @BeforeTest
    fun setUp() {
        dir = createTempDirectory("tether-store")
        now = 1_000L
        counter = 0
        store = SnapshotStore(dir, "device-a", clock = { now++ }, newId = { "snap-${counter++}" })
    }

    @AfterTest
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun tree(vararg files: Pair<String, String>) =
        InMemorySaveTree(files.associate { it.first to it.second.toByteArray() })

    private fun snap(
        t: InMemorySaveTree,
        game: String = "g",
    ) = store.create(t, game, "fmt", SnapshotReason.MANUAL, "runner")

    private fun objectCount() = dir.resolve("objects").listDirectoryEntries().size

    @Test
    fun createRecordsManifestAndBlobs() {
        val t = tree("a.bin" to "hello", "d/b.bin" to "world")
        val m = snap(t)
        assertEquals("snap-0", m.snapshotId)
        assertEquals(listOf("a.bin", "d/b.bin"), m.files.map { it.path })
        assertEquals(SaveSetHasher.hash(t).setHash, m.setHash)
        assertEquals(10, m.totalBytes)
        assertEquals(m, store.get("snap-0"))
        assertContentEquals("hello".toByteArray(), store.openBlob(m.files[0].sha256).use(InputStream::readBytes))
        assertEquals(emptyList(), store.verify(m))
    }

    @Test
    fun identicalContentIsStoredOnce() {
        val a = snap(tree("x" to "same", "y" to "same"))
        snap(tree("z" to "same"))
        assertEquals(1, objectCount())
        assertEquals(a.files[0].sha256, a.files[1].sha256)
    }

    @Test
    fun emptyTreeAndEmptyFileWork() {
        val empty = snap(InMemorySaveTree())
        assertEquals(0, empty.files.size)
        val withEmptyFile = snap(InMemorySaveTree(mapOf("e" to ByteArray(0))))
        assertEquals(0, withEmptyFile.files.single().size)
        assertEquals(emptyList(), store.verify(withEmptyFile))
    }

    @Test
    fun listIsNewestFirstAndFilteredByGame() {
        snap(tree("a" to "1"), "g1")
        snap(tree("a" to "2"), "g2")
        snap(tree("a" to "3"), "g1")
        assertEquals(listOf("snap-2", "snap-0"), store.list("g1").map { it.snapshotId })
        assertEquals(3, store.list().size)
        assertNull(store.get("nope"))
    }

    @Test
    fun deleteThenGcKeepsSharedBlobs() {
        snap(tree("a" to "shared", "b" to "only-first"))
        snap(tree("a" to "shared"))
        assertEquals(2, objectCount())
        assertTrue(store.delete("snap-0"))
        assertEquals(1, store.gc())
        assertEquals(1, objectCount())
        assertEquals(emptyList(), store.verify(store.get("snap-1")!!))
    }

    @Test
    fun retentionKeepsNewestAndProtected() {
        repeat(6) { snap(tree("a" to "v$it")) } // snap-0 .. snap-5
        val deleted = store.retain("g", keepLast = 2, protectedIds = setOf("snap-1"))
        assertEquals(setOf("snap-0", "snap-2", "snap-3"), deleted.toSet())
        assertEquals(setOf("snap-5", "snap-4", "snap-1"), store.list("g").map { it.snapshotId }.toSet())
        assertEquals(3, objectCount()) // blobs of deleted snapshots are collected
    }

    @Test
    fun aClockSetBackDoesNotMakeTheNewestSnapshotTheFirstToGo() {
        now = 1_800_000_000_000L
        repeat(3) { snap(tree("a" to "v$it")) }
        now = 1_000L // the device started with its clock reset
        val undo = snap(tree("a" to "unsaved progress"))

        store.retain("g", keepLast = 3, protectedIds = emptySet())

        assertNotNull(store.get(undo.snapshotId), "the snapshot that was just taken is the newest one")
        assertNull(store.get("snap-0"), "the one taken first goes")
        val reopened = SnapshotStore(dir, "device-a", clock = { now++ }, newId = { "snap-${counter++}" })
        reopened.retain("g", keepLast = 1, protectedIds = emptySet())
        assertEquals(listOf(undo.snapshotId), reopened.list("g").map { it.snapshotId }, "also after a restart")
    }

    @Test
    fun snapshotsFromBeforeTheOrderWasKeptCountAsOlder() {
        repeat(2) { snap(tree("a" to "v$it")) }
        Files.deleteIfExists(dir.resolve("order")) // as written by v0.4.1
        now = 10L
        val newest = snap(tree("a" to "new"))
        store.retain("g", keepLast = 2, protectedIds = emptySet())
        assertEquals(setOf("snap-1", newest.snapshotId), store.list("g").map { it.snapshotId }.toSet())
    }

    @Test
    fun cleanUpDeletesNoDataWhileASnapshotCannotBeRead() {
        val m = snap(tree("a" to "only copy"))
        val file = dir.resolve("sets/${m.snapshotId}.json")
        val text = Files.readAllBytes(file)
        Files.write(file, ByteArray(0)) // unreadable for now

        assertEquals(0, store.gc())

        Files.write(file, text)
        assertEquals(emptyList(), store.verify(m), "the data is still there once the snapshot reads again")
    }

    @Test
    fun aDamagedObjectIsReplacedWhenTheSameContentIsStoredAgain() {
        val m = snap(tree("a" to "content"))
        Files.write(dir.resolve("objects").resolve(m.files.single().sha256), "damaged".toByteArray())
        val again = snap(tree("a" to "content"))
        assertEquals(emptyList(), store.verify(again))
    }

    @Test
    fun retentionOnlyTouchesTheGivenGame() {
        repeat(3) { snap(tree("a" to "v$it"), "g1") }
        snap(tree("a" to "other"), "g2")
        store.retain("g1", keepLast = 1, protectedIds = emptySet())
        assertEquals(1, store.list("g1").size)
        assertEquals(1, store.list("g2").size)
    }

    @Test
    fun retentionNeverDeletesProtectedEvenWithZeroKeep() {
        snap(tree("a" to "1"))
        val deleted = store.retain("g", keepLast = 0, protectedIds = setOf("snap-0"))
        assertEquals(emptyList(), deleted)
        assertNotNull(store.get("snap-0"))
    }

    @Test
    fun failureWhileReadingLeavesNoSnapshotAndNoPartialFiles() {
        val failing =
            object : SaveTree by tree("a" to "ok", "b" to "boom") {
                override fun openRead(path: String): InputStream =
                    if (path == "b") {
                        object : InputStream() {
                            override fun read(): Int = throw IOException("disk error")
                        }
                    } else {
                        tree("a" to "ok").openRead(path)
                    }
            }
        assertFailsWith<IOException> { store.create(failing, "g", "fmt", SnapshotReason.MANUAL) }
        assertEquals(0, store.list().size)
        assertEquals(0, dir.resolve("tmp").listDirectoryEntries().size)
        store.gc() // blob of "a" was orphaned by the failed attempt
        assertEquals(0, objectCount())
    }

    @Test
    fun verifyDetectsCorruptAndMissingBlobs() {
        val m = snap(tree("a" to "aaaa", "b" to "bbbb", "c" to "cccc"))
        Files.write(dir.resolve("objects").resolve(m.files[0].sha256), "XXXX".toByteArray()) // corrupt, same size
        Files.delete(dir.resolve("objects").resolve(m.files[1].sha256)) // missing
        assertEquals(listOf("a", "b"), store.verify(m))
    }

    @Test
    fun blobIdsAreValidated() {
        assertFailsWith<IllegalArgumentException> { store.openBlob("../../etc/passwd") }
    }

    @Test
    fun snapshotIsIndependentOfLaterSourceChanges() {
        val t = tree("a" to "original")
        val m = snap(t)
        t.openWrite("a").use { it.write("changed".toByteArray()) }
        assertContentEquals("original".toByteArray(), store.openBlob(m.files[0].sha256).use(InputStream::readBytes))
    }

    @Test
    fun createRecordsParents() {
        val m = store.create(tree("a" to "x"), "g", "fmt", SnapshotReason.MERGE, null, parents = listOf("p1", "p2"))
        assertEquals(listOf("p1", "p2"), store.get(m.snapshotId)?.parents)
        assertEquals(emptyList(), snap(tree("a" to "y")).parents)
    }

    @Test
    fun importedBlobsAreVerifiedAndABadOneStoresNothing() {
        val bytes = "from another device".toByteArray()
        val sha = CanonicalHash.sha256(bytes)
        assertTrue(!store.hasBlob(sha))
        assertFailsWith<CorruptObjectException> {
            store.importBlob(
                sha,
                bytes.size.toLong(),
                "tampered".byteInputStream(),
            )
        }
        assertFailsWith<CorruptObjectException> { store.importBlob(sha, 3, bytes.inputStream()) } // wrong size
        assertTrue(!store.hasBlob(sha))
        assertEquals(0, objectCount())
        store.importBlob(sha, bytes.size.toLong(), bytes.inputStream())
        store.importBlob(sha, bytes.size.toLong(), bytes.inputStream()) // idempotent
        assertTrue(store.hasBlob(sha))
        assertContentEquals(bytes, store.openBlob(sha).use(InputStream::readBytes))
    }

    @Test
    fun anImportedManifestKeepsItsIdAndNeedsAllItsBlobs() {
        val other = SnapshotStore(dir.resolve("other-device"), "device-b")
        val m =
            other.create(
                tree("a" to "one", "b" to "two"),
                "g",
                "fmt",
                SnapshotReason.SESSION_END,
                null,
                listOf("p"),
            )
        assertFailsWith<CorruptObjectException> { store.importManifest(m) } // no blobs yet
        assertNull(store.get(m.snapshotId))
        for (f in m.files) store.importBlob(f.sha256, f.size, other.openBlob(f.sha256))
        store.importManifest(m)
        store.importManifest(m) // idempotent
        assertEquals(m, store.get(m.snapshotId))
        assertEquals(emptyList(), store.verify(m))
    }
}
