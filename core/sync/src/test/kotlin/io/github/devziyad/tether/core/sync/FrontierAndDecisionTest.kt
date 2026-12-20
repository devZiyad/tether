// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.sync

import io.github.devziyad.tether.core.model.SnapshotManifest
import io.github.devziyad.tether.core.model.SnapshotReason
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// Synthetic snapshot graphs: ids and hashes are made up.
class FrontierAndDecisionTest {
    /** A tiny remote: snapshots with parents, heads per device, and some manifests that are not visible. */
    private class World {
        val parents = HashMap<String, List<String>>()
        val hidden = HashSet<String>()
        val heads = ArrayList<Head>()
        var retired = emptySet<String>()

        fun snap(
            id: String,
            vararg parent: String,
        ) {
            parents[id] = parent.toList()
        }

        fun head(
            device: String,
            id: String,
            updatedAt: Long = 1,
        ): Head = Head(id, "h-$id", device, updatedAt).also { heads += it }

        fun manifest(id: String): SnapshotManifest? =
            if (id in hidden || id !in parents) {
                null
            } else {
                SnapshotManifest(
                    snapshotId = id,
                    gameId = "g",
                    format = "f",
                    device = "x",
                    createdAt = 0,
                    reason = SnapshotReason.SESSION_END,
                    setHash = "h-$id",
                    files = emptyList(),
                    parents = parents.getValue(id),
                )
            }

        suspend fun state(listed: List<String> = emptyList()): FrontierState =
            FrontierComputer.compute(HeadListing(heads.toList(), listed), retired) { manifest(it) }
    }

    private fun frontierIds(world: World) = runBlocking { world.state().frontier.map { it.snapshotId } }

    private fun base(id: String) = Base(id, "h-$id")

    private fun decide(
        world: World,
        localHash: String?,
        base: Base?,
    ) = runBlocking { SyncDecider.decide(LocalState(localHash, base), world.state()) }

    // ---- frontier ---------------------------------------------------------------------------------------------

    @Test
    fun aLinearHistoryHasOneFrontierHeadEvenIfTheOldHeadIsStillPublished() {
        val w = World()
        w.snap("s1")
        w.snap("s2", "s1")
        w.snap("s3", "s2")
        w.head("a", "s1")
        w.head("b", "s3")
        assertEquals(listOf("s3"), frontierIds(w))
    }

    @Test
    fun divergedDevicesAreBothInTheFrontier() {
        val w = World()
        w.snap("s1")
        w.snap("s2", "s1")
        w.snap("s3", "s1")
        w.head("a", "s2")
        w.head("b", "s3")
        assertEquals(listOf("s2", "s3"), frontierIds(w))
    }

    @Test
    fun orderingComesOnlyFromParentsNeverFromClocks() {
        val w = World()
        w.snap("old")
        w.snap("new", "old")
        w.head("a", "new", updatedAt = 1) // clock far in the past
        w.head("b", "old", updatedAt = 9_999_999_999) // clock far in the future
        assertEquals(listOf("new"), frontierIds(w))
    }

    @Test
    fun twoDevicesOnTheSameSnapshotAreOneHead() {
        val w = World()
        w.snap("s1")
        w.head("a", "s1")
        w.head("b", "s1")
        assertEquals(listOf("s1"), frontierIds(w))
    }

    @Test
    fun aRetiredDevicesHeadIsIgnored() {
        val w = World()
        w.snap("s1")
        w.snap("s2", "s1")
        w.snap("lost", "s1")
        w.head("a", "s2")
        w.head("dead", "lost")
        w.retired = setOf("dead")
        assertEquals(listOf("s2"), frontierIds(w))
    }

    @Test
    fun aHeadWhoseManifestIsNotVisibleYetIsPendingNotLostAndNotAnError() {
        val w = World()
        w.snap("s1")
        w.snap("s2", "s1")
        w.head("a", "s1")
        w.head("b", "s2")
        w.hidden += "s2"
        val state = runBlocking { w.state() }
        assertEquals(listOf("s1"), state.frontier.map { it.snapshotId })
        assertEquals(listOf("b"), state.pending.map { it.head.device })
        assertTrue(!state.incomplete)
        // once it arrives it is simply used
        w.hidden.clear()
        assertEquals(listOf("s2"), frontierIds(w))
    }

