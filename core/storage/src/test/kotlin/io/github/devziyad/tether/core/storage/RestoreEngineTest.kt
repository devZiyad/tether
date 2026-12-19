// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.storage

import io.github.devziyad.tether.core.model.SnapshotReason
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createTempDirectory
import kotlin.io.path.deleteRecursively
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// All data here is synthetic (seeded random bytes); no real saves are used.
@OptIn(kotlin.io.path.ExperimentalPathApi::class)
class RestoreEngineTest {
    private lateinit var dir: Path
    private lateinit var store: SnapshotStore
    private lateinit var engine: RestoreEngine
    private var counter = 0

    @BeforeTest
    fun setUp() {
        dir = createTempDirectory("tether-restore")
        counter = 0
        store = SnapshotStore(dir, "dev", newId = { "s${counter++}" })
        engine = RestoreEngine(store)
    }

    @AfterTest
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun randomContent(seed: Int): Map<String, ByteArray> {
        val rnd = Random(seed)
        val names =
            listOf(
                "slot1.bin",
                "slot2.bin",
                "empty.bin",
                "ü/ñ 日本.sav",
                "dir with space/a.b.c",
                "deep/er/est/x.dat",
                "UPPER.SAV",
                "zero.0",
                "a",
                "b",
            )
        val map = LinkedHashMap<String, ByteArray>()
        names.forEach { n -> map[n] = if (n == "empty.bin") ByteArray(0) else rnd.nextBytes(rnd.nextInt(1, 200_000)) }
        map["big/save.img"] = rnd.nextBytes(3 * 1024 * 1024 + 17) // multi-MB, not buffer-aligned
        return map
    }

    private fun assertSameContent(
        expected: Map<String, ByteArray>,
        actual: InMemorySaveTree,
    ) {
        val a = actual.snapshot()
        assertEquals(expected.keys, a.keys)
        expected.forEach { (p, b) -> assertContentEquals(b, a[p], "bytes differ for $p") }
    }

    @Test
    fun snapshotModifyRestoreIsByteExact() {
        val original = randomContent(1)
        val tree = InMemorySaveTree(original)
        val snap = store.create(tree, "g", "fmt", SnapshotReason.MANUAL)

        // Modify, delete and add files.
        tree.openWrite("slot1.bin").use { it.write(byteArrayOf(9, 9, 9)) }
        tree.delete("ü/ñ 日本.sav")
        tree.openWrite("new.bin").use { it.write(byteArrayOf(1)) }
        tree.openWrite("big/save.img").use { it.write(ByteArray(10)) }

        val result = engine.restore(snap.snapshotId, tree)

        assertSameContent(original, tree)
        assertEquals(snap.setHash, result.restoredSetHash)
        assertEquals(snap.setHash, SaveSetHasher.hash(tree).setHash)
    }

    @Test
    fun restoreTakesPreRestoreSnapshotOfTheOverwrittenState() {
        val original = randomContent(2)
        val tree = InMemorySaveTree(original)
        val snap = store.create(tree, "g", "fmt", SnapshotReason.MANUAL)
        tree.openWrite("slot1.bin").use { it.write("modified".toByteArray()) }
        val modified = tree.snapshot()

        val result = engine.restore(snap.snapshotId, tree)

        assertEquals(SnapshotReason.PRE_RESTORE, result.preRestore.reason)
        // Restoring the pre-restore snapshot brings back exactly what was overwritten ("undo").
        engine.restore(result.preRestore.snapshotId, tree)
        assertSameContent(modified, tree)
    }

    @Test
    fun restoreIsIdempotent() {
        val original = randomContent(3)
        val tree = InMemorySaveTree(original)
        val snap = store.create(tree, "g", "fmt", SnapshotReason.MANUAL)
        engine.restore(snap.snapshotId, tree)
        engine.restore(snap.snapshotId, tree)
        assertSameContent(original, tree)
    }

    @Test
    fun restoreIntoEmptyAndIntoDirectoryTree() {
        val original = randomContent(4)
        val snap = store.create(InMemorySaveTree(original), "g", "fmt", SnapshotReason.MANUAL)
        val target = dir.resolve("target")
        val tree = DirectorySaveTree(target)
        engine.restore(snap.snapshotId, tree)
        original.forEach { (p, b) -> assertContentEquals(b, Files.readAllBytes(target.resolve(p)), p) }
    }

    @Test
    fun unrelatedFilesOutsideThePatternsAreNeverTouched() {
        val base =
            InMemorySaveTree(
                mapOf(
                    "g.srm" to byteArrayOf(1, 2, 3),
                    "other.srm" to byteArrayOf(7),
                    "g.state" to byteArrayOf(5),
                ),
            )
        val view = FilteredSaveTree(base, listOf("g.srm"))
        val snap = store.create(view, "g", "fmt", SnapshotReason.MANUAL)
        view.openWrite("g.srm").use { it.write(byteArrayOf(0)) }
        engine.restore(snap.snapshotId, view)
        val after = base.snapshot()
        assertContentEquals(byteArrayOf(1, 2, 3), after["g.srm"])
        assertContentEquals(byteArrayOf(7), after["other.srm"])
        assertContentEquals(byteArrayOf(5), after["g.state"])
    }

