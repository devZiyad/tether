// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.data.repo

import io.github.devziyad.tether.core.data.TetherDatabase
import io.github.devziyad.tether.core.data.entity.SnapshotEntity
import io.github.devziyad.tether.core.model.SavePlace
import io.github.devziyad.tether.core.model.SnapshotManifest
import io.github.devziyad.tether.core.model.SnapshotReason
import io.github.devziyad.tether.core.storage.RestoreEngine
import io.github.devziyad.tether.core.storage.RestoreResult
import io.github.devziyad.tether.core.storage.SaveTree
import io.github.devziyad.tether.core.storage.SnapshotStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Snapshots and restores for the UI: runs the file work of `:core:storage` off the main thread and keeps the
 * Room index (queries, pinned flag) in step with the manifests on disk. [lock] is the one that syncs hold too, so a
 * restore never runs at the same time as a sync.
 */
public class SnapshotService(
    db: TetherDatabase,
    private val store: SnapshotStore,
    private val keepLast: Int = DEFAULT_KEEP_LAST,
    private val lock: Mutex = Mutex(),
) {
    private val dao = db.snapshotDao()
    private val engine = RestoreEngine(store)

    public fun observe(gameId: String): Flow<List<SnapshotEntity>> = dao.observeForGame(gameId)

    /** Snapshots [tree] (already limited to the location's patterns) as a manual snapshot. */
    public suspend fun snapshotNow(
        gameId: String,
        locationId: Long?,
        format: String,
        runner: String?,
        tree: SaveTree,
    ): SnapshotManifest =
        locked {
            val manifest = store.create(tree, gameId, format, SnapshotReason.MANUAL, runner)
            record(manifest, locationId)
            retain(gameId)
            manifest
        }

    /**
     * Restores [snapshotId] into [tree]. The overwritten state is snapshotted first and indexed, so it appears
     * in the history and can itself be restored. Throws `RestoreException` if the restore fails.
     *
     * [mayWrite] is asked before anything is done and again right before the first file is replaced. If it says no,
     * null is returned and the save is untouched. [place] says where [tree] is, for repairing an interrupted restore.
     */
    public suspend fun restore(
        snapshotId: String,
        locationId: Long?,
        place: SavePlace,
        tree: SaveTree,
        mayWrite: suspend () -> Boolean,
    ): RestoreResult? =
        locked {
            if (!mayWrite()) return@locked null
            val target = dao.get(snapshotId)
            try {
                engine.restoreIf(snapshotId, tree, place.runner, place) { mayWrite() }
            } finally {
                // Index whatever pre-restore snapshots now exist, even if the restore itself failed.
                indexNewPreRestoreSnapshots(target?.gameId, locationId)
            }.also { target?.gameId?.let { retain(it) } }
        }

    /**
     * Adds the snapshots that sync created on disk (session snapshots, pre-pull and merge snapshots) to the index
     * and applies retention. Call after every sync of [gameId]. Snapshots in [pinned] (the user's own save after "keep
     * both") are pinned first, so that retention never removes them. Does not take the lock: a sync holds it.
     */
    public suspend fun indexNew(
        gameId: String,
        locationId: Long?,
        pinned: List<String> = emptyList(),
    ) {
        withContext(Dispatchers.IO) {
            indexNewPreRestoreSnapshots(gameId, locationId)
            pinned.forEach { dao.setPinned(it, true) }
            retain(gameId)
        }
    }

    private suspend fun <T> locked(block: suspend () -> T): T =
        lock.withLock { withContext(Dispatchers.IO) { block() } }

    public suspend fun setPinned(
        snapshotId: String,
        pinned: Boolean,
    ) {
        dao.setPinned(snapshotId, pinned)
    }

    private suspend fun indexNewPreRestoreSnapshots(
        gameId: String?,
        locationId: Long?,
    ) {
        if (gameId == null) return
        val known = dao.idsForGame(gameId).toSet()
        store.list(gameId).filter { it.snapshotId !in known }.forEach { record(it, locationId) }
    }

    private suspend fun record(
        m: SnapshotManifest,
        locationId: Long?,
    ) {
        dao.insert(
            SnapshotEntity(
                snapshotId = m.snapshotId,
                gameId = m.gameId,
                locationId = locationId,
                format = m.format,
                createdAt = m.createdAt,
                reason = m.reason,
                setHash = m.setHash,
                fileCount = m.files.size,
                totalBytes = m.totalBytes,
            ),
        )
    }

    /** Applies retention: newest [keepLast] plus pinned snapshots are kept. */
    private suspend fun retain(gameId: String) {
        val deleted = store.retain(gameId, keepLast, dao.pinnedIds(gameId).toSet())
        if (deleted.isNotEmpty()) dao.delete(deleted)
    }

    public companion object {
        /** SPEC section 3: keep the last 20 snapshots per game. */
        public const val DEFAULT_KEEP_LAST: Int = 20
    }
}
