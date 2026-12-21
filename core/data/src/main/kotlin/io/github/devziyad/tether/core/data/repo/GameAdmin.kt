// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.data.repo

import androidx.room.withTransaction
import io.github.devziyad.tether.core.data.TetherDatabase
import io.github.devziyad.tether.core.data.dao.ManagedRow
import io.github.devziyad.tether.core.data.entity.GameEntity
import io.github.devziyad.tether.core.data.entity.GameOrigin
import io.github.devziyad.tether.core.data.entity.LocationOrigin
import io.github.devziyad.tether.core.data.entity.SaveLocationEntity
import io.github.devziyad.tether.core.data.entity.SteamGameEntity
import io.github.devziyad.tether.core.registry.scan.LocationStats
import io.github.devziyad.tether.core.storage.SnapshotStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

/** What a manual game's snapshots become when the game is removed. */
public enum class SnapshotsOnRemove {
    /** The snapshots stay in Tether's own storage; the game is listed under "Hidden and removed games". */
    KEEP,

    /** The snapshots are deleted from Tether's own storage. */
    DISCARD,
}

/** Why an edit or a removal did nothing. The text is meant for the user. */
public class GameAdminRefusal(
    public val reason: String,
)

/** The new values of a manual game. The files are not read here: [stats] is what the caller found at the new place. */
public data class ManualGameEdit(
    val name: String,
    val folderId: Long,
    val rootPath: String,
    val patterns: List<String>,
    val stats: LocationStats,
)

/**
 * Managing the library: hiding, pausing, removing and editing games.
 *
 * Nothing here can touch a save file on the device or on a remote: this class has no access to a folder or to a
 * backend, only to the database and to Tether's own snapshot store. A removed game's snapshots are the one thing it
 * may delete, and only when the user said so ([SnapshotsOnRemove.DISCARD], or [forget]).
 */
