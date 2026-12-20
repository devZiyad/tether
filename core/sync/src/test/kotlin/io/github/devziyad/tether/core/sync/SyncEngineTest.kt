// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.sync

import io.github.devziyad.tether.core.model.SnapshotReason
import io.github.devziyad.tether.core.storage.DirectorySaveTree
import io.github.devziyad.tether.core.storage.SaveSetHasher
import io.github.devziyad.tether.core.storage.SnapshotStore
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

// All data is synthetic: made-up file names and bytes.
class SyncEngineTest {
    private val game = GameKey("example-game", "example-fmt")
    private val remote = InMemoryRemote()
    private val dirs = ArrayList<Path>()
    private var now = 1_000L

    /** Serves a frozen head listing, to model "this device had not seen the others' newest heads yet". */
    private class StaleView(
        private val inner: Backend,
    ) : Backend by inner {
        var frozen: HeadListing? = null

        override suspend fun listHeads(game: GameKey): HeadListing = frozen ?: inner.listHeads(game)
    }

    private inner class Device(
        val id: String,
        wrap: (Backend) -> Backend = { it },
    ) {
        private val root = Files.createTempDirectory("tether-sync-$id").also { dirs.add(it) }
        val saves: Path = Files.createDirectories(root.resolve("saves"))
        val tree = DirectorySaveTree(saves)
        val store = SnapshotStore(root.resolve("snapshots"), id)
        private val view = StaleView(wrap(InMemoryBackend(remote, id)))
        val backend: Backend = view
        private val engine = SyncEngine(view, store) { now++ }
        var base: Base? = null

        fun write(
            name: String,
            text: String,
        ) {
            Files.write(saves.resolve(name), text.toByteArray())
        }

        fun read(name: String) = String(Files.readAllBytes(saves.resolve(name)))

        fun files(): List<String> = Files.list(saves).use { s -> s.map { it.fileName.toString() }.toList().sorted() }

        fun hash() = SaveSetHasher.hash(tree).setHash

        fun freeze(listing: HeadListing?) {
            view.frozen = listing
        }

        private fun target() = SyncTarget(game, tree, base)

        fun sync(): SyncOutcome = runBlocking { engine.sync(target()) }.also { base = it.base }.outcome

        fun resolve(resolution: Resolution): SyncOutcome =
            runBlocking { engine.resolve(target(), resolution) }.also { base = it.base }.outcome
    }

    @AfterEach
    fun cleanUp() {
        dirs.forEach { it.toFile().deleteRecursively() }
    }

    private fun heads() = remote.headsOf(game).mapValues { it.value.snapshotId }

    private fun frontier(viewer: Device) =
        runBlocking {
            val listing = viewer.backend.listHeads(game)
            FrontierComputer.compute(listing, viewer.backend.listRetired()) { viewer.backend.getSet(game, it) }.frontier
        }

    /** Every device pushes while still looking at the remote as it was before any of them pushed. */
    private fun race(vararg devices: Device) {
        val before = runBlocking { InMemoryBackend(remote, "observer").listHeads(game) }
        devices.forEach { it.freeze(before) }
        devices.forEach { assertTrue(it.sync() is SyncOutcome.Pushed, "${it.id} pushes from a stale view") }
        devices.forEach { it.freeze(null) }
    }

    private fun threeInSyncOnV1(): Triple<Device, Device, Device> {
        val a = Device("a")
        val b = Device("b")
        val c = Device("c")
        a.write("save.dat", "v1")
        a.sync()
        b.sync()
        c.sync()
        return Triple(a, b, c)
    }

    @Test
    fun firstPushPublishesObjectsSetAndHeadInThatOrder() {
        val a = Device("a")
        a.write("save.dat", "one")
        assertTrue(a.sync() is SyncOutcome.Pushed)
        assertEquals(listOf("a"), heads().keys.toList())
        assertEquals(listOf("object", "set", "head"), remote.writes.map { it.substringBefore(':') })
    }

    @Test
    fun anEmptyLocalSaveSetIsNeverPushed() {
        val a = Device("a")
        assertEquals(SyncOutcome.UpToDate, a.sync())
        assertEquals(emptyList(), remote.writes.toList())
    }

