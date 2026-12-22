// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.storage

import io.github.devziyad.tether.core.model.PendingFile
import io.github.devziyad.tether.core.model.PendingRestore
import io.github.devziyad.tether.core.model.SavePlace
import io.github.devziyad.tether.core.model.SnapshotManifest
import io.github.devziyad.tether.core.model.SnapshotReason
import java.io.IOException

/** Outcome of a successful [RestoreEngine.restore]. */
public data class RestoreResult(
    /** Snapshot of the state that was overwritten; keep it so the restore itself can be undone. */
    val preRestore: SnapshotManifest,
    /** Canonical hash of the tree after restoring; equal to the restored snapshot's `setHash`. */
    val restoredSetHash: String,
)

/** Why a restore did not complete. The tree is left as it was unless [Failed.rolledBack] is false. */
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

    /** The save files changed while the restore was being prepared (a game wrote them). Nothing was touched. */
    public class SaveChanged : RestoreException("The save changed while it was about to be replaced; nothing was done")

    /**
     * Writing or verifying failed.
     *
     * @property rolledBack true if the save is what it was before (nothing was touched, or it was put back and
     * verified). If false, the restore counts as interrupted ([SnapshotStore.pendingRestores]): the save must not be
     * uploaded until [RestoreEngine.recover] repaired it, and the previous state is safe in [preRestoreSnapshotId].
     */
    public class Failed(
        public val preRestoreSnapshotId: String,
        public val rolledBack: Boolean,
        message: String,
        cause: Throwable? = null,
    ) : RestoreException(message, cause)
}

/** What [RestoreEngine.recover] did with an interrupted restore. */
public enum class Recovery {
    /** The save had not been touched yet; only temporary files were removed. */
    UNTOUCHED,

    /** Every file was already replaced: the restore is complete. */
    FINISHED,

    /** The save is again what it was before the restore. */
    UNDONE,

    /** Something wrote to the save after the interruption. Nothing was changed; the user has to ask for the repair. */
    NEEDS_USER,
}

/**
 * Restores a snapshot into a [SaveTree] without ever losing the current state (SPEC principle 2) and without ever
 * leaving a save that is half old and half new, or cut short (ADR 0008):
 *
 * 1. verify all blobs of the snapshot (nothing is touched if any is bad),
 * 2. snapshot the current state as [SnapshotReason.PRE_RESTORE],
 * 3. write every file that differs **next to** the save under a temporary name, flush it and read it back. A full disk
 *    shows up here, where the save is still untouched,
 * 4. ask the caller one last time and check that the save is still the one of step 2,
 * 5. swap the files by renaming, which needs no space, compare the result with the snapshot's set hash and flush it,
 * 6. on any failure, rename the previous files back (and verify that too).
 *
 * From step 3 on a [PendingRestore] note is on disk. If the app dies in between, the note is still there at the next
 * start: [recover] then finishes or undoes the restore. Until that happened the save must not be uploaded.
 *
 * The [SaveTree] should already be limited to the location's file patterns (see [FilteredSaveTree]), so unrelated
 * files in the same folder are never deleted. Modification times are not restored (SAF cannot set them).
 */
