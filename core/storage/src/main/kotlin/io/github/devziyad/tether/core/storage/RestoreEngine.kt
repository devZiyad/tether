// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.storage

import io.github.devziyad.tether.core.model.SnapshotManifest
import io.github.devziyad.tether.core.model.SnapshotReason

/** Outcome of a successful [RestoreEngine.restore]. */
public data class RestoreResult(
    /** Snapshot of the state that was overwritten; keep it so the restore itself can be undone. */
    val preRestore: SnapshotManifest,
    /** Canonical hash of the tree after restoring; equal to the restored snapshot's `setHash`. */
    val restoredSetHash: String,
)

/** Why a restore did not complete. The tree is left as it was unless [rolledBack] is false. */
public sealed class RestoreException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause) {
    /** The snapshot does not exist. Nothing was touched. */
    public class SnapshotNotFound(
        public val snapshotId: String,
    ) : RestoreException("Snapshot not found: $snapshotId")

    /** Some blobs of the snapshot are missing or corrupt. Nothing was touched. */
    public class CorruptSnapshot(
        public val badPaths: List<String>,
    ) : RestoreException("Snapshot data is missing or corrupt for: ${badPaths.joinToString()}")

    /**
     * Writing or verifying failed after the tree may have been modified.
     *
     * @property rolledBack true if the pre-restore state was put back and verified. If false, the previous state
     * is still safe in snapshot [preRestoreSnapshotId] and can be restored manually.
     */
    public class Failed(
        public val preRestoreSnapshotId: String,
        public val rolledBack: Boolean,
        message: String,
        cause: Throwable? = null,
    ) : RestoreException(message, cause)
}

/**
 * Restores a snapshot into a [SaveTree] without ever losing the current state (SPEC principle 2):
 *
 * 1. verify all blobs of the snapshot (nothing is touched if any is bad),
 * 2. snapshot the current state as [SnapshotReason.PRE_RESTORE],
 * 3. write the snapshot's files and delete files that are not part of it,
 * 4. re-hash the tree and compare with the snapshot's set hash,
 * 5. on any failure, put the pre-restore state back (and verify that too).
 *
 * The [tree] should already be limited to the location's file patterns (see [FilteredSaveTree]), so unrelated
 * files in the same folder are never deleted. Modification times are not restored (SAF cannot set them).
 */
public class RestoreEngine(
    private val store: SnapshotStore,
) {
    @Throws(RestoreException::class)
    // Any failure at all (I/O, verification, unexpected provider errors) must trigger the rollback.
    @Suppress("TooGenericExceptionCaught")
    public fun restore(
        snapshotId: String,
        tree: SaveTree,
        runner: String? = null,
    ): RestoreResult {
        val target = loadVerified(snapshotId)
        val pre = store.create(tree, target.gameId, target.format, SnapshotReason.PRE_RESTORE, runner)
        try {
            applyAndVerify(target, tree)
        } catch (e: Exception) {
            val rolledBack = runCatching { applyAndVerify(pre, tree) }.isSuccess
            throw failure(pre, rolledBack, e)
        }
        return RestoreResult(pre, target.setHash)
    }

    private fun loadVerified(snapshotId: String): SnapshotManifest {
        val manifest = store.get(snapshotId) ?: throw RestoreException.SnapshotNotFound(snapshotId)
        val bad = store.verify(manifest)
        if (bad.isNotEmpty()) throw RestoreException.CorruptSnapshot(bad)
        return manifest
    }

    private fun failure(
        pre: SnapshotManifest,
        rolledBack: Boolean,
        cause: Throwable,
    ) = RestoreException.Failed(
        preRestoreSnapshotId = pre.snapshotId,
        rolledBack = rolledBack,
        message =
            if (rolledBack) {
                "Restore failed; the previous state was put back."
            } else {
                "Restore failed and could not be rolled back; recover from snapshot ${pre.snapshotId}."
            },
        cause = cause,
    )

    /** Makes [tree] contain exactly the files of [manifest] and checks the result byte for byte via the hash. */
    private fun applyAndVerify(
        manifest: SnapshotManifest,
        tree: SaveTree,
    ) {
        for (f in manifest.files) {
            store.openBlob(f.sha256).use { input -> tree.openWrite(f.path).use { out -> input.copyTo(out) } }
        }
        val wanted = manifest.files.map { it.path }.toSet()
        tree.list().filter { it.path !in wanted }.forEach { tree.delete(it.path) }

        val actual = SaveSetHasher.hash(tree)
        check(actual.setHash == manifest.setHash) { "Verification failed: tree does not match the snapshot" }
    }
}