    @Test
    fun theOtherDevicePullsByteExactAndKeepsAPreRestoreSnapshot() {
        val a = Device("a")
        val b = Device("b")
        a.write("save.dat", "from a")
        a.sync()
        val outcome = b.sync()
        assertTrue(outcome is SyncOutcome.Pulled, "$outcome")
        assertEquals("from a", b.read("save.dat"))
        assertEquals(a.hash(), b.hash())
        assertTrue(
            b.store.list(game.gameId).any { it.reason == SnapshotReason.PRE_RESTORE },
            "snapshot before overwrite",
        )
        assertEquals(SyncOutcome.UpToDate, b.sync())
        assertEquals(SyncOutcome.UpToDate, a.sync())
    }

    @Test
    fun aSecondEditRoundTripsWithoutAnyConflict() {
        val (a, b, _) = threeInSyncOnV1()
        b.write("save.dat", "v2 from b")
        assertTrue(b.sync() is SyncOutcome.Pushed)
        assertTrue(a.sync() is SyncOutcome.Pulled)
        assertEquals("v2 from b", a.read("save.dat"))
        assertEquals(SyncOutcome.UpToDate, b.sync())
    }

    @Test
    fun editsOnBothSidesWithoutARaceAskTheUserBeforeTouchingAnything() {
        val (a, b, _) = threeInSyncOnV1()
        a.write("save.dat", "edit on a")
        b.write("save.dat", "edit on b")
        assertTrue(a.sync() is SyncOutcome.Pushed)
        val outcome = b.sync()
        assertTrue(outcome is SyncOutcome.NeedsResolution, "$outcome")
        assertEquals(ConflictKind.BOTH_CHANGED, outcome.conflict.kind)
        assertEquals("edit on b", b.read("save.dat"), "nothing was changed locally")
    }

    @Test
    fun simultaneousPushesBothSucceedAndTheNextSyncAsksTheUserWithoutLosingData() {
        val (a, b, _) = threeInSyncOnV1()
        a.write("save.dat", "edit on a")
        b.write("save.dat", "edit on b")
        race(a, b)
        val seenByA = a.sync()
        assertTrue(seenByA is SyncOutcome.NeedsResolution, "$seenByA")
        assertEquals(ConflictKind.DIVERGED_REMOTE, seenByA.conflict.kind)
        assertEquals("edit on a", a.read("save.dat"), "nothing was changed locally")
        assertEquals(2, frontier(a).size)
        assertEquals(setOf("a", "b"), heads().keys)
    }

    @Test
    fun keepLocalPublishesAMergeThatCollapsesTheFrontier() {
        val (a, b, c) = threeInSyncOnV1()
        a.write("save.dat", "edit on a")
        b.write("save.dat", "edit on b")
        race(a, b)
        val out = b.resolve(Resolution.KeepLocal)
        assertTrue(out is SyncOutcome.Merged, "$out")
        assertEquals(listOf(out.merge.snapshotId), frontier(b).map { it.snapshotId }, "one head left")
        assertEquals(2, out.merge.parents.size, "the merge covers both diverged heads: ${out.merge.parents}")
        assertEquals("edit on b", b.read("save.dat"))
        // Nobody is asked again.
        assertTrue(a.sync() is SyncOutcome.Pulled)
        assertEquals("edit on b", a.read("save.dat"))
        assertTrue(c.sync() is SyncOutcome.Pulled)
        assertEquals(SyncOutcome.UpToDate, b.sync())
        assertEquals(SyncOutcome.UpToDate, a.sync())
    }

    @Test
    fun keepLocalTieBreakLeavesTheLosingHeadsVersionOfAMissingFileRecoverable() {
        val a = Device("a")
        val b = Device("b")
        val c = Device("c")
        a.write("save.dat", "v1")
        a.write("extra.dat", "x")
        a.sync()
        b.sync()
        c.sync()
        a.write("extra.dat", "x-from-a")
        c.write("extra.dat", "x-from-c")
        race(a, c)
        val headC = heads().getValue("c")
        b.write("save.dat", "b-edit")
        Files.delete(b.saves.resolve("extra.dat"))
        assertTrue(b.sync() is SyncOutcome.NeedsResolution)
        val merged = b.resolve(Resolution.KeepLocal) as SyncOutcome.Merged
        // The first head in device order ("a") wins the path that is missing here; the next sync brings it back.
        assertTrue(b.sync() is SyncOutcome.Pulled)
        assertEquals("x-from-a", b.read("extra.dat"))
        assertEquals("b-edit", b.read("save.dat"))
        // ... and the merge keeps both heads as parents, so the loser's snapshot and its content stay on the remote.
        assertTrue(headC in merged.merge.parents, "the losing head is a parent of the merge: ${merged.merge.parents}")
        val loser = runBlocking { b.backend.getSet(game, headC) }
        assertNotNull(loser, "the losing head's manifest is still readable")
        val sha = loser.files.single { it.path == "extra.dat" }.sha256
        val bytes = runBlocking { b.backend.getObject(sha).use { it.readBytes() } }
        assertEquals("x-from-c", String(bytes))
    }

