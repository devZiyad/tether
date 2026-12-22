// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.steam

import io.github.devziyad.tether.core.model.SnapshotManifest
import io.github.devziyad.tether.core.model.SnapshotReason
import io.github.devziyad.tether.core.storage.FilteredSaveTree
import io.github.devziyad.tether.core.storage.InMemorySaveTree
import io.github.devziyad.tether.core.storage.RestoreEngine
import io.github.devziyad.tether.core.storage.SaveTree
import io.github.devziyad.tether.core.storage.SnapshotStore
import io.github.devziyad.tether.core.sync.Base
import io.github.devziyad.tether.core.sync.Decision
import io.github.devziyad.tether.core.sync.GameKey
import io.github.devziyad.tether.core.sync.LocalState
import io.github.devziyad.tether.core.sync.Replacement
import io.github.devziyad.tether.core.sync.Resolution
import io.github.devziyad.tether.core.sync.SyncOutcome
import io.github.devziyad.tether.core.sync.SyncResult
import io.github.devziyad.tether.core.sync.SyncRunner
import io.github.devziyad.tether.core.sync.SyncTarget
import io.github.devziyad.tether.core.sync.WaitReason
import io.github.devziyad.tether.core.sync.replaceSave

/** What the engine needs to know about one game's Steam side: the app and which cloud files are the game's. */
public class SteamGameConfig(
    public val appId: Long,
    public val mapping: CloudMapping,
    public val limits: CloudLimits? = null,
)

/**
 * The app's Steam Cloud limits from its cloud definition (`quota` and `maxnumfiles` in the app info; the test game
 * lists 10,000,000 bytes and 16 files). They cover **all** of the app's cloud files, also the ones outside the game's
 * mapping, so a push that would pass them is refused ([WaitReason.CLOUD_FULL]) instead of being rejected half-way.
 */
public data class CloudLimits(
    val maxBytes: Long,
    val maxFiles: Int,
)

/**
 * Result of [SteamSyncEngine.deleteFromCloud]. [deleted] is empty and [blocked] says why when nothing was removed;
 * [base] is the base to store afterwards (unchanged if nothing was removed).
 */
public data class CloudDeletion(
    val deleted: List<String>,
    val base: Base?,
    val blocked: WaitReason?,
)

/**
 * Sync of one game against Steam Cloud, a **single-state remote** (SPEC section 2, ADR 0007).
 *
 * Guarantees, each covered by tests:
 * - Nothing on either side is overwritten without a snapshot of it first: a pull goes through [RestoreEngine]
 *   (which snapshots the local state), and a push first downloads what Steam holds into a snapshot
 *   ([SnapshotReason.PRE_OVERWRITE_REMOTE]).
 * - A push is one Steam batch. If it fails, Steam is unchanged and the base is not moved.
 * - If Steam changes while a sync runs (another machine writes), or its list is incomplete, nothing is written on
 *   either side. The same holds if [SteamCloudPort.hasPendingRemoteOperations] reports an unfinished operation, but
 *   the JavaSteam adapter never does, so today an unfinished upload elsewhere is not detected.
 * - Only the game's own files are read, written or deleted ([CloudMapping]); other cloud files are untouched.
 * - An empty side never overwrites a non-empty one.
 * - Deleting locally never deletes in the cloud: a missing file means "no local copy" and is pulled. Cloud files
 *   are removed only by [deleteFromCloud], an explicit confirmed action, after a snapshot of them.
 *
 * The base is returned, not stored: [SyncResult.base] has the change number as its snapshot id and the SHA-1 set
 * hash as its set hash. Network failures are thrown as [java.io.IOException] ([SteamUnavailableException]).
 */
