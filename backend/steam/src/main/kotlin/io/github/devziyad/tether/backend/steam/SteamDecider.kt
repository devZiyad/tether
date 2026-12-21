// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.steam

import io.github.devziyad.tether.core.sync.ConflictKind
import io.github.devziyad.tether.core.sync.Decision
import io.github.devziyad.tether.core.sync.Head
import io.github.devziyad.tether.core.sync.LocalState

/**
 * What Steam Cloud holds for one game, reduced to what the decision needs.
 *
 * @property changeNumber Steam's change number when it was read; names the state in a [Head].
 * @property files the game's files by local path (see [CloudMapping]); empty if the cloud holds none of them.
 * @property updatedAt newest file time in epoch milliseconds, for display only: no decision reads it (ADR 0005).
 */
internal class RemoteSet(
    val changeNumber: Long,
    val files: Map<String, CloudFile>,
    val updatedAt: Long,
    /** How many cloud files of the app are outside the game's mapping, and their bytes (for the app's limits). */
    val otherFiles: Int = 0,
    val otherBytes: Long = 0,
) {
    val sha1ByPath: Map<String, String> = files.mapValues { it.value.sha1 }
    val isEmpty: Boolean get() = files.isEmpty()
    val setHash: String by lazy { SteamHashes.setHash(sha1ByPath) }

    fun head(): Head = Head(changeNumber.toString(), setHash, DEVICE, updatedAt)

    companion object {
        const val DEVICE = "steam"
    }
}

/**
 * The decision table for a single-state remote (SPEC section 2, ADR 0007). Pure: it reads nothing and writes nothing.
 *
 * `local.setHash` and `local.base.setHash` are [SteamHashes.setHash] values over SHA-1, the same domain as
 * [RemoteSet.setHash]; the base is the Steam state this device last agreed on.
 */
internal object SteamDecider {
    /**
     * Deleting locally never deletes in the cloud (maintainer rule, ADR 0007): a file missing locally means "no
     * local copy", so when every local file equals its cloud file the cloud wins and the missing ones are pulled.
     *
     * @param localSha1 the local files of the game by path, to tell "some files are missing" from "changed".
     */
    fun decide(
        local: LocalState,
        localSha1: Map<String, String>,
        remote: RemoteSet,
    ): Decision {
        val localHash = local.setHash
        val base = local.base
        return when {
            // Never delete or overwrite with nothing: an empty side never wins (same rule as the heads protocol).
            remote.isEmpty -> if (localHash == null) Decision.Nothing else Decision.Push(emptyList())
            localHash == null -> Decision.Pull(remote.head())
            localHash == remote.setHash -> Decision.InSync(remote.head())
            localSha1.all { (path, sha1) -> remote.sha1ByPath[path] == sha1 } -> Decision.Pull(remote.head())
            base == null -> Decision.Conflict(listOf(remote.head()), ConflictKind.NO_COMMON_ANCESTOR)
            remote.setHash == base.setHash -> Decision.Push(listOf(base.snapshotId)) // only local changed
            localHash == base.setHash -> Decision.Pull(remote.head()) // only Steam changed
            else -> Decision.Conflict(listOf(remote.head()), ConflictKind.BOTH_CHANGED)
        }
    }
}