    @Test
    fun keepRemoteSnapshotsTheLocalStateFirstThenTakesTheRemoteFiles() {
        val (a, b, _) = threeInSyncOnV1()
        a.write("save.dat", "edit on a")
        b.write("save.dat", "edit on b")
        race(a, b)
        val aHead = frontier(b).first { it.device == "a" }
        val before = b.hash()
        val out = b.resolve(Resolution.KeepRemote(aHead))
        assertTrue(out is SyncOutcome.Merged, "$out")
        assertEquals("edit on a", b.read("save.dat"))
        assertTrue(
            b.store.list(game.gameId).any { it.reason == SnapshotReason.PRE_RESTORE && it.setHash == before },
            "the replaced local state is still stored",
        )
        assertEquals(1, frontier(b).size)
        assertTrue(a.sync() is SyncOutcome.Pulled || a.sync() == SyncOutcome.UpToDate)
        assertEquals(SyncOutcome.UpToDate, b.sync())
    }

    @Test
    fun keepBothPublishesTheLocalStateAsAPinnedSnapshotThatIsAParentOfTheMerge() {
        val (a, b, _) = threeInSyncOnV1()
        a.write("save.dat", "edit on a")
        b.write("save.dat", "edit on b")
        race(a, b)
        val aHead = frontier(b).first { it.device == "a" }
        val localHash = b.hash()
        val out = b.resolve(Resolution.KeepBoth(aHead))
        assertTrue(out is SyncOutcome.Merged, "$out")
        val copyId = out.pinned.single()
        assertTrue(copyId in out.merge.parents)
        assertEquals(localHash, out.preservedLocal?.setHash)
        assertEquals(localHash, runBlocking { a.backend.getSet(game, copyId) }?.setHash, "visible to every device")
        assertEquals("edit on a", b.read("save.dat"))
        assertEquals(1, frontier(a).size)
    }

    @Test
    fun threeDivergedDevicesCollapseAfterOneResolution() {
        val (a, b, c) = threeInSyncOnV1()
        a.write("save.dat", "edit on a")
        b.write("save.dat", "edit on b")
        c.write("save.dat", "edit on c")
        race(a, b, c)
        assertEquals(3, frontier(a).size)
        val out = a.resolve(Resolution.KeepLocal) as SyncOutcome.Merged
        assertEquals(3, out.merge.parents.size)
        assertEquals(1, frontier(b).size)
        assertTrue(b.sync() is SyncOutcome.Pulled)
        assertTrue(c.sync() is SyncOutcome.Pulled)
        assertEquals(listOf("edit on a", "edit on a", "edit on a"), listOf(a, b, c).map { it.read("save.dat") })
    }

    @Test
    fun anInterruptedPushLeavesEveryHeadUnchangedAndCanBeRetried() {
        val a = Device("a")
        a.write("save.dat", "v1")
        a.write("other.dat", "second file")
        a.sync()
        val headsBefore = heads()
        var failAt = 1
        var interruptions = 0
        while (true) {
            val flaky = Device("flaky$failAt") { FaultyBackend(it) { n, _ -> n == failAt } }
            flaky.write("save.dat", "v2")
            flaky.write("other.dat", "second file")
            flaky.base = a.base
            val result = runCatching { flaky.sync() }
            if (result.isSuccess) break
            assertTrue(result.exceptionOrNull() is IOException)
            interruptions++
            assertEquals(headsBefore, heads(), "no head changed after a failure at call $failAt")
            failAt++
        }
        assertTrue(interruptions >= 4, "a push has several remote steps; it was interrupted at $interruptions of them")
        assertTrue(heads().keys.any { it.startsWith("flaky") }, "the push that was not interrupted published its head")
    }

