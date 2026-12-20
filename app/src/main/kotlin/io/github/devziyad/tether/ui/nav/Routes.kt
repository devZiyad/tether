// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.ui.nav

object Routes {
    const val LIBRARY = "library"
    const val FOLDERS = "folders"
    const val GAME = "game/{gameId}"
    const val SETTINGS = "registry"
    const val ADD_GAME = "add-game"
    const val SYNC = "sync"
    const val SYNC_LOG = "sync-log"
    const val STEAM = "steam"

    fun game(gameId: String) = "game/${android.net.Uri.encode(gameId)}"
}