    @Test
    fun unknownSnapshotTouchesNothing() {
        val tree = InMemorySaveTree(mapOf("a" to byteArrayOf(1)))
        assertFailsWith<RestoreException.SnapshotNotFound> { engine.restore("nope", tree) }
        assertEquals(0, store.list().size)
    }

    @Test
    fun corruptSnapshotIsRefusedBeforeAnyChange() {
        val tree = InMemorySaveTree(mapOf("a" to "aaaa".toByteArray()))
        val snap = store.create(tree, "g", "fmt", SnapshotReason.MANUAL)
        Files.write(dir.resolve("objects").resolve(snap.files[0].sha256), "XXXX".toByteArray())
        tree.openWrite("a").use { it.write("current".toByteArray()) }

        val e = assertFailsWith<RestoreException.CorruptSnapshot> { engine.restore(snap.snapshotId, tree) }

        assertEquals(listOf("a"), e.badPaths)
        assertContentEquals("current".toByteArray(), tree.snapshot()["a"])
        assertEquals(1, store.list().size, "no pre-restore snapshot is taken when the restore is refused")
    }

    /** Fails on the Nth write to simulate an I/O error after some files were already overwritten. */
    private class FailingTree(
        private val inner: InMemorySaveTree,
        private var failOnWriteNumber: Int,
        private val partial: Boolean,
    ) : SaveTree by inner {
        private var writes = 0

        override fun openWrite(path: String): OutputStream {
            writes++
            val out = inner.openWrite(path)
            if (writes != failOnWriteNumber) return out
            failOnWriteNumber = -1 // fail only once so the rollback can succeed
            return object : OutputStream() {
                override fun write(b: Int) {
                    if (partial) out.write(b)
                    throw IOException("injected write failure")
                }

                override fun write(
                    b: ByteArray,
                    off: Int,
                    len: Int,
                ) {
                    if (partial) out.write(b, off, len / 2)
                    throw IOException("injected write failure")
                }

                override fun close() = out.close()
            }
        }
    }

    @Test
    fun failedWriteIsRolledBackToTheOriginalBytes() {
        val original = randomContent(5)
        val inner = InMemorySaveTree(original)
        val snap = store.create(inner, "g", "fmt", SnapshotReason.MANUAL)
        inner.openWrite("slot1.bin").use { it.write("modified".toByteArray()) }
        val modified = inner.snapshot()

        val tree = FailingTree(inner, failOnWriteNumber = 3, partial = true)
        val e = assertFailsWith<RestoreException.Failed> { engine.restore(snap.snapshotId, tree) }

        assertTrue(e.rolledBack)
        assertSameContent(modified, inner) // the state before the restore attempt is back, byte for byte
    }

    @Test
    fun silentCorruptionIsCaughtByVerificationAndRolledBack() {
        val original = mapOf("a" to ByteArray(1000) { it.toByte() })
        val inner = InMemorySaveTree(original)
        val snap = store.create(inner, "g", "fmt", SnapshotReason.MANUAL)
        inner.openWrite("a").use { it.write(byteArrayOf(1)) }
        val modified = inner.snapshot()

        // A tree that flips one bit of everything written once, without reporting an error.
        var corrupt = true
        val tree =
            object : SaveTree by inner {
                override fun openWrite(path: String): OutputStream {
                    val out = inner.openWrite(path)
                    if (!corrupt) return out
                    corrupt = false
                    return object : OutputStream() {
                        override fun write(b: Int) = out.write(b xor 1)

                        override fun close() = out.close()
                    }
                }
            }
        val e = assertFailsWith<RestoreException.Failed> { engine.restore(snap.snapshotId, tree) }

        assertTrue(e.rolledBack)
        assertSameContent(modified, inner)
    }

    @Test
    fun whenRollbackAlsoFailsThePreRestoreSnapshotRemainsRecoverable() {
        val inner = InMemorySaveTree(mapOf("a" to "good".toByteArray()))
        val snap = store.create(inner, "g", "fmt", SnapshotReason.MANUAL)
        inner.openWrite("a").use { it.write("current".toByteArray()) }

        val alwaysFailing =
            object : SaveTree by inner {
                override fun openWrite(path: String): OutputStream = throw IOException("device gone")
            }
        val e = assertFailsWith<RestoreException.Failed> { engine.restore(snap.snapshotId, alwaysFailing) }

        assertFalse(e.rolledBack)
        val pre = store.get(e.preRestoreSnapshotId)!!
        assertEquals(emptyList(), store.verify(pre))
        // Once the device is back, the previous state is recoverable from the pre-restore snapshot.
        engine.restore(pre.snapshotId, inner)
        assertContentEquals("current".toByteArray(), inner.snapshot()["a"])
    }
}
