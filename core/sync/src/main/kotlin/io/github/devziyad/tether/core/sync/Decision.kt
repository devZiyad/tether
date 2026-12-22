// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.sync

/** The snapshot this device last synced: its id in the sync graph and the hash of its save set. */
public data class Base(
    val snapshotId: String,
    val setHash: String,
)

/**
 * What this device has locally for one game.
 *
 * @property setHash canonical hash of the local save set, or null if there are no local save files.
 * @property base the last synced snapshot, or null if this game was never synced here.
 * @property files the local files by path with their SHA-256. Used for the rule that deleting locally never deletes
 * remotely: a local set whose files are all unchanged copies of known files has no edits, only missing files, and
 * those are pulled back. Empty means unknown, and then the rule is not applied.
 */
public data class LocalState(
    val setHash: String?,
    val base: Base?,
    val files: Map<String, String> = emptyMap(),
)

public enum class ConflictKind {
    /** Two or more devices published heads that do not descend from each other. */
    DIVERGED_REMOTE,

    /** Local changed since the base and the remote head moved on from the base too. */
    BOTH_CHANGED,

    /** Never synced here, local has saves, and the remote has a different head. */
    NO_COMMON_ANCESTOR,

    /** Local changed and the remote head is unrelated to the base. */
    UNRELATED_HISTORY,
}

public enum class WaitReason {
    /** Some device's head is published but its data is not readable yet. */
    PENDING_HEADS,

    /** The parent graph could not be read far enough to decide. */
    INCOMPLETE_GRAPH,

    /** A head's objects are missing or corrupt on the remote (partly uploaded or synced). */
    OBJECTS_NOT_READY,

    /** A single-state remote (Steam Cloud) changed while this sync was running, so nothing was written. */
    REMOTE_CHANGED,

    /** The save on this device changed while this sync was running, so it was not replaced. */
    LOCAL_CHANGED,

    /** The push would exceed the remote's quota or file limit (Steam Cloud), so nothing was uploaded. */
    CLOUD_FULL,
}

/** What the sync engine should do for one game (SPEC section 2). A decision never writes anything itself. */
public sealed interface Decision {
    /** Nothing to do. */
    public data object Nothing : Decision

    /** Local equals [head]: record it as the base. */
    public data class InSync(
        val head: Head,
    ) : Decision

    /** Publish a new snapshot with these [parents]. */
    public data class Push(
        val parents: List<String>,
    ) : Decision

    /** Apply [head] locally (after snapshotting the current state). */
    public data class Pull(
        val head: Head,
    ) : Decision

    /** Ask the user. [heads] are the frontier heads involved. */
    public data class Conflict(
        val heads: List<Head>,
        val kind: ConflictKind,
    ) : Decision

    /** Do nothing now and try again later; never an error and never data loss. */
    public data class Waiting(
        val reason: WaitReason,
    ) : Decision
}

/** The pure decision function of the sync state machine. Reads the parent graph, writes nothing. */
public object SyncDecider {
    public suspend fun decide(
        local: LocalState,
        remote: FrontierState,
    ): Decision =
        when {
            remote.pending.isNotEmpty() -> Decision.Waiting(WaitReason.PENDING_HEADS)
            remote.incomplete -> Decision.Waiting(WaitReason.INCOMPLETE_GRAPH)
            remote.frontier.isEmpty() -> firstPush(local)
            remote.frontier.size > 1 -> Decision.Conflict(remote.frontier, ConflictKind.DIVERGED_REMOTE)
            else -> againstOneHead(local, remote.frontier.single(), remote.graph)
        }

    /** Nothing is published yet. An empty local save set is never pushed. */
    private fun firstPush(local: LocalState): Decision =
        // Parents stay empty: a reference to a base the remote does not have would make readers wait forever.
        if (local.setHash == null) Decision.Nothing else Decision.Push(emptyList())

    private suspend fun againstOneHead(
        local: LocalState,
        head: Head,
        graph: SnapshotGraph,
    ): Decision {
        val base = local.base
        return when {
            local.setHash == null -> Decision.Pull(head) // never push an empty save set
            local.setHash == head.setHash -> Decision.InSync(head)
            // Deleting locally never deletes remotely: only unchanged files left means "no local copy" of the rest.
            hasOnlyUnchangedFilesOf(local, head.snapshotId, graph) -> Decision.Pull(head)
            base == null -> Decision.Conflict(listOf(head), ConflictKind.NO_COMMON_ANCESTOR)
            else -> againstBase(editedSince(local, base, graph), base, head, graph)
        }
    }

    /** True if every local file is byte-identical to the same path in snapshot [snapshotId] (and it is readable). */
    private suspend fun hasOnlyUnchangedFilesOf(
        local: LocalState,
        snapshotId: String,
        graph: SnapshotGraph,
    ): Boolean {
        val known = graph.manifest(snapshotId)?.files?.associate { it.path to it.sha256 }
        return known != null && local.files.isNotEmpty() && local.files.all { (path, sha) -> known[path] == sha }
    }

    /** Did the user change or add a file since [base]? Missing files are not a change (see [LocalState.files]). */
    private suspend fun editedSince(
        local: LocalState,
        base: Base,
        graph: SnapshotGraph,
    ): Boolean = local.setHash != base.setHash && !hasOnlyUnchangedFilesOf(local, base.snapshotId, graph)

    private suspend fun againstBase(
        dirty: Boolean,
        base: Base,
        head: Head,
        graph: SnapshotGraph,
    ): Decision {
        if (head.snapshotId == base.snapshotId) return Decision.Push(listOf(head.snapshotId)) // dirty by elimination
        val baseBehindHead = graph.isAncestor(base.snapshotId, head.snapshotId)
        val headBehindBase = graph.isAncestor(head.snapshotId, base.snapshotId)
        return when {
            baseBehindHead == Ancestor.UNKNOWN || headBehindBase == Ancestor.UNKNOWN ->
                Decision.Waiting(WaitReason.INCOMPLETE_GRAPH)
            baseBehindHead == Ancestor.YES ->
                if (dirty) Decision.Conflict(listOf(head), ConflictKind.BOTH_CHANGED) else Decision.Pull(head)
            headBehindBase == Ancestor.YES ->
                if (dirty) Decision.Push(listOf(base.snapshotId)) else Decision.Nothing
            else ->
                if (dirty) Decision.Conflict(listOf(head), ConflictKind.UNRELATED_HISTORY) else Decision.Pull(head)
        }
    }

    /**
     * The parents of the merge snapshot that resolves a conflict: **every** frontier head, plus the base if it is
     * not already an ancestor of one of them. Once the merge is published it descends from all of them, so the
     * frontier is one head and the conflict does not come back (ADR 0005).
     */
    public suspend fun mergeParents(
        frontier: List<Head>,
        base: Base?,
        graph: SnapshotGraph,
    ): List<String> {
        val parents = frontier.map { it.snapshotId }.toMutableList()
        if (base != null && base.snapshotId !in parents) {
            val covered = frontier.any { graph.isAncestor(base.snapshotId, it.snapshotId) != Ancestor.NO }
            if (!covered) parents += base.snapshotId
        }
        return parents.distinct().sorted()
    }
}