    @Test
    fun aManifestThatDoesNotMatchItsHeadIsPending() {
        val w = World()
        w.snap("s1")
        w.heads += Head("s1", "some-other-hash", "a", 1)
        val state = runBlocking { w.state() }
        assertEquals(emptyList(), state.frontier)
        assertEquals(1, state.pending.size)
    }

    @Test
    fun anUnreadableAncestorMakesTheStateIncompleteInsteadOfGuessing() {
        val w = World()
        w.snap("s1")
        w.snap("s2", "s1")
        w.snap("s3", "s2")
        w.head("a", "s1")
        w.head("b", "s3")
        w.hidden += "s2" // the link between s1 and s3 is not visible yet
        val state = runBlocking { w.state() }
        assertTrue(state.incomplete)
        assertEquals(listOf("s1", "s3"), state.frontier.map { it.snapshotId })
        assertEquals(Decision.Waiting(WaitReason.INCOMPLETE_GRAPH), decide(w, "h-s3", base("s3")))
    }

    @Test
    fun ignoredFilesAreCarriedThrough() {
        val w = World()
        val state = runBlocking { w.state(listOf("a.json.sync-conflict-1.json")) }
        assertEquals(listOf("a.json.sync-conflict-1.json"), state.ignoredFiles)
    }

    // ---- decision table (SPEC section 2) -------------------------------------------------------------------------

    @Test
    fun noRemoteHeadPushesOnlyWhenThereIsSomethingLocal() {
        val w = World()
        assertEquals(Decision.Nothing, decide(w, null, null))
        assertEquals(Decision.Push(emptyList()), decide(w, "x", null))
        assertEquals(Decision.Push(emptyList()), decide(w, "x", base("old"))) // never reference a base the remote lacks
    }

    @Test
    fun pendingHeadsMeanWaiting() {
        val w = World()
        w.snap("s1")
        w.head("a", "s1")
        w.hidden += "s1"
        assertEquals(Decision.Waiting(WaitReason.PENDING_HEADS), decide(w, "x", null))
    }

    @Test
    fun anEmptyLocalSaveSetIsPulledNeverPushed() {
        val w = World()
        w.snap("s1")
        val h = w.head("a", "s1")
        assertEquals(Decision.Pull(h), decide(w, null, base("s1")))
    }

    @Test
    fun equalHashesAreInSync() {
        val w = World()
        w.snap("s1")
        val h = w.head("a", "s1")
        assertEquals(Decision.InSync(h), decide(w, "h-s1", null))
    }

    @Test
    fun neverSyncedAndDifferentIsAConflict() {
        val w = World()
        w.snap("s1")
        val h = w.head("a", "s1")
        assertEquals(Decision.Conflict(listOf(h), ConflictKind.NO_COMMON_ANCESTOR), decide(w, "mine", null))
    }

    @Test
    fun remoteUnchangedAndLocalChangedPushes() {
        val w = World()
        w.snap("s1")
        w.head("a", "s1")
        assertEquals(Decision.Push(listOf("s1")), decide(w, "mine", base("s1")))
    }

    @Test
    fun remoteMovedOnAndLocalUnchangedPulls() {
        val w = World()
        w.snap("s1")
        w.snap("s2", "s1")
        val h = w.head("b", "s2")
        assertEquals(Decision.Pull(h), decide(w, "h-s1", base("s1")))
    }

    @Test
    fun remoteMovedOnAndLocalChangedIsAConflict() {
        val w = World()
        w.snap("s1")
        w.snap("s2", "s1")
        val h = w.head("b", "s2")
        assertEquals(Decision.Conflict(listOf(h), ConflictKind.BOTH_CHANGED), decide(w, "mine", base("s1")))
    }

    @Test
    fun remoteBehindOurBasePushesIfDirtyAndOtherwiseDoesNothing() {
        val w = World()
        w.snap("s1")
        w.snap("s2", "s1")
        w.head("b", "s1") // our own newer head is not visible, only the old one
        assertEquals(Decision.Push(listOf("s2")), decide(w, "mine", base("s2")))
        assertEquals(Decision.Nothing, decide(w, "h-s2", base("s2")))
    }

