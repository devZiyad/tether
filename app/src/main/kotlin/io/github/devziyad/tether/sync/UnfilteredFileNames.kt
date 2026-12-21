// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.sync

import io.github.devziyad.tether.core.data.TetherDatabase
import io.github.devziyad.tether.core.sync.GameKey
import io.github.devziyad.tether.scan.FolderAccess

/**
 * Lists a game's folder without the location's file patterns, so the game page can tell the user about files that sync
 * ignores (near-matches, `NearMatches`). It only reads names: nothing is opened, written, snapshotted or synced.
 */
class UnfilteredFileNames(
    private val db: TetherDatabase,
    private val access: FolderAccess,
) {
    /**
     * Every file name (relative to the location's folder) in the first granted location of [game] with the same save
     * format, or null if there is none or its folder can no longer be read.
     */
    suspend fun of(game: GameKey): List<String>? =
        db
            .locationDao()
            .locationsOf(listOf(game.gameId))
            .filter { it.format == game.format }
            .firstNotNullOfOrNull { location ->
                db
                    .folderDao()
                    .get(location.folderId)
                    ?.takeIf { access.isAccessible(it) }
                    ?.let { access.tree(it, location.rootPath).list().map { file -> file.path } }
            }
}