public class GameAdmin(
    private val db: TetherDatabase,
    private val store: SnapshotStore,
) {
    private val games = db.gameDao()
    private val locations = db.locationDao()

    /**
     * Saves a new Steam link for a manual game (the caller has just previewed exactly these values). A different link
     * is a different remote, so what this device last agreed on with Steam no longer applies and is forgotten, and the
     * Steam Cloud switch (and presence) go back to off: the user turns sync on again, on purpose. Nothing is read from
     * or written to Steam or to any file here.
     */
    public suspend fun relinkSteam(
        gameId: String,
        appId: Long,
        root: String,
        patterns: List<String>,
    ) {
        db.withTransaction {
            val steam = db.steamDao()
            steam.clearSyncState(gameId)
            steam.putGame(
                SteamGameEntity(
                    gameId,
                    appId,
                    cloudSync = false,
                    presence = false,
                    cloudRoot = root,
                    cloudFiles = patterns.joinToString("\n"),
                ),
            )
        }
    }

    /** The games the user hid or paused, including removed games whose snapshots were kept. */
    public fun observeManaged(): Flow<List<ManagedRow>> = games.observeManaged()

    /** Hides (or shows again) a game. Works for any game; a rescan never changes it. */
    public suspend fun setHidden(
        gameId: String,
        hidden: Boolean,
    ) {
        games.setHidden(gameId, hidden)
    }

    /** Pauses (or resumes) syncing of a game with the server and with Steam. Files and snapshots are untouched. */
    public suspend fun setSyncPaused(
        gameId: String,
        paused: Boolean,
    ) {
        games.setSyncPaused(gameId, paused)
    }

    /** True for a game the user added by hand: the only kind that can be removed or edited. */
    public suspend fun isManual(gameId: String): Boolean {
        val game = games.getGame(gameId) ?: return false
        val all = locations.locationsFor(gameId)
        return game.origin == GameOrigin.LOCAL && all.isNotEmpty() && all.all { it.origin == LocationOrigin.MANUAL }
    }

    /**
     * Removes a manual game: its entry, its locations, its Steam link and its sync base. No file on the device or on a
     * remote is touched. With [SnapshotsOnRemove.KEEP] the game stays as a hidden entry with its snapshots; with
     * [SnapshotsOnRemove.DISCARD] its snapshots are deleted from Tether's own storage too.
     */
    public suspend fun removeManual(
        gameId: String,
        snapshots: SnapshotsOnRemove,
    ): GameAdminRefusal? {
        if (!isManual(gameId)) return GameAdminRefusal("Only a game you added by hand can be removed.")
        db.withTransaction {
            locations.locationsFor(gameId).forEach { locations.deleteLocation(it.id) }
            forgetSyncAndSteam(gameId)
            games.setHidden(gameId, true)
        }
        // Nothing to keep means nothing to list under "removed games" either.
        val nothingToKeep = withContext(Dispatchers.IO) { store.list(gameId).isEmpty() }
        if (snapshots == SnapshotsOnRemove.DISCARD || nothingToKeep) discardSnapshots(gameId)
        return null
    }

    /** Deletes a removed game's kept snapshots and its entry. Refuses for a game that still has a location. */
    public suspend fun forget(gameId: String): GameAdminRefusal? {
        val game = games.getGame(gameId) ?: return null
        return if (!game.hidden || locations.locationsFor(gameId).isNotEmpty()) {
            GameAdminRefusal("This game still has a save location. Remove it first.")
        } else {
            discardSnapshots(gameId)
            null
        }
    }

    /**
     * Applies an edit to a manual game with one location. A new name only renames. A new folder, sub-folder or pattern
     * list also forgets what this device agreed on with the server and with Steam, and switches Steam Cloud off for
     * the game until the user turns it on again: the old agreement was about other files.
     */
    public suspend fun editManual(
        gameId: String,
        edit: ManualGameEdit,
    ): GameAdminRefusal? {
        val name = edit.name.trim()
        val location = locations.locationsFor(gameId).singleOrNull()
        val game = games.getGame(gameId)
        return when {
            game == null || !isManual(gameId) || location == null ->
                GameAdminRefusal("Only a game you added by hand, with one save location, can be edited.")
            name.isEmpty() -> GameAdminRefusal("Enter a name.")
            edit.patterns.isEmpty() -> GameAdminRefusal("Enter at least one file pattern.")
            edit.stats.fileCount == 0 ->
                GameAdminRefusal(
                    "No files match there. Check the sub-folder and the patterns.",
                )
            else -> {
                db.withTransaction { apply(game, location, edit.copy(name = name)) }
                null
            }
        }
    }

    private suspend fun apply(
        game: GameEntity,
        location: SaveLocationEntity,
        edit: ManualGameEdit,
    ) {
        if (game.name != edit.name) games.updateGame(game.copy(name = edit.name))
        val moved =
            location.folderId != edit.folderId ||
                location.rootPath != edit.rootPath ||
                location.patterns != edit.patterns
        if (moved) {
            locations.updateLocation(
                location.copy(
                    folderId = edit.folderId,
                    rootPath = edit.rootPath,
                    patterns = edit.patterns,
                    totalBytes = edit.stats.totalBytes,
                    fileCount = edit.stats.fileCount,
                    newestMtime = edit.stats.newestMtime,
                    lastScanAt = System.currentTimeMillis(),
                ),
            )
            db.syncStateDao().clear(game.gameId)
            db.steamDao().clearSyncState(game.gameId)
            db.steamDao().switchCloudSyncOff(game.gameId)
        }
    }

    private suspend fun forgetSyncAndSteam(gameId: String) {
        db.syncStateDao().clear(gameId)
        db.steamDao().clearSyncState(gameId)
        db.steamDao().deleteGame(gameId)
    }

    private suspend fun discardSnapshots(gameId: String) {
        withContext(Dispatchers.IO) {
            val known = db.snapshotDao().idsForGame(gameId) + store.list(gameId).map { it.snapshotId }
            known.distinct().forEach(store::delete)
            store.gc()
        }
        games.deleteGame(gameId)
    }
}