@Suppress("TooManyFunctions") // the steps of one operation and of its repair
public class RestoreEngine(
    private val store: SnapshotStore,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** Restores [snapshotId] without asking anyone in between: only where no game can have the save open. */
    @Throws(RestoreException::class)
    public fun restore(
        snapshotId: String,
        tree: SaveTree,
        runner: String? = null,
    ): RestoreResult = prepare(snapshotId, tree, runner).commit()

    /**
     * Restores [snapshotId], or returns null (with the save untouched) if [mayWrite] says no. [mayWrite] gets the
     * snapshot of the current state and is called right before the first file of the save is replaced. It is inlined,
     * so it may suspend where the caller may.
     */
    @Throws(RestoreException::class)
    public inline fun restoreIf(
        snapshotId: String,
        tree: SaveTree,
        runner: String? = null,
        place: SavePlace? = null,
        mayWrite: (SnapshotManifest) -> Boolean,
    ): RestoreResult? {
        val prepared = prepare(snapshotId, tree, runner, place)
        var go = false
        try {
            go = mayWrite(prepared.previous)
        } finally {
            if (!go) prepared.discard()
        }
        return if (go) prepared.commit() else null
    }

    /** Steps 1 to 3. The caller must end with [Prepared.commit] or [Prepared.discard]. */
    @Suppress("TooGenericExceptionCaught") // providers fail in many ways; each means "could not prepare"
    public fun prepare(
        snapshotId: String,
        tree: SaveTree,
        runner: String? = null,
        place: SavePlace? = null,
    ): Prepared {
        val target = loadVerified(snapshotId)
        val previous = store.create(tree, target.gameId, target.format, SnapshotReason.PRE_RESTORE, runner)
        val note =
            PendingRestore(
                previousId = previous.snapshotId,
                targetId = target.snapshotId,
                gameId = target.gameId,
                format = target.format,
                place = place,
                files = changes(previous, target),
                since = clock(),
                swapping = false,
            )
        val prepared = Prepared(tree, previous, target, note)
        try {
            store.putPending(note)
            sweep(tree, previous)
            note.files.forEach { file -> file.after?.let { stage(tree, file.path, it) } }
        } catch (e: Exception) {
            prepared.discard()
            throw failure(previous, rolledBack = true, e)
        }
        return prepared
    }

    /** A restore whose new files are ready next to the save; the save itself is still untouched. */
    public inner class Prepared internal constructor(
        private val tree: SaveTree,
        /** The snapshot of the state that is about to be replaced. */
        public val previous: SnapshotManifest,
        private val target: SnapshotManifest,
        private val note: PendingRestore,
    ) {
        /** Gives up: removes the prepared files. If even that fails, the note stays and [recover] does it later. */
        public fun discard() {
            runCatching { clean(tree, note) }
        }

        /** Steps 4 to 6. */
        @Suppress("TooGenericExceptionCaught") // any failure at all must trigger the rollback
        public fun commit(): RestoreResult {
            val unchanged = runCatching { SaveSetHasher.hash(tree).setHash == previous.setHash }.getOrDefault(false)
            if (!unchanged) {
                discard()
                throw RestoreException.SaveChanged()
            }
            val running = note.copy(swapping = true)
            try {
                store.putPending(running)
                note.files.forEach { swap(tree, it) }
                check(SaveSetHasher.hash(tree).setHash == target.setHash) { "The save does not match the snapshot" }
                flushSwapped(tree, note)
            } catch (e: Exception) {
                val rolledBack = runCatching { undo(running, tree, previous) }.isSuccess
                throw failure(previous, rolledBack, e)
            }
            runCatching { clean(tree, running) } // the save is complete; recover() removes any leftovers
            return RestoreResult(previous, target.setHash)
        }
    }

    /**
     * Repairs the save after an interrupted restore, using the note [pending] ([SnapshotStore.pendingRestores]). Call
     * it only while no restore is running. If something wrote to the save since, nothing is done unless [force]: then
     * the current files are kept as a snapshot first. Throws if the repair itself fails; the note then stays.
     */
    public fun recover(
        pending: PendingRestore,
        tree: SaveTree,
        force: Boolean = false,
    ): Recovery {
        if (!pending.swapping) {
            clean(tree, pending)
            return Recovery.UNTOUCHED
        }
        val now = SaveSetHasher.hash(tree)
        val finished = store.get(pending.targetId)?.setHash == now.setHash
        val foreign = !finished && writtenSince(pending, now.files.associate { it.path to it.sha256 })
        return when {
            finished -> {
                // An earlier repair by hand may have died while it prepared a file that the note does not name.
                store.get(pending.previousId)?.let { sweep(tree, it, except = pending) }
                flushSwapped(tree, pending)
                clean(tree, pending)
                Recovery.FINISHED
            }
            foreign && !force -> Recovery.NEEDS_USER
            else -> {
                val previous =
                    store.get(pending.previousId) ?: throw RestoreException.SnapshotNotFound(pending.previousId)
                sweep(tree, previous, except = pending)
                if (foreign) {
                    val reason = SnapshotReason.CONFLICT_COPY
                    store.create(tree, pending.gameId, pending.format, reason, pending.place?.runner)
                    val wanted = previous.files.map { it.path }.toSet()
                    now.files.filter { it.path !in wanted }.forEach { tree.delete(it.path) }
                    val changed = pending.files.map { it.path }.toSet()
                    previous.files.filter { it.path !in changed }.forEach { putBack(tree, it.path, it.sha256) }
                }
                undo(pending, tree, previous)
                Recovery.UNDONE
            }
        }
    }

    /** True if the save holds anything that neither the previous state nor the restored one explains. */
    private fun writtenSince(
        pending: PendingRestore,
        now: Map<String, String>,
    ): Boolean {
        val changed = pending.files.associateBy { it.path }
        val same =
            store
                .get(pending.previousId)
                ?.files
                .orEmpty()
                .filter { it.path !in changed }
                .associate { it.path to it.sha256 }
        val unexpected =
            now.any { (path, sha) ->
                changed[path]?.let { sha != it.before && sha != it.after } ?: (same[path] != sha)
            }
        return unexpected || same.keys.any { it !in now }
    }

    private fun loadVerified(snapshotId: String): SnapshotManifest {
        val manifest = store.get(snapshotId) ?: throw RestoreException.SnapshotNotFound(snapshotId)
        val bad = store.verify(manifest)
        if (bad.isNotEmpty()) throw RestoreException.CorruptSnapshot(bad)
        return manifest
    }

    private fun changes(
        previous: SnapshotManifest,
        target: SnapshotManifest,
    ): List<PendingFile> {
        val before = previous.files.associate { it.path to it.sha256 }
        val after = target.files.associate { it.path to it.sha256 }
        return (before.keys + after.keys)
            .sorted()
            .filter { before[it] != after[it] }
            .map { PendingFile(it, before[it], after[it]) }
    }

    /** Writes the whole new content next to [path] and reads it back. */
    private fun stage(
        tree: SaveTree,
        path: String,
        sha256: String,
    ) {
        val staged = StagedNames.new(path)
        store.openBlob(sha256).use { input -> tree.openWrite(staged).use { out -> input.copyTo(out) } }
        tree.flush(staged) // before it can get the name of the save: a power cut must not leave that empty
        if (shaOf(tree, staged) != sha256) throw IOException("The new file for $path was not written correctly")
    }

    private fun shaOf(
        tree: SaveTree,
        path: String,
    ): String? = if (tree.exists(path)) tree.openRead(path).use(CanonicalHash::sha256) else null

    private fun swap(
        tree: SaveTree,
        file: PendingFile,
    ) {
        if (file.before != null) tree.rename(file.path, StagedNames.old(file.path))
        if (file.after != null) tree.rename(StagedNames.new(file.path), file.path)
    }

    /** Makes the new names of a finished swap last. Until then the note must stay: a power cut can take them back. */
    private fun flushSwapped(
        tree: SaveTree,
        note: PendingRestore,
    ) {
        for (file in note.files) {
            val now = if (file.after != null) file.path else StagedNames.old(file.path)
            if (tree.exists(now)) tree.flush(now)
        }
    }

    /**
     * Removes temporary files of the save [of] that no note explains any more: a power cut can bring back files whose
     * deletion was not written yet. Those of [except] are still needed.
     */
    private fun sweep(
        tree: SaveTree,
        of: SnapshotManifest,
        except: PendingRestore? = null,
    ) {
        val needed =
            except
                ?.files
                .orEmpty()
                .map { it.path }
                .toSet()
        for (path in of.files.map { it.path }.filter { it !in needed }) {
            tree.delete(StagedNames.new(path))
            tree.delete(StagedNames.old(path))
        }
    }

    /** Puts [previous] back, whatever part of the swap had happened, verifies it and removes the note. */
    private fun undo(
        note: PendingRestore,
        tree: SaveTree,
        previous: SnapshotManifest,
    ) {
        for (file in note.files) {
            val old = StagedNames.old(file.path)
            if (file.before == null) {
                // Renamed instead of deleted, because only that can be flushed.
                if (tree.exists(file.path)) {
                    tree.delete(StagedNames.new(file.path))
                    tree.rename(file.path, StagedNames.new(file.path))
                    tree.flush(StagedNames.new(file.path))
                }
            } else if (tree.exists(old)) {
                tree.delete(file.path)
                tree.rename(old, file.path)
            } else {
                putBack(tree, file.path, file.before!!)
            }
        }
        check(SaveSetHasher.hash(tree).setHash == previous.setHash) { "The previous save could not be put back" }
        note.files.filter { it.before != null }.forEach { tree.flush(it.path) }
        clean(tree, note)
    }

    /** Makes [path] hold the stored content [sha256] again, if it does not. */
    private fun putBack(
        tree: SaveTree,
        path: String,
        sha256: String,
    ) {
        if (shaOf(tree, path) == sha256) return
        stage(tree, path, sha256)
        tree.delete(path)
        tree.rename(StagedNames.new(path), path)
    }

    /**
     * Removes the temporary files and then the note. The save is settled when this runs, so the note says so first:
     * if the app dies in here, only the temporary files are left to remove and the save is not touched again.
     */
    private fun clean(
        tree: SaveTree,
        note: PendingRestore,
    ) {
        if (note.swapping) store.putPending(note.copy(swapping = false))
        for (file in note.files) {
            tree.delete(StagedNames.new(file.path))
            tree.delete(StagedNames.old(file.path))
        }
        store.removePending(note)
    }

    private fun failure(
        previous: SnapshotManifest,
        rolledBack: Boolean,
        cause: Throwable,
    ) = RestoreException.Failed(
        preRestoreSnapshotId = previous.snapshotId,
        rolledBack = rolledBack,
        message =
            if (rolledBack) {
                "The save could not be replaced (${cause.message ?: "storage error"}); it is unchanged."
            } else {
                "The save could not be replaced or put back; Tether will repair it from a snapshot."
            },
        cause = cause,
    )
}
