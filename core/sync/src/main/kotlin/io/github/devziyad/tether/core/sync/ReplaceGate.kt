// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.sync

import io.github.devziyad.tether.core.model.SnapshotManifest
import io.github.devziyad.tether.core.storage.RestoreEngine
import io.github.devziyad.tether.core.storage.RestoreException
import io.github.devziyad.tether.core.storage.SaveTree

/** Why a save on this device may not be replaced now (ADR 0008). */
public enum class ReplaceBlock {
    /** Nobody asked for this sync: background sync uploads, but never replaces a save on the device. */
    BACKGROUND,

    /** The game is open or paused, or Tether cannot tell. The user has to close it and say so. */
    GAME_MAY_BE_OPEN,
}

/**
 * Asked by an engine before it downloads anything that would replace the save on this device, and **again** right
 * before it writes: a download can take long enough for the game to be opened. Never asked when nothing would be
 * replaced, so the user is only ever stopped for a reason.
 */
public fun interface ReplaceGate {
    /** Null if the save may be replaced now. */
    public suspend fun block(): ReplaceBlock?
}

/** How an attempt to replace the save on this device ended. For engines; the outcome is what callers see. */
public sealed interface Replacement<out T> {
    public data class Done<T>(
        val value: T,
    ) : Replacement<T>

    /** Nothing was changed. */
    public data class No(
        val outcome: SyncOutcome,
    ) : Replacement<Nothing>
}

/**
 * Restores [snapshotId] (the content of [head]) into [tree], after asking everything once more right before the first
 * file is replaced: the save must still be the one the decision was made about ([isStill]), and [SyncTarget.gate]
 * must allow it. Returns the snapshot of the replaced state.
 */
public suspend fun RestoreEngine.replaceSave(
    target: SyncTarget,
    snapshotId: String,
    tree: SaveTree,
    head: Head,
    isStill: (SnapshotManifest) -> Boolean,
): Replacement<SnapshotManifest> {
    var refusal: SyncOutcome = SyncOutcome.Waiting(WaitReason.LOCAL_CHANGED)
    val restored =
        try {
            restoreIf(snapshotId, tree, target.runner, target.place) { now ->
                val blocked = if (isStill(now)) target.gate.block() else null
                if (blocked != null) refusal = SyncOutcome.ReplaceBlocked(head, blocked)
                isStill(now) && blocked == null
            }
        } catch (
            @Suppress("SwallowedException") e: RestoreException.SaveChanged, // the same as "no longer the save"
        ) {
            null
        }
    return if (restored == null) Replacement.No(refusal) else Replacement.Done(restored.preRestore)
}