@Suppress("TooManyFunctions") // one cohesive protocol: sync, preview, resolve and their push/pull steps
public class SteamSyncEngine(
    private val cloud: SteamCloudPort,
    private val store: SnapshotStore,
    private val configs: (GameKey) -> SteamGameConfig,
) : SyncRunner {
    private val restoreEngine = RestoreEngine(store)

    override suspend fun sync(target: SyncTarget): SyncResult {
        val config = configs(target.game)
        val remote = readRemote(config) ?: return waiting(target, WaitReason.INCOMPLETE_GRAPH)
        val tree = scoped(target, config)
        val local = readLocal(tree, target)
        val decision = SteamDecider.decide(local.state, local.sha1ByPath, remote)
        return act(target, Side(config, tree, local), remote, decision)
    }

    override suspend fun preview(target: SyncTarget): Decision {
        val config = configs(target.game)
        val remote = readRemote(config) ?: return Decision.Waiting(WaitReason.INCOMPLETE_GRAPH)
        val local = readLocal(scoped(target, config), target)
        return SteamDecider.decide(local.state, local.sha1ByPath, remote)
    }

    override suspend fun resolve(
        target: SyncTarget,
        resolution: Resolution,
    ): SyncResult {
        val config = configs(target.game)
        val remote = readRemote(config) ?: return waiting(target, WaitReason.INCOMPLETE_GRAPH)
        val tree = scoped(target, config)
        val local = readLocal(tree, target)
        val decision = SteamDecider.decide(local.state, local.sha1ByPath, remote)
        val side = Side(config, tree, local)
        return if (decision is Decision.Conflict) {
            resolveConflict(target, side, remote, decision, resolution)
        } else {
            act(target, side, remote, decision)
        }
    }

    private suspend fun resolveConflict(
        target: SyncTarget,
        side: Side,
        remote: RemoteSet,
        conflict: Decision.Conflict,
        resolution: Resolution,
    ): SyncResult {
        val chosen = (resolution as? Resolution.KeepRemote)?.head ?: (resolution as? Resolution.KeepBoth)?.head
        return when {
            // The user chose between two states; if Steam moved on since, ask again instead of applying a stale choice.
            chosen != null && chosen.snapshotId != remote.head().snapshotId ->
                SyncResult(SyncOutcome.NeedsResolution(conflict), target.base)
            cloud.hasPendingRemoteOperations(side.config.appId) -> waiting(target, WaitReason.PENDING_HEADS)
            resolution is Resolution.KeepLocal -> keepLocal(target, side, remote)
            else -> keepRemote(target, side, remote, preserveLocal = resolution is Resolution.KeepBoth)
        }
    }

    // --- reading ---------------------------------------------------------------------------------------------

    /** The game's files in the cloud, or null if Steam could not list them completely (then nothing is decided). */
    private suspend fun readRemote(config: SteamGameConfig): RemoteSet? {
        val listing = cloud.list(config.appId)
        if (!listing.complete) return null
        val mine = config.mapping.select(listing)
        val others = listing.files.filter { it !in mine.values }
        return RemoteSet(
            listing.changeNumber,
            mine,
            (mine.values.maxOfOrNull { it.timestamp } ?: 0L) * MILLIS_PER_SECOND,
            others.size,
            others.sumOf { it.size },
        )
    }

    /** The game's local files only: the registry patterns of the Steam profile bound reads, writes and deletes. */
    private fun scoped(
        target: SyncTarget,
        config: SteamGameConfig,
    ): SaveTree = FilteredSaveTree(target.tree, config.mapping.patterns)

    private class Local(
        val state: LocalState,
        val sha1ByPath: Map<String, String>,
    )

    /** This device's side of one sync: the game's settings, its files, and what they held when the sync decided. */
    private class Side(
        val config: SteamGameConfig,
        val tree: SaveTree,
        val local: Local,
    )

    private fun readLocal(
        tree: SaveTree,
        target: SyncTarget,
    ): Local {
        val sha1 = tree.list().associate { file -> file.path to tree.openRead(file.path).use { SteamHashes.sha1(it) } }
        val hash = if (sha1.isEmpty()) null else SteamHashes.setHash(sha1)
        return Local(LocalState(hash, target.base), sha1)
    }

    // --- acting ------------------------------------------------------------------------------------------------

    private suspend fun act(
        target: SyncTarget,
        side: Side,
        remote: RemoteSet,
        decision: Decision,
    ): SyncResult =
        when (decision) {
            Decision.Nothing -> SyncResult(SyncOutcome.UpToDate, target.base)
            is Decision.InSync ->
                SyncResult(
                    SyncOutcome.UpToDate,
                    Base(decision.head.snapshotId, decision.head.setHash),
                )
            is Decision.Conflict -> SyncResult(SyncOutcome.NeedsResolution(decision), target.base)
            is Decision.Waiting -> waiting(target, decision.reason)
            is Decision.Push -> guarded(target, side.config) { push(target, side, remote) }
            is Decision.Pull -> guarded(target, side.config) { pull(target, side, remote) }
        }

    /** Writes only if no other machine reports an unfinished operation for the app. */
    private suspend fun guarded(
        target: SyncTarget,
        config: SteamGameConfig,
        block: suspend () -> SyncResult,
    ): SyncResult =
        if (cloud.hasPendingRemoteOperations(config.appId)) waiting(target, WaitReason.PENDING_HEADS) else block()

    private fun waiting(
        target: SyncTarget,
        reason: WaitReason,
    ) = SyncResult(SyncOutcome.Waiting(reason), target.base)

    private suspend fun push(
        target: SyncTarget,
        side: Side,
        remote: RemoteSet,
    ): SyncResult =
        when (val attempt = pushAttempt(target, side.config, side.tree, remote, target.pushReason)) {
            is Attempt.Wait -> waiting(target, attempt.reason)
            is Attempt.Done -> {
                val done = attempt.value
                SyncResult(SyncOutcome.Pushed(done.manifest, done.uploads, done.bytes), done.base)
            }
        }

    private suspend fun pull(
        target: SyncTarget,
        side: Side,
        remote: RemoteSet,
    ): SyncResult =
        when (val attempt = pullAttempt(target, side, remote)) {
            is Replacement.No -> SyncResult(attempt.outcome, target.base)
            is Replacement.Done ->
                SyncResult(SyncOutcome.Pulled(remote.head(), attempt.value.preRestore), attempt.value.base)
        }

    private suspend fun keepLocal(
        target: SyncTarget,
        side: Side,
        remote: RemoteSet,
    ): SyncResult =
        when (val attempt = pushAttempt(target, side.config, side.tree, remote, SnapshotReason.MERGE)) {
            is Attempt.Wait -> waiting(target, attempt.reason)
            is Attempt.Done ->
                SyncResult(SyncOutcome.Merged(attempt.value.manifest, emptyList(), null), attempt.value.base)
        }

    private suspend fun keepRemote(
        target: SyncTarget,
        side: Side,
        remote: RemoteSet,
        preserveLocal: Boolean,
    ): SyncResult {
        // Before the copy of "keep both" is made: a choice that is refused must not leave one behind.
        val blocked = target.gate.block()
        if (blocked != null) return SyncResult(SyncOutcome.ReplaceBlocked(remote.head(), blocked), target.base)
        // The local copy of "keep both" lives only in the local snapshot store (pinned): Steam has no place for it.
        val game = target.game
        val copy =
            if (preserveLocal && side.local.sha1ByPath.isNotEmpty()) {
                store.create(side.tree, game.gameId, game.format, SnapshotReason.CONFLICT_COPY, target.runner)
            } else {
                null
            }
        return when (val attempt = pullAttempt(target, side, remote)) {
            is Replacement.No -> SyncResult(attempt.outcome, target.base)
            is Replacement.Done -> {
                val pulled = attempt.value
                val preserved = copy ?: pulled.preRestore.takeIf { it.files.isNotEmpty() }
                SyncResult(
                    SyncOutcome.Merged(pulled.copy, listOfNotNull(copy?.snapshotId), preserved),
                    pulled.base,
                )
            }
        }
    }

    // --- push and pull steps -----------------------------------------------------------------------------------

    private sealed interface Attempt<out T> {
        data class Done<T>(
            val value: T,
        ) : Attempt<T>

        data class Wait(
            val reason: WaitReason,
        ) : Attempt<Nothing>
    }

    private class PushDone(
        val manifest: SnapshotManifest,
        val uploads: Int,
        val bytes: Long,
        val base: Base,
    )

    private class PullDone(
        val copy: SnapshotManifest,
        val preRestore: SnapshotManifest,
        val base: Base,
    )

    /**
     * Snapshots the local files (the pushed bytes come from that snapshot, so the hashes we record are those of
     * what was uploaded), snapshots what Steam holds, checks that Steam did not move, and sends one batch.
     */
    private suspend fun pushAttempt(
        target: SyncTarget,
        config: SteamGameConfig,
        tree: SaveTree,
        remote: RemoteSet,
        reason: SnapshotReason,
    ): Attempt<PushDone> {
        val game = target.game
        if (overLimits(config, remote, tree)) return Attempt.Wait(WaitReason.CLOUD_FULL)
        val manifest = store.create(tree, game.gameId, game.format, reason, target.runner)
        // Before Steam's copy is replaced, keep it: downloaded, verified, stored (ADR 0007).
        val old = if (remote.isEmpty) emptyMap() else downloadAll(config, remote)
        if (old != null && old.isNotEmpty()) {
            store.create(
                InMemorySaveTree(old),
                game.gameId,
                game.format,
                SnapshotReason.PRE_OVERWRITE_REMOTE,
                target.runner,
            )
        }
        return when {
            old == null -> Attempt.Wait(WaitReason.OBJECTS_NOT_READY)
            remoteMoved(config, remote) -> Attempt.Wait(WaitReason.REMOTE_CHANGED)
            else -> Attempt.Done(sendBatch(config, remote, manifest))
        }
    }

    /** Would the app's cloud pass its quota or file limit after this push? Counts the files outside the mapping too. */
    private fun overLimits(
        config: SteamGameConfig,
        remote: RemoteSet,
        tree: SaveTree,
    ): Boolean {
        val limits = config.limits ?: return false
        val sizes = HashMap<String, Long>()
        remote.files.forEach { (path, file) -> sizes[path] = file.size }
        tree.list().forEach { sizes[it.path] = it.size } // a push keeps remote-only files and overwrites the rest
        return sizes.size + remote.otherFiles > limits.maxFiles ||
            sizes.values.sum() + remote.otherBytes > limits.maxBytes
    }

    /** Sends the snapshot's files as one batch. [remote] is current: Steam's change number was just re-checked. */
    private suspend fun sendBatch(
        config: SteamGameConfig,
        remote: RemoteSet,
        manifest: SnapshotManifest,
    ): PushDone {
        val existing = remote.files
        val sha1 = HashMap<String, String>()
        val uploads = ArrayList<CloudUpload>()
        for (file in manifest.files) {
            val bytes = store.openBlob(file.sha256).use { it.readBytes() }
            val hash = SteamHashes.sha1(bytes)
            sha1[file.path] = hash
            val old = existing[file.path]
            // Keep an existing file's platform flags so the PC keeps downloading it; new files get the adapter default.
            if (old?.sha1 != hash) uploads += CloudUpload(config.mapping.root, file.path, bytes, old?.platforms)
        }
        // A push never removes anything: a file missing locally means "no local copy", not "delete it in the cloud".
        // Removing a cloud file is only [deleteFromCloud], an explicit user action.
        val newChange =
            if (uploads.isEmpty()) remote.changeNumber else cloud.apply(config.appId, CloudBatch(uploads, emptyList()))
        val cloudAfter = remote.sha1ByPath + sha1 // what Steam holds for this game once the batch is applied
        val sent = uploads.sumOf { it.bytes.size.toLong() }
        return PushDone(manifest, uploads.size, sent, Base(newChange.toString(), SteamHashes.setHash(cloudAfter)))
    }

    /**
     * Removes [paths] from Steam Cloud. Only ever called for an explicit user action that has been confirmed; sync
     * never calls it. First keeps Steam's current copy of the game's files as a snapshot
     * ([SnapshotReason.PRE_OVERWRITE_REMOTE]), and writes nothing if Steam changed meanwhile, another machine reports
     * an unfinished operation, or a path is not one of the game's own files.
     *
     * @return the base to store afterwards, or null if nothing was removed ([DeleteBlocked] says why).
     */
    public suspend fun deleteFromCloud(
        target: SyncTarget,
        paths: Set<String>,
    ): CloudDeletion {
        val config = configs(target.game)
        val remote = readRemote(config)
        require(remote == null || (paths.isNotEmpty() && paths.all { it in remote.files })) {
            "Only existing files of this game can be removed from Steam Cloud"
        }
        val wait =
            when {
                remote == null -> WaitReason.INCOMPLETE_GRAPH
                cloud.hasPendingRemoteOperations(config.appId) -> WaitReason.PENDING_HEADS
                else -> null
            }
        if (remote == null || wait != null) return CloudDeletion(emptyList(), target.base, wait)

        val old = downloadAll(config, remote)
        if (old != null) {
            val game = target.game
            val reason = SnapshotReason.PRE_OVERWRITE_REMOTE
            store.create(InMemorySaveTree(old), game.gameId, game.format, reason, target.runner)
        }
        return when {
            old == null -> CloudDeletion(emptyList(), target.base, WaitReason.OBJECTS_NOT_READY)
            remoteMoved(config, remote) -> CloudDeletion(emptyList(), target.base, WaitReason.REMOTE_CHANGED)
            else -> {
                val removals = paths.map { CloudRemoval(remote.files.getValue(it).root, it) }
                val newChange = cloud.apply(config.appId, CloudBatch(emptyList(), removals))
                CloudDeletion(
                    paths.sorted(),
                    Base(newChange.toString(), SteamHashes.setHash(remote.sha1ByPath - paths)),
                    null,
                )
            }
        }
    }

    /** True if Steam's list is incomplete now or its change number is no longer the one the decision was made on. */
    private suspend fun remoteMoved(
        config: SteamGameConfig,
        remote: RemoteSet,
    ): Boolean {
        val fresh = cloud.list(config.appId)
        return !fresh.complete || fresh.changeNumber != remote.changeNumber
    }

    /**
     * Downloads Steam's copy of the game's files, checks each against the SHA-1 Steam listed, keeps it as a snapshot
     * and restores it into the tree (which snapshots the local state first). Nothing local is touched unless every file
     * arrived intact, Steam did not move meanwhile, the local save is still the one the decision was made about, and
     * [SyncTarget.gate] allows it: before the download and again right before the write.
     */
    private suspend fun pullAttempt(
        target: SyncTarget,
        side: Side,
        remote: RemoteSet,
    ): Replacement<PullDone> {
        val blocked = target.gate.block()
        val files = if (blocked == null) downloadAll(side.config, remote) else null
        return when {
            blocked != null -> Replacement.No(SyncOutcome.ReplaceBlocked(remote.head(), blocked))
            files == null -> Replacement.No(SyncOutcome.Waiting(WaitReason.OBJECTS_NOT_READY))
            remoteMoved(side.config, remote) -> Replacement.No(SyncOutcome.Waiting(WaitReason.REMOTE_CHANGED))
            else -> restoreFrom(target, side, remote, files)
        }
    }

    private suspend fun restoreFrom(
        target: SyncTarget,
        side: Side,
        remote: RemoteSet,
        files: Map<String, ByteArray>,
    ): Replacement<PullDone> {
        val game = target.game
        val copy =
            store.create(InMemorySaveTree(files), game.gameId, game.format, SnapshotReason.REMOTE_COPY, target.runner)
        val place = target.place?.copy(within = side.config.mapping.patterns)
        val noted = with(target) { SyncTarget(game, tree, base, runner, pushReason, place, gate) }
        val replaced =
            restoreEngine.replaceSave(noted, copy.snapshotId, side.tree, remote.head()) {
                readLocal(side.tree, target).sha1ByPath == side.local.sha1ByPath
            }
        return when (replaced) {
            is Replacement.No -> replaced
            is Replacement.Done ->
                Replacement.Done(
                    PullDone(copy, replaced.value, Base(remote.changeNumber.toString(), remote.setHash)),
                )
        }
    }

    /** The bytes of every file in [remote], or null if one is missing or does not match the SHA-1 Steam listed. */
    private suspend fun downloadAll(
        config: SteamGameConfig,
        remote: RemoteSet,
    ): Map<String, ByteArray>? {
        val result = LinkedHashMap<String, ByteArray>()
        for ((path, file) in remote.files) {
            val bytes = cloud.download(config.appId, file)
            if (SteamHashes.sha1(bytes) != file.sha1) return null
            result[path] = bytes
        }
        return result
    }

    private companion object {
        const val MILLIS_PER_SECOND = 1000L
    }
}
