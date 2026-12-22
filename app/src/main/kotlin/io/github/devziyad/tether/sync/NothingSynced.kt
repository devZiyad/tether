// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.sync

import io.github.devziyad.tether.core.data.TetherDatabase
import io.github.devziyad.tether.core.data.entity.GameEntity
import io.github.devziyad.tether.core.data.entity.GameOrigin
import io.github.devziyad.tether.scan.FolderAccess

/** Finds out why "Sync now" had nothing to do, so that the message names the real reason and what to do about it. */
class NothingSynced(
    private val db: TetherDatabase,
    private val access: FolderAccess,
    private val hasServer: suspend () -> Boolean,
    private val hasSteam: suspend () -> Boolean,
) {
    suspend fun reasonFor(gameId: String): String {
        val game = db.gameDao().getGame(gameId)
        val onSteam =
            db.steamDao().cloudSyncGames().any {
                it.gameId == gameId && (game?.origin == GameOrigin.REGISTRY || it.cloudRoot != null)
            }
        return when {
            game == null -> "This game is no longer in the library."
            game.syncPaused -> "Not synced: syncing is paused for this game."
            !canRead(gameId) ->
                "Not synced: Tether has no access to this game's save folder. Grant it again under Folders."
            else -> missingRemote(game, onSteam)
        }
    }

    private suspend fun missingRemote(
        game: GameEntity,
        onSteam: Boolean,
    ): String =
        when {
            onSteam && !hasSteam() -> "Not synced: nobody is signed in to Steam (Sync, then Steam account)."
            game.origin == GameOrigin.LOCAL && !onSteam ->
                "Not synced: this game is not in Tether's game list, so it can only sync with Steam Cloud. Link it " +
                    "and switch that on below."
            !onSteam && !hasServer() -> "Not synced: no server is set up. Add one under Sync."
            else -> FAILED
        }

    /** For "Sync all". */
    suspend fun reasonForAll(): String =
        when {
            !hasServer() && !hasSteam() -> "Nothing was synced: no server is set up and nobody is signed in to Steam."
            else ->
                "Nothing was synced. Paused games, games you added by hand without a Steam link, and games whose " +
                    "folder Tether cannot read are left out. The log below shows any error."
        }

    private suspend fun canRead(gameId: String): Boolean =
        db.locationDao().locationsFor(gameId).any { location ->
            db.folderDao().get(location.folderId)?.let { access.isAccessible(it) } == true
        }

    private companion object {
        const val FAILED = "Not synced. The Sync log shows what went wrong."
    }
}
