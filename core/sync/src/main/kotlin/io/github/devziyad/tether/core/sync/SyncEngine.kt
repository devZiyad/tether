// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.sync

import io.github.devziyad.tether.core.model.ManifestFile
import io.github.devziyad.tether.core.model.SaveFile
import io.github.devziyad.tether.core.model.SavePlace
import io.github.devziyad.tether.core.model.SnapshotManifest
import io.github.devziyad.tether.core.model.SnapshotReason
import io.github.devziyad.tether.core.storage.CorruptObjectException
import io.github.devziyad.tether.core.storage.RestoreEngine
import io.github.devziyad.tether.core.storage.SaveSetHasher
import io.github.devziyad.tether.core.storage.SaveTree
import io.github.devziyad.tether.core.storage.SnapshotStore
import java.io.FileNotFoundException
import java.io.InputStream
import java.io.OutputStream

/**
 * One game to sync on this device.
 *
 * @property tree the game's save files, already limited to the location's patterns (the engine deletes files of the
 * tree that are not in a pulled snapshot).
 * @property base the last synced snapshot, kept by the caller; null if never synced.
 * @property pushReason the reason recorded on the snapshot if this sync turns out to be a push (why the sync ran).
 * @property place where the save is, noted while it is being replaced so an interrupted restore can be repaired.
 * @property gate whether the save on this device may be replaced. The coordinator always sets it.
 */
public class SyncTarget(
    public val game: GameKey,
    public val tree: SaveTree,
    public val base: Base?,
    public val runner: String? = null,
    public val pushReason: SnapshotReason = SnapshotReason.SESSION_END,
    public val place: SavePlace? = null,
    public val gate: ReplaceGate = ReplaceGate { null },
)

public sealed interface SyncOutcome {
    public data object UpToDate : SyncOutcome

    public data class Pushed(
        val snapshot: SnapshotManifest,
        val objectsUploaded: Int,
        val bytesUploaded: Long,
    ) : SyncOutcome

    /** [preRestore] is the snapshot of the local state that the pull replaced. */
    public data class Pulled(
        val head: Head,
        val preRestore: SnapshotManifest,
    ) : SyncOutcome

    /** Nothing was changed. The caller shows the conflict and later calls [SyncEngine.resolve]. */
    public data class NeedsResolution(
        val conflict: Decision.Conflict,
    ) : SyncOutcome

    /** [head] is newer than the save on this device, which was not replaced because of [reason]. */
    public data class ReplaceBlocked(
        val head: Head,
        val reason: ReplaceBlock,
    ) : SyncOutcome

    /** Nothing was changed; try again later. */
    public data class Waiting(
        val reason: WaitReason,
    ) : SyncOutcome

    /**
     * A conflict was resolved. [merge] is now this device's head. [pinned] are snapshots the caller should pin so the
     * retention policy never removes them (the preserved local copy of "keep both"). [preservedLocal] is the snapshot
     * that holds the local state that was replaced, if any.
     */
    public data class Merged(
        val merge: SnapshotManifest,
        val pinned: List<String>,
        val preservedLocal: SnapshotManifest?,
    ) : SyncOutcome
}

/** The outcome plus the base the caller must store afterwards (unchanged if nothing was synced). */
public data class SyncResult(
    val outcome: SyncOutcome,
    val base: Base?,
)

public sealed interface Resolution {
    /** Keep this device's files; they become the merge. */
    public data object KeepLocal : Resolution

    /** Take the files of [head] (one of the conflicting heads); the local files are snapshotted first. */
    public data class KeepRemote(
        val head: Head,
    ) : Resolution

    /** Like [KeepRemote], and the local files are also published as a pinned snapshot that is a parent of the merge. */
    public data class KeepBoth(
        val head: Head,
    ) : Resolution
}

/**
 * Session-aware sync of one game against a [Backend] (SPEC section 2/3, ADR 0005).
 *
 * Guarantees, each covered by tests:
 * - A failure at any step of a push leaves every head unchanged (own head is written last).
 * - Nothing local is overwritten without a snapshot of it first (pulls and "keep remote" go through
 *   [RestoreEngine], which snapshots, verifies and rolls back).
 * - Nothing local is overwritten unless [SyncTarget.gate] allows it, before the download and again right before the
 *   write, and only if the save is still the one the decision was made about.
 * - Pending or incomplete remote data never causes a write.
 * - Resolving a conflict publishes a merge whose parents cover every diverging head.
 *
 * The engine does not decide *when* to sync (sessions do, ADR 0006) and does not persist the base: it returns it.
 * Network and I/O failures are thrown as [java.io.IOException].
 */
