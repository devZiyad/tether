// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.sync

import io.github.devziyad.tether.backend.steam.CloudMapping
import io.github.devziyad.tether.backend.steam.SteamGameConfig
import io.github.devziyad.tether.backend.steam.SteamServices
import io.github.devziyad.tether.backend.steam.SteamSyncEngine
import io.github.devziyad.tether.core.data.TetherDatabase
import io.github.devziyad.tether.core.data.entity.SteamSyncStateEntity
import io.github.devziyad.tether.core.storage.SnapshotStore
import io.github.devziyad.tether.core.sync.Base
import io.github.devziyad.tether.core.sync.GameKey
import io.github.devziyad.tether.core.sync.JournalEntry
import io.github.devziyad.tether.core.sync.SyncOutcome
import io.github.devziyad.tether.core.sync.SyncPorts
import io.github.devziyad.tether.core.sync.SyncRunner
import io.github.devziyad.tether.core.sync.SyncUnit
import io.github.devziyad.tether.data.RegistryManager

/**
 * The Steam Cloud side of sync (ADR 0007): the same coordinator as for the WebDAV server, with these ports. Only games
 * the user switched on ([io.github.devziyad.tether.core.data.entity.SteamGameEntity.cloudSync]) and that have a
 * `steamCloud` profile in the registry are synced. Its base lives in `steam_sync_state`, apart from the WebDAV base.
 * Everything else (folders, journal, "is the runner open") is shared with [AppSyncPorts].
 */
class SteamSyncPorts(
    private val app: AppSyncPorts,
    private val db: TetherDatabase,
    private val store: SnapshotStore,
    private val registry: RegistryManager,
    private val services: SteamServices,
) : SyncPorts {
    /** The games to sync with their Steam side, from the opt-in switches and the registry. */
    private suspend fun configs(): Map<GameKey, SteamGameConfig> {
        val catalog = registry.current().catalog
        val out = HashMap<GameKey, SteamGameConfig>()
        for (game in db.steamDao().cloudSyncGames()) {
            val cloud = catalog.byGameId(game.gameId)?.steamCloud ?: continue
            out[GameKey(game.gameId, cloud.format)] =
                SteamGameConfig(cloud.appId, CloudMapping(cloud.root, cloud.files))
        }
        return out
    }

    /** Null (nothing syncs, no error) while nobody is signed in to Steam. */
    override suspend fun runner(): SyncRunner? {
        val cloud = services.cloud() ?: return null
        val configs = configs()
        return SteamSyncEngine(cloud, store) { key -> configs.getValue(key) }
    }

    override suspend fun units(): List<SyncUnit> {
        val keys = configs().keys
        return app.units().filter { it.game in keys }
    }

    override suspend fun base(game: GameKey): Base? {
        val state = db.steamDao().syncState(game.gameId) ?: return null
        val change = state.baseChangeNumber
        val hash = state.baseSetHash
        return if (change != null && hash != null) Base(change.toString(), hash) else null
    }

    override suspend fun saveBase(
        game: GameKey,
        base: Base?,
        at: Long,
        result: String,
    ) {
        val state = SteamSyncStateEntity(game.gameId, base?.snapshotId?.toLongOrNull(), base?.setHash, at, result)
        db.steamDao().putSyncState(state)
    }

    override suspend fun journal(entry: JournalEntry) =
        app.journal(JournalEntry(entry.at, entry.gameId, entry.kind, "Steam Cloud: ${entry.detail}"))

    override suspend fun isRunning(runnerId: String) = app.isRunning(runnerId)

    override suspend fun afterSync(
        unit: SyncUnit,
        outcome: SyncOutcome,
        base: Base?,
    ) = app.afterSync(unit, outcome, base)

    /** Playtime logs are a WebDAV matter; Steam keeps its own. */
    override suspend fun afterBatch() = Unit
}