    @Test
    fun unrelatedHistoryPullsWhenCleanAndConflictsWhenDirty() {
        val w = World()
        w.snap("s1")
        w.snap("other")
        val h = w.head("b", "other")
        assertEquals(Decision.Pull(h), decide(w, "h-s1", base("s1")))
        assertEquals(Decision.Conflict(listOf(h), ConflictKind.UNRELATED_HISTORY), decide(w, "mine", base("s1")))
    }

    @Test
    fun divergedRemoteHeadsAreAConflictWhateverTheLocalState() {
        val w = World()
        w.snap("s1")
        w.snap("s2", "s1")
        w.snap("s3", "s1")
        w.head("a", "s2")
        w.head("b", "s3")
        for (local in listOf(null, "h-s2", "mine")) {
            val d = decide(w, local, base("s1"))
            assertTrue(d is Decision.Conflict && d.kind == ConflictKind.DIVERGED_REMOTE, "local=$local -> $d")
        }
    }

    // ---- resolving a conflict collapses the frontier ----------------------------------------------------------

    private fun resolveAndCheckCollapse(
        world: World,
        diverged: List<String>,
        base: Base?,
    ) {
        val state = runBlocking { world.state() }
        assertEquals(diverged, state.frontier.map { it.snapshotId })
        val parents = runBlocking { SyncDecider.mergeParents(state.frontier, base, state.graph) }
        assertEquals(diverged.sorted(), parents.filter { it in diverged }) // every frontier head is a parent

        // The resolving device publishes the merge as its head.
        world.snap("merge", *parents.toTypedArray())
        world.heads.removeAll { it.device == "resolver" }
        val merge = world.head("resolver", "merge")

        val after = runBlocking { world.state() }
        assertEquals(listOf("merge"), after.frontier.map { it.snapshotId }, "the frontier is one head")
        // Every device that took part in the divergence now just pulls the merge: nobody is asked again.
        for (id in diverged) {
            assertEquals(Decision.Pull(merge), decide(world, "h-$id", base(id)), "device that was on $id")
        }
        assertEquals(Decision.InSync(merge), decide(world, "h-merge", base("merge")))
    }

    @Test
    fun resolvingTwoDivergedDevicesCollapsesTheFrontierToOneHead() {
        val w = World()
        w.snap("s1")
        w.snap("s2", "s1")
        w.snap("s3", "s1")
        w.head("a", "s2")
        w.head("b", "s3")
        resolveAndCheckCollapse(w, listOf("s2", "s3"), base("s1"))
    }

    @Test
    fun resolvingThreeDivergedDevicesCollapsesTheFrontierToOneHead() {
        val w = World()
        w.snap("s1")
        w.snap("s2", "s1")
        w.snap("s3", "s1")
        w.snap("s4", "s1")
        w.head("a", "s2")
        w.head("b", "s3")
        w.head("c", "s4")
        resolveAndCheckCollapse(w, listOf("s2", "s3", "s4"), base("s1"))
    }

    @Test
    fun theMergeAlsoCoversTheBaseWhenNoFrontierHeadDescendsFromIt() {
        val w = World()
        w.snap("mine-base") // our base is on a branch the frontier does not contain
        w.snap("s2")
        w.snap("s3")
        w.head("a", "s2")
        w.head("b", "s3")
        val state = runBlocking { w.state() }
        val parents = runBlocking { SyncDecider.mergeParents(state.frontier, base("mine-base"), state.graph) }
        assertEquals(listOf("mine-base", "s2", "s3"), parents)
    }

    @Test
    fun theMergeDoesNotRepeatABaseThatIsAlreadyAnAncestor() {
        val w = World()
        w.snap("s1")
        w.snap("s2", "s1")
        w.snap("s3", "s1")
        w.head("a", "s2")
        w.head("b", "s3")
        val state = runBlocking { w.state() }
        assertEquals(
            listOf("s2", "s3"),
            runBlocking { SyncDecider.mergeParents(state.frontier, base("s1"), state.graph) },
        )
    }
}
