// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.sync

import io.github.devziyad.tether.core.data.TetherDatabase
import io.github.devziyad.tether.core.data.entity.SaveLocationEntity
import io.github.devziyad.tether.core.data.entity.SyncLogEntity
import io.github.devziyad.tether.core.data.entity.SyncLogKind
import io.github.devziyad.tether.core.data.entity.SyncStateEntity
import io.github.devziyad.tether.core.data.repo.SnapshotService
import io.github.devziyad.tether.core.model.SavePlace
import io.github.devziyad.tether.core.storage.FilteredSaveTree
import io.github.devziyad.tether.core.storage.SaveSetHasher
import io.github.devziyad.tether.core.storage.SnapshotStore
import io.github.devziyad.tether.core.sync.Backend
import io.github.devziyad.tether.core.sync.Base
import io.github.devziyad.tether.core.sync.GameKey
import io.github.devziyad.tether.core.sync.Head
import io.github.devziyad.tether.core.sync.JournalEntry
import io.github.devziyad.tether.core.sync.JournalKind
import io.github.devziyad.tether.core.sync.PlayRecord
import io.github.devziyad.tether.core.sync.Playtime
import io.github.devziyad.tether.core.sync.PlaytimeLog
import io.github.devziyad.tether.core.sync.SyncEngine
import io.github.devziyad.tether.core.sync.SyncOutcome
import io.github.devziyad.tether.core.sync.SyncPorts
import io.github.devziyad.tether.core.sync.SyncUnit
import io.github.devziyad.tether.data.BackendFactory
import io.github.devziyad.tether.data.SyncSettingsStore
import io.github.devziyad.tether.scan.FolderAccess
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Connects the sync coordinator to the app: Room for games, bases and the log, the SAF folders for the save trees, the
 * Keystore-backed settings for the server, and session detection for "is this runner open right now".
 *
 * Only games that come from the registry are synced (SPEC section 2); local-only games are never uploaded.
 */
