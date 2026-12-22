// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.sync

import io.github.devziyad.tether.backend.steam.CloudDeletion
import io.github.devziyad.tether.backend.steam.CloudLinkCheck
import io.github.devziyad.tether.backend.steam.CloudListing
import io.github.devziyad.tether.backend.steam.CloudMapping
import io.github.devziyad.tether.backend.steam.LinkCheck
import io.github.devziyad.tether.backend.steam.NearMatch
import io.github.devziyad.tether.backend.steam.NearMatches
import io.github.devziyad.tether.backend.steam.SteamGameConfig
import io.github.devziyad.tether.backend.steam.SteamServices
import io.github.devziyad.tether.backend.steam.SteamSyncEngine
import io.github.devziyad.tether.core.data.TetherDatabase
import io.github.devziyad.tether.core.data.entity.SteamGameEntity
import io.github.devziyad.tether.core.data.entity.SteamSyncStateEntity
import io.github.devziyad.tether.core.model.SnapshotReason
import io.github.devziyad.tether.core.storage.SnapshotStore
import io.github.devziyad.tether.core.sync.Base
import io.github.devziyad.tether.core.sync.GameKey
import io.github.devziyad.tether.core.sync.Head
import io.github.devziyad.tether.core.sync.JournalEntry
import io.github.devziyad.tether.core.sync.SyncOutcome
import io.github.devziyad.tether.core.sync.SyncPorts
import io.github.devziyad.tether.core.sync.SyncRunner
import io.github.devziyad.tether.core.sync.SyncTarget
import io.github.devziyad.tether.core.sync.SyncUnit
import io.github.devziyad.tether.data.RegistryManager

/**
 * The Steam Cloud side of sync (ADR 0007): the same coordinator as for the WebDAV server, with these ports. Only games
 * the user switched on ([io.github.devziyad.tether.core.data.entity.SteamGameEntity.cloudSync]) and that have a
 * `steamCloud` profile in the registry are synced. Its base lives in `steam_sync_state`, apart from the WebDAV base.
 * Everything else (folders, journal, "is the runner open") is shared with [AppSyncPorts].
 */