    @Test
    fun aRetryAfterAnInterruptedPushCompletesIt() {
        val a = Device("a")
        a.write("save.dat", "v1")
        var failing = true
        val flaky = Device("a2") { FaultyBackend(it) { _, op -> failing && op == "putSet" } }
        flaky.write("save.dat", "v1")
        assertFailsWith<IOException> { flaky.sync() }
        assertTrue(heads().isEmpty())
        failing = false
        assertTrue(flaky.sync() is SyncOutcome.Pushed)
        assertEquals(setOf("a2"), heads().keys)
    }

    @Test
    fun anInterruptedPullLeavesTheLocalFilesUntouched() {
        val a = Device("a")
        a.write("save.dat", "from a")
        a.write("two.dat", "more")
        a.sync()
        var failAt = 1
        var interruptions = 0
        while (true) {
            val b = Device("b$failAt") { FaultyBackend(it) { n, op -> n >= failAt && op == "getObject" } }
            val result = runCatching { b.sync() }
            if (result.isSuccess) break
            interruptions++
            assertEquals(emptyList(), b.files(), "nothing written locally after a failure at call $failAt")
            failAt++
        }
        assertTrue(interruptions >= 2)
    }

    @Test
    fun aHeadWhoseSetIsNotVisibleYetIsWaitedForAndNothingChanges() {
        val a = Device("a")
        val b = Device("b")
        a.write("save.dat", "from a")
        val pushed = a.sync() as SyncOutcome.Pushed
        remote.hideSet(game, pushed.snapshot.snapshotId)
        assertEquals(SyncOutcome.Waiting(WaitReason.PENDING_HEADS), b.sync())
        assertEquals(emptyList(), b.files())
        remote.revealSet(game, pushed.snapshot.snapshotId)
        assertTrue(b.sync() is SyncOutcome.Pulled)
        assertEquals("from a", b.read("save.dat"))
    }

    @Test
    fun missingOrCorruptObjectsMeanWaitingNotDamage() {
        val a = Device("a")
        val b = Device("b")
        a.write("save.dat", "from a")
        val sha =
            (a.sync() as SyncOutcome.Pushed)
                .snapshot.files
                .single()
                .sha256
        remote.corruptObject(sha)
        assertEquals(SyncOutcome.Waiting(WaitReason.OBJECTS_NOT_READY), b.sync())
        assertEquals(emptyList(), b.files())
        remote.hideObject(sha)
        assertEquals(SyncOutcome.Waiting(WaitReason.OBJECTS_NOT_READY), b.sync())
        assertEquals(emptyList(), b.files())
    }

    @Test
    fun aRetiredDevicesHeadStopsCountingAndItsHistoryStays() {
        val (a, b, _) = threeInSyncOnV1()
        a.write("save.dat", "from a, then a is lost")
        b.write("save.dat", "b went on from v1")
        race(a, b)
        val lostId = heads().getValue("a")
        assertEquals(2, frontier(b).size)
        runBlocking { b.backend.retire("a") }
        assertEquals(1, frontier(b).size)
        assertEquals(SyncOutcome.UpToDate, b.sync())
        assertNotNull(runBlocking { b.backend.getSet(game, lostId) }, "history is kept")
    }

    @Test
    fun resolvingAConflictThatIsGoneJustSyncsNormallyAndABadChoiceIsRefused() {
        val (a, b, c) = threeInSyncOnV1()
        a.write("save.dat", "v2")
        a.sync()
        // b is clean: there is nothing to resolve, so resolve() behaves like sync() and pulls.
        assertTrue(b.resolve(Resolution.KeepLocal) is SyncOutcome.Pulled)
        c.write("save.dat", "c edits")
        assertTrue(c.sync() is SyncOutcome.NeedsResolution)
        val real = frontier(c).single()
        assertFailsWith<IllegalArgumentException> {
            c.resolve(Resolution.KeepRemote(real.copy(snapshotId = "not-a-conflicting-head")))
        }
        assertEquals("c edits", c.read("save.dat"))
    }