@Suppress("LongParameterList", "TooManyFunctions") // plain wiring of app services; each one is used
class AppSyncPorts(
    private val db: TetherDatabase,
    private val access: FolderAccess,
    private val store: SnapshotStore,
    private val snapshots: SnapshotService,
    private val settings: SyncSettingsStore,
    private val factory: BackendFactory,
    private val guard: SaveGuard,
    private val recovery: RestoreRecovery,
    private val waiting: WaitingSaves,
) : SyncPorts {
    private val locationIds = ConcurrentHashMap<GameKey, Long>()

    @Suppress("SwallowedException") // a stored address that is no longer allowed means "no server", never a crash
    override suspend fun backend(): Backend? {
        val config = settings.load() ?: return null
        return try {
            factory.create(config)
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    override fun engine(backend: Backend) = SyncEngine(backend, store)

    override suspend fun units(): List<SyncUnit> = unitsOf(db.locationDao().registryLocations())

    /**
     * Units for the given games whatever their origin. Only for manual games that the user linked to Steam by hand;
     * the WebDAV sync keeps to registry games (SPEC section 2) and never calls this.
     */
    suspend fun unitsFor(gameIds: Collection<String>): List<SyncUnit> =
        if (gameIds.isEmpty()) emptyList() else unitsOf(db.locationDao().locationsOf(gameIds.toList()))

    /**
     * Every file name in the folder of [game]'s first granted location, **without** the location's file patterns, or
     * null if no such folder can be read. Only for telling the user about files sync ignores (near-matches); nothing
     * here is ever read, written or synced.
     */
    suspend fun allFileNames(game: GameKey): List<String>? = UnfilteredFileNames(db, access).of(game)

    private suspend fun unitsOf(locations: List<SaveLocationEntity>): List<SyncUnit> {
        val names = HashMap<String, String>()
        val out = LinkedHashMap<GameKey, SyncUnit>()
        // One unit per (game, format): the first location whose folder is still granted.
        for (location in locations) {
            val key = GameKey(location.gameId, location.format)
            val tree = if (key in out) null else treeFor(location)
            if (tree != null) {
                val name = names.getOrPut(location.gameId) { gameName(location.gameId) }
                locationIds[key] = location.id
                out[key] = SyncUnit(key, location.runner, name, tree, location.place())
            }
        }
        return out.values.toList()
    }

    private suspend fun gameName(gameId: String) = db.gameDao().getGame(gameId)?.name ?: gameId

    private suspend fun treeFor(location: SaveLocationEntity) =
        db
            .folderDao()
            .get(location.folderId)
            ?.takeIf { access.isAccessible(it) }
            ?.let { FilteredSaveTree(access.tree(it, location.rootPath), location.patterns) }

    override suspend fun base(game: GameKey): Base? =
        db.syncStateDao().get(game.gameId, game.format)?.let { state ->
            val id = state.baseSnapshotId
            val hash = state.baseSetHash
            if (id != null && hash != null) Base(id, hash) else null
        }

    override suspend fun saveBase(
        game: GameKey,
        base: Base?,
        at: Long,
        result: String,
    ) {
        db.syncStateDao().upsert(SyncStateEntity(game.gameId, game.format, base?.snapshotId, base?.setHash, at, result))
    }

    override suspend fun journal(entry: JournalEntry) {
        db.syncLogDao().insert(
            SyncLogEntity(at = entry.at, gameId = entry.gameId, kind = entry.kind.toLog(), detail = entry.detail),
        )
        db.syncLogDao().prune(MAX_LOG_LINES)
    }

    override suspend fun isRunning(runnerId: String): Boolean = guard.isRunning(runnerId)

    override suspend fun mayBeOpen(unit: SyncUnit): Boolean = guard.mayBeOpen(unit.game.gameId, unit.runner)

    override suspend fun repair(unit: SyncUnit): String? = recovery.repair(unit.game.gameId)

    override suspend fun newerSaveWaiting(
        unit: SyncUnit,
        head: Head,
    ): Boolean = newerSaveWaiting(unit, head, remoteName)

    /** The same for any remote: Steam Cloud shares the notification, one per game. */
    fun newerSaveWaiting(
        unit: SyncUnit,
        head: Head,
        remote: String,
    ): Boolean = waiting.waiting(unit.game.gameId, unit.name, remote, head.snapshotId)

    private val published = ConcurrentHashMap<String, String>()

    /** Publishes this device's finished sessions, one file per month, skipping months that did not change. */
    override suspend fun afterBatch(backend: Backend) {
        val records =
            db.playSessionDao().finished().map {
                PlayRecord(it.id.toString(), it.runner, it.gameId, it.startedAt, checkNotNull(it.endedAt))
            }
        for ((month, list) in records.groupBy { PlaytimeLog.month(it.startedAt) }) {
            val text = PlaytimeLog.encode(list)
            if (published[month] != text) {
                backend.putOwnSessionLog(month, text)
                published[month] = text
            }
        }
    }

    /** Playtime of every device, as far as their logs are visible. */
    suspend fun playtime(): Playtime? = backend()?.let { PlaytimeLog.summarize(PlaytimeLog.load(it)) }

    override suspend fun afterSync(
        unit: SyncUnit,
        outcome: SyncOutcome,
        base: Base?,
    ) = afterSync(unit, outcome, remoteName)

    /** The same for any remote. */
    suspend fun afterSync(
        unit: SyncUnit,
        outcome: SyncOutcome,
        remote: String,
    ) {
        val stopped =
            outcome is SyncOutcome.ReplaceBlocked ||
                outcome is SyncOutcome.Waiting ||
                outcome is SyncOutcome.NeedsResolution
        if (!stopped) waiting.settled(unit.game.gameId, remote)
        if (outcome is SyncOutcome.UpToDate) return
        val pinned = (outcome as? SyncOutcome.Merged)?.pinned.orEmpty()
        snapshots.indexNew(unit.game.gameId, locationIds[unit.game], pinned)
    }

    /**
     * Content hash of each save set of [runnerId], per game. Used to see which games changed during a session. A tree
     * that cannot be read is left out (unknown), never reported as changed.
     */
    suspend fun hashes(runnerId: String): Map<GameKey, String> {
        val out = HashMap<GameKey, String>()
        for (unit in units().filter { it.runner == runnerId }) {
            hashOrNull(unit)?.let { out[unit.game] = it }
        }
        return out
    }

    @Suppress("SwallowedException") // unreadable means "unknown", see hashes()
    private fun hashOrNull(unit: SyncUnit): String? =
        try {
            if (unit.tree.list().isEmpty()) "" else SaveSetHasher.hash(unit.tree).setHash
        } catch (e: IOException) {
            null
        } catch (e: SecurityException) {
            null
        }

    private fun JournalKind.toLog(): SyncLogKind =
        when (this) {
            JournalKind.PUSHED -> SyncLogKind.PUSHED
            JournalKind.PULLED -> SyncLogKind.PULLED
            JournalKind.UP_TO_DATE -> SyncLogKind.UP_TO_DATE
            JournalKind.CONFLICT -> SyncLogKind.CONFLICT
            JournalKind.RESOLVED -> SyncLogKind.RESOLVED
            JournalKind.WAITING -> SyncLogKind.WAITING
            JournalKind.SKIPPED -> SyncLogKind.SKIPPED
            JournalKind.NEWER_AVAILABLE -> SyncLogKind.NEWER_AVAILABLE
            JournalKind.ERROR -> SyncLogKind.ERROR
        }

    private companion object {
        const val MAX_LOG_LINES = 500
    }
}

/** Where this location is, for the note a restore leaves while it runs. */
fun SaveLocationEntity.place() = SavePlace(folderId, rootPath, patterns, runner)