@Suppress("TooManyFunctions") // one cohesive protocol: sync, preview, resolve and their publish steps
public class SyncEngine(
    private val backend: Backend,
    private val store: SnapshotStore,
    private val clock: () -> Long = System::currentTimeMillis,
) : SyncRunner {
    private val restoreEngine = RestoreEngine(store)

    /** Looks at the remote and local state and does what SPEC section 2 says. */
    override suspend fun sync(target: SyncTarget): SyncResult {
        val remote = readRemote(target.game)
        val local = readLocal(target)
        val decision = SyncDecider.decide(local, remote)
        // Deleting locally never deletes remotely: a push keeps the files of the head that are missing here.
        val tree = if (decision is Decision.Push) withRemoteOnlyFiles(target, remote) else target.tree
        return if (tree == null) {
            act(target, local, Decision.Waiting(WaitReason.OBJECTS_NOT_READY))
        } else {
            act(retarget(target, tree), local, decision)
        }
    }

    /**
     * [target]'s tree plus the files of the remote frontier heads that are missing locally (for several heads, the
     * first head in device order wins a path); null if those files cannot be downloaded yet.
     */
    private suspend fun withRemoteOnlyFiles(
        target: SyncTarget,
        remote: FrontierState,
    ): SaveTree? {
        val local =
            target.tree
                .list()
                .map { it.path }
                .toSet()
        val missing = LinkedHashMap<String, ManifestFile>()
        val sources = ArrayList<SnapshotManifest>()
        for (head in remote.frontier) {
            val manifest = remote.graph.manifest(head.snapshotId) ?: continue
            val wanted = manifest.files.filter { it.path !in local && it.path !in missing }
            wanted.forEach { missing[it.path] = it }
            if (wanted.isNotEmpty()) sources += manifest
        }
        return when {
            missing.isEmpty() -> target.tree
            sources.all { importRemote(it) } -> RemoteOnlyOverlay(target.tree, missing, store)
            else -> null
        }
    }

    private fun retarget(
        target: SyncTarget,
        tree: SaveTree,
    ) = with(target) { SyncTarget(game, tree, base, runner, pushReason, place, gate) }

    /** "Keep this device's": publishes the local files, plus the remote's files that are missing here. */
    private suspend fun keepLocal(
        target: SyncTarget,
        remote: FrontierState,
        parents: List<String>,
    ): SyncResult {
        val tree = withRemoteOnlyFiles(target, remote)
        return if (tree == null) {
            SyncResult(SyncOutcome.Waiting(WaitReason.OBJECTS_NOT_READY), target.base)
        } else {
            publishMerge(retarget(target, tree), parents, null, emptyList())
        }
    }

    /** A read-only view of [local] plus [extra] files whose content is already in [store]. */
    private class RemoteOnlyOverlay(
        private val local: SaveTree,
        private val extra: Map<String, ManifestFile>,
        private val store: SnapshotStore,
    ) : SaveTree {
        override fun list(): List<SaveFile> = local.list() + extra.values.map { SaveFile(it.path, it.size, it.mtime) }

        override fun openRead(path: String): InputStream =
            extra[path]?.let { store.openBlob(it.sha256) } ?: local.openRead(path)

        override fun openWrite(path: String): OutputStream = throw UnsupportedOperationException("read-only view")

        override fun delete(path: String): Unit = throw UnsupportedOperationException("read-only view")

        override fun exists(path: String): Boolean = path in extra || local.exists(path)

        override fun rename(
            from: String,
            to: String,
        ): Unit = throw UnsupportedOperationException("read-only view")

        override fun flush(path: String): Unit = throw UnsupportedOperationException("read-only view")
    }

    /**
     * What [sync] would do, without doing it: reads the remote and decides, and writes nothing, locally or remotely.
     * Safe to call while a game is running.
     */
    override suspend fun preview(target: SyncTarget): Decision =
        SyncDecider.decide(readLocal(target), readRemote(target.game))

    /** Resolves the current conflict. If it is no longer a conflict (it changed meanwhile) the usual sync runs. */
    override suspend fun resolve(
        target: SyncTarget,
        resolution: Resolution,
    ): SyncResult {
        val remote = readRemote(target.game)
        val local = readLocal(target)
        val decision = SyncDecider.decide(local, remote)
        return when {
            decision !is Decision.Conflict -> act(target, local, decision)
            // Either side moved on since the user chose: ask again with what is there now.
            !resolution.isOffered(decision, local) -> SyncResult(SyncOutcome.NeedsResolution(decision), target.base)
            else -> {
                val parents = SyncDecider.mergeParents(decision.heads, target.base, remote.graph)
                when (resolution) {
                    is Resolution.KeepLocal -> keepLocal(target, remote, parents)
                    is Resolution.KeepRemote -> keepRemote(target, local, parents, resolution.head, preserve = false)
                    is Resolution.KeepBoth -> keepRemote(target, local, parents, resolution.head, preserve = true)
                }
            }
        }
    }

    private fun Resolution.isOffered(
        conflict: Decision.Conflict,
        local: LocalState,
    ): Boolean {
        val chosen = (this as? Resolution.KeepRemote)?.head ?: (this as? Resolution.KeepBoth)?.head
        return if (chosen == null) {
            local.setHash != null
        } else {
            conflict.heads.any { it.snapshotId == chosen.snapshotId }
        }
    }

    private suspend fun readRemote(game: GameKey): FrontierState =
        FrontierComputer.compute(backend.listHeads(game), backend.listRetired()) { backend.getSet(game, it) }

    private fun readLocal(target: SyncTarget): LocalState {
        val hashed = if (target.tree.list().isEmpty()) null else SaveSetHasher.hash(target.tree)
        return LocalState(hashed?.setHash, target.base, hashed?.files?.associate { it.path to it.sha256 }.orEmpty())
    }

    private suspend fun act(
        target: SyncTarget,
        local: LocalState,
        decision: Decision,
    ): SyncResult =
        when (decision) {
            Decision.Nothing -> SyncResult(SyncOutcome.UpToDate, target.base)
            is Decision.InSync ->
                SyncResult(
                    SyncOutcome.UpToDate,
                    Base(decision.head.snapshotId, decision.head.setHash),
                )
            is Decision.Push -> push(target, decision.parents)
            is Decision.Pull -> pull(target, local, decision.head)
            is Decision.Conflict -> SyncResult(SyncOutcome.NeedsResolution(decision), target.base)
            is Decision.Waiting -> SyncResult(SyncOutcome.Waiting(decision.reason), target.base)
        }

    private suspend fun push(
        target: SyncTarget,
        parents: List<String>,
    ): SyncResult {
        val snapshot = snapshotAndPublish(target, target.pushReason, parents)
        return SyncResult(
            SyncOutcome.Pushed(snapshot.manifest, snapshot.objects, snapshot.bytes),
            Base(snapshot.manifest.snapshotId, snapshot.manifest.setHash),
        )
    }

    private class Published(
        val manifest: SnapshotManifest,
        val objects: Int,
        val bytes: Long,
    )

    /** Snapshots the tree, uploads objects then the set, and only then publishes this device's head. */
    private suspend fun snapshotAndPublish(
        target: SyncTarget,
        reason: SnapshotReason,
        parents: List<String>,
    ): Published {
        val manifest = store.create(target.tree, target.game.gameId, target.game.format, reason, target.runner, parents)
        val upload = upload(target.game, manifest)
        backend.putOwnHead(target.game, Head(manifest.snapshotId, manifest.setHash, backend.deviceId, clock()))
        return Published(manifest, upload.first, upload.second)
    }

    /** Uploads the blobs the remote lacks, then the manifest. Returns (objects uploaded, bytes uploaded). */
    private suspend fun upload(
        game: GameKey,
        manifest: SnapshotManifest,
    ): Pair<Int, Long> {
        var objects = 0
        var bytes = 0L
        for (file in manifest.files.distinctBy { it.sha256 }) {
            if (!backend.hasObject(file.sha256, file.size)) {
                backend.putObject(file.sha256, file.size) { store.openBlob(file.sha256) }
                objects++
                bytes += file.size
            }
        }
        backend.putSet(game, manifest)
        return objects to bytes
    }

    private suspend fun pull(
        target: SyncTarget,
        local: LocalState,
        head: Head,
    ): SyncResult =
        when (val applied = applyRemote(target, local, head)) {
            is Replacement.No -> SyncResult(applied.outcome, target.base)
            is Replacement.Done ->
                SyncResult(SyncOutcome.Pulled(head, applied.value), Base(head.snapshotId, head.setHash))
        }

    /**
     * Downloads and verifies [head]'s snapshot into the local store, then restores it into the tree (which snapshots
     * the current state first) and returns that pre-restore snapshot. The tree is not touched if the remote objects
     * are not ready, if the gate says no, or if the save is no longer the [local] one the decision was made about.
     */
    private suspend fun applyRemote(
        target: SyncTarget,
        local: LocalState,
        head: Head,
    ): Replacement<SnapshotManifest> {
        val notReady = Replacement.No(SyncOutcome.Waiting(WaitReason.OBJECTS_NOT_READY))
        val blocked = target.gate.block()
        val manifest = if (blocked == null) backend.getSet(target.game, head.snapshotId) else null
        return when {
            blocked != null -> Replacement.No(SyncOutcome.ReplaceBlocked(head, blocked))
            manifest == null || !importRemote(manifest) -> notReady
            else -> restoreEngine.replaceSave(target, manifest.snapshotId, target.tree, head, isStill(local))
        }
    }

    private fun isStill(local: LocalState): (SnapshotManifest) -> Boolean =
        { now -> (now.setHash.takeIf { now.files.isNotEmpty() }) == local.setHash }

    /**
     * Downloads the manifest's objects into the local store. Returns false if some are missing or corrupt on the
     * remote (not synced yet): that is "not ready", not an error. Real I/O and network failures are rethrown.
     */
    private suspend fun importRemote(manifest: SnapshotManifest): Boolean =
        runCatching {
            for (file in manifest.files.distinctBy { it.sha256 }) {
                if (!store.hasBlob(
                        file.sha256,
                    )
                ) {
                    store.importBlob(file.sha256, file.size, backend.getObject(file.sha256))
                }
            }
            store.importManifest(manifest)
        }.fold(
            onSuccess = { true },
            onFailure = { if (it is FileNotFoundException || it is CorruptObjectException) false else throw it },
        )

    private suspend fun keepRemote(
        target: SyncTarget,
        local: LocalState,
        mergeParents: List<String>,
        head: Head,
        preserve: Boolean,
    ): SyncResult {
        // Before the copy of "keep both" is made: a choice that is refused must not leave one behind.
        val blocked = target.gate.block()
        if (blocked != null) return SyncResult(SyncOutcome.ReplaceBlocked(head, blocked), target.base)
        val copy = if (preserve) preserveLocal(target) else null
        return when (val applied = applyRemote(target, local, head)) {
            is Replacement.No -> SyncResult(applied.outcome, target.base)
            is Replacement.Done -> {
                val parents = (mergeParents + listOfNotNull(copy?.snapshotId)).distinct().sorted()
                val preserved = copy ?: applied.value.takeIf { local.setHash != null }
                publishMerge(target, parents, preserved, listOfNotNull(copy?.snapshotId))
            }
        }
    }

    /** Uploads the local state as its own (head-less) snapshot so every device can see it. */
    private suspend fun preserveLocal(target: SyncTarget): SnapshotManifest? {
        if (target.tree.list().isEmpty()) return null
        val parents = listOfNotNull(target.base?.snapshotId)
        val game = target.game
        val copy =
            store.create(
                target.tree,
                game.gameId,
                game.format,
                SnapshotReason.CONFLICT_COPY,
                target.runner,
                parents,
            )
        upload(game, copy)
        return copy
    }

    private suspend fun publishMerge(
        target: SyncTarget,
        parents: List<String>,
        preservedLocal: SnapshotManifest?,
        pinned: List<String>,
    ): SyncResult {
        val published = snapshotAndPublish(target, SnapshotReason.MERGE, parents)
        val merge = published.manifest
        return SyncResult(SyncOutcome.Merged(merge, pinned, preservedLocal), Base(merge.snapshotId, merge.setHash))
    }
}
