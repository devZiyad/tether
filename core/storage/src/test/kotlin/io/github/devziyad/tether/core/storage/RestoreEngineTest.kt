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
import kotlin.test.assertNull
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
        listOf("slot1.bin", "slot2.bin", "a", "b").forEach { path ->
            inner.openWrite(path).use { it.write("modified".toByteArray()) }
        }
        val modified = inner.snapshot()

        val tree = FailingTree(inner, failOnWriteNumber = 3, partial = true)
        val e = assertFailsWith<RestoreException.Failed> { engine.restore(snap.snapshotId, tree) }

        assertTrue(e.rolledBack)
        assertSameContent(modified, inner) // the state before the restore attempt is back, byte for byte
    }

    /** A volume with [free] bytes left: a write that does not fit leaves the file cut short, as a real one does. */
    private class FullVolume(
        private val inner: InMemorySaveTree,
        private var free: Int,
    ) : SaveTree by inner {
        override fun openWrite(path: String): OutputStream {
            val out = inner.openWrite(path) // truncates
            return object : OutputStream() {
                override fun write(b: Int) {
                    if (free-- <= 0) throw IOException("No space left on device")
                    out.write(b)
                }

                override fun close() = out.close()
            }
        }
    }

    @Test
    fun aFullDiskNeverLeavesAnEmptyOrPartialSave() {
        val old = mapOf("a" to ByteArray(500) { 1 }, "b" to ByteArray(500) { 2 })
        for (free in listOf(0, 1, 499, 500, 700, 999)) {
            val inner = InMemorySaveTree(old)
            val snap = store.create(inner, "g", "fmt", SnapshotReason.MANUAL)
            val current = mapOf("a" to ByteArray(300) { 3 }, "b" to ByteArray(300) { 4 }, "c" to ByteArray(9) { 5 })
            old.keys.forEach { inner.delete(it) }
            current.forEach { (path, bytes) -> inner.openWrite(path).use { it.write(bytes) } }

            val e =
                assertFailsWith<RestoreException.Failed>("free=$free") {
                    engine.restore(snap.snapshotId, FullVolume(inner, free))
                }

            assertTrue(e.rolledBack, "free=$free")
            assertSameContent(current, inner)
        }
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

    /** Lets [steps] changes through and then fails every one with [failure]: the storage is gone, or the app is. */
    private class DiesAfter(
        private val inner: InMemorySaveTree,
        private var steps: Int,
        private val failure: () -> Throwable,
    ) : SaveTree by inner {
        var died = false
            private set

        private fun step() {
            if (steps-- <= 0) {
                died = true
                throw failure()
            }
        }

        override fun openWrite(path: String): OutputStream {
            inner.openWrite(path).close() // cut short first, like a real one
            step()
            return inner.openWrite(path)
        }

        override fun delete(path: String) {
            step()
            inner.delete(path)
        }

        override fun rename(
            from: String,
            to: String,
        ) {
            step()
            inner.rename(from, to)
        }
    }

    private val before = mapOf("a" to "current-a", "b" to "current-b", "only-before" to "x", "same" to "same")
    private val after = mapOf("a" to "restored-a", "b" to "restored-b", "only-after" to "y", "same" to "same")

    private fun bytes(files: Map<String, String>) = files.mapValues { it.value.toByteArray() }

    /** Runs [check] for a restore that dies after 0, 1, 2, ... changes, until one gets through. */
    private fun atEveryStep(
        failure: () -> Throwable,
        check: (InMemorySaveTree) -> Unit,
    ) {
        var steps = 0
        do {
            val snap = store.create(InMemorySaveTree(bytes(after)), "g", "fmt", SnapshotReason.MANUAL)
            val inner = InMemorySaveTree(bytes(before))
            val tree = DiesAfter(inner, steps, failure)
            runCatching { engine.restore(snap.snapshotId, tree) }
            if (tree.died) check(inner)
            steps++
        } while (tree.died)
        assertTrue(steps > 10, "only $steps steps")
    }

    private fun assertBeforeOrAfter(tree: InMemorySaveTree) {
        val now = tree.snapshot().mapValues { String(it.value) }
        assertTrue(now == before || now == after, "a mix, or leftovers: $now")
    }

    @Test
    fun whateverStepTheAppDiesInTheNextStartFindsAndRepairsIt() =
        atEveryStep({ Error("killed") }) { tree ->
            val reopened = SnapshotStore(dir, "dev", newId = { "s${counter++}" })
            val left = reopened.pendingRestores()
            if (left.isEmpty()) assertBeforeOrAfter(tree)
            left.forEach { assertTrue(RestoreEngine(reopened).recover(it, tree) != Recovery.NEEDS_USER) }
            assertBeforeOrAfter(tree)
            assertEquals(emptyList(), reopened.pendingRestores())
        }

    @Test
    fun aRepairThatDiesTooIsRepairedAgain() =
        atEveryStep({ Error("killed") }) { tree ->
            var steps = 0
            while (store.pendingRestores().isNotEmpty()) {
                val dying = DiesAfter(tree, steps++) { Error("killed again") }
                runCatching { engine.recover(store.pendingRestores().single(), dying) }
            }
            assertBeforeOrAfter(tree)
        }

    @Test
    fun storageThatDisappearsHalfwayEitherChangesNothingOrIsKnownToBeUnfinished() =
        atEveryStep({ IOException("device gone") }) { tree ->
            val left = store.pendingRestores()
            if (left.none { it.swapping }) {
                assertBeforeOrAfter(InMemorySaveTree(tree.list().associate { it.path to tree.snapshot()[it.path]!! }))
            }
            left.forEach { engine.recover(it, tree) }
            assertBeforeOrAfter(tree)
        }

    private fun interruptedAfterTheFirstFile(): InMemorySaveTree {
        val snap = store.create(InMemorySaveTree(bytes(after)), "g", "fmt", SnapshotReason.MANUAL)
        val inner = InMemorySaveTree(bytes(before))
        val steps = 2 * 4 + 3 + 2 // leftovers of four files removed, three files prepared, then one file swapped
        runCatching { engine.restore(snap.snapshotId, DiesAfter(inner, steps) { Error("killed") }) }
        assertTrue(store.pendingRestores().single().swapping)
        return inner
    }

    @Test
    fun progressWrittenAfterTheInterruptionIsNotThrownAwayByTheRepair() {
        val tree = interruptedAfterTheFirstFile()
        tree.openWrite("same").use { it.write("played on".toByteArray()) }
        val pending = store.pendingRestores().single()

        assertEquals(Recovery.NEEDS_USER, engine.recover(pending, tree))
        assertEquals("played on", String(tree.snapshot()["same"]!!))

        assertEquals(Recovery.UNDONE, engine.recover(pending, tree, force = true))
        assertSameContent(bytes(before), tree)
        val copy = store.list("g").first { it.reason == SnapshotReason.CONFLICT_COPY }
        val kept = copy.files.single { it.path == "same" }
        assertEquals("played on", String(store.openBlob(kept.sha256).use { it.readBytes() }))
    }

    /** Not an Exception: Tether does not get to react to it. */
    private class NoPower : Error()

    /**
     * Storage that loses power after [steps] changes. Like ext4 and f2fs, it keeps what was flushed, and flushing a
     * file also keeps every rename and deletion before it. The rest is lost in one of two ways ([cut]).
     */
    private class PowerCut(
        private val inner: InMemorySaveTree,
        private var steps: Int,
    ) : SaveTree by inner {
        private var kept = inner.snapshot()
        private val unflushed = mutableSetOf<String>()
        var died = false
            private set

        private fun step() {
            if (steps-- <= 0) {
                died = true
                throw NoPower()
            }
        }

        private fun withoutUnflushedContent() =
            inner.snapshot().mapValues { if (it.key in unflushed) ByteArray(0) else it.value }

        /** What is there after the power is back: old names, or the new names with nothing in the unflushed files. */
        fun cut(newNames: Boolean) = InMemorySaveTree(if (newNames) withoutUnflushedContent() else kept)

        override fun openWrite(path: String): OutputStream {
            step()
            unflushed += path
            return inner.openWrite(path)
        }

        override fun delete(path: String) {
            step()
            inner.delete(path)
            unflushed -= path
        }

        override fun rename(
            from: String,
            to: String,
        ) {
            step()
            inner.rename(from, to)
            if (unflushed.remove(from)) unflushed += to
        }

        override fun flush(path: String) {
            step()
            inner.flush(path)
            unflushed -= path
            kept = withoutUnflushedContent()
        }
    }

    private fun afterEveryPowerCut(
        newNames: Boolean,
        firstDeath: Int? = null,
    ) {
        var steps = 0
        do {
            val snap = store.create(InMemorySaveTree(bytes(after)), "g", "fmt", SnapshotReason.MANUAL)
            var storage = PowerCut(InMemorySaveTree(bytes(before)), firstDeath ?: steps)
            runCatching { engine.restore(snap.snapshotId, storage) }
            if (firstDeath != null) {
                storage = PowerCut(storage.cut(newNames), steps)
                store.pendingRestores().forEach { runCatching { engine.recover(it, storage) } }
            }
            val tree = storage.cut(newNames)
            store.pendingRestores().forEach { assertTrue(engine.recover(it, tree) != Recovery.NEEDS_USER, "$steps") }
            // Temporary files may survive (their deletion was lost); they are never part of the save.
            assertBeforeOrAfter(InMemorySaveTree(tree.list().associate { it.path to tree.snapshot()[it.path]!! }))
            steps++
        } while (storage.died)
        assertTrue(steps > 5, "only $steps steps")
    }

    @Test
    fun aPowerCutThatLosesUnflushedContentNeverLeavesAnEmptySave() = afterEveryPowerCut(newNames = true)

    @Test
    fun aPowerCutThatLosesTheLastRenamesNeverLeavesAMixedSave() = afterEveryPowerCut(newNames = false)

    @Test
    fun aPowerCutDuringTheRepairIsRepairedToo() {
        for (firstDeath in 7..12) {
            afterEveryPowerCut(newNames = true, firstDeath)
            afterEveryPowerCut(newNames = false, firstDeath)
        }
    }

    /** A power cut can bring back files whose deletion was not written yet, when their note is already gone. */
    @Test
    fun forgottenTemporaryFilesDoNotBlockTheNextRestoreAndAreRemovedByIt() {
        val snap = store.create(InMemorySaveTree(bytes(after)), "g", "fmt", SnapshotReason.MANUAL)
        val forgotten = mapOf(StagedNames.old("a") to "old", StagedNames.new("b") to "", StagedNames.new("same") to "x")
        val tree = InMemorySaveTree(bytes(before + forgotten))
        engine.restore(snap.snapshotId, tree)
        assertSameContent(bytes(after), tree)
    }

    @Test
    fun aRepairByHandThatDiesLeavesNoTemporaryFiles() {
        var steps = 0
        do {
            val tree = interruptedAfterTheFirstFile()
            val pending = store.pendingRestores().single()
            tree.openWrite("same").use { it.write("played on".toByteArray()) }
            val dying = DiesAfter(tree, steps++) { Error("killed again") }
            runCatching { engine.recover(pending, dying, force = true) }
            // "same" was not part of the restore. Its content comes back without Tether, so nothing prepares it again.
            tree.openWrite("same").use { it.write("same".toByteArray()) }
            store.pendingRestores().forEach { engine.recover(it, tree, force = true) }
            assertBeforeOrAfter(tree)
        } while (dying.died)
        assertTrue(steps > 5, "only $steps steps")
    }

    @Test
    fun aWholeFolderSaveNeverContainsTemporaryFilesWhereverTheAppDies() =
        atEveryStep({ Error("killed") }) { tree ->
            val whole = FilteredSaveTree(tree, listOf("**"))
            val snapshot = store.create(whole, "whole", "fmt", SnapshotReason.MANUAL)
            val seen = (whole.list().map { it.path } + snapshot.files.map { it.path }).toSet()
            assertTrue((before.keys + after.keys).containsAll(seen), "$seen")
            store.pendingRestores().forEach { engine.recover(it, tree) }
        }

    @Test
    fun theSnapshotsAnUnfinishedRestoreNeedsAreNotDeleted() {
        interruptedAfterTheFirstFile()
        val pending = store.pendingRestores().single()
        store.retain("g", keepLast = 0, protectedIds = emptySet())
        assertEquals(setOf(pending.previousId, pending.targetId), store.list("g").map { it.snapshotId }.toSet())
    }

    @Test
    fun aNoRightBeforeWritingLeavesTheSaveAndNoLeftovers() {
        val tree = InMemorySaveTree(bytes(after))
        val snap = store.create(tree, "g", "fmt", SnapshotReason.MANUAL)
        val current = InMemorySaveTree(bytes(before))
        assertNull(engine.restoreIf(snap.snapshotId, current) { false })
        assertSameContent(bytes(before), current)
        assertEquals(emptyList(), store.pendingRestores())
    }

    @Test
    fun aSaveThatChangesWhileTheRestoreIsPreparedIsLeftAlone() {
        val snap = store.create(InMemorySaveTree(bytes(after)), "g", "fmt", SnapshotReason.MANUAL)
        val tree = InMemorySaveTree(bytes(before))
        assertFailsWith<RestoreException.SaveChanged> {
            engine.restoreIf(snap.snapshotId, tree) {
                tree.openWrite("a").use { it.write("the game saved".toByteArray()) }
                true
            }
        }
        assertSameContent(bytes(before + ("a" to "the game saved")), tree)
        assertEquals(emptyList(), store.pendingRestores())
    }
}
