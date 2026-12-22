// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.sync

import android.util.Log
import io.github.devziyad.tether.core.data.TetherDatabase
import io.github.devziyad.tether.core.data.repo.SnapshotService
import io.github.devziyad.tether.core.model.PendingRestore
import io.github.devziyad.tether.core.model.SavePlace
import io.github.devziyad.tether.core.storage.FilteredSaveTree
import io.github.devziyad.tether.core.storage.Recovery
import io.github.devziyad.tether.core.storage.RestoreEngine
import io.github.devziyad.tether.core.storage.SaveTree
import io.github.devziyad.tether.core.storage.SnapshotStore
import io.github.devziyad.tether.scan.FolderAccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Repairs restores that were interrupted (Tether was killed, the device lost power, the storage disappeared).
 *
 * [lock] is held by everything that restores, so a note found while holding it belongs to no running restore. Such a
 * game is finished or undone from its snapshot at the next start, and again before every sync; until that worked,
 * [repair] gives the reason and the game is not synced. Tether does not repair by itself if the game's app was opened
 * since, or if something wrote to the save since: then the game page offers it ([repairByHand]).
 */
@Suppress("LongParameterList") // plain wiring of app services; each one is used
class RestoreRecovery(
    private val db: TetherDatabase,
    private val store: SnapshotStore,
    private val snapshots: SnapshotService,
    private val access: FolderAccess,
    private val guard: SaveGuard,
    private val lock: Mutex,
) {
    private val engine = RestoreEngine(store)
    private val _broken = MutableStateFlow<Map<String, String>>(emptyMap())

    /** Game id to the reason why its interrupted restore could not be repaired yet. */
    val broken: StateFlow<Map<String, String>> = _broken.asStateFlow()

    /** At the start of the app. Never throws: what could not be repaired is in [broken], and is not synced. */
    @Suppress("TooGenericExceptionCaught")
    suspend fun repairAll() {
        try {
            locked {
                store
                    .pendingRestores()
                    .map { it.gameId }
                    .distinct()
                    .forEach { repair(it) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("Tether", "Could not look for interrupted restores", e)
        }
    }

    /**
     * Repairs [gameId] if it needs it. Returns null if its save is whole, else why not. The caller holds the lock (a
     * sync does).
     */
    suspend fun repair(gameId: String): String? = repair(gameId, force = false)

    /** The same for a caller that does not hold the lock. */
    suspend fun repairNow(gameId: String): String? = locked { repair(gameId, force = false) }

    /**
     * The user asked for the repair and said that the game is closed. Files that were written since are kept as a
     * snapshot, then the save is put back to what it was before the restore.
     */
    suspend fun repairByHand(gameId: String): String? =
        guard.closed(setOf(gameId)) { locked { repair(gameId, force = true) } }

    private suspend fun <T> locked(block: suspend () -> T): T =
        lock.withLock { withContext(Dispatchers.IO) { block() } }

    private suspend fun repair(
        gameId: String,
        force: Boolean,
    ): String? {
        val notes = store.pendingRestores().filter { it.gameId == gameId }
        val problem = notes.sortedByDescending { it.since }.firstNotNullOfOrNull { attempt(it, force) }
        _broken.update { if (problem == null) it - gameId else it + (gameId to problem) }
        return problem
    }

    @Suppress("TooGenericExceptionCaught", "SwallowedException") // any failure means "not repaired yet"
    private suspend fun attempt(
        note: PendingRestore,
        force: Boolean,
    ): String? =
        try {
            val place = note.place
            val tree = place?.let { treeOf(note.gameId, it) }
            when {
                tree == null -> "$INTERRUPTED Its save folder is not accessible; grant it again under Folders."
                note.swapping && maybeUsed(note, force) ->
                    "$INTERRUPTED The game was opened since then. Close it, then repair the save on the game's page."
                engine.recover(note, tree, force) == Recovery.NEEDS_USER ->
                    "$INTERRUPTED The save was changed since then. Repair it on the game's page."
                else -> null.also { index(note, place) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "$INTERRUPTED Repairing it failed: ${e.message ?: e.javaClass.simpleName}"
        }

    private suspend fun maybeUsed(
        note: PendingRestore,
        force: Boolean,
    ): Boolean {
        val runner = note.place?.runner
        // The restore itself began only because the game was closed, so that is the last moment we know of.
        return if (force) guard.mayBeOpen(note.gameId, runner) else guard.openedSince(runner, note.since)
    }

    private suspend fun treeOf(
        gameId: String,
        place: SavePlace,
    ): SaveTree? {
        // A folder that was removed and granted again has a new id; the game's location then leads to it.
        val granted =
            db.folderDao().get(place.folderId)
                ?: db
                    .locationDao()
                    .locationsFor(gameId)
                    .firstOrNull { it.rootPath == place.rootPath && it.patterns == place.patterns }
                    ?.let { db.folderDao().get(it.folderId) }
        val folder = granted?.takeIf { access.isAccessible(it) } ?: return null
        val location = FilteredSaveTree(access.tree(folder, place.rootPath), place.patterns)
        return if (place.within.isEmpty()) location else FilteredSaveTree(location, place.within)
    }

    /** Puts the snapshots of the interrupted restore into the game's history. */
    private suspend fun index(
        note: PendingRestore,
        place: SavePlace,
    ) {
        if (db.gameDao().getGame(note.gameId) == null) return
        val location =
            db.locationDao().locationsFor(note.gameId).firstOrNull {
                it.folderId == place.folderId && it.rootPath == place.rootPath
            }
        snapshots.indexNew(note.gameId, location?.id)
    }

    private companion object {
        const val INTERRUPTED = "Restoring this game's save was interrupted, so it is not synced."
    }
}