@Suppress("TooManyFunctions") // one class for the one Steam side: sync ports, the game page's look and the preview
class SteamSyncPorts(
    private val app: AppSyncPorts,
    private val db: TetherDatabase,
    private val store: SnapshotStore,
    private val registry: RegistryManager,
    private val services: SteamServices,
) : SyncPorts {
    /** A game with its Steam side, and for a manual game the unit that says where its local files are. */
    private class Linked(
        val key: GameKey,
        val config: SteamGameConfig,
        val manualUnit: SyncUnit?,
    )

    /**
     * The games linked to Steam: a registry profile with a `steamCloud` entry, or, for a manually added game, the
     * root and patterns the user entered. With [enabledOnly] only the games whose Steam Cloud switch is on (what
     * syncs); without it every linked game (what the game page can look at and clean up).
     */
    private suspend fun linked(enabledOnly: Boolean): List<Linked> {
        val catalog = registry.current().catalog
        val dao = db.steamDao()
        val rows = if (enabledOnly) dao.cloudSyncGames() else dao.linkedGames()
        val fromRegistry = rows.associateWith { catalog.byGameId(it.gameId)?.steamCloud }
        val manual = fromRegistry.filterValues { it == null }.keys.filter { it.cloudRoot != null }
        val units = app.unitsFor(manual.map { it.gameId }).associateBy { it.game.gameId }
        return rows.mapNotNull { row ->
            val cloud = fromRegistry[row]
            val appId = row.appId
            val unit = units[row.gameId]
            when {
                // The registry's mapping, unless the user replaced it with a link of their own (an override keeps the
                // registry's format key: it only changes which cloud files and which app are looked at).
                cloud != null ->
                    Linked(
                        GameKey(row.gameId, cloud.format),
                        overrideOf(row) ?: SteamGameConfig(cloud.appId, CloudMapping(cloud.root, cloud.files)),
                        null,
                    )
                appId != null && unit != null && row.manualFiles().isNotEmpty() && row.cloudRoot != null ->
                    Linked(unit.game, SteamGameConfig(appId, CloudMapping(row.cloudRoot!!, row.manualFiles())), unit)
                else -> null
            }
        }
    }

    /** The user's own link for a registry game, or null if they use the registry's. */
    private fun overrideOf(row: SteamGameEntity): SteamGameConfig? {
        val root = row.cloudRoot
        val appId = row.appId
        return if (root != null && appId != null && row.manualFiles().isNotEmpty()) {
            SteamGameConfig(appId, CloudMapping(root, row.manualFiles()))
        } else {
            null
        }
    }

    private suspend fun configs(enabledOnly: Boolean = true): Map<GameKey, SteamGameConfig> =
        linked(enabledOnly).associate { it.key to it.config }

    /** The key a game syncs under, once it is linked to Steam (switch on or not), or null if it is not linked. */
    suspend fun keyOf(gameId: String): GameKey? =
        linked(enabledOnly = false).firstOrNull { it.key.gameId == gameId }?.key

    /**
     * What a manual link would do to the cloud files Steam lists for [appId], or null if nobody is signed in. Nothing
     * is saved or written; the signed-in account is only read.
     */
    suspend fun previewLink(
        appId: Long,
        root: String,
        patterns: List<String>,
    ): LinkCheck? = services.cloud()?.list(appId)?.let { CloudLinkCheck.check(root, patterns, it) }

    /**
     * Files in the game's folder that sync ignores because their name does not match the patterns, but that look like
     * a save saved under a new name by the file picker (`user1 (1).dat`). Empty if the game is not linked or its folder
     * cannot be read. Reads the local folder only; nothing is sent to Steam.
     */
    suspend fun nearMatches(gameId: String): List<NearMatch> {
        val link = linked(enabledOnly = false).firstOrNull { it.key.gameId == gameId }
        val names = link?.let { app.allFileNames(it.key) }
        return if (link == null || names == null) emptyList() else NearMatches.find(names, link.config.mapping)
    }

    override val remoteName: String = "Steam Cloud"

    /** Null (nothing syncs, no error) while nobody is signed in to Steam. */
    override suspend fun runner(): SyncRunner? = engine(enabledOnly = true)

    private suspend fun engine(enabledOnly: Boolean): SteamSyncEngine? {
        val cloud = services.cloud() ?: return null
        val configs = configs(enabledOnly)
        return SteamSyncEngine(cloud, store) { key -> configs.getValue(key) }
    }

    /** The game's files that Steam Cloud holds now (names relative to the game's cloud folder), or null if unknown. */
    suspend fun cloudFiles(game: GameKey): List<String>? {
        val config = configs(enabledOnly = false)[game]
        val listing = config?.let { services.cloud()?.list(it.appId) }?.takeIf { it.complete }
        return if (config == null || listing == null) {
            null
        } else {
            cloudNames(config, listing)
        }
    }

    private fun cloudNames(
        config: SteamGameConfig,
        listing: CloudListing,
    ): List<String> =
        config.mapping
            .select(listing)
            .keys
            .sorted()

    /**
     * The explicit, confirmed removal of [paths] from Steam Cloud (the only way sync's remote copy ever shrinks, SPEC
     * section 2). Steam's current files are snapshotted first; see [SteamSyncEngine.deleteFromCloud]. The new base is
     * stored. Returns null if nothing could be done (not signed in, or the game is not set up for Steam).
     */
    suspend fun deleteFromCloud(
        game: GameKey,
        paths: Set<String>,
    ): CloudDeletion? {
        val engine = engine(enabledOnly = false)
        val unit = unitsOf(linked(enabledOnly = false)).firstOrNull { it.game == game }
        val result =
            if (engine == null || unit == null) {
                null
            } else {
                val target = SyncTarget(game, unit.tree, base(game), unit.runner, SnapshotReason.MANUAL_SYNC)
                engine.deleteFromCloud(target, paths)
            }
        if (result != null && result.deleted.isNotEmpty()) {
            val text = "Removed ${result.deleted.size} file(s) from Steam Cloud"
            saveBase(game, result.base, System.currentTimeMillis(), text)
        }
        return result
    }

    override suspend fun units(): List<SyncUnit> = unitsOf(linked(enabledOnly = true))

    /** Registry games come from the shared units; a manual game brings its own. */
    private suspend fun unitsOf(linked: List<Linked>): List<SyncUnit> {
        val keys = linked.map { it.key }.toSet()
        return app.units().filter { it.game in keys } + linked.mapNotNull { it.manualUnit }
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

    override suspend fun mayBeOpen(unit: SyncUnit) = app.mayBeOpen(unit)

    override suspend fun repair(unit: SyncUnit) = app.repair(unit)

    override suspend fun newerSaveWaiting(
        unit: SyncUnit,
        head: Head,
    ) = app.newerSaveWaiting(unit, head, remoteName)

    override suspend fun afterSync(
        unit: SyncUnit,
        outcome: SyncOutcome,
        base: Base?,
    ) = app.afterSync(unit, outcome, remoteName)

    /** Playtime logs are a WebDAV matter; Steam keeps its own. */
    override suspend fun afterBatch() = Unit
}