    @Test
    fun keepLocalWithNothingLocalIsRefusedSoAnEmptySetIsNeverPublished() {
        val (a, b, _) = threeInSyncOnV1()
        a.write("save.dat", "edit on a")
        b.write("save.dat", "edit on b")
        race(a, b)
        Files.delete(b.saves.resolve("save.dat"))
        assertFailsWith<IllegalArgumentException> { b.resolve(Resolution.KeepLocal) }
        assertNull(null)
        assertEquals(setOf("a", "b"), heads().keys)
    }

    // --- deleting locally never deletes remotely --------------------------------------------------------------

    private fun twoFilesInSync(): Pair<Device, Device> {
        val a = Device("a")
        val b = Device("b")
        a.write("slot1.sav", "one")
        a.write("slot2.sav", "two")
        assertTrue(a.sync() is SyncOutcome.Pushed)
        assertTrue(b.sync() is SyncOutcome.Pulled)
        return a to b
    }

    @Test
    fun aFileDeletedLocallyIsPulledBackAndNothingIsPublished() {
        val (_, b) = twoFilesInSync()
        val before = heads()
        Files.delete(b.saves.resolve("slot2.sav"))
        assertTrue(b.sync() is SyncOutcome.Pulled)
        assertEquals("two", b.read("slot2.sav"))
        assertEquals(before, heads())
    }

    @Test
    fun emptyingTheLocalFolderPublishesNothingAndRestoresEverything() {
        val (_, b) = twoFilesInSync()
        val before = heads()
        Files.delete(b.saves.resolve("slot1.sav"))
        Files.delete(b.saves.resolve("slot2.sav"))
        assertTrue(b.sync() is SyncOutcome.Pulled)
        assertEquals(listOf("slot1.sav", "slot2.sav"), b.files())
        assertEquals(before, heads())
    }

    @Test
    fun editingOneFileAndDeletingAnotherPushesTheEditButKeepsTheDeletedFileRemotely() {
        val (a, b) = twoFilesInSync()
        b.write("slot1.sav", "one-edited")
        Files.delete(b.saves.resolve("slot2.sav"))
        assertTrue(b.sync() is SyncOutcome.Pushed)
        assertTrue(a.sync() is SyncOutcome.Pulled)
        assertEquals("one-edited", a.read("slot1.sav"))
        assertEquals("two", a.read("slot2.sav"))
    }

    @Test
    fun aDeletionOnlyChangeWhileTheRemoteMovedOnIsPulledNotAConflict() {
        val (a, b) = twoFilesInSync()
        a.write("slot1.sav", "one-played-elsewhere")
        assertTrue(a.sync() is SyncOutcome.Pushed)
        Files.delete(b.saves.resolve("slot2.sav"))
        assertTrue(b.sync() is SyncOutcome.Pulled)
        assertEquals("one-played-elsewhere", b.read("slot1.sav"))
        assertEquals("two", b.read("slot2.sav"))
    }

    @Test
    fun keepLocalKeepsEveryLocalFileAndTheRemotesFilesThatAreMissingHere() {
        val (a, b) = twoFilesInSync()
        a.write("slot1.sav", "one-played-elsewhere")
        assertTrue(a.sync() is SyncOutcome.Pushed)
        b.write("slot1.sav", "one-edited-here")
        Files.delete(b.saves.resolve("slot2.sav"))
        assertTrue(b.sync() is SyncOutcome.NeedsResolution)
        assertTrue(b.resolve(Resolution.KeepLocal) is SyncOutcome.Merged)
        assertEquals("one-edited-here", b.read("slot1.sav"))
        assertTrue(a.sync() is SyncOutcome.Pulled)
        assertEquals("one-edited-here", a.read("slot1.sav"))
        assertEquals("two", a.read("slot2.sav"))
    }

    @Test
    fun aRealEditPlusADeletionStillConflictsWhenTheRemoteMovedOn() {
        val (a, b) = twoFilesInSync()
        a.write("slot1.sav", "one-played-elsewhere")
        assertTrue(a.sync() is SyncOutcome.Pushed)
        b.write("slot1.sav", "one-edited-here")
        Files.delete(b.saves.resolve("slot2.sav"))
        assertTrue(b.sync() is SyncOutcome.NeedsResolution)
        assertEquals("one-edited-here", b.read("slot1.sav"))
    }
}
